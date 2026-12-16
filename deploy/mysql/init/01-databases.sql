-- 显式指定连接字符集，否则 mysql 客户端默认 latin1 会把中文二次编码成乱码
SET NAMES utf8mb4;

-- 三个库模拟三个独立系统：A 银行核心、B 银行核心、转账平台。
-- 生产中它们部署在不同机器上、彼此不能跨库访问，这里为了本地演示放在同一个 MySQL 实例。
CREATE DATABASE IF NOT EXISTS bank_a       DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS bank_b       DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS ctb_transfer DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

-- 用户 ctb 由 docker-compose 的 MYSQL_USER 创建，这里授权三个库
GRANT ALL PRIVILEGES ON bank_a.*       TO 'ctb'@'%';
GRANT ALL PRIVILEGES ON bank_b.*       TO 'ctb'@'%';
GRANT ALL PRIVILEGES ON ctb_transfer.* TO 'ctb'@'%';
FLUSH PRIVILEGES;
