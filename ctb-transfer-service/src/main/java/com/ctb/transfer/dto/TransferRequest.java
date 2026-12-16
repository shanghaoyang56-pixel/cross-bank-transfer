package com.ctb.transfer.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 跨行转账请求。
 *
 * @param requestId 客户端请求号，全局唯一；重复提交返回同一笔转账单，不会重复扣款
 * @param payerBank 付款行代码，如 A
 * @param payeeName 收款人户名，收款行会校验与账户户名一致
 */
public record TransferRequest(
        @NotBlank @Size(max = 64) String requestId,
        @NotBlank String payerBank,
        @NotBlank String payerAccountNo,
        @NotBlank String payeeBank,
        @NotBlank String payeeAccountNo,
        @NotBlank @Size(max = 64) String payeeName,
        @NotNull @DecimalMin("0.01") @Digits(integer = 15, fraction = 2) BigDecimal amount) {
}
