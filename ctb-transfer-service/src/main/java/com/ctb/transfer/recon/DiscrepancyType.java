package com.ctb.transfer.recon;

/** 对账差错类型 */
public enum DiscrepancyType {
    /** 平台转账成功，付款行当日及其他日期都没有入账（短款：平台认为扣了钱，银行没扣） */
    MISSING_AT_PAYER(true),
    /** 平台转账成功，收款行没有入账（收款人没收到钱） */
    MISSING_AT_PAYEE(true),
    /** 双方都有记录，金额不一致 */
    AMOUNT_MISMATCH(true),
    /** 银行已入账，但平台转账单不是成功状态（处理中的会自动核实推进） */
    POSTED_BUT_ORDER_NOT_SUCCESS(true),
    /** 银行有跨行转账入账，平台却没有这笔转账单 */
    POSTED_WITHOUT_ORDER(true),
    /** 银行入账日期与平台完成日期不同（跨日），双方都已入账，仅提示 */
    CROSS_DAY(false),
    /** 银行内部日终检查未通过 */
    BANK_INTERNAL_CHECK_FAILED(true),
    /** 银行 3001 清算往来科目净额与清算明细轧差不一致 */
    BANK_GL_INCONSISTENT(true);

    private final boolean error;

    DiscrepancyType(boolean error) {
        this.error = error;
    }

    /** true：需要处理的差错；false：仅提示，不影响对账结果 */
    public boolean isError() {
        return error;
    }
}
