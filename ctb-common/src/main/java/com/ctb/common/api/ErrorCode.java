package com.ctb.common.api;

/**
 * 错误码约定：
 * A 开头 —— 调用方/参数问题；
 * B 开头 —— 账户相关业务错误；
 * T 开头 —— 转账相关业务错误；
 * S 开头 —— 系统错误。
 */
public enum ErrorCode {

    BAD_REQUEST("A0400", "请求参数不合法"),
    DUPLICATE_REQUEST("A0409", "重复请求"),

    ACCOUNT_NOT_FOUND("B0404", "账户不存在"),
    ACCOUNT_STATUS_INVALID("B0410", "账户状态不允许该操作"),
    INSUFFICIENT_BALANCE("B0420", "可用余额不足"),
    CURRENCY_MISMATCH("B0430", "币种不一致"),
    ACCOUNT_NAME_MISMATCH("B0440", "收款人户名与账户不符"),

    TRANSFER_NOT_FOUND("T0404", "转账单不存在"),
    TRANSFER_SAME_ACCOUNT("T0410", "收付款账户不能相同"),
    TCC_BRANCH_CANCELLED("T0420", "分支事务已回滚，拒绝执行 Try"),
    TCC_NOT_IN_GLOBAL_TX("T0430", "TCC 接口必须在全局事务中调用"),

    SYSTEM_ERROR("S0500", "系统繁忙，请稍后重试");

    private final String code;
    private final String message;

    /** 按错误码查找；远程服务返回了本地不认识的错误码时归为系统错误 */
    public static ErrorCode fromCode(String code) {
        for (ErrorCode e : values()) {
            if (e.code.equals(code)) {
                return e;
            }
        }
        return SYSTEM_ERROR;
    }

    ErrorCode(String code, String message) {
        this.code = code;
        this.message = message;
    }

    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }
}
