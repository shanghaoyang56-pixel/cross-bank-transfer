package com.ctb.account.api.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 清算明细：本行一笔已入账的跨行转账。
 *
 * @param direction D 转出（本行付款）/ C 转入（本行收款）
 */
public record ClearingDetailDTO(String transferNo, String direction, String accountNo,
                                BigDecimal amount, LocalDateTime postedAt) {
}
