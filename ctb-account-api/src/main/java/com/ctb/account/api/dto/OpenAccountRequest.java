package com.ctb.account.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 开户请求。账号由银行生成，开户后余额为 0，通过存款入账。
 *
 * @param currency 币种，目前仅支持 CNY；为空时默认 CNY
 */
public record OpenAccountRequest(
        @NotBlank @Size(max = 64) String customerName,
        @Pattern(regexp = "CNY", message = "目前仅支持 CNY") String currency) {
}
