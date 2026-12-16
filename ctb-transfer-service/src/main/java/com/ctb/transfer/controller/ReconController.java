package com.ctb.transfer.controller;

import com.ctb.common.api.Result;
import com.ctb.transfer.recon.ClearingReconService;
import com.ctb.transfer.recon.ReconReportDTO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
public class ReconController {

    private final ClearingReconService service;

    public ReconController(ClearingReconService service) {
        this.service = service;
    }

    /** 执行某日清算对账（不传日期则对数据库当天对账，便于演示） */
    @PostMapping("/api/recon/clearing")
    public Result<ReconReportDTO> run(@RequestParam(value = "date", required = false)
                                      @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return Result.ok(service.reconcile(date != null ? date : service.dbToday()));
    }

    /** 查询某日最新对账结果 */
    @GetMapping("/api/recon/clearing")
    public Result<ReconReportDTO> latest(@RequestParam(value = "date", required = false)
                                         @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return Result.ok(service.latest(date != null ? date : service.dbToday()));
    }

    /** 人工处理差错 */
    @PostMapping("/api/recon/discrepancies/{id}/resolve")
    public Result<ReconReportDTO> resolve(@PathVariable("id") long id, @Valid @RequestBody ResolveRequest request) {
        return Result.ok(service.resolve(id, request.note()));
    }

    public record ResolveRequest(@NotBlank @Size(max = 256) String note) {
    }
}
