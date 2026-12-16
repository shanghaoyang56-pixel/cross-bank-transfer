package com.ctb.transfer.service;

/**
 * 记录全局事务执行到了哪一步，用来在出现异常时判断结果：
 * <ul>
 *   <li>业务方法（所有 Try）没执行完就抛异常：TM 不会发起提交，全局事务必然回滚
 *       （即使 TM 的回滚请求没送达，TC 也会在超时后回滚），可以判定为失败；</li>
 *   <li>业务方法已执行完、异常发生在提交阶段：提交请求可能已被 TC 接收，结果未知，不能判定为失败。</li>
 * </ul>
 */
public class TransferProgress {

    private String xid;
    private boolean triesCompleted;

    public String getXid() {
        return xid;
    }

    void setXid(String xid) {
        this.xid = xid;
    }

    public boolean isTriesCompleted() {
        return triesCompleted;
    }

    void markTriesCompleted() {
        this.triesCompleted = true;
    }
}
