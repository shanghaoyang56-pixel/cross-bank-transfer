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

运行测试（需要本机 Docker，集成测试会用 Testcontainers 启动真实的 MySQL 8.0）：

```bash
mvn test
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

## 账户服务接口（Step 2）

以 A 行（8081）为例，B 行端口为 8082：

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/accounts` | 开户 `{"customerName":"周八"}` |
| GET | `/api/accounts/{accountNo}` | 查询账户（余额、冻结金额、可用余额） |
| POST | `/api/accounts/{accountNo}/deposit` | 存款 `{"requestNo":"uuid","amount":100.00}` |
| POST | `/api/accounts/{accountNo}/withdraw` | 取款，参数同上 |
| GET | `/api/accounts/{accountNo}/transactions?limit=20` | 交易流水 |
| GET | `/api/ledger/trial-balance` | 试算平衡与总分核对 |

```bash
curl -X POST localhost:8081/api/accounts/6210000100000001/withdraw \
     -H 'Content-Type: application/json' -d '{"requestNo":"req-001","amount":100}'
curl localhost:8081/api/ledger/trial-balance
```

## 设计要点

### 一次入账 = 余额 + 流水 + 分录，同一个本地事务

`AccountService#post` 在一个事务里完成三件事：原子更新余额、写交易流水（含入账后余额）、写一借一贷两条会计分录。任何一步失败都整体回滚，所以不会出现“余额变了但没有流水”或“有流水但借贷不平”的情况。

### 并发扣款：条件更新，而不是“先查后改”

```sql
UPDATE account SET balance = balance - #{amount}, version = version + 1
 WHERE id = #{id} AND status = 'ACTIVE' AND balance - frozen_amount >= #{amount}
```

“检查余额”和“扣减”在同一条语句里完成，由 InnoDB 行锁保证原子性；影响行数为 0 时再查询具体原因（余额不足或状态异常）。考虑过的几种方案：

| 方案 | 问题 / 取舍 |
|---|---|
| 先 SELECT 判断余额，再 UPDATE | 两个请求同时读到余额充足，都扣成功，造成超扣 |
| 乐观锁（`WHERE version = ?`）+ 重试 | 正确，但热点账户冲突时大量请求重试失败，需要额外的重试策略 |
| `SELECT ... FOR UPDATE` 悲观锁 | 正确，但多一次往返，锁持有时间更长 |
| **条件更新（本项目采用）** | 一条语句完成判断与扣减，冲突时自然排队，无需重试 |

另外，数据库 `CHECK (balance >= 0)` 约束作为最后一道防线。测试 `concurrentWithdrawalsNeverOverdraw` 用 20 个线程同时从余额 1000 的账户各取 100，断言恰好 10 笔成功、最终余额为 0。

### 幂等：请求号 + 唯一索引

- 客户端为每个请求生成唯一的 `requestNo`，写入流水的 `biz_no`。
- 快速路径：入账前先按 `requestNo` 查流水，已存在则直接返回首次结果；如果同一个请求号对应的金额或类型不同，返回 `A0409 重复请求`。
- 兜底：相同请求并发到达、都通过了快速路径时，唯一索引 `(biz_no, account_id, direction)` 让后到的插入失败，它的整个事务（包括已经执行的余额更新）回滚，然后返回先成功那一笔的结果。测试 `concurrentDuplicateRequestsArePostedOnce` 覆盖了这条路径。

### 对账不变量

`GET /api/ledger/trial-balance` 检查两件事：所有科目借方合计等于贷方合计；2011 吸收存款科目余额（总账）等于全部客户账户余额之和（分户账）。集成测试在每个用例结束后都会断言这两点成立。

## 路线图

- [x] **Step 1** 项目骨架：多模块工程、docker-compose、数据模型与演示数据、服务注册与 Feign 路由
- [x] **Step 2** 账户领域：开户、查询、存取款；余额变动同时写流水与复式分录；条件更新防超扣；请求号幂等；试算平衡
- [ ] **Step 3** 跨行转账（Seata TCC）：Try 冻结 / Confirm 扣减入账 / Cancel 解冻；手写事务控制表处理幂等、空回滚、悬挂，再对比 Seata TCC Fence
- [ ] **Step 4** 接口幂等（`request_id` 唯一约束 + Redis）、转账状态机、异常与超时处理
- [ ] **Step 5** 日终对账：流水与分录核对、两行清算往来核对、差错处理
- [ ] **Step 6** 压测与资金守恒验证（JMeter）；RocketMQ 事务消息方案对比
