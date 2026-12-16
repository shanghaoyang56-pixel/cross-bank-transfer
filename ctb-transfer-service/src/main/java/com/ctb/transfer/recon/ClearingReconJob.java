package com.ctb.transfer.recon;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * 日终对账定时任务：每天凌晨对前一天对账。日期取数据库日期，与 finished_at / posted_at 口径一致。
 * 多实例部署时需要加分布式锁（或交给 XXL-Job 这类调度平台单点触发），否则会生成重复批次；
 * 重复批次不影响结果（查询取最新批次），只是多余。
 */
@Component
public class ClearingReconJob {

    private static final Logger log = LoggerFactory.getLogger(ClearingReconJob.class);

    private final ClearingReconService service;
    private final boolean enabled;

    public ClearingReconJob(ClearingReconService service, @Value("${ctb.recon.enabled:true}") boolean enabled) {
        this.service = service;
        this.enabled = enabled;
    }

    @Scheduled(cron = "${ctb.recon.cron:0 30 0 * * *}", zone = "Asia/Shanghai")
    public void run() {
        if (!enabled) {
            return;
        }
        LocalDate date = service.dbToday().minusDays(1);
        try {
            service.reconcile(date);
        } catch (Exception e) {
            log.error("[ALERT] clearing recon {} failed, retry manually: {}", date, e.toString());
        }
    }
}
