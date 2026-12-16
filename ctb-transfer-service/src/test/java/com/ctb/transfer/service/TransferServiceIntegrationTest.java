package com.ctb.transfer.service;

import com.ctb.account.api.AccountApi;
import com.ctb.account.api.BankCode;
import com.ctb.account.api.dto.AccountDTO;
import com.ctb.account.api.dto.TccTransferRequest;
import com.ctb.common.api.ErrorCode;
import com.ctb.common.api.Result;
import com.ctb.common.exception.BizException;
import com.ctb.transfer.MySqlTestContainer;
import com.ctb.transfer.client.BankClientRouter;
import com.ctb.transfer.dto.TransferDTO;
import com.ctb.transfer.dto.TransferRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 转账编排测试：银行服务用 Mock 替代，验证转账单状态推进、幂等与失败处理。
 * 跨服务的真实 TCC 提交/回滚在 README 的端到端演示中验证。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(MySqlTestContainer.class)
class TransferServiceIntegrationTest {

    @Autowired
    TransferService transferService;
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
        when(bankB.getAccount("B001")).thenReturn(Result.ok(account("B001", "赵六")));
        when(bankA.tryTransferOut(any())).thenReturn(Result.ok());
        when(bankB.tryTransferIn(any())).thenReturn(Result.ok());
    }

    @Test
    void successfulTransferCallsBothTriesAndSucceeds() {
        TransferDTO result = transferService.transfer(request("100.00"), FaultType.NONE);

        assertThat(result.status()).isEqualTo("SUCCESS");
        ArgumentCaptor<TccTransferRequest> out = ArgumentCaptor.forClass(TccTransferRequest.class);
        ArgumentCaptor<TccTransferRequest> in = ArgumentCaptor.forClass(TccTransferRequest.class);
        verify(bankA).tryTransferOut(out.capture());
        verify(bankB).tryTransferIn(in.capture());
        assertThat(out.getValue().transferNo()).isEqualTo(result.transferNo()).isEqualTo(in.getValue().transferNo());
        assertThat(out.getValue().accountNo()).isEqualTo("A001");
        assertThat(in.getValue().accountName()).isEqualTo("赵六");
        assertThat(in.getValue().amount()).isEqualByComparingTo("100.00");
    }

    @Test
    void payerTryFailureFailsTransferWithoutCallingPayee() {
        when(bankA.tryTransferOut(any())).thenReturn(Result.fail("B0420", "可用余额不足: 可用余额 0.00，需要 100.00"));

        TransferDTO result = transferService.transfer(request("100.00"), FaultType.NONE);

        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.failReason()).contains("可用余额不足");
        verify(bankB, never()).tryTransferIn(any());
    }

    @Test
    void payeeTryExceptionFailsTransfer() {
        when(bankB.tryTransferIn(any())).thenThrow(new RuntimeException("connect timed out"));

        TransferDTO result = transferService.transfer(request("100.00"), FaultType.NONE);

        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.failReason()).contains("connect timed out");
    }

    @Test
    void faultAfterTriesFailsTransfer() {
        TransferDTO result = transferService.transfer(request("100.00"), FaultType.AFTER_TRIES);

        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.failReason()).contains("故障注入");
        verify(bankA).tryTransferOut(any());
        verify(bankB).tryTransferIn(any());
    }

    @Test
    void unknownPayeeFailsBeforeGlobalTransaction() {
        when(bankB.getAccount("B404")).thenReturn(Result.fail(ErrorCode.ACCOUNT_NOT_FOUND));

        TransferDTO result = transferService.transfer(new TransferRequest(UUID.randomUUID().toString(),
                "A", "A001", "B", "B404", "赵六", new BigDecimal("100.00")), FaultType.NONE);

        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.failReason()).contains("账户不存在");
        verify(bankA, never()).tryTransferOut(any());
    }

    @Test
    void payeeNameMismatchFailsBeforeGlobalTransaction() {
        TransferDTO result = transferService.transfer(new TransferRequest(UUID.randomUUID().toString(),
                "A", "A001", "B", "B001", "冒名顶替", new BigDecimal("100.00")), FaultType.NONE);

        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.failReason()).contains("户名");
        verify(bankA, never()).tryTransferOut(any());
    }

    @Test
    void duplicateRequestIdReturnsSameTransferWithoutRetrying() {
        TransferRequest request = request("100.00");

        TransferDTO first = transferService.transfer(request, FaultType.NONE);
        TransferDTO second = transferService.transfer(request, FaultType.NONE);

        assertThat(second.transferNo()).isEqualTo(first.transferNo());
        assertThat(second.status()).isEqualTo("SUCCESS");
        verify(bankA, times(1)).tryTransferOut(any());
    }

    @Test
    void reusedRequestIdWithDifferentAmountIsRejected() {
        String requestId = UUID.randomUUID().toString();
        transferService.transfer(new TransferRequest(requestId, "A", "A001", "B", "B001", "赵六", new BigDecimal("100.00")), FaultType.NONE);

        assertThatThrownBy(() -> transferService.transfer(
                new TransferRequest(requestId, "A", "A001", "B", "B001", "赵六", new BigDecimal("999.00")), FaultType.NONE))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.DUPLICATE_REQUEST);
    }

    @Test
    void transferToSameAccountIsRejected() {
        assertThatThrownBy(() -> transferService.transfer(new TransferRequest(UUID.randomUUID().toString(),
                "A", "A001", "A", "A001", "张三", new BigDecimal("1.00")), FaultType.NONE))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.TRANSFER_SAME_ACCOUNT);
        verify(bankA, never()).getAccount(anyString());
    }

    private static TransferRequest request(String amount) {
        return new TransferRequest(UUID.randomUUID().toString(), "A", "A001", "B", "B001", "赵六", new BigDecimal(amount));
    }

    private static AccountDTO account(String no, String name) {
        return new AccountDTO(no, name, "CNY", BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN, "ACTIVE");
    }
}
