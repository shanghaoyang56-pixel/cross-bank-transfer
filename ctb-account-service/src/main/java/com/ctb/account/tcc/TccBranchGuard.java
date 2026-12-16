package com.ctb.account.tcc;

import com.ctb.account.config.BankProperties;
import com.ctb.common.api.ErrorCode;
import com.ctb.common.exception.BizException;
import org.apache.seata.rm.tcc.api.BusinessActionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * TCC 分支控制：用 {@code tcc_branch_log} 表解决 TCC 的三个经典问题。
 * 控制记录的读写和业务操作在同一个本地事务中，保证“状态”和“资金”一起变化。
 *
 * <pre>
 *  阶段      控制表中已有记录        处理
 *  -------   ---------------------   ------------------------------------------------
 *  Try       无                      插入 TRIED，执行业务预留
 *            CANCELLED               【防悬挂】Cancel 已先执行（空回滚），拒绝 Try
 *            TRIED / CONFIRMED       重复 Try，幂等返回
 *  Confirm   TRIED                   执行确认，置 CONFIRMED
 *            CONFIRMED               【幂等】直接返回成功
 *            无 / CANCELLED          异常，返回 false 让 TC 重试并告警
 *  Cancel    TRIED                   执行取消，置 CANCELLED
 *            CANCELLED               【幂等】直接返回成功
 *            无                      【空回滚】Try 没执行过：插入 CANCELLED 后返回成功
 *            CONFIRMED               异常，返回 false 让 TC 重试并告警
 * </pre>
 *
 * 并发（Try 与 Cancel 同时到达）：
 * <ul>
 *   <li>Cancel 采用“先插入”：直接插入 CANCELLED。插入成功即空回滚；迟到的 Try 插入时撞唯一索引 (xid, branch_id)，被拒绝。</li>
 *   <li>如果 Try 已插入记录但尚未提交，Cancel 的插入会等待 Try 的事务结束，然后撞唯一索引，
 *       再加锁读取到 TRIED，正常执行取消。</li>
 * </ul>
 * 死锁教训：最初的实现是 Cancel 先 {@code SELECT ... FOR UPDATE} 查询一条不存在的记录。在 REPEATABLE READ 下
 * 这会加间隙锁，而不同分支的 (xid, branch_id) 在索引上相邻，多个分支的 Try 插入与 Cancel 互相等待间隙锁，造成死锁
 * （并发测试 concurrentTryAndCancelNeverLeakFrozenFunds 复现过）。因此这里改为“先插入”，
 * 并且控制事务使用 READ COMMITTED：该隔离级别下加锁读不加间隙锁。
 */
@Component
public class TccBranchGuard {

    private static final Logger log = LoggerFactory.getLogger(TccBranchGuard.class);

    /** 动作上下文中的参数名，由 Try 方法上的 {@code @BusinessActionContextParameter} 写入 */
    public static final String CTX_BANK_CODE = "bankCode";
    public static final String CTX_TRANSFER_NO = "transferNo";
    public static final String CTX_ACCOUNT_NO = "accountNo";
    public static final String CTX_AMOUNT = "amount";

    private final TccBranchLogMapper mapper;
    private final TransactionTemplate transactionTemplate;
    private final BankProperties bankProperties;

    public TccBranchGuard(TccBranchLogMapper mapper, PlatformTransactionManager transactionManager,
                          BankProperties bankProperties) {
        this.mapper = mapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.bankProperties = bankProperties;
    }

    public void doTry(BusinessActionContext ctx, String actionName, String bizNo, Runnable business) {
        requireBranch(ctx);
        transactionTemplate.executeWithoutResult(status -> {
            try {
                mapper.insert(newLog(ctx, actionName, bizNo, TccStatus.TRIED));
            } catch (DuplicateKeyException e) {
                TccBranchLog existing = mapper.selectByBranch(ctx.getXid(), ctx.getBranchId());
                if (existing != null && existing.getStatus() == TccStatus.CANCELLED) {
                    log.warn("[TCC] suspend prevented: try after cancel, xid={} branch={} biz={}",
                            ctx.getXid(), ctx.getBranchId(), bizNo);
                    throw new BizException(ErrorCode.TCC_BRANCH_CANCELLED);
                }
                log.info("[TCC] duplicate try ignored, xid={} branch={}", ctx.getXid(), ctx.getBranchId());
                return;
            }
            // 业务失败抛异常时，整个本地事务（包括上面插入的 TRIED 记录）回滚
            business.run();
            log.info("[TCC] {} try ok, xid={} branch={} biz={}", actionName, ctx.getXid(), ctx.getBranchId(), bizNo);
        });
    }

    public boolean doConfirm(BusinessActionContext ctx, String actionName, Runnable business) {
        if (!belongsToThisBank(ctx)) {
            return false;
        }
        Boolean ok = transactionTemplate.execute(status -> {
            TccBranchLog branch = mapper.selectForUpdate(ctx.getXid(), ctx.getBranchId());
            if (branch == null || branch.getStatus() == TccStatus.CANCELLED) {
                log.error("[TCC] {} confirm on illegal state {}, xid={} branch={}", actionName,
                        branch == null ? "NONE" : branch.getStatus(), ctx.getXid(), ctx.getBranchId());
                return false;
            }
            if (branch.getStatus() == TccStatus.CONFIRMED) {
                log.info("[TCC] {} duplicate confirm ignored, xid={} branch={}", actionName, ctx.getXid(), ctx.getBranchId());
                return true;
            }
            business.run();
            mapper.updateStatus(branch.getId(), TccStatus.CONFIRMED);
            log.info("[TCC] {} confirm ok, xid={} branch={}", actionName, ctx.getXid(), ctx.getBranchId());
            return true;
        });
        return Boolean.TRUE.equals(ok);
    }

    public boolean doCancel(BusinessActionContext ctx, String actionName, Runnable business) {
        if (!belongsToThisBank(ctx)) {
            return false;
        }
        Boolean ok = transactionTemplate.execute(status -> {
            String bizNo = ctx.getActionContext(CTX_TRANSFER_NO, String.class);
            try {
                // 空回滚：Try 没有执行（超时未到达，或执行失败已回滚）。
                // 插入 CANCELLED 记录，既表示“已回滚”，也用来挡住之后可能迟到的 Try（防悬挂）。
                mapper.insert(newLog(ctx, actionName, bizNo, TccStatus.CANCELLED));
                log.info("[TCC] {} empty rollback, xid={} branch={}", actionName, ctx.getXid(), ctx.getBranchId());
                return true;
            } catch (DuplicateKeyException e) {
                // 已有记录：Try 执行过，或者是重复的 Cancel，按状态处理
            }
            TccBranchLog branch = mapper.selectForUpdate(ctx.getXid(), ctx.getBranchId());
            if (branch.getStatus() == TccStatus.CANCELLED) {
                log.info("[TCC] {} duplicate cancel ignored, xid={} branch={}", actionName, ctx.getXid(), ctx.getBranchId());
                return true;
            }
            if (branch.getStatus() == TccStatus.CONFIRMED) {
                log.error("[TCC] {} cancel after confirm, xid={} branch={}", actionName, ctx.getXid(), ctx.getBranchId());
                return false;
            }
            business.run();
            mapper.updateStatus(branch.getId(), TccStatus.CANCELLED);
            log.info("[TCC] {} cancel ok, xid={} branch={}", actionName, ctx.getXid(), ctx.getBranchId());
            return true;
        });
        return Boolean.TRUE.equals(ok);
    }

    /**
     * A、B 两行运行同一份代码，向 TC 注册的 TCC 资源名相同。
     * 正常情况下 TC 会把二阶段请求发回注册分支的那个实例；但当原实例连接断开时，
     * TC 可能把请求转给同名资源的其他应用。这里校验分支确实属于本行，否则返回 false 让 TC 稍后重试，
     * 避免在别的银行里做一次“空回滚”，导致本该释放的冻结资金永远不释放。
     */
    private boolean belongsToThisBank(BusinessActionContext ctx) {
        String bank = ctx.getActionContext(CTX_BANK_CODE, String.class);
        if (!bankProperties.code().getCode().equals(bank)) {
            log.warn("[TCC] branch of bank {} routed to bank {}, reject and wait for retry, xid={} branch={}",
                    bank, bankProperties.code().getCode(), ctx.getXid(), ctx.getBranchId());
            return false;
        }
        return true;
    }

    private static void requireBranch(BusinessActionContext ctx) {
        if (ctx == null || ctx.getXid() == null || ctx.getBranchId() <= 0) {
            throw new BizException(ErrorCode.TCC_NOT_IN_GLOBAL_TX);
        }
    }

    private static TccBranchLog newLog(BusinessActionContext ctx, String actionName, String bizNo, TccStatus status) {
        TccBranchLog l = new TccBranchLog();
        l.setXid(ctx.getXid());
        l.setBranchId(ctx.getBranchId());
        l.setActionName(actionName);
        l.setBizNo(bizNo);
        l.setStatus(status);
        return l;
    }
}
