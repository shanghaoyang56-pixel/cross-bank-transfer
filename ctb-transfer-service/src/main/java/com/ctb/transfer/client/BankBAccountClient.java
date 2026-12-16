package com.ctb.transfer.client;

import com.ctb.account.api.AccountApi;
import org.springframework.cloud.openfeign.FeignClient;

/** B 银行账户服务客户端，通过 Nacos 服务名路由。 */
@FeignClient(name = "bank-b-account-service", contextId = "bankBAccountClient")
public interface BankBAccountClient extends AccountApi {
}
