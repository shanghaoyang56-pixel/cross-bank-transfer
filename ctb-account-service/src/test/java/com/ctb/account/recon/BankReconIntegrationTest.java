package com.ctb.account.recon;

import com.ctb.account.MySqlTestContainer;
import com.ctb.account.api.dto.AmountRequest;
import com.ctb.account.api.dto.ClearingDetailDTO;
import com.ctb.account.api.dto.ClearingStatementDTO;
import com.ctb.account.api.dto.InternalCheckDTO;
import com.ctb.account.api.dto.OpenAccountRequest;
import com.ctb.account.service.AccountService;
import com.ctb.account.tcc.TccBranchGuard;
import com.ctb.account.tcc.TransferInTccAction;
import com.ctb.account.tcc.TransferOutTccAction;
import org.apache.seata.rm.tcc.api.BusinessActionContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 银行侧日终核对：故意篡改数据，验证每类不一致都能被发现；每个用例结束前恢复数据。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(MySqlTestContainer.class)
class BankReconIntegrationTest {

    private static final AtomicLong BRANCH_ID = new AtomicLong(900_000);

    @Autowired
    BankReconService reconService;
    @Autowired
    AccountService accountService;
    @Autowired
    TransferOutTccAction outAction;
    @Autowired
    TransferInTccAction inAction;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    void consistentLedgerPassesInternalCheck() {
        accountWithBalance("100.00");
        InternalCheckDTO check = reconService.internalCheck();

        assertThat(check.passed()).as(check.toString()).isTrue();
    }

    @Test
    void tamperedBalanceIsDetected() {
        String no = accountWithBalance("100.00");
        jdbc.update("UPDATE account SET balance = balance + 1 WHERE account_no = ?", no);
        try {
            InternalCheckDTO check = reconService.internalCheck();
            assertThat(check.passed()).isFalse();
            assertThat(check.accountBalanceMismatches()).anyMatch(s -> s.contains(no));
            assertThat(check.depositReconciled()).as("总分核对同样不平").isFalse();
        } finally {
            jdbc.update("UPDATE account SET balance = balance - 1 WHERE account_no = ?", no);
        }
        assertThat(reconService.internalCheck().passed()).isTrue();
    }

    @Test
    void extraJournalEntryIsDetected() {
        String no = accountWithBalance("100.00");
        Long txnId = jdbc.queryForObject("SELECT id FROM account_txn WHERE account_no = ? LIMIT 1", Long.class, no);
        jdbc.update("""
                INSERT INTO journal_entry (entry_no, txn_id, biz_no, gl_code, account_no, direction, amount)
                VALUES ('JE-TAMPER', ?, 'TAMPER', '1001', NULL, 'D', 5)""", txnId);
        try {
            InternalCheckDTO check = reconService.internalCheck();
            assertThat(check.passed()).isFalse();
            assertThat(check.trialBalanced()).as("多一条借方分录，借贷不平").isFalse();
            assertThat(check.txnJournalMismatches()).anyMatch(s -> s.contains("分录 3 条"));
        } finally {
            jdbc.update("DELETE FROM journal_entry WHERE entry_no = 'JE-TAMPER'");
        }
    }

    @Test
    void tamperedFrozenAmountIsDetected() {
        String no = accountWithBalance("100.00");
        jdbc.update("UPDATE account SET frozen_amount = 10 WHERE account_no = ?", no);
        try {
            InternalCheckDTO check = reconService.internalCheck();
            assertThat(check.frozenMismatches()).anyMatch(s -> s.contains(no));
        } finally {
            jdbc.update("UPDATE account SET frozen_amount = 0 WHERE account_no = ?", no);
        }
    }

    @Test
    void stalePendingTransferIsReported() {
        String no = accountWithBalance("100.00");
        String transferNo = "TF-STALE-" + UUID.randomUUID().toString().substring(0, 8);
        BusinessActionContext ctx = ctx(transferNo, no, "10.00");
        outAction.prepare(ctx, "A", transferNo, no, "10.00", "test");
        jdbc.update("UPDATE account_txn SET created_at = NOW(3) - INTERVAL 1 HOUR WHERE biz_no = ?", transferNo);
        try {
            assertThat(reconService.internalCheck().stalePendingTxns()).anyMatch(s -> s.contains(transferNo));
        } finally {
            outAction.cancel(ctx);
        }
    }

    @Test
    void clearingStatementListsTodaysPostedTransfersAndMatchesGl() {
        LocalDate today = jdbc.queryForObject("SELECT CURDATE()", LocalDate.class);
        String payer = accountWithBalance("1000.00");
        String payee = accountWithBalance("0.00");
        String out = "TF-OUT-" + UUID.randomUUID().toString().substring(0, 8);
        String in = "TF-IN-" + UUID.randomUUID().toString().substring(0, 8);
        String cancelled = "TF-CXL-" + UUID.randomUUID().toString().substring(0, 8);

        BusinessActionContext outCtx = ctx(out, payer, "100.00");
        outAction.prepare(outCtx, "A", out, payer, "100.00", "test");
        outAction.confirm(outCtx);
        BusinessActionContext inCtx = ctx(in, payee, "30.00");
        inAction.prepare(inCtx, "A", in, payee, "30.00", "测试用户", "test");
        inAction.confirm(inCtx);
        BusinessActionContext cxlCtx = ctx(cancelled, payer, "5.00");
        outAction.prepare(cxlCtx, "A", cancelled, payer, "5.00", "test");
        outAction.cancel(cxlCtx);

        ClearingStatementDTO stmt = reconService.clearingStatement(today);

        assertThat(stmt.details()).extracting(ClearingDetailDTO::transferNo).contains(out, in).doesNotContain(cancelled);
        assertThat(stmt.details()).filteredOn(d -> d.transferNo().equals(out)).singleElement()
                .extracting(ClearingDetailDTO::direction).isEqualTo("D");
        assertThat(stmt.glConsistent()).isTrue();
        assertThat(stmt.clearingGlNet()).isEqualByComparingTo(stmt.totalOut().subtract(stmt.totalIn()));
        // 其他日期没有数据
        assertThat(reconService.clearingStatement(today.minusDays(1)).details()).isEmpty();
    }

    private String accountWithBalance(String amount) {
        String no = accountService.open(new OpenAccountRequest("测试用户", null)).accountNo();
        if (new BigDecimal(amount).signum() > 0) {
            accountService.deposit(no, new AmountRequest(UUID.randomUUID().toString(), new BigDecimal(amount), null));
        }
        return no;
    }

    private static BusinessActionContext ctx(String transferNo, String accountNo, String amount) {
        BusinessActionContext ctx = new BusinessActionContext("127.0.0.1:8091:" + UUID.randomUUID(), "test", Map.of(
                TccBranchGuard.CTX_BANK_CODE, "A",
                TccBranchGuard.CTX_TRANSFER_NO, transferNo,
                TccBranchGuard.CTX_ACCOUNT_NO, accountNo,
                TccBranchGuard.CTX_AMOUNT, amount));
        ctx.setBranchId(BRANCH_ID.incrementAndGet());
        return ctx;
    }
}
