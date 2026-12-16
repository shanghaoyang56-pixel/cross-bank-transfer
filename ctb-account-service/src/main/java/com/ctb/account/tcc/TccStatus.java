package com.ctb.account.tcc;

public enum TccStatus {
    /** Try 已执行，资源已预留 */
    TRIED,
    /** Confirm 已执行 */
    CONFIRMED,
    /** Cancel 已执行（含空回滚） */
    CANCELLED
}
