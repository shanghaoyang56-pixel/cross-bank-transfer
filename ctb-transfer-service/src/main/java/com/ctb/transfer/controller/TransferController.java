package com.ctb.transfer.controller;

import com.ctb.common.api.ErrorCode;
import com.ctb.common.api.Result;
import com.ctb.common.exception.BizException;
import com.ctb.transfer.config.TransferProperties;
import com.ctb.transfer.dto.TransferDTO;
import com.ctb.transfer.dto.TransferRequest;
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
    static final String FAULT_AFTER_TRIES = "AFTER_TRIES";

    private final TransferService transferService;
    private final TransferProperties properties;

    public TransferController(TransferService transferService, TransferProperties properties) {
        this.transferService = transferService;
        this.properties = properties;
    }

    /**
     * 发起跨行转账。业务结果看返回的 status：SUCCESS / FAILED / PROCESSING（结果待核实）。
     * 演示回滚：启动时加 --ctb.transfer.fault-injection-enabled=true，请求头带 X-Fault-Injection: AFTER_TRIES。
     */
    @PostMapping("/api/transfers")
    public Result<TransferDTO> transfer(@Valid @RequestBody TransferRequest request,
                                        @RequestHeader(value = FAULT_HEADER, required = false) String fault) {
        boolean injectFault = false;
        if (fault != null) {
            if (!properties.faultInjectionEnabled() || !FAULT_AFTER_TRIES.equals(fault)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "故障注入未开启或类型不支持");
            }
            injectFault = true;
        }
        return Result.ok(transferService.transfer(request, injectFault));
    }

    @GetMapping("/api/transfers/{transferNo}")
    public Result<TransferDTO> get(@PathVariable String transferNo) {
        return Result.ok(transferService.get(transferNo));
    }
}
