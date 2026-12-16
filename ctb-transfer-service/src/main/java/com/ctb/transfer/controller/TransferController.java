package com.ctb.transfer.controller;

import com.ctb.common.api.ErrorCode;
import com.ctb.common.api.Result;
import com.ctb.common.exception.BizException;
import com.ctb.transfer.config.TransferProperties;
import com.ctb.transfer.dto.TransferDTO;
import com.ctb.transfer.dto.TransferRequest;
import com.ctb.transfer.service.FaultType;
import com.ctb.transfer.service.TransferReconciler;
import com.ctb.transfer.service.TransferService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TransferController {

    static final String FAULT_HEADER = "X-Fault-Injection";

    private final TransferService transferService;
    private final TransferReconciler reconciler;
    private final TransferProperties properties;

    public TransferController(TransferService transferService, TransferReconciler reconciler,
                              TransferProperties properties) {
        this.transferService = transferService;
        this.reconciler = reconciler;
        this.properties = properties;
    }

    /**
     * 发起跨行转账。业务结果看返回的 status：SUCCESS / FAILED / PROCESSING（结果待核实）。
     * 演示故障：启动时加 --ctb.transfer.fault-injection-enabled=true，
     * 请求头 X-Fault-Injection 取值见 {@link FaultType}。
     */
    @PostMapping("/api/transfers")
    public Result<TransferDTO> transfer(@Valid @RequestBody TransferRequest request,
                                        @RequestHeader(value = FAULT_HEADER, required = false) String fault) {
        FaultType faultType = FaultType.NONE;
        if (fault != null) {
            if (!properties.faultInjectionEnabled()) {
                throw new BizException(ErrorCode.BAD_REQUEST, "故障注入未开启");
            }
            try {
                faultType = FaultType.valueOf(fault);
            } catch (IllegalArgumentException e) {
                throw new BizException(ErrorCode.BAD_REQUEST, "不支持的故障类型 " + fault);
            }
        }
        return Result.ok(transferService.transfer(request, faultType));
    }

    /** 手动核实一笔处理中的转账单（与定时任务规则相同，停留时间不足时不处理） */
    @PostMapping("/api/transfers/{transferNo}/reconcile")
    public Result<TransferReconciler.Outcome> reconcile(@PathVariable String transferNo) {
        return Result.ok(reconciler.reconcile(transferNo));
    }

    @GetMapping("/api/transfers/{transferNo}")
    public Result<TransferDTO> get(@PathVariable String transferNo) {
        return Result.ok(transferService.get(transferNo));
    }
}
