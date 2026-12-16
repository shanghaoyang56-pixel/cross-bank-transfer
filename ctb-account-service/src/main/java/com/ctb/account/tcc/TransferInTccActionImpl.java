package com.ctb.account.tcc;

import com.ctb.account.service.TransferPostingService;
import org.apache.seata.rm.tcc.api.BusinessActionContext;
import org.apache.seata.rm.tcc.api.BusinessActionContextParameter;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

@Component
public class TransferInTccActionImpl implements TransferInTccAction {

    private final TccBranchGuard guard;
    private final TransferPostingService posting;

    public TransferInTccActionImpl(TccBranchGuard guard, TransferPostingService posting) {
        this.guard = guard;
        this.posting = posting;
    }

    /**
     * 注意：{@code @BusinessActionContextParameter} 必须标在实现类的参数上。
     * Seata 代理拦截到的是实现类的方法，只标在接口上时读不到，二阶段拿到的上下文是空的。
     */
    @Override
    public boolean prepare(BusinessActionContext ctx,
                           @BusinessActionContextParameter(paramName = TccBranchGuard.CTX_BANK_CODE) String bankCode,
                           @BusinessActionContextParameter(paramName = TccBranchGuard.CTX_TRANSFER_NO) String transferNo,
                           @BusinessActionContextParameter(paramName = TccBranchGuard.CTX_ACCOUNT_NO) String accountNo,
                           @BusinessActionContextParameter(paramName = TccBranchGuard.CTX_AMOUNT) String amount,
                           String accountName, String remark) {
        guard.doTry(ctx, NAME, transferNo, () -> posting.reserveIn(transferNo, accountNo, accountName, new BigDecimal(amount), remark));
        return true;
    }

    @Override
    public boolean confirm(BusinessActionContext ctx) {
        return guard.doConfirm(ctx, NAME, () -> posting.confirmIn(transferNo(ctx), accountNo(ctx)));
    }

    @Override
    public boolean cancel(BusinessActionContext ctx) {
        return guard.doCancel(ctx, NAME, () -> posting.cancelIn(transferNo(ctx), accountNo(ctx)));
    }

    private static String transferNo(BusinessActionContext ctx) {
        return ctx.getActionContext(TccBranchGuard.CTX_TRANSFER_NO, String.class);
    }

    private static String accountNo(BusinessActionContext ctx) {
        return ctx.getActionContext(TccBranchGuard.CTX_ACCOUNT_NO, String.class);
    }
}
