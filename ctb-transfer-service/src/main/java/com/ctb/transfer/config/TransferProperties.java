package com.ctb.transfer.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param faultInjectionEnabled 是否允许通过请求头 X-Fault-Injection 注入故障（仅用于本地演示回滚，生产必须关闭）
 */
@ConfigurationProperties(prefix = "ctb.transfer")
public record TransferProperties(boolean faultInjectionEnabled) {
}
