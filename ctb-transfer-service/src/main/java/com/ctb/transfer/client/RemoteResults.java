package com.ctb.transfer.client;

import com.ctb.common.api.Result;
import com.ctb.common.exception.BizException;

/** 远程调用返回业务失败时转成 BizException，保留对方的错误码和提示 */
public final class RemoteResults {

    private RemoteResults() {
    }

    public static <T> T unwrap(Result<T> result) {
        if (result == null) {
            throw new IllegalStateException("empty response from remote service");
        }
        if (!result.isSuccess()) {
            throw BizException.remote(result.code(), result.message());
        }
        return result.data();
    }
}
