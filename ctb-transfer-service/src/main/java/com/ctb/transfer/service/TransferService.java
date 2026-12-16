package com.ctb.transfer.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.ctb.account.api.BankCode;
import com.ctb.account.api.dto.AccountDTO;
import com.ctb.common.api.ErrorCode;
import com.ctb.common.exception.BizException;
import com.ctb.transfer.client.BankClientRouter;
import com.ctb.transfer.domain.TransferOrder;
import com.ctb.transfer.domain.TransferStatus;
import com.ctb.transfer.dto.TransferDTO;
import com.ctb.transfer.dto.TransferRequest;
import com.ctb.transfer.mapper.TransferOrderMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;

import static com.ctb.transfer.client.RemoteResults.unwrap;

/**
 * 跨行转账编排：
 * <ol>
 *   <li>参数校验，创建转账单（request_id 唯一索引保证幂等）</li>
 *   <li>预校验收款账户（存在、户名一致），失败则不必开启全局事务</li>
 *   <li>转账单 INIT -> PROCESSING，开启 Seata 全局事务执行两个 TCC 分支</li>
 *   <li>根据全局事务结果推进为 SUCCESS / FAILED；结果未知时保持 PROCESSING</li>
 * </ol>
 * 转账单状态更新是本地操作，不在全局事务内：全局事务回滚不应把“失败”这条记录也回滚掉。
 */
@Service
public class TransferService {

    private static final Logger log = LoggerFactory.getLogger(TransferService.class);
    private static final String CURRENCY = "CNY";

    private final TransferOrderMapper orderMapper;
    private final BankClientRouter router;
    private final TransferTccExecutor executor;

    public TransferService(TransferOrderMapper orderMapper, BankClientRouter router, TransferTccExecutor executor) {
        this.orderMapper = orderMapper;
        this.router = router;
        this.executor = executor;
    }

    public TransferDTO transfer(TransferRequest request, FaultType fault) {
        BankCode payerBank = parseBank(request.payerBank());
        BankCode payeeBank = parseBank(request.payeeBank());
        if (payerBank == payeeBank && request.payerAccountNo().equals(request.payeeAccountNo())) {
            throw new BizException(ErrorCode.TRANSFER_SAME_ACCOUNT);
        }
        BigDecimal amount = request.amount().setScale(2, RoundingMode.UNNECESSARY);

        TransferOrder order = new TransferOrder();
        order.setTransferNo("TF" + IdWorker.getIdStr());
        order.setRequestId(request.requestId());
        order.setPayerBank(payerBank.getCode());
        order.setPayerAccountNo(request.payerAccountNo());
        order.setPayeeBank(payeeBank.getCode());
        order.setPayeeAccountNo(request.payeeAccountNo());
        order.setPayeeName(request.payeeName());
        order.setAmount(amount);
        order.setCurrency(CURRENCY);
        order.setStatus(TransferStatus.INIT);
        try {
            orderMapper.insert(order);
        } catch (DuplicateKeyException e) {
            // 重复提交：返回已有转账单的当前状态，不重复执行
            TransferOrder existing = findByRequestId(request.requestId());
            if (!sameRequest(existing, order)) {
                throw new BizException(ErrorCode.DUPLICATE_REQUEST, "requestId 已被用于另一笔转账 " + existing.getTransferNo());
            }
            log.info("duplicate transfer request {}, return {}", request.requestId(), existing.getTransferNo());
            return toDto(existing);
        }

        // 预校验收款账户：失败直接结束，不开启全局事务
        try {
            AccountDTO payee = unwrap(router.route(payeeBank).getAccount(request.payeeAccountNo()));
            if (!payee.customerName().equals(request.payeeName())) {
                throw new BizException(ErrorCode.ACCOUNT_NAME_MISMATCH);
            }
        } catch (Exception e) {
            finish(order, TransferStatus.INIT, TransferStatus.FAILED, null, "收款账户校验失败：" + reason(e));
            return toDto(reload(order));
        }

        if (!transit(order, TransferStatus.INIT, TransferStatus.PROCESSING)) {
            return toDto(reload(order));
        }

        TransferProgress progress = new TransferProgress();
        try {
            executor.execute(order, fault, progress);
            if (fault == FaultType.COMMIT_RESPONSE_LOST) {
                // 全局事务实际已提交，但假装没收到结果：转账单停在 PROCESSING，等待核实任务推进
                log.warn("[fault] transfer {} committed but response treated as lost, xid={}", order.getTransferNo(), progress.getXid());
                markUnknown(order, progress.getXid(), "[故障注入] 提交响应丢失，结果待核实");
                return toDto(reload(order));
            }
            finish(order, TransferStatus.PROCESSING, TransferStatus.SUCCESS, progress.getXid(), null);
        } catch (Exception e) {
            if (!progress.isTriesCompleted()) {
                // 提交前失败：全局事务必然回滚，TC 会回调各分支 Cancel
                log.info("transfer {} failed and rolled back, xid={}: {}", order.getTransferNo(), progress.getXid(), reason(e));
                finish(order, TransferStatus.PROCESSING, TransferStatus.FAILED, progress.getXid(), reason(e));
            } else {
                // 提交阶段异常：结果未知，保持 PROCESSING，由 TransferReconciler 核实后推进
                log.error("transfer {} commit outcome unknown, xid={}", order.getTransferNo(), progress.getXid(), e);
                markUnknown(order, progress.getXid(), "提交结果未知，待核实：" + reason(e));
            }
        }
        return toDto(reload(order));
    }

    public TransferDTO get(String transferNo) {
        TransferOrder order = orderMapper.selectOne(new LambdaQueryWrapper<TransferOrder>()
                .eq(TransferOrder::getTransferNo, transferNo));
        if (order == null) {
            throw new BizException(ErrorCode.TRANSFER_NOT_FOUND, transferNo);
        }
        return toDto(order);
    }

    // ------------------------------------------------------------------ 状态推进

    /** 条件更新推进状态，防止并发或重复处理把状态改乱 */
    private boolean transit(TransferOrder order, TransferStatus from, TransferStatus to) {
        return orderMapper.update(null, new LambdaUpdateWrapper<TransferOrder>()
                .set(TransferOrder::getStatus, to)
                .eq(TransferOrder::getId, order.getId())
                .eq(TransferOrder::getStatus, from)) == 1;
    }

    /** 条件推进状态；返回是否推进成功。xid 为空时保留已记录的值 */
    boolean finish(TransferOrder order, TransferStatus from, TransferStatus to, String xid, String failReason) {
        LambdaUpdateWrapper<TransferOrder> update = new LambdaUpdateWrapper<TransferOrder>()
                .set(TransferOrder::getStatus, to)
                .set(TransferOrder::getFailReason, truncate(failReason))
                .eq(TransferOrder::getId, order.getId())
                .eq(TransferOrder::getStatus, from);
        if (xid != null) {
            update.set(TransferOrder::getXid, xid);
        }
        if (to == TransferStatus.SUCCESS || to == TransferStatus.FAILED) {
            update.setSql("finished_at = NOW(3)");
        }
        return orderMapper.update(null, update) == 1;
    }

    /** 结果未知：状态保持 PROCESSING，只记录原因 */
    void markUnknown(TransferOrder order, String xid, String reason) {
        LambdaUpdateWrapper<TransferOrder> update = new LambdaUpdateWrapper<TransferOrder>()
                .set(TransferOrder::getFailReason, truncate(reason))
                .eq(TransferOrder::getId, order.getId())
                .eq(TransferOrder::getStatus, TransferStatus.PROCESSING);
        if (xid != null) {
            update.set(TransferOrder::getXid, xid);
        }
        orderMapper.update(null, update);
    }

    // ------------------------------------------------------------------ helpers

    private static BankCode parseBank(String code) {
        try {
            return BankCode.of(code);
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.BAD_REQUEST, "未知银行代码 " + code);
        }
    }

    private static boolean sameRequest(TransferOrder a, TransferOrder b) {
        return a.getPayerBank().equals(b.getPayerBank())
                && a.getPayerAccountNo().equals(b.getPayerAccountNo())
                && a.getPayeeBank().equals(b.getPayeeBank())
                && a.getPayeeAccountNo().equals(b.getPayeeAccountNo())
                && a.getAmount().compareTo(b.getAmount()) == 0;
    }

    /**
     * 异常原因说明。Seata 在 TM 侧抛出的是受检异常（如提交前检测到超时），经过 Spring 代理会被包装成
     * UndeclaredThrowableException，消息为空，所以这里取最底层的原因。
     */
    private static String reason(Exception e) {
        if (e instanceof BizException) {
            return e.getMessage();
        }
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName() + ": " + root.getMessage();
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 250 ? s : s.substring(0, 250);
    }

    private TransferOrder findByRequestId(String requestId) {
        return orderMapper.selectOne(new LambdaQueryWrapper<TransferOrder>()
                .eq(TransferOrder::getRequestId, requestId));
    }

    private TransferOrder reload(TransferOrder order) {
        return orderMapper.selectById(order.getId());
    }

    static TransferDTO toDto(TransferOrder o) {
        return new TransferDTO(o.getTransferNo(), o.getRequestId(), o.getPayerBank(), o.getPayerAccountNo(),
                o.getPayeeBank(), o.getPayeeAccountNo(), o.getPayeeName(), o.getAmount(), o.getCurrency(),
                o.getStatus().name(), o.getXid(), o.getFailReason(), o.getFinishedAt(), o.getCreatedAt(), o.getUpdatedAt());
    }
}
