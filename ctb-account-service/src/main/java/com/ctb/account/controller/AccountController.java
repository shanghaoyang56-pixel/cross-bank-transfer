package com.ctb.account.controller;

import com.ctb.account.api.AccountApi;
import com.ctb.account.api.dto.AccountDTO;
import com.ctb.account.api.dto.AccountTxnDTO;
import com.ctb.account.api.dto.AmountRequest;
import com.ctb.account.api.dto.BankInfoDTO;
import com.ctb.account.api.dto.OpenAccountRequest;
import com.ctb.account.api.dto.TrialBalanceDTO;
import com.ctb.account.config.BankProperties;
import com.ctb.account.service.AccountService;
import com.ctb.account.service.LedgerService;
import com.ctb.common.api.Result;
import jakarta.validation.Valid;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class AccountController implements AccountApi {

    private final AccountService accountService;
    private final LedgerService ledgerService;
    private final BankProperties bankProperties;
    private final JdbcTemplate jdbcTemplate;

    public AccountController(AccountService accountService, LedgerService ledgerService,
                             BankProperties bankProperties, JdbcTemplate jdbcTemplate) {
        this.accountService = accountService;
        this.ledgerService = ledgerService;
        this.bankProperties = bankProperties;
        this.jdbcTemplate = jdbcTemplate;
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
