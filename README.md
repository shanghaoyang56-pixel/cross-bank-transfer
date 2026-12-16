# cross-bank-transfer

基于 **Seata TCC** 的跨行转账分布式事务系统。账户、流水、会计分录模型参考 [Apache Fineract](https://github.com/apache/fineract) 核心银行系统设计。

> 个人学习项目。目标：用一个足够小、但符合银行业务规则的系统，把**资金一致性**相关的问题讲清楚，包括分布式事务、幂等、并发扣款、复式记账和对账。

## 架构

```mermaid
flowchart LR
    C[客户端] -->|POST /api/transfers| T[transfer-service<br/>转账编排 / TM]
    T -->|Feign + Nacos| A[bank-a-account-service<br/>A 行账户核心 / RM]
    T -->|Feign + Nacos| B[bank-b-account-service<br/>B 行账户核心 / RM]
    T --- TDB[(ctb_transfer)]
    A --- ADB[(bank_a)]
    B --- BDB[(bank_b)]
    T -.全局事务.-> S[Seata Server / TC]
    A -.分支事务.-> S
    B -.分支事务.-> S
```

- **同一份账户服务代码部署为两家银行**（profile `bank-a` / `bank-b`），各自独立数据库，互相不能直接访问对方的库，因此跨行转账必须依靠分布式事务。
- **transfer-service** 负责转账单、接口幂等和状态机，作为 Seata 全局事务发起方。

## 技术栈

| 类别 | 选型 |
|---|---|
| 基础框架 | Java 17、Spring Boot 3.2、Spring Cloud 2023.0 |
| 微服务 | Spring Cloud Alibaba 2023.0.3（Nacos 服务发现）、OpenFeign |
| 分布式事务 | Apache Seata 2.1（TCC 模式） |
| 持久层 | MySQL 8.0、MyBatis-Plus |

## 模块

```
ctb-common            统一返回体、错误码、全局异常处理
ctb-account-api       账户服务契约（AccountApi 接口 + DTO），Controller 实现它，Feign 继承它
ctb-account-service   银行账户核心服务（A 行 / B 行两个实例）
ctb-transfer-service  转账编排服务
deploy/               docker-compose 与数据库初始化脚本
```

## 数据模型

银行核心库（`bank_a` / `bank_b` 结构相同），对应 Fineract 的表：

| 表 | 说明 | 参考 Fineract |
|---|---|---|
| `account` | 客户账户：账面余额 `balance`、冻结金额 `frozen_amount`、乐观锁 `version` | `m_savings_account` |
| `account_txn` | 交易流水：每次余额变动都有一条；状态 PENDING / POSTED / CANCELLED | `m_savings_account_transaction` |
| `gl_account` | 会计科目：1001 库存现金、2011 吸收存款、3001 清算资金往来 | `acc_gl_account` |
| `journal_entry` | 会计分录：每笔入账一借一贷，借贷必相等 | `acc_gl_journal_entry` |

转账库 `ctb_transfer`：`transfer_order`（转账单，`request_id` 唯一索引用于幂等）。

关键约束：

- 可用余额 = `balance - frozen_amount`；数据库 `CHECK` 约束兜底，禁止负余额和超额冻结。
- `account_txn` 上的 `(biz_no, account_id, direction)` 唯一索引：同一转账单不会在同一账户重复记账。
- 不变量：科目 2011（吸收存款）的贷方余额 = 所有客户账户 `balance` 之和。这是日终对账的依据。

跨行转账的会计分录（规划）：

| | 借 | 贷 |
|---|---|---|
| A 行（付款行） | 2011 吸收存款（付款人） | 3001 清算资金往来 |
| B 行（收款行） | 3001 清算资金往来 | 2011 吸收存款（收款人） |

## 快速开始

依赖：JDK 17+、Maven 3.9+、Docker。

```bash
# 1. 启动 MySQL / Nacos / Seata Server（首次启动会自动建库建表并导入演示数据）
docker compose -f deploy/docker-compose.yml up -d

# 2. 构建
mvn clean package -DskipTests

# 3. 启动三个服务（分别在三个终端）
java -jar ctb-account-service/target/ctb-account-service-0.1.0-SNAPSHOT.jar --spring.profiles.active=bank-a
java -jar ctb-account-service/target/ctb-account-service-0.1.0-SNAPSHOT.jar --spring.profiles.active=bank-b
java -jar ctb-transfer-service/target/ctb-transfer-service-0.1.0-SNAPSHOT.jar

# 4. 连通性检查：转账服务 -> Nacos -> 两家银行 -> 各自数据库
curl http://localhost:8080/api/banks
```

| 服务 | 地址 |
|---|---|
| transfer-service | http://localhost:8080 |
| bank-a-account-service | http://localhost:8081 |
| bank-b-account-service | http://localhost:8082 |
| Nacos 控制台 | http://localhost:8848/nacos |
| Seata 控制台 | http://localhost:7091 |

修改了 `deploy/mysql/init` 下的 SQL 后，需要重建数据卷：`docker compose -f deploy/docker-compose.yml down -v`。

演示账户：

| 银行 | 账号 | 户名 | 余额 |
|---|---|---|---|
| A | 6210000100000001 | 张三 | 10000.00 |
| A | 6210000100000002 | 李四 | 5000.00 |
| A | 6210000100000003 | 王五 | 0.00 |
| B | 6220000200000001 | 赵六 | 20000.00 |
| B | 6220000200000002 | 孙七 | 3000.00 |

## 路线图

- [x] **Step 1** 项目骨架：多模块工程、docker-compose、数据模型与演示数据、服务注册与 Feign 路由
- [ ] **Step 2** 账户领域：开户、查询、存取款；余额变动同时写流水与复式分录（乐观锁并发控制）
- [ ] **Step 3** 跨行转账（Seata TCC）：Try 冻结 / Confirm 扣减入账 / Cancel 解冻；手写事务控制表处理幂等、空回滚、悬挂，再对比 Seata TCC Fence
- [ ] **Step 4** 接口幂等（`request_id` 唯一约束 + Redis）、转账状态机、异常与超时处理
- [ ] **Step 5** 日终对账：流水与分录核对、两行清算往来核对、差错处理
- [ ] **Step 6** 压测与资金守恒验证（JMeter）；RocketMQ 事务消息方案对比
