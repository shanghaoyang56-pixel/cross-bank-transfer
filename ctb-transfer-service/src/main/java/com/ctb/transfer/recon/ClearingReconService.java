package com.ctb.transfer.recon;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ctb.account.api.BankCode;
import com.ctb.account.api.dto.ClearingDetailDTO;
import com.ctb.account.api.dto.ClearingStatementDTO;
import com.ctb.account.api.dto.InternalCheckDTO;
import com.ctb.account.api.dto.TransferLegDTO;
import com.ctb.common.exception.BizException;
import com.ctb.common.api.ErrorCode;
import com.ctb.transfer.client.BankClientRouter;
import com.ctb.transfer.domain.TransferOrder;
import com.ctb.transfer.domain.TransferStatus;
import com.ctb.transfer.mapper.TransferOrderMapper;
import com.ctb.transfer.service.TransferReconciler;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.ctb.transfer.client.RemoteResults.unwrap;

/**
 * 日终清算对账：以平台转账单为一方，两家银行的清算明细为另一方，逐笔勾对。
 *
 * <pre>
 * 1. 银行内部检查：试算平衡、总分核对、流水与分录、余额与流水、冻结与待入账（由银行自己执行，平台汇总结果）
 * 2. 银行科目核对：3001 清算资金往来当日净额 = 清算明细轧差（转出 - 转入）
 * 3. 逐笔勾对：平台当日成功的每笔转账，付款行必须有一笔金额相同的转出，收款行必须有一笔金额相同的转入
 *    反向：银行当日入账的每笔跨行转账，平台必须有对应的成功转账单
 * 4. 轧差：A→B 合计、B→A 合计、A 行应付 B 行净额（真实清算中按净额划拨，而不是逐笔划拨）
 * </pre>
 *
 * 日期口径：平台按转账单完成时间（finished_at），银行按入账时间（posted_at），都取数据库时间。
 * 二者可能落在不同日期（如 23:59:59 完成、银行次日 00:00:00 入账），这类记为“跨日”提示项而不是差错。
 */
@Service
public class ClearingReconService {

    private static final Logger log = LoggerFactory.getLogger(ClearingReconService.class);

    private final TransferOrderMapper orderMapper;
    private final ReconBatchMapper batchMapper;
    private final ReconDiscrepancyMapper discrepancyMapper;
    private final BankClientRouter router;
    private final TransferReconciler reconciler;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    public ClearingReconService(TransferOrderMapper orderMapper, ReconBatchMapper batchMapper,
                                ReconDiscrepancyMapper discrepancyMapper, BankClientRouter router,
                                TransferReconciler reconciler, TransactionTemplate tx, ObjectMapper json) {
        this.orderMapper = orderMapper;
        this.batchMapper = batchMapper;
        this.discrepancyMapper = discrepancyMapper;
        this.router = router;
        this.reconciler = reconciler;
        this.tx = tx;
        this.json = json;
    }

    /** 数据库当前日期。日期口径统一用数据库时间，避免应用服务器与数据库时区不同 */
    public LocalDate dbToday() {
        return orderMapper.dbToday();
    }

    /**
     * 执行某日的清算对账，生成一个新批次。可以重复执行（例如处理完差错后重新对账），查询时取最新批次。
     * 调用银行失败时直接抛出异常、不生成批次，由调用方稍后重试：对账结果不完整比没有结果更危险。
     */
    public ReconReportDTO reconcile(LocalDate date) {
        Map<String, InternalCheckDTO> checks = new LinkedHashMap<>();
        Map<LegKey, ClearingDetailDTO> bankLegs = new LinkedHashMap<>();
        List<ReconDiscrepancy> found = new ArrayList<>();

        // 1、2：银行内部检查与科目核对
        for (BankCode bank : BankCode.values()) {
            InternalCheckDTO check = unwrap(router.route(bank).internalCheck());
            checks.put(bank.getCode(), check);
            if (!check.passed()) {
                found.add(discrepancy(null, bank.getCode(), DiscrepancyType.BANK_INTERNAL_CHECK_FAILED,
                        "银行内部检查未通过：" + summarize(check)));
            }
            ClearingStatementDTO stmt = unwrap(router.route(bank).clearingStatement(date));
            if (!stmt.glConsistent()) {
                found.add(discrepancy(null, bank.getCode(), DiscrepancyType.BANK_GL_INCONSISTENT,
                        "3001 科目净额 " + plain(stmt.clearingGlNet()) + " ≠ 明细轧差 "
                                + plain(stmt.totalOut().subtract(stmt.totalIn()))));
            }
            for (ClearingDetailDTO d : stmt.details()) {
                bankLegs.put(new LegKey(bank.getCode(), d.transferNo(), d.direction()), d);
            }
        }

        // 先推进“处理中”的转账单：银行已入账而平台结果未知（如提交响应丢失），交给核实任务按两边流水推进。
        // 必须在加载平台成功转账单之前做，否则当场推进成功的转账单不会计入本批的笔数和轧差。
        Map<String, TransferReconciler.Outcome> outcomes = new LinkedHashMap<>();
        for (String transferNo : bankLegs.keySet().stream().map(LegKey::transferNo).distinct().toList()) {
            TransferOrder order = orderMapper.selectOne(new LambdaQueryWrapper<TransferOrder>()
                    .eq(TransferOrder::getTransferNo, transferNo));
            if (order != null && (order.getStatus() == TransferStatus.INIT || order.getStatus() == TransferStatus.PROCESSING)) {
                TransferReconciler.Outcome outcome = reconciler.reconcile(transferNo);
                outcomes.put(transferNo, outcome);
                if (outcome.decision() == TransferReconciler.Decision.SUCCESS) {
                    ReconDiscrepancy d = discrepancy(transferNo, null, DiscrepancyType.POSTED_BUT_ORDER_NOT_SUCCESS,
                            "银行已入账，平台转账单为 " + order.getStatus() + "；核实两家银行流水后已推进为 SUCCESS");
                    d.setStatus(ReconDiscrepancy.AUTO_RESOLVED);
                    d.setResolutionNote("对账时自动核实处理");
                    found.add(d);
                }
            }
        }

        // 3：平台 → 银行
        List<TransferOrder> orders = orderMapper.selectList(new LambdaQueryWrapper<TransferOrder>()
                .eq(TransferOrder::getStatus, TransferStatus.SUCCESS)
                .ge(TransferOrder::getFinishedAt, date.atStartOfDay())
                .lt(TransferOrder::getFinishedAt, date.plusDays(1).atStartOfDay())
                .orderByAsc(TransferOrder::getId));
        BigDecimal aToB = BigDecimal.ZERO;
        BigDecimal bToA = BigDecimal.ZERO;
        for (TransferOrder o : orders) {
            if (BankCode.BANK_A.getCode().equals(o.getPayerBank())) {
                aToB = aToB.add(o.getAmount());
            } else {
                bToA = bToA.add(o.getAmount());
            }
            matchLeg(o, o.getPayerBank(), "D", bankLegs, found);
            matchLeg(o, o.getPayeeBank(), "C", bankLegs, found);
        }

        // 3：银行 → 平台（勾对后剩下的银行记录）
        Map<String, List<LegKey>> unmatched = new LinkedHashMap<>();
        for (LegKey k : bankLegs.keySet()) {
            unmatched.computeIfAbsent(k.transferNo(), x -> new ArrayList<>()).add(k);
        }
        unmatched.forEach((transferNo, legs) -> found.add(explainUnmatched(transferNo, legs, outcomes.get(transferNo))));

        BigDecimal a = aToB;
        BigDecimal b = bToA;
        BigDecimal net = a.subtract(b);
        String detail = toJson(checks);
        int orderCount = orders.size();
        Long batchId = tx.execute(s -> saveBatch(date, orderCount, a.add(b), a, b, net, detail, found));
        ReconReportDTO report = report(batchMapper.selectById(batchId));
        log.info("clearing recon {} finished: status={} orders={} net={} errors={}",
                date, report.status(), orderCount, plain(net), report.errorCount());
        return report;
    }

    /** 最新批次 */
    public ReconReportDTO latest(LocalDate date) {
        ReconBatch batch = batchMapper.selectOne(new LambdaQueryWrapper<ReconBatch>()
                .eq(ReconBatch::getBizDate, date).orderByDesc(ReconBatch::getId).last("LIMIT 1"));
        if (batch == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "no recon batch for " + date);
        }
        return report(batch);
    }

    /** 人工处理差错：记录处理说明，并重新计算批次状态 */
    @Transactional
    public ReconReportDTO resolve(long discrepancyId, String note) {
        ReconDiscrepancy d = discrepancyMapper.selectById(discrepancyId);
        if (d == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "discrepancy " + discrepancyId + " not found");
        }
        int updated = discrepancyMapper.update(null, new LambdaUpdateWrapper<ReconDiscrepancy>()
                .set(ReconDiscrepancy::getStatus, ReconDiscrepancy.RESOLVED)
                .set(ReconDiscrepancy::getResolutionNote, note)
                .eq(ReconDiscrepancy::getId, discrepancyId)
                .eq(ReconDiscrepancy::getStatus, ReconDiscrepancy.OPEN));
        if (updated == 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "discrepancy " + discrepancyId + " is " + d.getStatus());
        }
        refreshBatchStatus(d.getBatchId());
        return report(batchMapper.selectById(d.getBatchId()));
    }

    // ------------------------------------------------------------------ 勾对

    private void matchLeg(TransferOrder o, String bank, String direction,
                          Map<LegKey, ClearingDetailDTO> bankLegs, List<ReconDiscrepancy> found) {
        ClearingDetailDTO leg = bankLegs.remove(new LegKey(bank, o.getTransferNo(), direction));
        boolean payer = "D".equals(direction);
        if (leg != null) {
            if (leg.amount().compareTo(o.getAmount()) != 0) {
                found.add(discrepancy(o.getTransferNo(), bank, DiscrepancyType.AMOUNT_MISMATCH,
                        (payer ? "付款行转出 " : "收款行转入 ") + plain(leg.amount()) + "，平台金额 " + plain(o.getAmount())));
            }
            return;
        }
        // 当日对账单里没有：再查一次单笔状态，区分“跨日入账”和“真的没入账”
        TransferLegDTO state = unwrap(router.route(BankCode.of(bank)).queryTransferLeg(o.getTransferNo(), direction));
        if (TransferLegDTO.POSTED.equals(state.status())) {
            found.add(discrepancy(o.getTransferNo(), bank, DiscrepancyType.CROSS_DAY,
                    (payer ? "付款行" : "收款行") + "已入账，但不在当日对账单中（入账日期与平台完成日期不同）"));
        } else {
            found.add(discrepancy(o.getTransferNo(), bank,
                    payer ? DiscrepancyType.MISSING_AT_PAYER : DiscrepancyType.MISSING_AT_PAYEE,
                    "平台转账成功，" + (payer ? "付款行" : "收款行") + "流水状态为 " + state.status()));
        }
    }

    /** 银行有入账、平台当日没有对应的成功转账单 */
    private ReconDiscrepancy explainUnmatched(String transferNo, List<LegKey> legs, TransferReconciler.Outcome outcome) {
        String bank = legs.size() == 1 ? legs.get(0).bank() : null;
        String where = legs.stream().map(k -> k.bank() + ("D".equals(k.direction()) ? " 转出" : " 转入"))
                .reduce((a, b) -> a + "、" + b).orElse("");
        TransferOrder order = orderMapper.selectOne(new LambdaQueryWrapper<TransferOrder>()
                .eq(TransferOrder::getTransferNo, transferNo));
        if (order == null) {
            return discrepancy(transferNo, bank, DiscrepancyType.POSTED_WITHOUT_ORDER, "银行已入账（" + where + "），平台无此转账单");
        }
        switch (order.getStatus()) {
            case SUCCESS:
                return discrepancy(transferNo, bank, DiscrepancyType.CROSS_DAY,
                        "银行当日已入账（" + where + "），平台在 " + order.getFinishedAt().toLocalDate() + " 完成");
            case INIT:
            case PROCESSING:
                // 前面已交给核实任务，但还推进不了（停留时间不足、二阶段未完成、两边不一致或银行暂时不可用）
                return discrepancy(transferNo, bank, DiscrepancyType.POSTED_BUT_ORDER_NOT_SUCCESS,
                        "银行已入账（" + where + "），平台转账单为 " + order.getStatus() + "；核实结果 "
                                + (outcome == null ? "N/A" : outcome.decision()));
            default:
                return discrepancy(transferNo, bank, DiscrepancyType.POSTED_BUT_ORDER_NOT_SUCCESS,
                        "银行已入账（" + where + "），平台转账单为 " + order.getStatus() + "，需人工核查");
        }
    }

    // ------------------------------------------------------------------ 持久化

    private Long saveBatch(LocalDate date, int orderCount, BigDecimal orderAmount, BigDecimal aToB, BigDecimal bToA,
                           BigDecimal net, String detail, List<ReconDiscrepancy> found) {
        ReconBatch batch = new ReconBatch();
        batch.setBizDate(date);
        batch.setOrderCount(orderCount);
        batch.setOrderAmount(orderAmount);
        batch.setaToBAmount(aToB);
        batch.setbToAAmount(bToA);
        batch.setNetAmount(net);
        batch.setDetail(detail);
        int errors = (int) found.stream().filter(ClearingReconService::isOpenError).count();
        batch.setErrorCount(errors);
        batch.setStatus(errors == 0 ? "BALANCED" : "UNBALANCED");
        batchMapper.insert(batch);
        for (ReconDiscrepancy d : found) {
            d.setBatchId(batch.getId());
            d.setBizDate(date);
            discrepancyMapper.insert(d);
        }
        return batch.getId();
    }

    private void refreshBatchStatus(Long batchId) {
        long errors = discrepancyMapper.selectList(new LambdaQueryWrapper<ReconDiscrepancy>()
                .eq(ReconDiscrepancy::getBatchId, batchId)).stream().filter(ClearingReconService::isOpenError).count();
        batchMapper.update(null, new LambdaUpdateWrapper<ReconBatch>()
                .set(ReconBatch::getErrorCount, (int) errors)
                .set(ReconBatch::getStatus, errors == 0 ? "BALANCED" : "UNBALANCED")
                .eq(ReconBatch::getId, batchId));
    }

    private static boolean isOpenError(ReconDiscrepancy d) {
        return d.getType().isError() && ReconDiscrepancy.OPEN.equals(d.getStatus());
    }

    private static ReconDiscrepancy discrepancy(String transferNo, String bank, DiscrepancyType type, String detail) {
        ReconDiscrepancy d = new ReconDiscrepancy();
        d.setTransferNo(transferNo);
        d.setBankCode(bank);
        d.setType(type);
        d.setSeverity(type.isError() ? "ERROR" : "INFO");
        d.setStatus(type.isError() ? ReconDiscrepancy.OPEN : ReconDiscrepancy.NOTED);
        d.setDetail(detail.length() > 500 ? detail.substring(0, 500) + "…" : detail);
        return d;
    }

    private ReconReportDTO report(ReconBatch b) {
        List<ReconReportDTO.Item> items = discrepancyMapper.selectList(new LambdaQueryWrapper<ReconDiscrepancy>()
                        .eq(ReconDiscrepancy::getBatchId, b.getId()).orderByAsc(ReconDiscrepancy::getId))
                .stream()
                .map(d -> new ReconReportDTO.Item(d.getId(), d.getTransferNo(), d.getBankCode(), d.getType().name(),
                        d.getSeverity(), d.getDetail(), d.getStatus(), d.getResolutionNote()))
                .toList();
        return new ReconReportDTO(b.getId(), b.getBizDate(), b.getStatus(), b.getOrderCount(), b.getOrderAmount(),
                b.getaToBAmount(), b.getbToAAmount(), b.getNetAmount(), b.getErrorCount(), fromJson(b.getDetail()), items);
    }

    private static String summarize(InternalCheckDTO c) {
        List<String> parts = new ArrayList<>();
        if (!c.trialBalanced()) parts.add("试算不平衡");
        if (!c.depositReconciled()) parts.add("总分不符");
        if (!c.txnJournalMismatches().isEmpty()) parts.add("流水与分录不符 " + c.txnJournalMismatches());
        if (!c.accountBalanceMismatches().isEmpty()) parts.add("余额与流水不符 " + c.accountBalanceMismatches());
        if (!c.frozenMismatches().isEmpty()) parts.add("冻结金额不符 " + c.frozenMismatches());
        if (!c.stalePendingTxns().isEmpty()) parts.add("长时间未完成的流水 " + c.stalePendingTxns());
        return String.join("；", parts);
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }

    private String toJson(Map<String, InternalCheckDTO> checks) {
        try {
            return json.writeValueAsString(checks);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, InternalCheckDTO> fromJson(String s) {
        if (s == null) {
            return Map.of();
        }
        try {
            return json.readValue(s, new TypeReference<LinkedHashMap<String, InternalCheckDTO>>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private record LegKey(String bank, String transferNo, String direction) {
    }
}
