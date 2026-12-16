package com.ctb.transfer.controller;

import com.ctb.account.api.BankCode;
import com.ctb.account.api.dto.BankInfoDTO;
import com.ctb.common.api.Result;
import com.ctb.transfer.client.BankClientRouter;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;

/**
 * 连通性检查：转账服务 -> Nacos 服务发现 -> 两家银行的账户服务 -> 各自数据库。
 */
@RestController
public class BankController {

    private final BankClientRouter router;

    public BankController(BankClientRouter router) {
        this.router = router;
    }

    @GetMapping("/api/banks")
    public Result<List<BankInfoDTO>> banks() {
        List<BankInfoDTO> infos = Arrays.stream(BankCode.values())
                .map(code -> router.route(code).info().data())
                .toList();
        return Result.ok(infos);
    }
}
