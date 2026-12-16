package com.ctb.transfer.service;

import com.ctb.account.api.AccountApi;
import com.ctb.account.api.BankCode;
import com.ctb.account.api.dto.AccountDTO;
import com.ctb.account.api.dto.TransferLegDTO;
import com.ctb.common.api.Result;
import com.ctb.transfer.MySqlTestContainer;
import com.ctb.transfer.client.BankClientRouter;
import com.ctb.transfer.domain.TransferOrder;
import com.ctb.transfer.domain.TransferStatus;
import com.ctb.transfer.dto.TransferDTO;
import com.ctb.transfer.dto.TransferRequest;
import com.ctb.transfer.mapper.TransferOrderMapper;
import com.ctb.transfer.service.TransferReconciler.Decision;
import com.ctb.transfer.service.TransferReconciler.Outcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 核实任务测试：两家银行的流水状态用 Mock 返回，覆盖每一条判定规则。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(MySqlTestContainer.class)
class TransferReconcilerIntegrationTest {

    @Autowired
    TransferService transferService;
    @Autowired
    TransferReconciler reconciler;
    @Autowired
    TransferOrderMapper orderMapper;
    @Autowired
    JdbcTemplate jdbcTemplate;
    @MockBean
    BankClientRouter router;

    AccountApi bankA;
    AccountApi bankB;

    @BeforeEach
    void setUp() {
        bankA = mock(AccountApi.class);
        bankB = mock(AccountApi.class);
        when(router.route(BankCode.BANK_A)).thenReturn(bankA);
        when(router.route(BankCode.BANK_B)).thenReturn(bankB);
        when(bankB.getAccount("B001")).thenReturn(Result.ok(new AccountDTO("B001", "赵六", "CNY",
                BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN, "ACTIVE")));
        when(bankA.tryTransferOut(any())).thenReturn(Result.ok());
        when(bankB.tryTransferIn(any())).thenReturn(Result.ok());
    }

    @Test
    void commitResponseLostIsResolvedToSuccessFromBankLedgers() {
        TransferDTO t = transferService.transfer(request(), FaultType.COMMIT_RESPONSE_LOST);
        assertThat(t.status()).isEqualTo("PROCESSING");

        // 停留时间不足：不处理，避免把仍在执行中的转账误判
        assertThat(reconciler.reconcile(t.transferNo()).decision()).isEqualTo(Decision.TOO_YOUNG);

        age(t.transferNo());
        legs(t.transferNo(), "POSTED", "PENDING"); // 收款行 Confirm 仍在重试，但全局提交已确定
        Outcome o = reconciler.reconcile(t.transferNo());

        assertThat(o.decision()).isEqualTo(Decision.SUCCESS);
        TransferDTO after = transferService.get(t.transferNo());
        assertThat(after.status()).isEqualTo("SUCCESS");
        assertThat(after.failReason()).isNull();
    }

    @Test
    void cancelledLegMeansRolledBack() {
        String no = stuckProcessing();
        legs(no, "CANCELLED", "NONE");

        assertThat(reconciler.reconcile(no).decision()).isEqualTo(Decision.FAILED);
        assertThat(transferService.get(no).status()).isEqualTo("FAILED");
    }

    @Test
    void noLedgerOnEitherSideAfterTimeoutMeansRolledBack() {
        String no = stuckProcessing();
        legs(no, "NONE", "NONE");

        assertThat(reconciler.reconcile(no).decision()).isEqualTo(Decision.FAILED);
        assertThat(transferService.get(no).failReason()).contains("超时回滚");
    }

    @Test
    void pendingWithoutSecondPhaseWaits() {
        String no = stuckProcessing();
        legs(no, "PENDING", "PENDING");

        assertThat(reconciler.reconcile(no).decision()).isEqualTo(Decision.UNDECIDED);
        assertThat(transferService.get(no).status()).isEqualTo("PROCESSING");
    }

    @Test
    void postedAndCancelledIsInconsistentAndNeedsManualHandling() {
        String no = stuckProcessing();
        legs(no, "POSTED", "CANCELLED");

        assertThat(reconciler.reconcile(no).decision()).isEqualTo(Decision.INCONSISTENT);
        TransferDTO after = transferService.get(no);
        assertThat(after.status()).isEqualTo("PROCESSING");
        assertThat(after.failReason()).contains("人工处理");
    }

    @Test
    void bankUnavailableKeepsOrderForNextRound() {
        String no = stuckProcessing();
        when(bankA.queryTransferLeg(no, "D")).thenThrow(new RuntimeException("connect timed out"));

        assertThat(reconciler.reconcile(no).decision()).isEqualTo(Decision.ERROR);
        assertThat(transferService.get(no).status()).isEqualTo("PROCESSING");
    }

    /** 受理后服务中断，转账单停在 INIT：从未调用过银行，直接关闭 */
    @Test
    void staleInitOrderIsClosedWithoutCallingBanks() {
        TransferOrder order = new TransferOrder();
        order.setTransferNo("TF-INIT-" + UUID.randomUUID().toString().substring(0, 8));
        order.setRequestId(UUID.randomUUID().toString());
        order.setPayerBank("A");
        order.setPayerAccountNo("A001");
        order.setPayeeBank("B");
        order.setPayeeAccountNo("B001");
        order.setPayeeName("赵六");
        order.setAmount(new BigDecimal("1.00"));
        order.setCurrency("CNY");
        order.setStatus(TransferStatus.INIT);
        orderMapper.insert(order);
        age(order.getTransferNo());

        List<Outcome> outcomes = reconciler.scan();

        assertThat(outcomes).filteredOn(o -> o.transferNo().equals(order.getTransferNo()))
                .singleElement().extracting(Outcome::decision).isEqualTo(Decision.FAILED);
        verify(bankA, never()).queryTransferLeg(order.getTransferNo(), "D");
    }

    @Test
    void scanSkipsRecentOrders() {
        TransferDTO t = transferService.transfer(request(), FaultType.COMMIT_RESPONSE_LOST);

        assertThat(reconciler.scan()).extracting(Outcome::transferNo).doesNotContain(t.transferNo());
        verify(bankA, never()).queryTransferLeg(t.transferNo(), "D");
    }

    @Test
    void finalOrdersAreLeftAlone() {
        TransferDTO t = transferService.transfer(request(), FaultType.NONE);
        assertThat(reconciler.reconcile(t.transferNo()).decision()).isEqualTo(Decision.ALREADY_FINAL);
        verify(bankA, never()).queryTransferLeg(anyString(), anyString());
    }

    // ------------------------------------------------------------------ helpers

    /** 制造一笔停留在 PROCESSING 且已超过最小停留时间的转账单 */
    private String stuckProcessing() {
        TransferDTO t = transferService.transfer(request(), FaultType.COMMIT_RESPONSE_LOST);
        age(t.transferNo());
        return t.transferNo();
    }

    private void age(String transferNo) {
        jdbcTemplate.update("UPDATE transfer_order SET updated_at = NOW(3) - INTERVAL 5 MINUTE WHERE transfer_no = ?",
                transferNo);
    }

    private void legs(String transferNo, String payer, String payee) {
        when(bankA.queryTransferLeg(transferNo, "D"))
                .thenReturn(Result.ok(new TransferLegDTO(transferNo, "D", payer, "A001", BigDecimal.ONE)));
        when(bankB.queryTransferLeg(transferNo, "C"))
                .thenReturn(Result.ok(new TransferLegDTO(transferNo, "C", payee, "B001", BigDecimal.ONE)));
    }

    private static TransferRequest request() {
        return new TransferRequest(UUID.randomUUID().toString(), "A", "A001", "B", "B001", "赵六", new BigDecimal("100.00"));
    }
}
