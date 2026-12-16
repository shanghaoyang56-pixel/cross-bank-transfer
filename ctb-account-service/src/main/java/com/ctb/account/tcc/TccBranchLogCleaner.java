package com.ctb.account.tcc;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定期清理已结束的 TCC 分支记录，防止控制表无限增长（Seata 的 TCC Fence 也有同样的清理任务）。
 * <p>
 * 只删 CONFIRMED / CANCELLED 且超过保留期的记录；TRIED 表示分支仍未结束，永远不删。
 * CANCELLED 记录还承担“防悬挂”的作用，但保留期（默认 7 天）远大于全局事务超时：
 * 全局事务结束后，迟到的 Try 无法再向 TC 注册分支，也就不会执行，所以过期后删除是安全的。
 */
@Component
public class TccBranchLogCleaner {

    private static final Logger log = LoggerFactory.getLogger(TccBranchLogCleaner.class);
    private static final int BATCH = 1000;

    private final TccBranchLogMapper mapper;
    private final boolean enabled;
    private final int retentionDays;

    public TccBranchLogCleaner(TccBranchLogMapper mapper,
                               @Value("${ctb.tcc.log-cleanup.enabled:true}") boolean enabled,
                               @Value("${ctb.tcc.log-cleanup.retention-days:7}") int retentionDays) {
        this.mapper = mapper;
        this.enabled = enabled;
        this.retentionDays = retentionDays;
    }

    @Scheduled(cron = "${ctb.tcc.log-cleanup.cron:0 30 3 * * *}")
    public void scheduledCleanup() {
        if (enabled) {
            cleanup(retentionDays);
        }
    }

    /** 分批删除，避免一次删除大量数据长时间持有锁 */
    public int cleanup(int days) {
        int total = 0;
        int deleted;
        do {
            deleted = mapper.deleteFinishedBefore(days, BATCH);
            total += deleted;
        } while (deleted == BATCH);
        if (total > 0) {
            log.info("[TCC] cleaned {} finished branch logs older than {} days", total, days);
        }
        return total;
    }
}
