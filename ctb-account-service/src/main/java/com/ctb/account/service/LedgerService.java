package com.ctb.account.service;

import com.ctb.account.api.dto.TrialBalanceDTO;
import com.ctb.account.domain.AccountTxn;
import com.ctb.account.domain.Direction;
import com.ctb.account.domain.JournalEntry;
import com.ctb.account.domain.TxnStatus;
import com.ctb.account.domain.TxnType;
import com.ctb.account.mapper.AccountMapper;
import com.ctb.account.mapper.JournalEntryMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/**
 * 总账服务：为已入账的流水生成复式记账分录，并提供试算平衡。
 */
@Service
public class LedgerService {

    private final JournalEntryMapper journalEntryMapper;
    private final AccountMapper accountMapper;

    public LedgerService(JournalEntryMapper journalEntryMapper, AccountMapper accountMapper) {
        this.journalEntryMapper = journalEntryMapper;
        this.accountMapper = accountMapper;
    }

    /**
     * 为一笔已入账（POSTED）的流水生成一借一贷两条分录。
     * <p>
     * 必须与余额变动、流水写入在同一个本地事务中：要么三者都成功，要么都不发生。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void post(AccountTxn txn) {
        if (txn.getStatus() != TxnStatus.POSTED) {
            throw new IllegalStateException("only POSTED txn can be journaled: " + txn.getTxnNo());
        }
        TxnType type = txn.getTxnType();
        String entryNo = "JE" + txn.getTxnNo();
        journalEntryMapper.insert(line(entryNo, txn, type.debitGlCode(), Direction.D));
        journalEntryMapper.insert(line(entryNo, txn, type.creditGlCode(), Direction.C));
    }

    private JournalEntry line(String entryNo, AccountTxn txn, String glCode, Direction direction) {
        JournalEntry e = new JournalEntry();
        e.setEntryNo(entryNo);
        e.setTxnId(txn.getId());
        e.setBizNo(txn.getBizNo());
        e.setGlCode(glCode);
        // 只有客户存款科目落到分户账，其余科目只记总账
        e.setAccountNo(TxnType.GlCodes.CUSTOMER_DEPOSIT.equals(glCode) ? txn.getAccountNo() : null);
        e.setDirection(direction);
        e.setAmount(txn.getAmount());
        return e;
    }

    /**
     * 试算平衡 + 总分核对。
     * <ol>
     *   <li>所有科目借方合计 = 贷方合计</li>
     *   <li>2011 吸收存款科目余额（总账）= 所有客户账户余额之和（分户账）</li>
     * </ol>
     * 在同一个只读事务里查询，避免两次查询之间有新的入账导致误报。
     * 默认的 REPEATABLE READ 隔离级别下，事务内的普通 SELECT 读取同一个快照。
     */
    @Transactional(readOnly = true)
    public TrialBalanceDTO trialBalance() {
        List<TrialBalanceDTO.Line> lines = journalEntryMapper.trialBalanceLines();
        BigDecimal totalDebit = lines.stream().map(TrialBalanceDTO.Line::debit).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalCredit = lines.stream().map(TrialBalanceDTO.Line::credit).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal depositLedger = lines.stream()
                .filter(l -> TxnType.GlCodes.CUSTOMER_DEPOSIT.equals(l.glCode()))
                .map(l -> l.credit().subtract(l.debit()))
                .findFirst().orElse(BigDecimal.ZERO);
        BigDecimal depositAccounts = accountMapper.sumBalance();
        return new TrialBalanceDTO(lines, totalDebit, totalCredit,
                totalDebit.compareTo(totalCredit) == 0,
                depositLedger, depositAccounts,
                depositLedger.compareTo(depositAccounts) == 0);
    }
}
