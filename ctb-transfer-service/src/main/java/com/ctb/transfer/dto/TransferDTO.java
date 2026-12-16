package com.ctb.transfer.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record TransferDTO(String transferNo,
                          String requestId,
                          String payerBank,
                          String payerAccountNo,
                          String payeeBank,
                          String payeeAccountNo,
                          String payeeName,
                          BigDecimal amount,
                          String currency,
                          String status,
                          String xid,
                          String failReason,
                          LocalDateTime finishedAt,
                          LocalDateTime createdAt,
                          LocalDateTime updatedAt) {
}
