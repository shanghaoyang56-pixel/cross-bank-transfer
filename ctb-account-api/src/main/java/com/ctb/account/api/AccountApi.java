package com.ctb.account.api;

import com.ctb.account.api.dto.BankInfoDTO;
import com.ctb.common.api.Result;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * 账户服务对外契约。
 * <p>
 * 账户服务的 Controller 实现该接口；转账服务为每家银行声明一个继承该接口的 FeignClient。
 * 这样接口路径、参数只定义一次，两边不会不一致。
 * <p>
 * 后续步骤会在这里加入：开户/查询、以及 TCC 的 Try/Confirm/Cancel 接口。
 */
public interface AccountApi {

    String BASE_PATH = "/api/bank";

    @GetMapping(BASE_PATH + "/info")
    Result<BankInfoDTO> info();
}
