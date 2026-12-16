package com.ctb.account.domain;

public enum TxnStatus {
    /** 待入账：TCC Try 阶段，已冻结/已登记但未改变账面余额 */
    PENDING,
    /** 已入账：余额已变动，已生成会计分录 */
    POSTED,
    /** 已撤销：TCC Cancel */
    CANCELLED
}
