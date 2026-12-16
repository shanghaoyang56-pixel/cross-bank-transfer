package com.ctb.account.controller;

import com.ctb.account.api.AccountApi;
import com.ctb.account.api.dto.AccountDTO;
import com.ctb.account.api.dto.AccountTxnDTO;
import com.ctb.account.api.dto.AmountRequest;
import com.ctb.account.api.dto.BankInfoDTO;
import com.ctb.account.api.dto.ClearingStatementDTO;
import com.ctb.account.api.dto.InternalCheckDTO;
import com.ctb.account.api.dto.OpenAccountRequest;
import com.ctb.account.api.dto.TccTransferRequest;
import com.ctb.account.api.dto.TransferLegDTO;
import com.ctb.account.api.dto.TrialBalanceDTO;
import com.ctb.account.config.BankProperties;
import com.ctb.account.recon.BankReconService;
import com.ctb.account.service.AccountService;
import com.ctb.account.service.LedgerService;
import com.ctb.account.tcc.TransferInTccAction;
import com.ctb.account.tcc.TransferOutTccAction;
import com.ctb.common.api.Result;
import jakarta.validation.Valid;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

@RestController
public class AccountController implements AccountApi {

    private final AccountService accountService;
    private final LedgerService ledgerService;
    private final BankProperties bankProperties;
    private final JdbcTemplate jdbcTemplate;
    private final TransferOutTccAction transferOutTccAction;
    private final TransferInTccAction transferInTccAction;
    private final BankReconService bankReconService;

    public AccountController(AccountService accountService, LedgerService ledgerService,
                             BankProperties bankProperties, JdbcTemplate jdbcTemplate,
                             TransferOutTccAction transferOutTccAction, TransferInTccAction transferInTccAction,
                             BankReconService bankReconService) {
        this.accountService = accountService;
        this.ledgerService = ledgerService;
        this.bankProperties = bankProperties;
        this.jdbcTemplate = jdbcTemplate;
        this.transferOutTccAction = transferOutTccAction;
        this.transferInTccAction = transferInTccAction;
        this.bankReconService = bankReconService;
    }

    // ----------------------------------------------------------- 服务间接口（AccountApi）

    @Override
    public Result<BankInfoDTO> info() {
        String database = jdbcTemplate.queryForObject("SELECT DATABASE()", String.class);
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM account", Long.class);
        return Result.ok(new BankInfoDTO(bankProperties.code().getCode(), bankProperties.code().getBankName(),
                database, count == null ? 0 : count));
    }

    @Override
    public Result<AccountDTO> getAccount(String accountNo) {
        return Result.ok(accountService.getAccount(accountNo));
    }

    /**
     * TCC Try（付款行）。第一个参数传 null：由 Seata 代理注入 BusinessActionContext（含 XID、分支 ID）。
     * XID 由 Spring Cloud Alibaba 的拦截器从请求头中取出并绑定到当前线程。
     */
    @Override
    public Result<Void> tryTransferOut(@Valid TccTransferRequest r) {
        transferOutTccAction.prepare(null, bankProperties.code().getCode(), r.transferNo(), r.accountNo(),
                r.amount().toPlainString(),
                "转账至 " + r.counterpartyBank() + " 行 " + r.counterpartyAccountNo());
        return Result.ok();
    }

    /** TCC Try（收款行） */
    @Override
    public Result<Void> tryTransferIn(@Valid TccTransferRequest r) {
        transferInTccAction.prepare(null, bankProperties.code().getCode(), r.transferNo(), r.accountNo(),
                r.amount().toPlainString(), r.accountName(),
                "来自 " + r.counterpartyBank() + " 行 " + r.counterpartyAccountNo());
        return Result.ok();
    }

    @Override
    public Result<TransferLegDTO> queryTransferLeg(String transferNo, String direction) {
        return Result.ok(accountService.queryTransferLeg(transferNo, direction));
    }

    @Override
    public Result<InternalCheckDTO> internalCheck() {
        return Result.ok(bankReconService.internalCheck());
    }

    @Override
    public Result<ClearingStatementDTO> clearingStatement(LocalDate date) {
        return Result.ok(bankReconService.clearingStatement(date));
    }

    // ----------------------------------------------------------- 银行内部接口

    @PostMapping("/api/accounts")
    public Result<AccountDTO> open(@Valid @RequestBody OpenAccountRequest request) {
        return Result.ok(accountService.open(request));
    }

    @PostMapping("/api/accounts/{accountNo}/deposit")
    public Result<AccountTxnDTO> deposit(@PathVariable String accountNo, @Valid @RequestBody AmountRequest request) {
        return Result.ok(accountService.deposit(accountNo, request));
    }

    @PostMapping("/api/accounts/{accountNo}/withdraw")
    public Result<AccountTxnDTO> withdraw(@PathVariable String accountNo, @Valid @RequestBody AmountRequest request) {
        return Result.ok(accountService.withdraw(accountNo, request));
    }

    @GetMapping("/api/accounts/{accountNo}/transactions")
    public Result<List<AccountTxnDTO>> transactions(@PathVariable String accountNo,
                                                    @RequestParam(defaultValue = "20") int limit) {
        return Result.ok(accountService.listTransactions(accountNo, limit));
    }

    /** 试算平衡与总分核对 */
    @GetMapping("/api/ledger/trial-balance")
    public Result<TrialBalanceDTO> trialBalance() {
        return Result.ok(ledgerService.trialBalance());
    }
}
