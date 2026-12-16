package com.ctb.transfer;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 转账编排服务：接收转账请求、生成转账单、作为全局事务发起方(TM)协调两家银行完成转账。
 */
@SpringBootApplication(scanBasePackages = {"com.ctb.transfer", "com.ctb.common"})
@EnableFeignClients(basePackages = "com.ctb.transfer.client")
@ConfigurationPropertiesScan
@EnableScheduling
public class TransferServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(TransferServiceApplication.class, args);
    }
}
