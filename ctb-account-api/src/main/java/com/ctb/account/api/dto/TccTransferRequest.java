package com.ctb.account.api.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/**
 * TCC Try 请求（转出、转入共用）。
 *
 * @param transferNo            转账单号，作为流水的 biz_no
 * @param accountNo             本行账号（转出为付款账号，转入为收款账号）
 * @param accountName           本行户名，转入时用于校验户名，转出时可为空
 * @param amount                金额
 * @param counterpartyBank      对手行代码
 * @param counterpartyAccountNo 对手行账号
 */
public record TccTransferRequest(
        @NotBlank String transferNo,
        @NotBlank String accountNo,
        String accountName,
        @NotNull @DecimalMin("0.01") @Digits(integer = 15, fraction = 2) BigDecimal amount,
        @NotBlank String counterpartyBank,
        @NotBlank String counterpartyAccountNo) {
}
