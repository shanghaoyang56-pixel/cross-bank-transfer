package com.ctb.account.controller;

import com.ctb.account.api.AccountApi;
import com.ctb.account.api.dto.BankInfoDTO;
import com.ctb.account.config.BankProperties;
import com.ctb.common.api.Result;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BankInfoController implements AccountApi {

    private final BankProperties bankProperties;
    private final JdbcTemplate jdbcTemplate;

    public BankInfoController(BankProperties bankProperties, JdbcTemplate jdbcTemplate) {
        this.bankProperties = bankProperties;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Result<BankInfoDTO> info() {
        String database = jdbcTemplate.queryForObject("SELECT DATABASE()", String.class);
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM account", Long.class);
        return Result.ok(new BankInfoDTO(
                bankProperties.code().getCode(),
                bankProperties.code().getBankName(),
                database,
                count == null ? 0 : count));
    }
}
