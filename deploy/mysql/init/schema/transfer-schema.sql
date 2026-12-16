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
    finished_at       DATETIME(3)    NULL COMMENT '进入终态（SUCCESS / FAILED）的时间，日终对账按此划分日期',
    created_at        DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at        DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_transfer_no (transfer_no),
    UNIQUE KEY uk_request_id (request_id),
    KEY idx_status_created (status, created_at),
    KEY idx_status_finished (status, finished_at),
    CONSTRAINT ck_transfer_amount_positive CHECK (amount > 0)
) ENGINE = InnoDB COMMENT = '转账单';

-- 日终清算对账批次：每次对账（含重跑）一条记录，同一日期以最新一批为准
CREATE TABLE recon_batch (
    id                BIGINT         NOT NULL AUTO_INCREMENT,
    biz_date          DATE           NOT NULL COMMENT '对账日期',
    status            VARCHAR(16)    NOT NULL COMMENT 'BALANCED 平 / UNBALANCED 不平（存在未解决的差错）',
    order_count       INT            NOT NULL COMMENT '平台当日成功转账笔数',
    order_amount      DECIMAL(19, 4) NOT NULL COMMENT '平台当日成功转账金额',
    a_to_b_amount     DECIMAL(19, 4) NOT NULL COMMENT 'A 行付给 B 行的金额',
    b_to_a_amount     DECIMAL(19, 4) NOT NULL COMMENT 'B 行付给 A 行的金额',
    net_amount        DECIMAL(19, 4) NOT NULL COMMENT '轧差：A 行应付 B 行净额（负数表示 B 行应付 A 行）',
    error_count       INT            NOT NULL COMMENT '未解决的差错数（不含跨日等提示项）',
    detail            TEXT           NULL COMMENT '两家银行内部检查结果等补充信息（JSON）',
    created_at        DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_biz_date (biz_date, id)
) ENGINE = InnoDB COMMENT = '日终清算对账批次';

-- 对账差错
CREATE TABLE recon_discrepancy (
    id               BIGINT        NOT NULL AUTO_INCREMENT,
    batch_id         BIGINT        NOT NULL,
    biz_date         DATE          NOT NULL,
    transfer_no      VARCHAR(64)   NULL,
    bank_code        VARCHAR(8)    NULL,
    type             VARCHAR(32)   NOT NULL COMMENT '差错类型，见 DiscrepancyType',
    severity         VARCHAR(8)    NOT NULL COMMENT 'ERROR 需处理 / INFO 仅提示（如跨日）',
    detail           VARCHAR(512)  NOT NULL,
    status           VARCHAR(16)   NOT NULL COMMENT 'OPEN 待处理 / AUTO_RESOLVED 已自动处理 / RESOLVED 已人工处理 / NOTED 提示项',
    resolution_note  VARCHAR(256)  NULL,
    created_at       DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_batch (batch_id),
    KEY idx_status (status, biz_date)
) ENGINE = InnoDB COMMENT = '对账差错';

