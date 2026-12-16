package com.ctb.common.api;

/**
 * 统一返回体。code = "0" 表示成功，其余为业务错误码（见 {@link ErrorCode}）。
 */
public record Result<T>(String code, String message, T data) {

    public static final String SUCCESS_CODE = "0";

    public static <T> Result<T> ok(T data) {
        return new Result<>(SUCCESS_CODE, "success", data);
    }

    public static <T> Result<T> ok() {
        return ok(null);
    }

    public static <T> Result<T> fail(ErrorCode errorCode) {
        return new Result<>(errorCode.getCode(), errorCode.getMessage(), null);
    }

    public static <T> Result<T> fail(String code, String message) {
        return new Result<>(code, message, null);
    }

    public boolean isSuccess() {
        return SUCCESS_CODE.equals(code);
    }
}
