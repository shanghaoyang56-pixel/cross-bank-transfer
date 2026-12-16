package com.ctb.account.config;

import com.ctb.account.api.BankCode;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 当前实例代表哪家银行，由 profile 配置 ctb.bank.code 决定。
 */
@Validated
@ConfigurationProperties(prefix = "ctb.bank")
public record BankProperties(@NotNull BankCode code) {
}
