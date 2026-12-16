package com.ctb.account.api.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 存款 / 取款请求。
 *
 * @param requestNo 客户端请求号，全局唯一（如 UUID）。同一请求号重复提交只会入账一次，返回首次的结果。
 * @param amount    金额，最多两位小数
 */
public record AmountRequest(
        @NotBlank @Size(max = 64) String requestNo,
        @NotNull @DecimalMin("0.01") @Digits(integer = 15, fraction = 2) BigDecimal amount,
        @Size(max = 128) String remark) {
}
