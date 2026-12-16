package com.ctb.account.recon;

import com.ctb.account.api.dto.ClearingDetailDTO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 日终核对用的查询：都是从流水、分录重新计算，再与账户表的数据比对 */
@Mapper
public interface ReconMapper {

    record TxnJournalRow(String txnNo, BigDecimal amount, Long entryCount, BigDecimal debit, BigDecimal credit) {
    }

    record AmountRow(String accountNo, BigDecimal actual, BigDecimal expected) {
    }

    record PendingRow(String txnNo, String bizNo, LocalDateTime createdAt) {
    }

    /** 已入账流水，但分录不是“恰好两条、借贷各等于流水金额” */
    @Select("""
            SELECT t.txn_no AS txnNo, t.amount AS amount, COUNT(j.id) AS entryCount,
                   COALESCE(SUM(CASE WHEN j.direction = 'D' THEN j.amount END), 0) AS debit,
                   COALESCE(SUM(CASE WHEN j.direction = 'C' THEN j.amount END), 0) AS credit
              FROM account_txn t
              LEFT JOIN journal_entry j ON j.txn_id = t.id
             WHERE t.status = 'POSTED'
             GROUP BY t.id, t.txn_no, t.amount
            HAVING entryCount <> 2 OR debit <> t.amount OR credit <> t.amount
            """)
    List<TxnJournalRow> postedTxnsWithBadJournal();

    /** 未入账（PENDING / CANCELLED）的流水却有分录 */
    @Select("""
            SELECT DISTINCT t.txn_no
              FROM account_txn t
              JOIN journal_entry j ON j.txn_id = t.id
             WHERE t.status <> 'POSTED'
            """)
    List<String> unpostedTxnsWithJournal();

    /** 找不到对应流水的分录 */
    @Select("""
            SELECT j.entry_no
              FROM journal_entry j
              LEFT JOIN account_txn t ON t.id = j.txn_id
             WHERE t.id IS NULL
            """)
    List<String> orphanJournalEntries();

    /** 账户余额 ≠ 已入账流水轧差（贷 - 借） */
    @Select("""
            SELECT a.account_no AS accountNo, a.balance AS actual,
                   COALESCE(SUM(CASE WHEN t.status = 'POSTED' AND t.direction = 'C' THEN t.amount
                                     WHEN t.status = 'POSTED' AND t.direction = 'D' THEN -t.amount END), 0) AS expected
              FROM account a
              LEFT JOIN account_txn t ON t.account_id = a.id
             GROUP BY a.id, a.account_no, a.balance
            HAVING actual <> expected
            """)
    List<AmountRow> balanceMismatches();

    /** 冻结金额 ≠ 待入账（PENDING）转出流水之和 */
    @Select("""
            SELECT a.account_no AS accountNo, a.frozen_amount AS actual,
                   COALESCE(SUM(CASE WHEN t.status = 'PENDING' AND t.direction = 'D' THEN t.amount END), 0) AS expected
              FROM account a
              LEFT JOIN account_txn t ON t.account_id = a.id
             GROUP BY a.id, a.account_no, a.frozen_amount
            HAVING actual <> expected
            """)
    List<AmountRow> frozenMismatches();

    @Select("""
            SELECT txn_no AS txnNo, biz_no AS bizNo, created_at AS createdAt
              FROM account_txn
             WHERE status = 'PENDING' AND created_at < NOW(3) - INTERVAL #{minutes} MINUTE
             ORDER BY created_at
             LIMIT 100
            """)
    List<PendingRow> stalePending(@Param("minutes") int minutes);

    /** 当日入账的跨行转账明细（日期以入账时间为准） */
    @Select("""
            SELECT biz_no AS transferNo, direction, account_no AS accountNo, amount, posted_at AS postedAt
              FROM account_txn
             WHERE status = 'POSTED'
               AND txn_type IN ('TRANSFER_OUT', 'TRANSFER_IN')
               AND posted_at >= #{date} AND posted_at < #{date} + INTERVAL 1 DAY
             ORDER BY posted_at, id
            """)
    List<ClearingDetailDTO> clearingDetails(@Param("date") LocalDate date);

    /**
     * 当日 3001 清算资金往来科目的发生净额（贷 - 借）。
     * 用流水的入账时间划分日期，而不是分录自己的创建时间，保证与明细的日期口径完全一致。
     */
    @Select("""
            SELECT COALESCE(SUM(CASE WHEN j.direction = 'C' THEN j.amount ELSE -j.amount END), 0)
              FROM journal_entry j
              JOIN account_txn t ON t.id = j.txn_id
             WHERE j.gl_code = '3001'
               AND t.posted_at >= #{date} AND t.posted_at < #{date} + INTERVAL 1 DAY
            """)
    BigDecimal clearingGlNet(@Param("date") LocalDate date);
}
