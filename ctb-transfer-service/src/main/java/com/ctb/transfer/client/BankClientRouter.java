package com.ctb.transfer.client;

import com.ctb.account.api.AccountApi;
import com.ctb.account.api.BankCode;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.Map;

/**
 * 根据银行代码选择对应的账户服务客户端。新增银行时只需新增一个 FeignClient 并在此注册。
 */
@Component
public class BankClientRouter {

    private final Map<BankCode, AccountApi> clients = new EnumMap<>(BankCode.class);

    public BankClientRouter(BankAAccountClient bankA, BankBAccountClient bankB) {
        clients.put(BankCode.BANK_A, bankA);
        clients.put(BankCode.BANK_B, bankB);
    }

    public AccountApi route(BankCode bankCode) {
        AccountApi client = clients.get(bankCode);
        if (client == null) {
            throw new IllegalArgumentException("no client for bank " + bankCode);
        }
        return client;
    }
}
