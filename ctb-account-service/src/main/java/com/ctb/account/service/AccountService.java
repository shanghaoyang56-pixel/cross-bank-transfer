package com.ctb.account.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.ctb.account.api.dto.AccountDTO;
import com.ctb.account.api.dto.AccountTxnDTO;
import com.ctb.account.api.dto.AmountRequest;
import com.ctb.account.api.dto.OpenAccountRequest;
import com.ctb.account.api.dto.TransferLegDTO;
import com.ctb.account.config.BankProperties;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;

/**
 * 账户服务：开户、查询、存取款。
 *
 * <h3>一次入账做了什么（同一个本地事务）</h3>
 * <ol>
 *   <li>原子更新余额（条件 UPDATE，见 {@link AccountMapper#debit}）</li>
 *   <li>写交易流水，记录入账后余额</li>
 *   <li>写一借一贷两条会计分录</li>
 * </ol>
 *
 * <h3>幂等</h3>
 * 客户端为每个请求生成唯一 requestNo，作为流水的 biz_no：
 * <ul>
 *   <li>快速路径：入账前先查是否已有该 requestNo 的流水，有则直接返回首次结果；</li>
 *   <li>兜底：两个相同请求并发进来、都通过了快速路径时，流水表唯一索引
 *       (biz_no, account_id, direction) 会让后一个插入失败，它的整个事务（包括余额变动）回滚，
 *       然后返回先成功那笔的结果。</li>
 * </ul>
 */
@Service
public class AccountService {

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);
    private static final String DEFAULT_CURRENCY = "CNY";

    private final AccountMapper accountMapper;
    private final AccountTxnMapper txnMapper;
    private final LedgerService ledgerService;
    private final BankProperties bankProperties;
    private final TransactionTemplate transactionTemplate;

    public AccountService(AccountMapper accountMapper,
                          AccountTxnMapper txnMapper,
                          LedgerService ledgerService,
                          BankProperties bankProperties,
                          TransactionTemplate transactionTemplate) {
        this.accountMapper = accountMapper;
        this.txnMapper = txnMapper;
        this.ledgerService = ledgerService;
        this.bankProperties = bankProperties;
        this.transactionTemplate = transactionTemplate;
    }

    // ------------------------------------------------------------------ 开户 / 查询

    /**
     * 开户。账号 = 银行 BIN（8 位）+ 账户 ID 左补零到 8 位。
     * 用数据库自增 ID 生成账号，天然唯一、无需额外的号段表（Fineract 的 AccountNumberGenerator 也是基于实体 ID 生成）。
     */
    @Transactional
    public AccountDTO open(OpenAccountRequest request) {
        Account account = new Account();
        // 先用临时唯一值占位拿到自增 ID，再回填正式账号
        account.setAccountNo("TMP" + IdWorker.getIdStr());
        account.setCustomerName(request.customerName());
        account.setCurrency(request.currency() == null ? DEFAULT_CURRENCY : request.currency());
        account.setBalance(BigDecimal.ZERO);
        account.setFrozenAmount(BigDecimal.ZERO);
        account.setStatus(AccountStatus.ACTIVE);
        accountMapper.insert(account);

        String accountNo = bankProperties.bin() + String.format("%08d", account.getId());
        accountMapper.update(null, new LambdaUpdateWrapper<Account>()
                .set(Account::getAccountNo, accountNo)
                .eq(Account::getId, account.getId()));
        account.setAccountNo(accountNo);
        log.info("account opened: {} {}", accountNo, request.customerName());
        return toDto(account);
    }

    public AccountDTO getAccount(String accountNo) {
        return toDto(requireAccount(accountNo));
    }

    public List<AccountTxnDTO> listTransactions(String accountNo, int limit) {
        Account account = requireAccount(accountNo);
        return txnMapper.selectList(new LambdaQueryWrapper<AccountTxn>()
                        .eq(AccountTxn::getAccountId, account.getId())
                        .orderByDesc(AccountTxn::getId)
                        .last("LIMIT " + Math.max(1, Math.min(limit, 200))))
                .stream().map(AccountService::toDto).toList();
    }

    /** 按转账单号和方向查询本行流水，没有流水时返回 NONE */
    public TransferLegDTO queryTransferLeg(String transferNo, String direction) {
        Direction d;
        try {
            d = Direction.valueOf(direction);
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.BAD_REQUEST, "direction 只能是 D 或 C");
        }
        return txnMapper.selectList(new LambdaQueryWrapper<AccountTxn>()
                        .eq(AccountTxn::getBizNo, transferNo)
                        .eq(AccountTxn::getDirection, d)
                        .in(AccountTxn::getTxnType, TxnType.TRANSFER_OUT, TxnType.TRANSFER_IN))
                .stream().findFirst()
                .map(t -> new TransferLegDTO(transferNo, direction, t.getStatus().name(), t.getAccountNo(), t.getAmount()))
                .orElse(TransferLegDTO.none(transferNo, direction));
    }

    // ------------------------------------------------------------------ 存取款

    public AccountTxnDTO deposit(String accountNo, AmountRequest request) {
        return postIdempotent(accountNo, TxnType.DEPOSIT, request);
    }

    public AccountTxnDTO withdraw(String accountNo, AmountRequest request) {
        return postIdempotent(accountNo, TxnType.WITHDRAW, request);
    }

    private AccountTxnDTO postIdempotent(String accountNo, TxnType type, AmountRequest request) {
        BigDecimal amount = normalize(request.amount());
        Account account = requireAccount(accountNo);

        // 快速路径：重复请求直接返回首次结果
        Optional<AccountTxn> existing = findByBizNo(account.getId(), request.requestNo());
        if (existing.isPresent()) {
            return replay(existing.get(), type, amount);
        }
        try {
            AccountTxn txn = transactionTemplate.execute(status ->
                    post(account, type, amount, request.requestNo(), request.remark()));
            return toDto(txn);
        } catch (DuplicateKeyException e) {
            // 兜底：并发的相同请求，另一笔已入账，本次事务已整体回滚
            log.info("concurrent duplicate request {}, replay the first result", request.requestNo());
            AccountTxn first = findByBizNo(account.getId(), request.requestNo())
                    .orElseThrow(() -> e);
            return replay(first, type, amount);
        }
    }

    /**
     * 入账核心逻辑：更新余额 + 写流水 + 写分录。
     * 必须在事务中调用；Step 3 的 TCC Confirm 阶段也会复用这一逻辑。
     */
    AccountTxn post(Account account, TxnType type, BigDecimal amount, String bizNo, String remark) {
        int updated = type.accountDirection() == Direction.C
                ? accountMapper.credit(account.getId(), amount)
                : accountMapper.debit(account.getId(), amount);
        if (updated == 0) {
            throw explainUpdateFailure(account.getId(), amount);
        }
        // UPDATE 之后本事务持有该行的排他锁，此时读到的余额就是本次入账后的余额
        BigDecimal balanceAfter = accountMapper.selectById(account.getId()).getBalance();

        AccountTxn txn = new AccountTxn();
        txn.setTxnNo("T" + IdWorker.getIdStr());
        txn.setAccountId(account.getId());
        txn.setAccountNo(account.getAccountNo());
        txn.setBizNo(bizNo);
        txn.setTxnType(type);
        txn.setDirection(type.accountDirection());
        txn.setAmount(amount);
        txn.setBalanceAfter(balanceAfter);
        txn.setStatus(TxnStatus.POSTED);
        txn.setRemark(remark);
        txnMapper.insert(txn);
        // 入账时间取数据库时间，与日终对账的日期口径一致
        txnMapper.update(null, new LambdaUpdateWrapper<AccountTxn>()
                .setSql("posted_at = NOW(3)")
                .eq(AccountTxn::getId, txn.getId()));

        ledgerService.post(txn);
        return txnMapper.selectById(txn.getId());
    }

    /** UPDATE 影响 0 行时，查出具体原因返回给调用方 */
    BizException explainUpdateFailure(Long accountId, BigDecimal amount) {
        Account current = accountMapper.selectById(accountId);
        if (current == null) {
            return new BizException(ErrorCode.ACCOUNT_NOT_FOUND);
        }
        if (current.getStatus() != AccountStatus.ACTIVE) {
            return new BizException(ErrorCode.ACCOUNT_STATUS_INVALID, current.getStatus().name());
        }
        return new BizException(ErrorCode.INSUFFICIENT_BALANCE,
                "可用余额 " + current.availableBalance().toPlainString() + "，需要 " + amount.toPlainString());
    }

    /** 重复请求：参数一致则返回首次结果；同一请求号被用于不同的交易则拒绝 */
    private AccountTxnDTO replay(AccountTxn first, TxnType type, BigDecimal amount) {
        if (first.getTxnType() != type || first.getAmount().compareTo(amount) != 0) {
            throw new BizException(ErrorCode.DUPLICATE_REQUEST, "请求号已被用于另一笔交易 " + first.getTxnNo());
        }
        return toDto(first);
    }

    private Optional<AccountTxn> findByBizNo(Long accountId, String bizNo) {
        return txnMapper.selectList(new LambdaQueryWrapper<AccountTxn>()
                        .eq(AccountTxn::getAccountId, accountId)
                        .eq(AccountTxn::getBizNo, bizNo))
                .stream().findFirst();
    }

    Account requireAccount(String accountNo) {
        Account account = accountMapper.selectOne(new LambdaQueryWrapper<Account>()
                .eq(Account::getAccountNo, accountNo));
        if (account == null) {
            throw new BizException(ErrorCode.ACCOUNT_NOT_FOUND, accountNo);
        }
        return account;
    }

    /** 金额统一保留两位小数；参数校验已限制最多两位小数，这里只是规范 scale */
    private static BigDecimal normalize(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.UNNECESSARY);
    }

    static AccountDTO toDto(Account a) {
        return new AccountDTO(a.getAccountNo(), a.getCustomerName(), a.getCurrency(),
                a.getBalance(), a.getFrozenAmount(), a.availableBalance(), a.getStatus().name());
    }

    static AccountTxnDTO toDto(AccountTxn t) {
        return new AccountTxnDTO(t.getTxnNo(), t.getAccountNo(), t.getBizNo(), t.getTxnType().name(),
                t.getDirection().name(), t.getAmount(), t.getBalanceAfter(), t.getStatus().name(),
                t.getRemark(), t.getCreatedAt(), t.getPostedAt());
    }
}
