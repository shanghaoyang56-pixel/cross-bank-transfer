package com.ctb.account.api.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 试算平衡表。
 *
 * @param lines                  各科目借、贷方发生额
 * @param totalDebit             借方合计
 * @param totalCredit            贷方合计
 * @param balanced               借贷是否平衡（复式记账的基本要求）
 * @param depositLedgerBalance   总账：2011 吸收存款科目余额（贷 - 借）
 * @param depositAccountsBalance 分户账：所有客户账户 balance 之和
 * @param depositReconciled      总分核对：总账 = 分户账
 */
public record TrialBalanceDTO(List<Line> lines,
                              BigDecimal totalDebit,
                              BigDecimal totalCredit,
                              boolean balanced,
                              BigDecimal depositLedgerBalance,
                              BigDecimal depositAccountsBalance,
                              boolean depositReconciled) {

    public record Line(String glCode, String glName, BigDecimal debit, BigDecimal credit) {
    }
}
