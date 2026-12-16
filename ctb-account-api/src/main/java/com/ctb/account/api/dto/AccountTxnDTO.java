package com.ctb.account.api.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 账户交易流水。
 *
 * @param bizNo        业务单号（存取款为客户端请求号，转账为转账单号）
 * @param direction    D 借：客户存款减少；C 贷：客户存款增加
 * @param balanceAfter 入账后余额
 * @param postedAt     入账时间（会计日期依据），未入账时为空
 */
public record AccountTxnDTO(String txnNo,
                            String accountNo,
                            String bizNo,
                            String txnType,
                            String direction,
                            BigDecimal amount,
                            BigDecimal balanceAfter,
                            String status,
                            String remark,
                            LocalDateTime createdAt,
                            LocalDateTime postedAt) {
}
