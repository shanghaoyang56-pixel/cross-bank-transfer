package com.ctb.account.api.dto;

/**
 * 银行实例信息，用于确认服务注册、路由与数据库连接是否正常。
 *
 * @param bankCode     银行代码
 * @param bankName     银行名称
 * @param database     当前实例连接的数据库名
 * @param accountCount 当前账户数
 */
public record BankInfoDTO(String bankCode, String bankName, String database, long accountCount) {
}
