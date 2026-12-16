package com.ctb.account.api.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 银行某日的跨行清算对账单。
 *
 * @param details       当日入账的跨行转账明细（按入账时间划分日期）
 * @param totalOut      当日转出合计
 * @param totalIn       当日转入合计
 * @param clearingGlNet 当日 3001 清算资金往来科目的发生净额（贷 - 借）
 * @param glConsistent  科目净额是否等于明细轧差（转出 - 转入）
 */
public record ClearingStatementDTO(String bankCode,
                                   LocalDate bizDate,
                                   List<ClearingDetailDTO> details,
                                   BigDecimal totalOut,
                                   BigDecimal totalIn,
                                   BigDecimal clearingGlNet,
                                   boolean glConsistent) {
}
