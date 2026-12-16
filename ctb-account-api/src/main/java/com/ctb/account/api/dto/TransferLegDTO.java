package com.ctb.account.api.dto;

import java.math.BigDecimal;

/**
 * 一笔跨行转账在本行的“一条腿”（付款行的转出或收款行的转入）的处理状态。
 *
 * @param direction D 转出（付款行）/ C 转入（收款行）
 * @param status    NONE 本行没有该转账的流水（Try 未执行或执行失败已回滚）/
 *                  PENDING 已预留，等待二阶段 / POSTED 已入账（Confirm）/ CANCELLED 已撤销（Cancel）
 */
public record TransferLegDTO(String transferNo, String direction, String status, String accountNo, BigDecimal amount) {

    public static final String NONE = "NONE";
    public static final String PENDING = "PENDING";
    public static final String POSTED = "POSTED";
    public static final String CANCELLED = "CANCELLED";

    public static TransferLegDTO none(String transferNo, String direction) {
        return new TransferLegDTO(transferNo, direction, NONE, null, null);
    }
}
