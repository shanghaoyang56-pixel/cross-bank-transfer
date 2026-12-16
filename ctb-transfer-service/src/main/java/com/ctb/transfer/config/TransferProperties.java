package com.ctb.transfer.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param faultInjectionEnabled 是否允许通过请求头 X-Fault-Injection 注入故障（仅用于本地演示，生产必须关闭）
 * @param reconcile             “处理中”转账单核实任务的配置
 */
@ConfigurationProperties(prefix = "ctb.transfer")
public record TransferProperties(boolean faultInjectionEnabled,
                                 @DefaultValue Reconcile reconcile) {

    /**
     * @param enabled    是否开启定时核实
     * @param minAgeSeconds 转账单在 INIT/PROCESSING 停留超过该时长才核实。
     *                   必须大于全局事务超时时间（30 秒）：超过后 TC 一定已经做出提交或回滚的决定，
     *                   迟到的 Try 也无法再注册分支，此时两家银行都查不到流水才能断定为失败。
     * @param batchSize  每轮最多处理的转账单数
     */
    public record Reconcile(@DefaultValue("true") boolean enabled,
                            @DefaultValue("60") int minAgeSeconds,
                            @DefaultValue("100") int batchSize) {
    }
}
