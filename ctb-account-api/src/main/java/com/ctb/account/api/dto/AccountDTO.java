package com.ctb.account.api.dto;

import java.math.BigDecimal;

/**
 * @param balance          账面余额
 * @param frozenAmount     冻结金额
 * @param availableBalance 可用余额 = 账面余额 - 冻结金额
 * @param status           ACTIVE / FROZEN / CLOSED
 */
public record AccountDTO(String accountNo,
                         String customerName,
                         String currency,
                         BigDecimal balance,
                         BigDecimal frozenAmount,
                         BigDecimal availableBalance,
                         String status) {
}
