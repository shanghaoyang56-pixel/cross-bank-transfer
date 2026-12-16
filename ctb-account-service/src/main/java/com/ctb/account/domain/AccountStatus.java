package com.ctb.account.domain;

public enum AccountStatus {
    /** 正常 */
    ACTIVE,
    /** 冻结（止付），不能发生资金变动 */
    FROZEN,
    /** 已销户 */
    CLOSED
}
