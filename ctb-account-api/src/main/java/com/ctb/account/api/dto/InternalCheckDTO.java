package com.ctb.account.api.dto;

import java.util.List;

/**
 * 银行内部日终检查结果。每个列表是发现的问题，为空表示该项通过。
 *
 * @param trialBalanced            试算平衡：所有科目借方合计 = 贷方合计
 * @param depositReconciled        总分核对：2011 吸收存款科目余额 = 所有账户余额之和
 * @param txnJournalMismatches     流水与分录不一致：已入账流水没有恰好一借一贷且金额相等的分录，或未入账流水却有分录，或分录找不到流水
 * @param accountBalanceMismatches 账户余额 ≠ 该账户全部已入账流水的轧差
 * @param frozenMismatches         冻结金额 ≠ 该账户待入账（PENDING）转出流水之和
 * @param stalePendingTxns         长时间停留在 PENDING 的流水（TCC 二阶段迟迟未完成）
 */
public record InternalCheckDTO(String bankCode,
                               boolean passed,
                               boolean trialBalanced,
                               boolean depositReconciled,
                               List<String> txnJournalMismatches,
                               List<String> accountBalanceMismatches,
                               List<String> frozenMismatches,
                               List<String> stalePendingTxns) {
}
