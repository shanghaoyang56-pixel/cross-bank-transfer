package com.ctb.transfer.recon;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@TableName("recon_batch")
public class ReconBatch {

    @TableId(type = IdType.AUTO)
    private Long id;
    private LocalDate bizDate;
    private String status;
    private Integer orderCount;
    private BigDecimal orderAmount;
    private BigDecimal aToBAmount;
    private BigDecimal bToAAmount;
    private BigDecimal netAmount;
    private Integer errorCount;
    private String detail;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public LocalDate getBizDate() { return bizDate; }
    public void setBizDate(LocalDate bizDate) { this.bizDate = bizDate; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Integer getOrderCount() { return orderCount; }
    public void setOrderCount(Integer orderCount) { this.orderCount = orderCount; }
    public BigDecimal getOrderAmount() { return orderAmount; }
    public void setOrderAmount(BigDecimal orderAmount) { this.orderAmount = orderAmount; }
    public BigDecimal getaToBAmount() { return aToBAmount; }
    public void setaToBAmount(BigDecimal aToBAmount) { this.aToBAmount = aToBAmount; }
    public BigDecimal getbToAAmount() { return bToAAmount; }
    public void setbToAAmount(BigDecimal bToAAmount) { this.bToAAmount = bToAAmount; }
    public BigDecimal getNetAmount() { return netAmount; }
    public void setNetAmount(BigDecimal netAmount) { this.netAmount = netAmount; }
    public Integer getErrorCount() { return errorCount; }
    public void setErrorCount(Integer errorCount) { this.errorCount = errorCount; }
    public String getDetail() { return detail; }
    public void setDetail(String detail) { this.detail = detail; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
