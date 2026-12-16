package com.ctb.transfer.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ctb.account.api.BankCode;
import com.ctb.account.api.dto.TransferLegDTO;
import com.ctb.common.api.ErrorCode;
import com.ctb.common.exception.BizException;
import com.ctb.transfer.client.BankClientRouter;
import com.ctb.transfer.config.TransferProperties;
import com.ctb.transfer.domain.TransferOrder;
import com.ctb.transfer.domain.TransferStatus;
import com.ctb.transfer.mapper.TransferOrderMapper;
import org.apache.seata.tm.api.GlobalTransactionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

import static com.ctb.transfer.client.RemoteResults.unwrap;

/**
 * 核实并推进“卡住”的转账单（INIT / PROCESSING 停留超过 minAgeSeconds）。
 *
 * <h3>为什么不直接问 Seata TC</h3>
 * TC 只保存进行中的全局事务：事务一结束（无论提交还是回滚），会话就被删除，
 * 再查询只能得到 Finished，分不清是提交了还是回滚了。所以这里以两家银行的流水为准，
 * TC 状态只记录到日志里辅助排查。
 *
 * <h3>判定规则（转出 = 付款行流水，转入 = 收款行流水）</h3>
 * <pre>
 * 任一方 POSTED 且任一方 CANCELLED  -> 资金状态不一致：保持 PROCESSING，告警人工处理
 * 任一方 POSTED                     -> SUCCESS（Confirm 只会在全局提交后发生；另一方若仍 PENDING，TC 会继续重试）
 * 任一方 CANCELLED                  -> FAILED （Cancel 只会在全局回滚后发生）
 * 两方都 NONE                       -> FAILED （停留已超过全局事务超时，TC 必然已回滚，迟到的 Try 也无法再注册分支）
 * 其他（有 PENDING，没有二阶段结果） -> 暂不处理，等待 TC 完成二阶段
 * INIT                              -> FAILED （还没开始执行就中断了，没有调用过任何银行）
 * </pre>
 * 多个实例同时运行时，状态推进使用条件更新（WHERE status = 原状态），不会重复推进。
 */
@Component
public class TransferReconciler {

    private static final Logger log = LoggerFactory.getLogger(TransferReconciler.class);

    public enum Decision { SUCCESS, FAILED, UNDECIDED, INCONSISTENT, TOO_YOUNG, ALREADY_FINAL, ERROR }

    /**
     * @param tcStatus Seata TC 中的全局事务状态，仅供排查（Finished 表示 TC 已删除该事务记录）
     */
    public record Outcome(String transferNo, Decision decision, String payerLeg, String payeeLeg,
                          String tcStatus, String orderStatus) {
    }

    private final TransferOrderMapper orderMapper;
    private final BankClientRouter router;
    private final TransferService transferService;
    private final TransferProperties.Reconcile config;

    public TransferReconciler(TransferOrderMapper orderMapper, BankClientRouter router,
                              TransferService transferService, TransferProperties properties) {
        this.orderMapper = orderMapper;
        this.router = router;
        this.transferService = transferService;
        this.config = properties.reconcile();
    }

    @Scheduled(initialDelayString = "${ctb.transfer.reconcile.interval-ms:30000}",
            fixedDelayString = "${ctb.transfer.reconcile.interval-ms:30000}")
    public void scheduledScan() {
        if (!config.enabled()) {
            return;
        }
        List<Outcome> outcomes = scan();
        if (!outcomes.isEmpty()) {
            log.info("reconcile round finished: {}", outcomes);
        }
    }

    /** 扫描并处理一批卡住的转账单 */
    public List<Outcome> scan() {
        List<TransferOrder> stuck = orderMapper.selectList(oldEnough(new LambdaQueryWrapper<TransferOrder>()
                .in(TransferOrder::getStatus, TransferStatus.INIT, TransferStatus.PROCESSING))
                .orderByAsc(TransferOrder::getId)
                .last("LIMIT " + config.batchSize()));
        List<Outcome> outcomes = new ArrayList<>();
        for (TransferOrder order : stuck) {
            outcomes.add(reconcileSafely(order));
        }
        return outcomes;
    }

    /** 手动核实单笔（同样要求停留时间足够长） */
    public Outcome reconcile(String transferNo) {
        TransferOrder order = orderMapper.selectOne(new LambdaQueryWrapper<TransferOrder>()
                .eq(TransferOrder::getTransferNo, transferNo));
        if (order == null) {
            throw new BizException(ErrorCode.TRANSFER_NOT_FOUND, transferNo);
        }
        if (order.getStatus() == TransferStatus.SUCCESS || order.getStatus() == TransferStatus.FAILED) {
            return outcome(order, Decision.ALREADY_FINAL, null, null, null);
        }
        boolean old = orderMapper.selectCount(oldEnough(new LambdaQueryWrapper<TransferOrder>()
                .eq(TransferOrder::getId, order.getId()))) > 0;
        if (!old) {
            return outcome(order, Decision.TOO_YOUNG, null, null, null);
        }
        return reconcileSafely(order);
    }

    private Outcome reconcileSafely(TransferOrder order) {
        try {
            return reconcileOne(order);
        } catch (Exception e) {
            log.warn("reconcile {} failed, will retry next round: {}", order.getTransferNo(), e.toString());
            return outcome(order, Decision.ERROR, null, null, null);
        }
    }

    private Outcome reconcileOne(TransferOrder order) {
        if (order.getStatus() == TransferStatus.INIT) {
            transferService.finish(order, TransferStatus.INIT, TransferStatus.FAILED, null, "受理后未开始执行即中断，已关闭");
            return outcome(order, Decision.FAILED, null, null, null);
        }

        String payer = unwrap(router.route(BankCode.of(order.getPayerBank()))
                .queryTransferLeg(order.getTransferNo(), "D")).status();
        String payee = unwrap(router.route(BankCode.of(order.getPayeeBank()))
                .queryTransferLeg(order.getTransferNo(), "C")).status();
        String tcStatus = tcStatus(order.getXid());
        // 注意不能用 Set.of：两边状态相同（如都是 NONE）时它会因重复元素抛异常
        List<String> legs = List.of(payer, payee);

        Decision decision;
        if (legs.contains(TransferLegDTO.POSTED) && legs.contains(TransferLegDTO.CANCELLED)) {
            decision = Decision.INCONSISTENT;
            log.error("[ALERT] transfer {} inconsistent: payer={} payee={} xid={}",
                    order.getTransferNo(), payer, payee, order.getXid());
            transferService.markUnknown(order, null,
                    "资金状态不一致（转出 " + payer + " / 转入 " + payee + "），需人工处理");
        } else if (legs.contains(TransferLegDTO.POSTED)) {
            decision = Decision.SUCCESS;
            transferService.finish(order, TransferStatus.PROCESSING, TransferStatus.SUCCESS, null, null);
        } else if (legs.contains(TransferLegDTO.CANCELLED)) {
            decision = Decision.FAILED;
            transferService.finish(order, TransferStatus.PROCESSING, TransferStatus.FAILED, null,
                    "核实：全局事务已回滚（转出 " + payer + " / 转入 " + payee + "）");
        } else if (TransferLegDTO.NONE.equals(payer) && TransferLegDTO.NONE.equals(payee)) {
            decision = Decision.FAILED;
            transferService.finish(order, TransferStatus.PROCESSING, TransferStatus.FAILED, null,
                    "核实：两家银行均无该转账流水，全局事务已超时回滚");
        } else {
            decision = Decision.UNDECIDED;
            log.warn("transfer {} still waiting for TC second phase: payer={} payee={} tc={}",
                    order.getTransferNo(), payer, payee, tcStatus);
        }
        log.info("reconciled {}: {} (payer={} payee={} tc={})", order.getTransferNo(), decision, payer, payee, tcStatus);
        return outcome(order, decision, payer, payee, tcStatus);
    }

    /** 停留时间用数据库时间计算，避免应用服务器与数据库时区或时钟不一致 */
    private LambdaQueryWrapper<TransferOrder> oldEnough(LambdaQueryWrapper<TransferOrder> wrapper) {
        return wrapper.apply("updated_at < NOW(3) - INTERVAL {0} SECOND", config.minAgeSeconds());
    }

    /** 查询 TC 中的全局事务状态，仅用于日志排查；TC 不可用时不影响核实 */
    private static String tcStatus(String xid) {
        if (xid == null) {
            return "N/A";
        }
        try {
            return GlobalTransactionContext.reload(xid).getStatus().name();
        } catch (Exception e) {
            return "UNAVAILABLE";
        }
    }

    private Outcome outcome(TransferOrder order, Decision decision, String payer, String payee, String tc) {
        TransferOrder current = orderMapper.selectById(order.getId());
        return new Outcome(order.getTransferNo(), decision, payer, payee, tc, current.getStatus().name());
    }
}
