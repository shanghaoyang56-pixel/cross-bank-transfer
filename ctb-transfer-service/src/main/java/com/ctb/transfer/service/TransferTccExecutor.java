package com.ctb.transfer.service;

import com.ctb.account.api.BankCode;
import com.ctb.account.api.dto.TccTransferRequest;
import com.ctb.transfer.client.BankClientRouter;
import com.ctb.transfer.domain.TransferOrder;
import com.ctb.transfer.mapper.TransferOrderMapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.apache.seata.core.context.RootContext;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.springframework.stereotype.Component;

import static com.ctb.transfer.client.RemoteResults.unwrap;

/**
 * 全局事务（TM）：依次调用付款行、收款行的 TCC Try。
 * <ul>
 *   <li>方法正常返回：Seata 发起全局提交，TC 回调两家银行的 Confirm；</li>
 *   <li>方法抛出任何异常：Seata 发起全局回滚，TC 回调已注册分支的 Cancel。</li>
 * </ul>
 * 单独放在一个 Bean 里，保证 @GlobalTransactional 通过代理生效（同类内部调用不会经过代理）。
 */
@Component
public class TransferTccExecutor {

    /** 必须大于 @GlobalTransactional 的 timeoutMills，用于演示 TC 超时回滚 */
    static final long SIMULATED_HANG_MILLIS = 35_000;

    private final BankClientRouter router;
    private final TransferOrderMapper orderMapper;

    public TransferTccExecutor(BankClientRouter router, TransferOrderMapper orderMapper) {
        this.router = router;
        this.orderMapper = orderMapper;
    }

    @GlobalTransactional(name = "cross-bank-transfer", timeoutMills = 30_000, rollbackFor = Exception.class)
    public void execute(TransferOrder order, FaultType fault, TransferProgress progress) {
        String xid = RootContext.getXID();
        progress.setXid(xid);
        // 立即记录 xid（本地更新，直接提交，不受全局事务回滚影响）：即使服务随后崩溃，也能凭 xid 追查
        if (xid != null) {
            orderMapper.update(null, new LambdaUpdateWrapper<TransferOrder>()
                    .set(TransferOrder::getXid, xid)
                    .eq(TransferOrder::getId, order.getId()));
        }

        // 先付款行：余额不足时尽早失败，收款行不必参与
        unwrap(router.route(BankCode.of(order.getPayerBank())).tryTransferOut(new TccTransferRequest(
                order.getTransferNo(), order.getPayerAccountNo(), null, order.getAmount(),
                order.getPayeeBank(), order.getPayeeAccountNo())));

        unwrap(router.route(BankCode.of(order.getPayeeBank())).tryTransferIn(new TccTransferRequest(
                order.getTransferNo(), order.getPayeeAccountNo(), order.getPayeeName(), order.getAmount(),
                order.getPayerBank(), order.getPayerAccountNo())));

        if (fault == FaultType.AFTER_TRIES) {
            throw new IllegalStateException("[故障注入] 两个分支 Try 均已成功，在全局提交前抛出异常");
        }
        progress.markTriesCompleted();

        if (fault == FaultType.TIMEOUT_AFTER_TRIES) {
            // 方法本身正常返回，但耗时超过全局事务超时：TC 先超时回滚，随后 TM 的提交请求失败
            try {
                Thread.sleep(SIMULATED_HANG_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
