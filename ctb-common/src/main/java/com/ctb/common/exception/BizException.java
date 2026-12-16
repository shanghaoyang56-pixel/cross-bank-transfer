package com.ctb.common.exception;

import com.ctb.common.api.ErrorCode;

/**
 * 业务异常：可预期的失败（余额不足、账户不存在等），不应打印堆栈告警。
 */
public class BizException extends RuntimeException {

    private final ErrorCode errorCode;

    public BizException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    public BizException(ErrorCode errorCode, String detail) {
        super(errorCode.getMessage() + ": " + detail);
        this.errorCode = errorCode;
    }

    private BizException(ErrorCode errorCode, String message, boolean ignored) {
        super(message);
        this.errorCode = errorCode;
    }

    /** 由远程服务返回的错误结果构造，保留对方的原始提示信息 */
    public static BizException remote(String code, String message) {
        return new BizException(ErrorCode.fromCode(code), message, true);
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
