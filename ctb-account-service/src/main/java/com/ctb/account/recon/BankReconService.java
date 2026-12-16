package com.ctb.account.recon;

import com.ctb.account.api.dto.ClearingDetailDTO;
import com.ctb.account.api.dto.ClearingStatementDTO;
import com.ctb.account.api.dto.InternalCheckDTO;
import com.ctb.account.api.dto.TrialBalanceDTO;
import com.ctb.account.config.BankProperties;
import com.ctb.account.service.LedgerService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 银行侧日终对账：内部核对 + 生成跨行清算对账单。
 * 查询都放在同一个只读事务中，读取同一个快照，避免核对过程中有新交易导致误报。
 */
@Service
public class BankReconService {

    private final ReconMapper mapper;
    private final LedgerService ledgerService;
    private final BankProperties bankProperties;
    private final int stalePendingMinutes;

    public BankReconService(ReconMapper mapper, LedgerService ledgerService, BankProperties bankProperties,
                            @Value("${ctb.recon.stale-pending-minutes:10}") int stalePendingMinutes) {
        this.mapper = mapper;
        this.ledgerService = ledgerService;
        this.bankProperties = bankProperties;
        this.stalePendingMinutes = stalePendingMinutes;
    }

    @Transactional(readOnly = true)
    public InternalCheckDTO internalCheck() {
        TrialBalanceDTO tb = ledgerService.trialBalance();

        List<String> txnJournal = new ArrayList<>();
        mapper.postedTxnsWithBadJournal().forEach(r -> txnJournal.add(String.format(
                "流水 %s 金额 %s：分录 %d 条，借 %s / 贷 %s", r.txnNo(), plain(r.amount()), r.entryCount(),
                plain(r.debit()), plain(r.credit()))));
        mapper.unpostedTxnsWithJournal().forEach(no -> txnJournal.add("流水 " + no + " 未入账却有分录"));
        mapper.orphanJournalEntries().forEach(no -> txnJournal.add("分录 " + no + " 找不到对应流水"));

        List<String> balance = mapper.balanceMismatches().stream()
                .map(r -> String.format("账户 %s 余额 %s，流水轧差 %s", r.accountNo(), plain(r.actual()), plain(r.expected())))
                .toList();
        List<String> frozen = mapper.frozenMismatches().stream()
                .map(r -> String.format("账户 %s 冻结 %s，待入账转出合计 %s", r.accountNo(), plain(r.actual()), plain(r.expected())))
                .toList();
        List<String> stale = mapper.stalePending(stalePendingMinutes).stream()
                .map(r -> String.format("流水 %s（业务单号 %s）自 %s 起处于 PENDING", r.txnNo(), r.bizNo(), r.createdAt()))
                .toList();

        boolean passed = tb.balanced() && tb.depositReconciled() && txnJournal.isEmpty()
                && balance.isEmpty() && frozen.isEmpty() && stale.isEmpty();
        return new InternalCheckDTO(bankProperties.code().getCode(), passed, tb.balanced(), tb.depositReconciled(),
                txnJournal, balance, frozen, stale);
    }

    @Transactional(readOnly = true)
    public ClearingStatementDTO clearingStatement(LocalDate date) {
        List<ClearingDetailDTO> details = mapper.clearingDetails(date);
        BigDecimal out = sum(details, "D");
        BigDecimal in = sum(details, "C");
        BigDecimal glNet = mapper.clearingGlNet(date);
        // 转出贷记 3001、转入借记 3001，所以科目净额（贷 - 借）应等于 转出 - 转入
        boolean consistent = glNet.compareTo(out.subtract(in)) == 0;
        return new ClearingStatementDTO(bankProperties.code().getCode(), date, details, out, in, glNet, consistent);
    }

    private static BigDecimal sum(List<ClearingDetailDTO> details, String direction) {
        return details.stream().filter(d -> direction.equals(d.direction()))
                .map(ClearingDetailDTO::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
