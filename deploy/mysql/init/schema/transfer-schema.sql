-- 显式指定连接字符集，否则 mysql 客户端默认 latin1 会把中文二次编码成乱码
SET NAMES utf8mb4;

-- =====================================================================
-- 转账平台库 ctb_transfer
-- =====================================================================
CREATE TABLE transfer_order (
    id                BIGINT         NOT NULL AUTO_INCREMENT,
    transfer_no       VARCHAR(64)    NOT NULL COMMENT '转账单号（平台生成）',
    request_id        VARCHAR(64)    NOT NULL COMMENT '客户端请求号，用于接口幂等',
    payer_bank        VARCHAR(8)     NOT NULL COMMENT '付款行代码',
    payer_account_no  VARCHAR(32)    NOT NULL,
    payee_bank        VARCHAR(8)     NOT NULL COMMENT '收款行代码',
    payee_account_no  VARCHAR(32)    NOT NULL,
    payee_name        VARCHAR(64)    NOT NULL COMMENT '收款人户名（收款行校验户名是否一致）',
    amount            DECIMAL(19, 4) NOT NULL,
    currency          CHAR(3)        NOT NULL DEFAULT 'CNY',
    status            VARCHAR(16)    NOT NULL COMMENT 'INIT 已受理 / PROCESSING 处理中 / SUCCESS 成功 / FAILED 失败',
    xid               VARCHAR(128)   NULL COMMENT 'Seata 全局事务 ID，便于排查',
    fail_reason       VARCHAR(256)   NULL,
    created_at        DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at        DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_transfer_no (transfer_no),
    UNIQUE KEY uk_request_id (request_id),
    KEY idx_status_created (status, created_at),
    CONSTRAINT ck_transfer_amount_positive CHECK (amount > 0)
) ENGINE = InnoDB COMMENT = '转账单';
