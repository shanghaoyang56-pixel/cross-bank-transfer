package com.ctb.account.tcc;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ctb.account.MySqlTestContainer;
import com.ctb.account.api.dto.AccountDTO;
import com.ctb.account.api.dto.AccountTxnDTO;
import com.ctb.account.api.dto.AmountRequest;
import com.ctb.account.api.dto.OpenAccountRequest;
import com.ctb.account.api.dto.TrialBalanceDTO;
import com.ctb.account.domain.JournalEntry;
import com.ctb.account.mapper.JournalEntryMapper;
import com.ctb.account.service.AccountService;
import com.ctb.account.service.LedgerService;
import com.ctb.common.api.ErrorCode;
import com.ctb.common.exception.BizException;
import org.apache.seata.rm.tcc.api.BusinessActionContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TCC 参与者测试。不连接 Seata Server：直接调用 TCC 动作，并按 Seata 的方式构造 BusinessActionContext，
 * 从而可以精确控制 Try / Confirm / Cancel 的到达顺序，覆盖空回滚、悬挂、重复调用等异常时序。
 * 测试实例是 A 行（bankCode = "A"）。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(MySqlTestContainer.class)
class TransferTccIntegrationTest {

    private static final AtomicLong BRANCH_ID = new AtomicLong(1000);

    @Autowired
    TransferOutTccAction outAction;
    @Autowired
    TransferInTccAction inAction;
    @Autowired
    AccountService accountService;
    @Autowired
    LedgerService ledgerService;
    @Autowired
    TccBranchLogMapper branchLogMapper;
    @Autowired
    JournalEntryMapper journalEntryMapper;

    @AfterEach
    void ledgerStaysBalanced() {
        TrialBalanceDTO tb = ledgerService.trialBalance();
        assertThat(tb.balanced()).as("借贷平衡").isTrue();
        assertThat(tb.depositReconciled()).as("总分核对").isTrue();
    }

    // ------------------------------------------------------------------ 付款行：正常流程

    @Test
    void transferOutTryFreezesThenConfirmDeducts() {
        String no = accountWithBalance("1000.00");
        Branch b = branch(no, "300.00");

        tryOut(b);
        AccountDTO afterTry = account(no);
        assertThat(afterTry.balance()).isEqualByComparingTo("1000.00");
        assertThat(afterTry.frozenAmount()).isEqualByComparingTo("300.00");
        assertThat(afterTry.availableBalance()).isEqualByComparingTo("700.00");
        assertThat(txn(no, b.transferNo).status()).isEqualTo("PENDING");

        assertThat(outAction.confirm(b.ctx)).isTrue();
        AccountDTO afterConfirm = account(no);
        assertThat(afterConfirm.balance()).isEqualByComparingTo("700.00");
        assertThat(afterConfirm.frozenAmount()).isEqualByComparingTo("0");
        AccountTxnDTO txn = txn(no, b.transferNo);
        assertThat(txn.status()).isEqualTo("POSTED");
        assertThat(txn.balanceAfter()).isEqualByComparingTo("700.00");
        assertThat(journal(b.transferNo)).containsExactlyInAnyOrder("2011D", "3001C");
        assertThat(status(b)).isEqualTo(TccStatus.CONFIRMED);
    }

    @Test
    void transferOutCancelReleasesFrozenFunds() {
        String no = accountWithBalance("1000.00");
        Branch b = branch(no, "300.00");

        tryOut(b);
        assertThat(outAction.cancel(b.ctx)).isTrue();

        AccountDTO a = account(no);
        assertThat(a.balance()).isEqualByComparingTo("1000.00");
        assertThat(a.frozenAmount()).isEqualByComparingTo("0");
        assertThat(txn(no, b.transferNo).status()).isEqualTo("CANCELLED");
        assertThat(journal(b.transferNo)).isEmpty();
    }

    @Test
    void tryWithInsufficientBalanceLeavesNoTrace() {
        String no = accountWithBalance("100.00");
        Branch b = branch(no, "100.01");

        assertThatThrownBy(() -> tryOut(b))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.INSUFFICIENT_BALANCE);
        // Try 失败，本地事务整体回滚：没有控制记录、没有冻结
        assertThat(branchLogMapper.selectByBranch(b.ctx.getXid(), b.ctx.getBranchId())).isNull();
        assertThat(account(no).frozenAmount()).isEqualByComparingTo("0");
        // 随后 TC 发起的 Cancel 就是一次空回滚
        assertThat(outAction.cancel(b.ctx)).isTrue();
        assertThat(status(b)).isEqualTo(TccStatus.CANCELLED);
    }

    // ------------------------------------------------------------------ 幂等

    @Test
    void confirmIsIdempotent() {
        String no = accountWithBalance("1000.00");
        Branch b = branch(no, "300.00");
        tryOut(b);

        assertThat(outAction.confirm(b.ctx)).isTrue();
        assertThat(outAction.confirm(b.ctx)).isTrue();
        assertThat(outAction.confirm(b.ctx)).isTrue();

        assertThat(account(no).balance()).isEqualByComparingTo("700.00");
        assertThat(journal(b.transferNo)).hasSize(2);
    }

    @Test
    void cancelIsIdempotent() {
        String no = accountWithBalance("1000.00");
        Branch b = branch(no, "300.00");
        tryOut(b);

        assertThat(outAction.cancel(b.ctx)).isTrue();
        assertThat(outAction.cancel(b.ctx)).isTrue();

        assertThat(account(no).frozenAmount()).isEqualByComparingTo("0");
        assertThat(account(no).balance()).isEqualByComparingTo("1000.00");
    }

    @Test
    void duplicateTryFreezesOnlyOnce() {
        String no = accountWithBalance("1000.00");
        Branch b = branch(no, "300.00");

        tryOut(b);
        tryOut(b);

        assertThat(account(no).frozenAmount()).isEqualByComparingTo("300.00");
    }

    // ------------------------------------------------------------------ 空回滚 / 悬挂

    @Test
    void cancelWithoutTryIsEmptyRollback() {
        String no = accountWithBalance("1000.00");
        Branch b = branch(no, "300.00");

        assertThat(outAction.cancel(b.ctx)).isTrue();

        assertThat(status(b)).isEqualTo(TccStatus.CANCELLED);
        assertThat(account(no).frozenAmount()).isEqualByComparingTo("0");
    }

    /** 悬挂：Try 请求在网络中滞留，TC 超时回滚（空回滚）之后 Try 才到达 —— 必须拒绝，否则资金被永久冻结 */
    @Test
    void lateTryAfterCancelIsRejected() {
        String no = accountWithBalance("1000.00");
        Branch b = branch(no, "300.00");
        outAction.cancel(b.ctx);

        assertThatThrownBy(() -> tryOut(b))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.TCC_BRANCH_CANCELLED);

        assertThat(account(no).frozenAmount()).isEqualByComparingTo("0");
        assertThat(accountService.listTransactions(no, 10)).hasSize(1); // 只有开户存款
    }

    /**
     * Try 与 Cancel 并发到达，谁先谁后不确定。无论哪种顺序，最终都不能有残留的冻结资金：
     * Try 先：Cancel 等待行锁后正常解冻；Cancel 先：Try 被拒绝。
     */
    @Test
    void concurrentTryAndCancelNeverLeakFrozenFunds() throws Exception {
        String no = accountWithBalance("10000.00");
        int rounds = 30;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<?>> futures = new ArrayList<>();
        List<Branch> branches = new ArrayList<>();
        for (int i = 0; i < rounds; i++) {
            Branch b = branch(no, "100.00");
            branches.add(b);
            CountDownLatch start = new CountDownLatch(1);
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    tryOut(b);
                } catch (BizException e) {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TCC_BRANCH_CANCELLED);
                }
                return null;
            }));
            futures.add(pool.submit(() -> {
                start.await();
                assertThat(outAction.cancel(b.ctx)).isTrue();
                return null;
            }));
            start.countDown();
        }
        try {
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        AccountDTO a = account(no);
        assertThat(a.frozenAmount()).isEqualByComparingTo("0");
        assertThat(a.balance()).isEqualByComparingTo("10000.00");
        for (Branch b : branches) {
            assertThat(status(b)).isEqualTo(TccStatus.CANCELLED);
        }
        assertThat(accountService.listTransactions(no, 100))
                .filteredOn(t -> t.txnType().equals("TRANSFER_OUT"))
                .allMatch(t -> t.status().equals("CANCELLED"));
    }

    // ------------------------------------------------------------------ 收款行

    @Test
    void transferInConfirmCreditsPayee() {
        String no = accountWithBalance("50.00");
        Branch b = branch(no, "300.00");

        tryIn(b, "测试用户");
        // Try 阶段收款人余额不变，防止回滚前被花掉
        assertThat(account(no).balance()).isEqualByComparingTo("50.00");

        assertThat(inAction.confirm(b.ctx)).isTrue();
        assertThat(account(no).balance()).isEqualByComparingTo("350.00");
        assertThat(txn(no, b.transferNo).balanceAfter()).isEqualByComparingTo("350.00");
        assertThat(journal(b.transferNo)).containsExactlyInAnyOrder("3001D", "2011C");
    }

    @Test
    void transferInCancelLeavesBalanceUntouched() {
        String no = accountWithBalance("50.00");
        Branch b = branch(no, "300.00");

        tryIn(b, "测试用户");
        assertThat(inAction.cancel(b.ctx)).isTrue();

        assertThat(account(no).balance()).isEqualByComparingTo("50.00");
        assertThat(txn(no, b.transferNo).status()).isEqualTo("CANCELLED");
    }

    @Test
    void transferInRejectsWrongPayeeName() {
        String no = accountWithBalance("50.00");
        Branch b = branch(no, "300.00");

        assertThatThrownBy(() -> tryIn(b, "冒名顶替"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(ErrorCode.ACCOUNT_NAME_MISMATCH);
    }

    // ------------------------------------------------------------------ 转账状态查询

    @Test
    void transferLegStatusFollowsTccLifecycle() {
        String no = accountWithBalance("1000.00");
        Branch confirmed = branch(no, "100.00");
        Branch cancelled = branch(no, "100.00");

        assertThat(leg(confirmed)).isEqualTo("NONE");
        tryOut(confirmed);
        tryOut(cancelled);
        assertThat(leg(confirmed)).isEqualTo("PENDING");

        outAction.confirm(confirmed.ctx);
        outAction.cancel(cancelled.ctx);
        assertThat(leg(confirmed)).isEqualTo("POSTED");
        assertThat(leg(cancelled)).isEqualTo("CANCELLED");
        // 方向不同（本行不是收款行）时查不到
        assertThat(accountService.queryTransferLeg(confirmed.transferNo, "C").status()).isEqualTo("NONE");
    }

    private String leg(Branch b) {
        return accountService.queryTransferLeg(b.transferNo, "D").status();
    }

    // ------------------------------------------------------------------ 控制表清理

    @Autowired
    TccBranchLogCleaner cleaner;
    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Test
    void cleanupRemovesOnlyOldFinishedBranches() {
        String no = accountWithBalance("1000.00");
        Branch oldConfirmed = branch(no, "1.00");
        Branch oldTried = branch(no, "1.00");
        Branch recentCancelled = branch(no, "1.00");
        tryOut(oldConfirmed);
        outAction.confirm(oldConfirmed.ctx);
        tryOut(oldTried);
        outAction.cancel(recentCancelled.ctx);
        for (Branch b : List.of(oldConfirmed, oldTried)) {
            jdbcTemplate.update("UPDATE tcc_branch_log SET updated_at = NOW(3) - INTERVAL 30 DAY WHERE xid = ?",
                    b.ctx.getXid());
        }

        cleaner.cleanup(7);

        assertThat(branchLogMapper.selectByBranch(oldConfirmed.ctx.getXid(), oldConfirmed.ctx.getBranchId())).isNull();
        // 未结束的分支（TRIED）无论多旧都保留
        assertThat(status(oldTried)).isEqualTo(TccStatus.TRIED);
        // 保留期内的 CANCELLED 继续承担防悬挂作用
        assertThat(status(recentCancelled)).isEqualTo(TccStatus.CANCELLED);
        outAction.cancel(oldTried.ctx);
    }

    // ------------------------------------------------------------------ 路由保护

    /** 二阶段请求被路由到了错误的银行：拒绝（返回 false 让 TC 重试），不能在本行做空回滚 */
    @Test
    void secondPhaseOfAnotherBankIsRejected() {
        String no = accountWithBalance("1000.00");
        Branch b = branch(no, "300.00");
        tryOut(b);

        BusinessActionContext foreign = context(b.ctx.getXid(), b.ctx.getBranchId(), "B", b.transferNo, no, "300.00");
        assertThat(outAction.cancel(foreign)).isFalse();
        assertThat(outAction.confirm(foreign)).isFalse();

        assertThat(status(b)).isEqualTo(TccStatus.TRIED);
        assertThat(account(no).frozenAmount()).isEqualByComparingTo("300.00");
        outAction.cancel(b.ctx);
    }

    // ------------------------------------------------------------------ helpers

    private record Branch(String transferNo, String accountNo, String amount, BusinessActionContext ctx) {
    }

    private Branch branch(String accountNo, String amount) {
        String transferNo = "TF" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        String xid = "127.0.0.1:8091:" + UUID.randomUUID();
        return new Branch(transferNo, accountNo, amount,
                context(xid, BRANCH_ID.incrementAndGet(), "A", transferNo, accountNo, amount));
    }

    /** 模拟 Seata：动作上下文里保存 Try 方法上 @BusinessActionContextParameter 标注的参数 */
    private static BusinessActionContext context(String xid, long branchId, String bank, String transferNo,
                                                 String accountNo, String amount) {
        Map<String, Object> params = new HashMap<>();
        params.put(TccBranchGuard.CTX_BANK_CODE, bank);
        params.put(TccBranchGuard.CTX_TRANSFER_NO, transferNo);
        params.put(TccBranchGuard.CTX_ACCOUNT_NO, accountNo);
        params.put(TccBranchGuard.CTX_AMOUNT, amount);
        BusinessActionContext ctx = new BusinessActionContext(xid, "test", params);
        ctx.setBranchId(branchId);
        return ctx;
    }

    private void tryOut(Branch b) {
        outAction.prepare(b.ctx, "A", b.transferNo, b.accountNo, b.amount, "test");
    }

    private void tryIn(Branch b, String payeeName) {
        inAction.prepare(b.ctx, "A", b.transferNo, b.accountNo, b.amount, payeeName, "test");
    }

    private String accountWithBalance(String amount) {
        String no = accountService.open(new OpenAccountRequest("测试用户", null)).accountNo();
        accountService.deposit(no, new AmountRequest(UUID.randomUUID().toString(), new BigDecimal(amount), null));
        return no;
    }

    private AccountDTO account(String no) {
        return accountService.getAccount(no);
    }

    private AccountTxnDTO txn(String no, String transferNo) {
        return accountService.listTransactions(no, 50).stream()
                .filter(t -> t.bizNo().equals(transferNo)).findFirst().orElseThrow();
    }

    private TccStatus status(Branch b) {
        return branchLogMapper.selectByBranch(b.ctx.getXid(), b.ctx.getBranchId()).getStatus();
    }

    private List<String> journal(String transferNo) {
        return journalEntryMapper.selectList(new LambdaQueryWrapper<JournalEntry>()
                        .eq(JournalEntry::getBizNo, transferNo))
                .stream().map(e -> e.getGlCode() + e.getDirection()).toList();
    }
}
