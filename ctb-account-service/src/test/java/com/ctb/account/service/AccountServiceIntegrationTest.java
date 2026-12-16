package com.ctb.account.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ctb.account.MySqlTestContainer;
import com.ctb.account.api.dto.AccountDTO;
import com.ctb.account.api.dto.AccountTxnDTO;
import com.ctb.account.api.dto.AmountRequest;
import com.ctb.account.api.dto.OpenAccountRequest;
import com.ctb.account.api.dto.TrialBalanceDTO;
import com.ctb.account.domain.JournalEntry;
import com.ctb.account.mapper.AccountTxnMapper;
import com.ctb.account.mapper.JournalEntryMapper;
import com.ctb.account.domain.AccountTxn;
import com.ctb.common.api.ErrorCode;
import com.ctb.common.exception.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Import(MySqlTestContainer.class)
class AccountServiceIntegrationTest {

    @Autowired
    AccountService accountService;
    @Autowired
    LedgerService ledgerService;
    @Autowired
    AccountTxnMapper txnMapper;
    @Autowired
    JournalEntryMapper journalEntryMapper;

    /** 每个测试结束后，账务必须仍然平衡 —— 无论测试中发生了什么失败 */
    @AfterEach
    void ledgerStaysBalanced() {
        TrialBalanceDTO tb = ledgerService.trialBalance();
        assertThat(tb.balanced()).as("借贷平衡").isTrue();
        assertThat(tb.depositReconciled()).as("总分核对").isTrue();
    }

    @Test
    void openAccountGeneratesAccountNoFromBin() {
        AccountDTO account = open("张三");

        assertThat(account.accountNo()).hasSize(16).startsWith("62100001");
        assertThat(account.balance()).isEqualByComparingTo("0");
        assertThat(account.status()).isEqualTo("ACTIVE");
    }

    @Test
    void depositAndWithdrawWriteTxnAndBalancedJournal() {
        String no = open("李四").accountNo();

        AccountTxnDTO dep = accountService.deposit(no, req("1000.00"));
        AccountTxnDTO wd = accountService.withdraw(no, req("300.50"));

        assertThat(dep.balanceAfter()).isEqualByComparingTo("1000.00");
        assertThat(wd.balanceAfter()).isEqualByComparingTo("699.50");
        assertThat(wd.direction()).isEqualTo("D");
        assertThat(accountService.getAccount(no).balance()).isEqualByComparingTo("699.50");

        List<JournalEntry> entries = journalEntryMapper.selectList(new LambdaQueryWrapper<JournalEntry>()
                .eq(JournalEntry::getBizNo, wd.bizNo()));
        assertThat(entries).hasSize(2);
        assertThat(entries).extracting(e -> e.getGlCode() + e.getDirection())
                .containsExactlyInAnyOrder("2011D", "1001C");
    }

    @Test
    void withdrawMoreThanAvailableIsRejectedWithoutSideEffects() {
        String no = open("王五").accountNo();
        accountService.deposit(no, req("100.00"));

        assertThatThrownBy(() -> accountService.withdraw(no, req("100.01")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.INSUFFICIENT_BALANCE);

        assertThat(accountService.getAccount(no).balance()).isEqualByComparingTo("100.00");
        assertThat(accountService.listTransactions(no, 10)).hasSize(1);
    }

    @Test
    void sameRequestNoIsPostedOnlyOnce() {
        String no = open("赵六").accountNo();
        AmountRequest request = req("500.00");

        AccountTxnDTO first = accountService.deposit(no, request);
        AccountTxnDTO second = accountService.deposit(no, request);

        assertThat(second.txnNo()).isEqualTo(first.txnNo());
        assertThat(accountService.getAccount(no).balance()).isEqualByComparingTo("500.00");
    }

    @Test
    void sameRequestNoForDifferentAmountIsRejected() {
        String no = open("孙七").accountNo();
        String requestNo = UUID.randomUUID().toString();
        accountService.deposit(no, new AmountRequest(requestNo, new BigDecimal("500.00"), null));

        assertThatThrownBy(() -> accountService.deposit(no, new AmountRequest(requestNo, new BigDecimal("600.00"), null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.DUPLICATE_REQUEST);
    }

    /**
     * 并发扣款：余额 1000，20 个线程同时各取 100。
     * 正确结果：恰好 10 笔成功、10 笔余额不足，最终余额 0，不会超扣。
     */
    @Test
    void concurrentWithdrawalsNeverOverdraw() throws Exception {
        String no = open("并发测试").accountNo();
        accountService.deposit(no, req("1000.00"));

        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Callable<Boolean> task = () -> {
                start.await();
                try {
                    accountService.withdraw(no, req("100.00"));
                    return true;
                } catch (BizException e) {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_BALANCE);
                    return false;
                }
            };
            results.add(pool.submit(task));
        }
        start.countDown();
        int success = 0;
        for (Future<Boolean> f : results) {
            if (f.get()) {
                success++;
            }
        }
        pool.shutdown();

        assertThat(success).isEqualTo(10);
        assertThat(accountService.getAccount(no).balance()).isEqualByComparingTo("0");
        // 每笔流水的入账后余额都不同，说明扣款是逐笔串行生效的
        assertThat(accountService.listTransactions(no, 50))
                .filteredOn(t -> t.txnType().equals("WITHDRAW"))
                .extracting(AccountTxnDTO::balanceAfter)
                .doesNotHaveDuplicates()
                .hasSize(10);
    }

    /** 同一请求号并发提交：只入账一次，所有调用都拿到同一笔流水 */
    @Test
    void concurrentDuplicateRequestsArePostedOnce() throws Exception {
        String no = open("重复提交").accountNo();
        AmountRequest request = req("88.00");

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<AccountTxnDTO>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            results.add(pool.submit(() -> {
                start.await();
                return accountService.deposit(no, request);
            }));
        }
        start.countDown();
        List<String> txnNos = new ArrayList<>();
        for (Future<AccountTxnDTO> f : results) {
            txnNos.add(f.get().txnNo());
        }
        pool.shutdown();

        assertThat(txnNos).containsOnly(txnNos.get(0));
        assertThat(accountService.getAccount(no).balance()).isEqualByComparingTo("88.00");
        assertThat(txnMapper.selectCount(new LambdaQueryWrapper<AccountTxn>()
                .eq(AccountTxn::getBizNo, request.requestNo()))).isEqualTo(1);
    }

    @Test
    void unknownAccountIsRejected() {
        assertThatThrownBy(() -> accountService.deposit("6210000199999999", req("1.00")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.ACCOUNT_NOT_FOUND);
    }

    private AccountDTO open(String name) {
        return accountService.open(new OpenAccountRequest(name, null));
    }

    private static AmountRequest req(String amount) {
        return new AmountRequest(UUID.randomUUID().toString(), new BigDecimal(amount), null);
    }
}
