-- 显式指定连接字符集，否则 mysql 客户端默认 latin1 会把中文二次编码成乱码
SET NAMES utf8mb4;

-- =====================================================================
-- 银行核心账户库（bank_a / bank_b 共用）
-- 设计参考 Apache Fineract：
--   m_savings_account              -> account
--   m_savings_account_transaction  -> account_txn
--   acc_gl_account                 -> gl_account
--   acc_gl_journal_entry           -> journal_entry
-- 金额统一 DECIMAL(19,4)，禁止使用 float/double。
-- =====================================================================

-- 会计科目
CREATE TABLE gl_account (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    gl_code     VARCHAR(16)  NOT NULL COMMENT '科目代码',
    gl_name     VARCHAR(64)  NOT NULL COMMENT '科目名称',
    gl_type     VARCHAR(16)  NOT NULL COMMENT 'ASSET 资产 / LIABILITY 负债 / EQUITY 权益 / INCOME 收入 / EXPENSE 支出 / COMMON 共同类',
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_gl_code (gl_code)
) ENGINE = InnoDB COMMENT = '会计科目';

-- 客户账户
CREATE TABLE account (
    id             BIGINT         NOT NULL AUTO_INCREMENT,
    account_no     VARCHAR(32)    NOT NULL COMMENT '账号',
    customer_name  VARCHAR(64)    NOT NULL COMMENT '户名',
    currency       CHAR(3)        NOT NULL DEFAULT 'CNY',
    balance        DECIMAL(19, 4) NOT NULL DEFAULT 0 COMMENT '账面余额',
    frozen_amount  DECIMAL(19, 4) NOT NULL DEFAULT 0 COMMENT '冻结金额；可用余额 = balance - frozen_amount',
    status         VARCHAR(16)    NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE 正常 / FROZEN 冻结(止付) / CLOSED 销户',
    version        INT            NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    created_at     DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at     DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_account_no (account_no),
    -- 数据库层兜底：即使应用层有 bug，也不允许出现负余额或超额冻结（MySQL 8.0.16+ 生效）
    CONSTRAINT ck_balance_non_negative CHECK (balance >= 0),
    CONSTRAINT ck_frozen_non_negative  CHECK (frozen_amount >= 0),
    CONSTRAINT ck_frozen_le_balance    CHECK (frozen_amount <= balance)
) ENGINE = InnoDB COMMENT = '客户账户';

-- 账户交易流水：每一次余额变动（或冻结）都必须有一条流水
CREATE TABLE account_txn (
    id             BIGINT         NOT NULL AUTO_INCREMENT,
    txn_no         VARCHAR(64)    NOT NULL COMMENT '流水号',
    account_id     BIGINT         NOT NULL,
    account_no     VARCHAR(32)    NOT NULL,
    biz_no         VARCHAR(64)    NOT NULL COMMENT '业务单号，如转账单号 transfer_no',
    txn_type       VARCHAR(16)    NOT NULL COMMENT 'DEPOSIT 存入 / WITHDRAW 支取 / TRANSFER_OUT 转出 / TRANSFER_IN 转入',
    direction      CHAR(1)        NOT NULL COMMENT 'D 借(减少客户存款) / C 贷(增加客户存款)',
    amount         DECIMAL(19, 4) NOT NULL,
    balance_after  DECIMAL(19, 4) NULL COMMENT '入账后余额，入账(POSTED)时写入',
    status         VARCHAR(16)    NOT NULL COMMENT 'PENDING 待入账(TCC Try) / POSTED 已入账 / CANCELLED 已撤销',
    posted_at      DATETIME(3)    NULL COMMENT '入账时间，会计日期以此为准（TCC 交易为 Confirm 时间，而非 Try 时间）',
    remark         VARCHAR(128)   NULL,
    created_at     DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at     DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_txn_no (txn_no),
    -- 同一业务单在同一账户同一方向只能有一条流水：从数据库层面防止重复记账
    UNIQUE KEY uk_biz_account_direction (biz_no, account_id, direction),
    KEY idx_account_created (account_id, created_at),
    KEY idx_posted_at (posted_at),
    CONSTRAINT ck_txn_amount_positive CHECK (amount > 0)
) ENGINE = InnoDB COMMENT = '账户交易流水';

-- 会计分录（复式记账）：每笔入账流水生成一借一贷两条分录，借贷必相等
CREATE TABLE journal_entry (
    id          BIGINT         NOT NULL AUTO_INCREMENT,
    entry_no    VARCHAR(64)    NOT NULL COMMENT '分录号，同一笔交易的借、贷两条分录共用',
    txn_id      BIGINT         NOT NULL COMMENT '关联 account_txn.id',
    biz_no      VARCHAR(64)    NOT NULL,
    gl_code     VARCHAR(16)    NOT NULL COMMENT '会计科目',
    account_no  VARCHAR(32)    NULL COMMENT '客户分户账号（客户存款科目才有）',
    direction   CHAR(1)        NOT NULL COMMENT 'D 借 / C 贷',
    amount      DECIMAL(19, 4) NOT NULL,
    created_at  DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_entry_no (entry_no),
    KEY idx_txn (txn_id),
    KEY idx_gl_created (gl_code, created_at),
    CONSTRAINT ck_je_amount_positive CHECK (amount > 0)
) ENGINE = InnoDB COMMENT = '会计分录';

-- TCC 分支事务控制表（手写实现，作用等同于 Seata 的 tcc_fence_log）
-- 每个 TCC 分支（xid + branch_id）一行，与业务数据在同一个本地事务中读写，用来解决：
--   幂等  ：Confirm / Cancel 被 TC 重复调用时，看到终态直接返回成功
--   空回滚：没有执行过 Try（没有记录）就收到 Cancel，插入 CANCELLED 记录后直接返回成功
--   悬挂  ：空回滚之后迟到的 Try 插入记录时撞唯一索引，拒绝执行，避免冻结的资金再也没人释放
CREATE TABLE tcc_branch_log (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    xid          VARCHAR(128) NOT NULL COMMENT 'Seata 全局事务 ID',
    branch_id    BIGINT       NOT NULL COMMENT 'Seata 分支事务 ID',
    action_name  VARCHAR(64)  NOT NULL COMMENT 'TCC 动作：transferOut / transferIn',
    biz_no       VARCHAR(64)  NOT NULL COMMENT '业务单号（转账单号）',
    status       VARCHAR(16)  NOT NULL COMMENT 'TRIED 已预留 / CONFIRMED 已确认 / CANCELLED 已取消',
    created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_xid_branch (xid, branch_id),
    KEY idx_status_created (status, created_at)
) ENGINE = InnoDB COMMENT = 'TCC 分支事务控制表';

-- 科目表（参考国内商业银行会计科目编号，简化版）
INSERT INTO gl_account (gl_code, gl_name, gl_type) VALUES
    ('1001', '库存现金',     'ASSET'),
    ('2011', '吸收存款',     'LIABILITY'),
    ('3001', '清算资金往来', 'COMMON');
