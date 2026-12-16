package com.ctb.transfer.recon;

import com.ctb.account.api.dto.InternalCheckDTO;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 日终清算对账报告。
 *
 * @param status      BALANCED 平 / UNBALANCED 不平（存在待处理差错）
 * @param netAmount   轧差：A 行应付 B 行的净额，负数表示 B 行应付 A 行
 * @param bankChecks  两家银行的内部日终检查结果
 */
public record ReconReportDTO(Long batchId,
                             LocalDate bizDate,
                             String status,
                             int orderCount,
                             BigDecimal orderAmount,
                             BigDecimal aToBAmount,
                             BigDecimal bToAAmount,
                             BigDecimal netAmount,
                             int errorCount,
                             Map<String, InternalCheckDTO> bankChecks,
                             List<Item> discrepancies) {

    public record Item(Long id, String transferNo, String bankCode, String type, String severity,
                       String detail, String status, String resolutionNote) {
    }
}
