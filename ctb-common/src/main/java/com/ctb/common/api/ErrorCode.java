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

    TRANSFER_NOT_FOUND("T0404", "转账单不存在"),
    TRANSFER_SAME_ACCOUNT("T0410", "收付款账户不能相同"),

    SYSTEM_ERROR("S0500", "系统繁忙，请稍后重试");

    private final String code;
    private final String message;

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
