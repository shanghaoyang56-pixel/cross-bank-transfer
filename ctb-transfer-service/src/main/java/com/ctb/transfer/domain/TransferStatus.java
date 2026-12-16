package com.ctb.transfer.domain;

/**
 * 转账单状态：
 * <pre>
 * INIT ──► PROCESSING ──► SUCCESS
 *   │           │
 *   └───────────┴──────► FAILED
 * </pre>
 * PROCESSING 停留不动表示结果未知（例如全局提交阶段超时），需要查询核实后再推进，绝不能直接当作失败。
 */
public enum TransferStatus {
    /** 已受理 */
    INIT,
    /** 处理中：全局事务执行中，或提交结果待核实 */
    PROCESSING,
    /** 成功：全局事务已提交（TC 保证各分支最终 Confirm） */
    SUCCESS,
    /** 失败：全局事务已回滚，或在发起前校验失败 */
    FAILED
}
