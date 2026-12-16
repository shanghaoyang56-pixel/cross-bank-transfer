package com.ctb.account.tcc;

import org.apache.seata.rm.tcc.api.BusinessActionContext;
import org.apache.seata.rm.tcc.api.BusinessActionContextParameter;
import org.apache.seata.rm.tcc.api.LocalTCC;
import org.apache.seata.rm.tcc.api.TwoPhaseBusinessAction;

/**
 * 收款行 TCC 动作：Try 校验并登记待入账 / Confirm 入账 / Cancel 撤销登记。
 */
@LocalTCC
public interface TransferInTccAction {

    String NAME = "transferIn";

    @TwoPhaseBusinessAction(name = NAME, commitMethod = "confirm", rollbackMethod = "cancel")
    boolean prepare(BusinessActionContext ctx,
                    @BusinessActionContextParameter(paramName = TccBranchGuard.CTX_BANK_CODE) String bankCode,
                    @BusinessActionContextParameter(paramName = TccBranchGuard.CTX_TRANSFER_NO) String transferNo,
                    @BusinessActionContextParameter(paramName = TccBranchGuard.CTX_ACCOUNT_NO) String accountNo,
                    @BusinessActionContextParameter(paramName = TccBranchGuard.CTX_AMOUNT) String amount,
                    String accountName,
                    String remark);

    boolean confirm(BusinessActionContext ctx);

    boolean cancel(BusinessActionContext ctx);
}
