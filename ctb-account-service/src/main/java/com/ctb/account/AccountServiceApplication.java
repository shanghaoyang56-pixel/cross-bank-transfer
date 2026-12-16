package com.ctb.account;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 银行账户服务。
 * <p>
 * 同一份代码通过 profile 部署为两家银行：
 * <pre>
 *   --spring.profiles.active=bank-a  -> 端口 8081，数据库 bank_a
 *   --spring.profiles.active=bank-b  -> 端口 8082，数据库 bank_b
 * </pre>
 * 这模拟了真实场景：两家银行各自运行独立的核心系统和数据库，彼此不能直接访问对方数据库，
 * 所以跨行转账必须通过分布式事务来保证一致性。
 */
@SpringBootApplication(scanBasePackages = {"com.ctb.account", "com.ctb.common"})
@ConfigurationPropertiesScan
@EnableScheduling
public class AccountServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AccountServiceApplication.class, args);
    }
}
