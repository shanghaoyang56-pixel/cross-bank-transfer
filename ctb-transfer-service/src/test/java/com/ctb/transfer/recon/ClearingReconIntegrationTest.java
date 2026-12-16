package com.ctb.transfer.recon;

import com.ctb.account.api.AccountApi;
import com.ctb.account.api.BankCode;
import com.ctb.account.api.dto.ClearingDetailDTO;
import com.ctb.account.api.dto.ClearingStatementDTO;
import com.ctb.account.api.dto.InternalCheckDTO;
import com.ctb.account.api.dto.TransferLegDTO;
import com.ctb.common.api.Result;
import com.ctb.transfer.MySqlTestContainer;
import com.ctb.transfer.client.BankClientRouter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 日终清算对账测试：平台转账单直接写库，两家银行的对账单、内部检查、单笔流水状态用 Mock 返回。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(MySqlTestContainer.class)
class ClearingReconIntegrationTest {

    @Autowired
    ClearingReconService service;
    @Autowired
    JdbcTemplate jdbc;
    @MockBean
    BankClientRouter router;

    AccountApi bankA;
    AccountApi bankB;
    LocalDate today;
    List<ClearingDetailDTO> stmtA;
    List<ClearingDetailDTO> stmtB;

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE TABLE transfer_order");
        jdbc.execute("TRUNCATE TABLE recon_batch");
        jdbc.execute("TRUNCATE TABLE recon_discrepancy");
        bankA = mock(AccountApi.class);
        bankB = mock(AccountApi.class);
        when(router.route(BankCode.BANK_A)).thenReturn(bankA);
        when(router.route(BankCode.BANK_B)).thenReturn(bankB);
        today = service.dbToday();
        stmtA = new ArrayList<>();
        stmtB = new ArrayList<>();
        when(bankA.internalCheck()).thenReturn(Result.ok(passed("A")));
        when(bankB.internalCheck()).thenReturn(Result.ok(passed("B")));
        when(bankA.clearingStatement(any())).thenAnswer(inv -> Result.ok(statement("A", stmtA)));
        when(bankB.clearingStatement(any())).thenAnswer(inv -> Result.ok(statement("B", stmtB)));
    }

    @Test
    void balancedDayWithTransfersInBothDirections() {
        order("T1", "A", "B", "100.00", "SUCCESS", 0);
        order("T2", "B", "A", "30.00", "SUCCESS", 0);
        leg(stmtA, "T1", "D", "100.00");
        leg(stmtB, "T1", "C", "100.00");
        leg(stmtB, "T2", "D", "30.00");
        leg(stmtA, "T2", "C", "30.00");

        ReconReportDTO r = service.reconcile(today);

        assertThat(r.status()).isEqualTo("BALANCED");
        assertThat(r.orderCount()).isEqualTo(2);
        assertThat(r.aToBAmount()).isEqualByComparingTo("100");
        assertThat(r.bToAAmount()).isEqualByComparingTo("30");
        assertThat(r.netAmount()).isEqualByComparingTo("70"); // A 行应付 B 行 70，而不是逐笔划拨 130
        assertThat(r.discrepancies()).isEmpty();
        assertThat(r.bankChecks()).containsKeys("A", "B");
        assertThat(service.latest(today).batchId()).isEqualTo(r.batchId());
    }

    @Test
    void payeeNotPostedIsAnErrorUntilResolvedManually() {
        order("T1", "A", "B", "100.00", "SUCCESS", 0);
        leg(stmtA, "T1", "D", "100.00");
        legState(bankB, "T1", "C", TransferLegDTO.PENDING);

        ReconReportDTO r = service.reconcile(today);

        assertThat(r.status()).isEqualTo("UNBALANCED");
        assertThat(r.errorCount()).isEqualTo(1);
        ReconReportDTO.Item item = r.discrepancies().get(0);
        assertThat(item.type()).isEqualTo("MISSING_AT_PAYEE");
        assertThat(item.status()).isEqualTo("OPEN");
        assertThat(item.detail()).contains("PENDING");

        ReconReportDTO after = service.resolve(item.id(), "收款行 Confirm 已人工重试完成");
        assertThat(after.status()).isEqualTo("BALANCED");
        assertThat(after.errorCount()).isZero();
        assertThat(after.discrepancies().get(0).status()).isEqualTo("RESOLVED");
    }

    @Test
    void crossDayPostingsAreNotedButDoNotUnbalance() {
        // 平台今天完成，收款行入账落在别的日期
        order("T1", "A", "B", "100.00", "SUCCESS", 0);
        leg(stmtA, "T1", "D", "100.00");
        legState(bankB, "T1", "C", TransferLegDTO.POSTED);
        // 平台昨天完成，银行今天才入账
        order("T0", "A", "B", "50.00", "SUCCESS", 1);
        leg(stmtA, "T0", "D", "50.00");
        leg(stmtB, "T0", "C", "50.00");

        ReconReportDTO r = service.reconcile(today);

        assertThat(r.status()).isEqualTo("BALANCED");
        assertThat(r.orderCount()).isEqualTo(1);
        assertThat(r.discrepancies()).extracting(ReconReportDTO.Item::type).containsExactly("CROSS_DAY", "CROSS_DAY");
        assertThat(r.discrepancies()).extracting(ReconReportDTO.Item::status).containsOnly("NOTED");
    }

    @Test
    void amountMismatchIsDetected() {
        order("T1", "A", "B", "100.00", "SUCCESS", 0);
        leg(stmtA, "T1", "D", "100.00");
        leg(stmtB, "T1", "C", "10.00");

        ReconReportDTO r = service.reconcile(today);

        assertThat(r.status()).isEqualTo("UNBALANCED");
        assertThat(r.discrepancies()).singleElement().satisfies(d -> {
            assertThat(d.type()).isEqualTo("AMOUNT_MISMATCH");
            assertThat(d.bankCode()).isEqualTo("B");
        });
    }

    @Test
    void bankPostingWithoutPlatformOrderIsDetected() {
        leg(stmtA, "GHOST", "D", "88.00");

        ReconReportDTO r = service.reconcile(today);

        assertThat(r.status()).isEqualTo("UNBALANCED");
        assertThat(r.discrepancies()).singleElement().extracting(ReconReportDTO.Item::type)
                .isEqualTo("POSTED_WITHOUT_ORDER");
    }

    /** 提交成功但响应丢失：平台仍是 PROCESSING，对账时调用核实任务推进为成功，差错自动处理 */
    @Test
    void processingOrderPostedAtBanksIsAutoResolved() {
        order("T1", "A", "B", "100.00", "PROCESSING", 0);
        jdbc.update("UPDATE transfer_order SET finished_at = NULL, updated_at = NOW(3) - INTERVAL 5 MINUTE");
        leg(stmtA, "T1", "D", "100.00");
        leg(stmtB, "T1", "C", "100.00");
        legState(bankA, "T1", "D", TransferLegDTO.POSTED);
        legState(bankB, "T1", "C", TransferLegDTO.POSTED);

        ReconReportDTO r = service.reconcile(today);

        assertThat(r.status()).isEqualTo("BALANCED");
        // 当场推进成功的转账单要计入本批：笔数、轧差都包含它，银行记录也正常勾对上
        assertThat(r.orderCount()).isEqualTo(1);
        assertThat(r.netAmount()).isEqualByComparingTo("100");
        assertThat(r.discrepancies()).singleElement().satisfies(d -> {
            assertThat(d.type()).isEqualTo("POSTED_BUT_ORDER_NOT_SUCCESS");
            assertThat(d.status()).isEqualTo("AUTO_RESOLVED");
        });
        assertThat(jdbc.queryForObject("SELECT status FROM transfer_order WHERE transfer_no = 'T1'", String.class))
                .isEqualTo("SUCCESS");
    }

    /** 刚提交、还在执行中的转账单：核实任务不处理（停留时间不足），对账记为待处理差错，不能误判 */
    @Test
    void recentProcessingOrderStaysOpen() {
        order("T1", "A", "B", "100.00", "PROCESSING", 0);
        jdbc.update("UPDATE transfer_order SET finished_at = NULL");
        leg(stmtA, "T1", "D", "100.00");
        leg(stmtB, "T1", "C", "100.00");

        ReconReportDTO r = service.reconcile(today);

        assertThat(r.status()).isEqualTo("UNBALANCED");
        assertThat(r.orderCount()).isZero();
        assertThat(r.discrepancies()).singleElement().satisfies(d -> {
            assertThat(d.status()).isEqualTo("OPEN");
            assertThat(d.detail()).contains("TOO_YOUNG");
        });
        assertThat(jdbc.queryForObject("SELECT status FROM transfer_order WHERE transfer_no = 'T1'", String.class))
                .isEqualTo("PROCESSING");
    }

    @Test
    void failedOrderPostedAtBankNeedsManualHandling() {
        order("T1", "A", "B", "100.00", "FAILED", 0);
        leg(stmtA, "T1", "D", "100.00");

        ReconReportDTO r = service.reconcile(today);

        assertThat(r.status()).isEqualTo("UNBALANCED");
        assertThat(r.discrepancies()).singleElement().satisfies(d -> {
            assertThat(d.type()).isEqualTo("POSTED_BUT_ORDER_NOT_SUCCESS");
            assertThat(d.detail()).contains("FAILED");
        });
    }

    @Test
    void bankInternalCheckAndGlInconsistencyAreReported() {
        when(bankB.internalCheck()).thenReturn(Result.ok(new InternalCheckDTO("B", false, true, false,
                List.of(), List.of("6220000200000001 余额 999 ≠ 流水轧差 1000"), List.of(), List.of())));
        when(bankA.clearingStatement(any())).thenReturn(Result.ok(new ClearingStatementDTO("A", today, List.of(),
                BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("5"), false)));

        ReconReportDTO r = service.reconcile(today);

        assertThat(r.status()).isEqualTo("UNBALANCED");
        assertThat(r.errorCount()).isEqualTo(2);
        assertThat(r.discrepancies()).extracting(ReconReportDTO.Item::type)
                .containsExactlyInAnyOrder("BANK_INTERNAL_CHECK_FAILED", "BANK_GL_INCONSISTENT");
        assertThat(r.discrepancies()).filteredOn(d -> d.type().equals("BANK_INTERNAL_CHECK_FAILED"))
                .singleElement().extracting(ReconReportDTO.Item::detail).asString().contains("总分不符", "余额与流水不符");
        assertThat(r.bankChecks().get("B").passed()).isFalse();
    }

    @Test
    void rerunCreatesNewBatchAndLatestWins() {
        order("T1", "A", "B", "100.00", "SUCCESS", 0);
        leg(stmtA, "T1", "D", "100.00");
        legState(bankB, "T1", "C", TransferLegDTO.PENDING);
        ReconReportDTO first = service.reconcile(today);

        leg(stmtB, "T1", "C", "100.00"); // 收款行补记后重新对账
        ReconReportDTO second = service.reconcile(today);

        assertThat(first.status()).isEqualTo("UNBALANCED");
        assertThat(second.status()).isEqualTo("BALANCED");
        assertThat(service.latest(today).batchId()).isEqualTo(second.batchId());
    }

    // ------------------------------------------------------------------ helpers

    /** daysAgo：finished_at 落在几天前（数据库时间） */
    private void order(String no, String payer, String payee, String amount, String status, int daysAgo) {
        jdbc.update("""
                INSERT INTO transfer_order (transfer_no, request_id, payer_bank, payer_account_no, payee_bank,
                    payee_account_no, payee_name, amount, currency, status, finished_at)
                VALUES (?, ?, ?, 'X001', ?, 'Y001', '测试', ?, 'CNY', ?, NOW(3) - INTERVAL ? DAY)
                """, no, "req-" + no, payer, payee, new BigDecimal(amount), status, daysAgo);
    }

    private void leg(List<ClearingDetailDTO> stmt, String no, String direction, String amount) {
        stmt.add(new ClearingDetailDTO(no, direction, "ACC", new BigDecimal(amount), LocalDateTime.now()));
    }

    private void legState(AccountApi bank, String no, String direction, String status) {
        when(bank.queryTransferLeg(no, direction))
                .thenReturn(Result.ok(new TransferLegDTO(no, direction, status, "ACC", BigDecimal.ONE)));
    }

    private ClearingStatementDTO statement(String bank, List<ClearingDetailDTO> details) {
        BigDecimal out = sum(details, "D");
        BigDecimal in = sum(details, "C");
        return new ClearingStatementDTO(bank, today, List.copyOf(details), out, in, out.subtract(in), true);
    }

    private static BigDecimal sum(List<ClearingDetailDTO> details, String direction) {
        return details.stream().filter(d -> d.direction().equals(direction))
                .map(ClearingDetailDTO::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static InternalCheckDTO passed(String bank) {
        return new InternalCheckDTO(bank, true, true, true, List.of(), List.of(), List.of(), List.of());
    }
}
