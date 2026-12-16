package com.ctb.account.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.ctb.account.domain.Account;
import com.ctb.account.domain.AccountStatus;
import com.ctb.account.domain.AccountTxn;
import com.ctb.account.domain.Direction;
import com.ctb.account.domain.TxnStatus;
import com.ctb.account.domain.TxnType;
import com.ctb.account.mapper.AccountMapper;
import com.ctb.account.mapper.AccountTxnMapper;
import com.ctb.common.api.ErrorCode;
import com.ctb.common.exception.BizException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

/**
 * 跨行转账在本行的资金处理，对应 TCC 三个阶段：
 * <pre>
 *            付款行（转出）                          收款行（转入）
 * Try      冻结资金 + 写 PENDING 流水               校验账户和户名 + 写 PENDING 流水
 * Confirm  扣减冻结资金 + 流水 POSTED + 分录        增加余额 + 流水 POSTED + 分录
 *          （借 2011 吸收存款 / 贷 3001 清算往来）   （借 3001 清算往来 / 贷 2011 吸收存款）
 * Cancel   解冻 + 流水 CANCELLED                    流水 CANCELLED
 * </pre>
 * 设计要点：
 * <ul>
 *   <li>Try 阶段收款人余额不增加：否则收款人可能在全局事务回滚前把钱花掉（读到“脏”余额）。</li>
 *   <li>Confirm / Cancel 不做业务校验：Try 成功就意味着资源已预留，二阶段只能成功，失败只能重试。</li>
 * </ul>
 * 幂等、空回滚、悬挂由调用方 {@code TccBranchGuard} 处理；这里的方法都必须在其事务内执行。
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class TransferPostingService {

    private final AccountService accountService;
    private final AccountMapper accountMapper;
    private final AccountTxnMapper txnMapper;
    private final LedgerService ledgerService;

    public TransferPostingService(AccountService accountService, AccountMapper accountMapper,
                                  AccountTxnMapper txnMapper, LedgerService ledgerService) {
        this.accountService = accountService;
        this.accountMapper = accountMapper;
        this.txnMapper = txnMapper;
        this.ledgerService = ledgerService;
    }

    // ------------------------------------------------------------------ 付款行

    public void reserveOut(String transferNo, String accountNo, BigDecimal amount, String remark) {
        Account account = accountService.requireAccount(accountNo);
        if (accountMapper.freeze(account.getId(), amount) == 0) {
            throw accountService.explainUpdateFailure(account.getId(), amount);
        }
        insertPending(account, transferNo, TxnType.TRANSFER_OUT, amount, remark);
    }

    public void confirmOut(String transferNo, String accountNo) {
        Account account = accountService.requireAccount(accountNo);
        AccountTxn txn = requirePending(account, transferNo, Direction.D);
        if (accountMapper.deductFrozen(account.getId(), txn.getAmount()) == 0) {
            // 冻结金额不足说明数据已被破坏，不能静默处理：抛异常让 TC 重试并触发告警
            throw new IllegalStateException("frozen amount insufficient on confirm: " + transferNo);
        }
        post(account, txn);
    }

    public void cancelOut(String transferNo, String accountNo) {
        Account account = accountService.requireAccount(accountNo);
        AccountTxn txn = requirePending(account, transferNo, Direction.D);
        if (accountMapper.unfreeze(account.getId(), txn.getAmount()) == 0) {
            throw new IllegalStateException("frozen amount insufficient on cancel: " + transferNo);
        }
        markCancelled(txn);
    }

    // ------------------------------------------------------------------ 收款行

    public void reserveIn(String transferNo, String accountNo, String accountName, BigDecimal amount, String remark) {
        Account account = accountService.requireAccount(accountNo);
        if (account.getStatus() == AccountStatus.CLOSED) {
            throw new BizException(ErrorCode.ACCOUNT_STATUS_INVALID, account.getStatus().name());
        }
        if (accountName == null || !accountName.equals(account.getCustomerName())) {
            throw new BizException(ErrorCode.ACCOUNT_NAME_MISMATCH);
        }
        insertPending(account, transferNo, TxnType.TRANSFER_IN, amount, remark);
    }

    public void confirmIn(String transferNo, String accountNo) {
        Account account = accountService.requireAccount(accountNo);
        AccountTxn txn = requirePending(account, transferNo, Direction.C);
        accountMapper.creditForConfirm(account.getId(), txn.getAmount());
        post(account, txn);
    }

    public void cancelIn(String transferNo, String accountNo) {
        Account account = accountService.requireAccount(accountNo);
        markCancelled(requirePending(account, transferNo, Direction.C));
    }

    // ------------------------------------------------------------------ 内部

    private void insertPending(Account account, String transferNo, TxnType type, BigDecimal amount, String remark) {
        AccountTxn txn = new AccountTxn();
        txn.setTxnNo("T" + IdWorker.getIdStr());
        txn.setAccountId(account.getId());
        txn.setAccountNo(account.getAccountNo());
        txn.setBizNo(transferNo);
        txn.setTxnType(type);
        txn.setDirection(type.accountDirection());
        txn.setAmount(amount);
        txn.setStatus(TxnStatus.PENDING);
        txn.setRemark(remark);
        txnMapper.insert(txn);
    }

    /** 二阶段：流水 PENDING -> POSTED，记录入账后余额，生成会计分录 */
    private void post(Account account, AccountTxn txn) {
        BigDecimal balanceAfter = accountMapper.selectById(account.getId()).getBalance();
        int updated = txnMapper.update(null, new LambdaUpdateWrapper<AccountTxn>()
                .set(AccountTxn::getStatus, TxnStatus.POSTED)
                .set(AccountTxn::getBalanceAfter, balanceAfter)
                .setSql("posted_at = NOW(3)")
                .eq(AccountTxn::getId, txn.getId())
                .eq(AccountTxn::getStatus, TxnStatus.PENDING));
        if (updated == 0) {
            throw new IllegalStateException("txn is not pending: " + txn.getTxnNo());
        }
        txn.setStatus(TxnStatus.POSTED);
        txn.setBalanceAfter(balanceAfter);
        ledgerService.post(txn);
    }

    private void markCancelled(AccountTxn txn) {
        txnMapper.update(null, new LambdaUpdateWrapper<AccountTxn>()
                .set(AccountTxn::getStatus, TxnStatus.CANCELLED)
                .eq(AccountTxn::getId, txn.getId())
                .eq(AccountTxn::getStatus, TxnStatus.PENDING));
    }

    private AccountTxn requirePending(Account account, String transferNo, Direction direction) {
        AccountTxn txn = txnMapper.selectOne(new LambdaQueryWrapper<AccountTxn>()
                .eq(AccountTxn::getAccountId, account.getId())
                .eq(AccountTxn::getBizNo, transferNo)
                .eq(AccountTxn::getDirection, direction));
        if (txn == null || txn.getStatus() != TxnStatus.PENDING) {
            // 控制表显示 Try 已执行，流水却不是 PENDING：数据异常，抛出让 TC 重试并人工介入
            throw new IllegalStateException("pending txn not found: " + transferNo + " " + direction);
        }
        return txn;
    }
}
