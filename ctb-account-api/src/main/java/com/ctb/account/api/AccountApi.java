package com.ctb.account.api;

import com.ctb.account.api.dto.AccountDTO;
import com.ctb.account.api.dto.BankInfoDTO;
import com.ctb.common.api.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * 账户服务对外（服务间）契约。
 * <p>
 * 账户服务的 Controller 实现该接口；转账服务为每家银行声明一个继承该接口的 FeignClient。
 * 这样接口路径、参数只定义一次，两边不会不一致。
 * <p>
 * 只放其他服务需要调用的接口。开户、存取款等银行内部操作不在这里。
 * Step 3 会在这里加入 TCC 的 Try/Confirm/Cancel 接口。
 */
public interface AccountApi {

    @GetMapping("/api/bank/info")
    Result<BankInfoDTO> info();

    /** 查询账户。转账前用于校验收款账户是否存在、户名是否一致。 */
    @GetMapping("/api/accounts/{accountNo}")
    Result<AccountDTO> getAccount(@PathVariable("accountNo") String accountNo);
}
