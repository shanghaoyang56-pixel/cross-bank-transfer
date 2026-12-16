-- 显式指定连接字符集，否则 mysql 客户端默认 latin1 会把中文二次编码成乱码
SET NAMES utf8mb4;

-- A 银行演示数据：开户并以现金存入开户金额。
-- 存入分录：借 1001 库存现金 / 贷 2011 吸收存款。
-- 这样从第一天起就满足：2011 科目贷方余额 = 所有客户账户 balance 之和（后续对账的基础）。

INSERT INTO account (account_no, customer_name, balance) VALUES ('6210000100000001', '张三', 10000.00);
INSERT INTO account_txn (txn_no, account_id, account_no, biz_no, txn_type, direction, amount, balance_after, status, remark)
    SELECT 'TXN-OPEN-6210000100000001', id, account_no, 'OPEN-6210000100000001', 'DEPOSIT', 'C', 10000.00, 10000.00, 'POSTED', '开户存入' FROM account WHERE account_no = '6210000100000001';
INSERT INTO journal_entry (entry_no, txn_id, biz_no, gl_code, account_no, direction, amount)
    SELECT 'JE-OPEN-6210000100000001', id, biz_no, '1001', NULL, 'D', amount FROM account_txn WHERE txn_no = 'TXN-OPEN-6210000100000001'
    UNION ALL
    SELECT 'JE-OPEN-6210000100000001', id, biz_no, '2011', account_no, 'C', amount FROM account_txn WHERE txn_no = 'TXN-OPEN-6210000100000001';

INSERT INTO account (account_no, customer_name, balance) VALUES ('6210000100000002', '李四', 5000.00);
INSERT INTO account_txn (txn_no, account_id, account_no, biz_no, txn_type, direction, amount, balance_after, status, remark)
    SELECT 'TXN-OPEN-6210000100000002', id, account_no, 'OPEN-6210000100000002', 'DEPOSIT', 'C', 5000.00, 5000.00, 'POSTED', '开户存入' FROM account WHERE account_no = '6210000100000002';
INSERT INTO journal_entry (entry_no, txn_id, biz_no, gl_code, account_no, direction, amount)
    SELECT 'JE-OPEN-6210000100000002', id, biz_no, '1001', NULL, 'D', amount FROM account_txn WHERE txn_no = 'TXN-OPEN-6210000100000002'
    UNION ALL
    SELECT 'JE-OPEN-6210000100000002', id, biz_no, '2011', account_no, 'C', amount FROM account_txn WHERE txn_no = 'TXN-OPEN-6210000100000002';

INSERT INTO account (account_no, customer_name, balance) VALUES ('6210000100000003', '王五', 0.00);  -- 零余额开户，无存入流水

-- 开户存入的入账时间即创建时间
UPDATE account_txn SET posted_at = created_at WHERE status = 'POSTED' AND posted_at IS NULL;
