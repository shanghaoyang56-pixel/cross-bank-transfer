package com.ctb.account.api;

import java.util.Arrays;

/**
 * 参与跨行转账的银行。每家银行是一个独立部署的账户服务实例，拥有独立数据库，
 * 在 Nacos 中以 serviceName 注册。
 */
public enum BankCode {

    BANK_A("A", "A 银行", "bank-a-account-service"),
    BANK_B("B", "B 银行", "bank-b-account-service");

    private final String code;
    private final String bankName;
    private final String serviceName;

    BankCode(String code, String bankName, String serviceName) {
        this.code = code;
        this.bankName = bankName;
        this.serviceName = serviceName;
    }

    public static BankCode of(String code) {
        return Arrays.stream(values())
                .filter(b -> b.code.equalsIgnoreCase(code))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown bank code: " + code));
    }

    public String getCode() {
        return code;
    }

    public String getBankName() {
        return bankName;
    }

    public String getServiceName() {
        return serviceName;
    }
}
