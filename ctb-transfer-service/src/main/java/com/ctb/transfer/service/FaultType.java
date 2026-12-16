package com.ctb.transfer.service;

/**
 * 演示用故障注入点（需开启 ctb.transfer.fault-injection-enabled，生产必须关闭）。
 */
public enum FaultType {
    /** 不注入 */
    NONE,
    /** 两个 Try 成功后、提交前抛异常：全局回滚，转账单 FAILED */
    AFTER_TRIES,
    /** 全局事务已提交，但 TM 没收到结果（模拟网络中断）：转账单停在 PROCESSING，由核实任务推进为 SUCCESS */
    COMMIT_RESPONSE_LOST,
    /** Try 全部成功后卡住超过全局事务超时时间：TC 超时回滚，TM 提交失败，转账单停在 PROCESSING，由核实任务推进为 FAILED */
    TIMEOUT_AFTER_TRIES
}
