package com.ctb.transfer.service;

import com.ctb.account.api.BankCode;
import com.ctb.account.api.dto.TccTransferRequest;
import com.ctb.transfer.client.BankClientRouter;
import com.ctb.transfer.domain.TransferOrder;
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

    private final BankClientRouter router;

    public TransferTccExecutor(BankClientRouter router) {
        this.router = router;
    }

    @GlobalTransactional(name = "cross-bank-transfer", timeoutMills = 30_000, rollbackFor = Exception.class)
    public void execute(TransferOrder order, boolean injectFault, TransferProgress progress) {
        progress.setXid(RootContext.getXID());

        // 先付款行：余额不足时尽早失败，收款行不必参与
        unwrap(router.route(BankCode.of(order.getPayerBank())).tryTransferOut(new TccTransferRequest(
                order.getTransferNo(), order.getPayerAccountNo(), null, order.getAmount(),
                order.getPayeeBank(), order.getPayeeAccountNo())));

        unwrap(router.route(BankCode.of(order.getPayeeBank())).tryTransferIn(new TccTransferRequest(
                order.getTransferNo(), order.getPayeeAccountNo(), order.getPayeeName(), order.getAmount(),
                order.getPayerBank(), order.getPayerAccountNo())));

        if (injectFault) {
            throw new IllegalStateException("[故障注入] 两个分支 Try 均已成功，在全局提交前抛出异常");
        }
        progress.markTriesCompleted();
    }
}
