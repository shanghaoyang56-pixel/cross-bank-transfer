package com.ctb.account.tcc;

import org.apache.seata.rm.tcc.api.BusinessActionContext;
import org.apache.seata.rm.tcc.api.BusinessActionContextParameter;
import org.apache.seata.rm.tcc.api.LocalTCC;
import org.apache.seata.rm.tcc.api.TwoPhaseBusinessAction;

/**
 * 付款行 TCC 动作：Try 冻结 / Confirm 扣款 / Cancel 解冻。
 * <p>
 * 调用 {@link #prepare} 时，Seata 代理先向 TC 注册分支事务，再执行 Try；
 * 全局提交或回滚时，TC 回调 {@link #confirm} 或 {@link #cancel}，
 * 并带回 Try 时通过 {@code @BusinessActionContextParameter} 保存的参数。
 * <p>
 * 没有开启 Seata 自带的 useTCCFence：幂等、空回滚、悬挂由 {@link TccBranchGuard} 手动实现。
 */
@LocalTCC
public interface TransferOutTccAction {

    String NAME = "transferOut";

    @TwoPhaseBusinessAction(name = NAME, commitMethod = "confirm", rollbackMethod = "cancel")
    boolean prepare(BusinessActionContext ctx,
                    @BusinessActionContextParameter(paramName = TccBranchGuard.CTX_BANK_CODE) String bankCode,
                    @BusinessActionContextParameter(paramName = TccBranchGuard.CTX_TRANSFER_NO) String transferNo,
                    @BusinessActionContextParameter(paramName = TccBranchGuard.CTX_ACCOUNT_NO) String accountNo,
                    @BusinessActionContextParameter(paramName = TccBranchGuard.CTX_AMOUNT) String amount,
                    String remark);

    boolean confirm(BusinessActionContext ctx);

    boolean cancel(BusinessActionContext ctx);
}
