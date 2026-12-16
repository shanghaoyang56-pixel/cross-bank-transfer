package com.ctb.account.config;

import com.ctb.account.api.BankCode;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 当前实例代表哪家银行，由 profile 配置。
 *
 * @param code 银行代码
 * @param bin  账号前缀（8 位），账号 = bin + 8 位账户 ID，共 16 位
 */
@Validated
@ConfigurationProperties(prefix = "ctb.bank")
public record BankProperties(@NotNull BankCode code,
                             @NotNull @Pattern(regexp = "\\d{8}") String bin) {
}
