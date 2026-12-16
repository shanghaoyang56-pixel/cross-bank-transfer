package com.ctb.account;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.MySQLContainer;

/**
 * 集成测试用的真实 MySQL 8.0（需要本机有 Docker）。
 * 不用 H2：CHECK 约束、行锁行为、唯一索引冲突等正是要验证的东西，必须用真实 MySQL。
 */
@TestConfiguration(proxyBeanMethods = false)
public class MySqlTestContainer {

    @Bean
    @ServiceConnection
    MySQLContainer<?> mysql() {
        return new MySQLContainer<>("mysql:8.0")
                .withInitScript("db/account-schema.sql");
    }
}
