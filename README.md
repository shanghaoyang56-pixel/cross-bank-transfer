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

转账库 `ctb_transfer`：`transfer_order`（转账单，`request_id` 唯一索引用于幂等；`finished_at` 为完成时间，日终对账按它划分日期）、`recon_batch`（日终对账批次）、`recon_discrepancy`（对账差错）。

`account_txn.posted_at` 是流水的入账时间（PENDING 流水在 Confirm 时才入账），银行侧清算对账单按它划分日期。

关键约束：

- 可用余额 = `balance - frozen_amount`；数据库 `CHECK` 约束兜底，禁止负余额和超额冻结。
- `account_txn` 上的 `(biz_no, account_id, direction)` 唯一索引：同一转账单不会在同一账户重复记账。
- 不变量：科目 2011（吸收存款）的贷方余额 = 所有客户账户 `balance` 之和。这是日终对账的依据。

跨行转账的会计分录：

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
# 加上该参数才允许通过请求头注入故障，仅用于演示回滚
java -jar ctb-transfer-service/target/ctb-transfer-service-0.1.0-SNAPSHOT.jar --ctb.transfer.fault-injection-enabled=true

# 4. 连通性检查：转账服务 -> Nacos -> 两家银行 -> 各自数据库
curl http://localhost:8080/api/banks
```

发起一笔跨行转账（张三 A 行 → 赵六 B 行）：

```bash
curl -X POST localhost:8080/api/transfers -H 'Content-Type: application/json' -d '{
  "requestId": "demo-001", "amount": 100,
  "payerBank": "A", "payerAccountNo": "6210000100000001",
  "payeeBank": "B", "payeeAccountNo": "6220000200000001", "payeeName": "赵六"}'
```

一键跑完所有演示场景（正常转账、重复提交、故障回滚、余额不足、户名不符，最后打印两行试算平衡）：

```bash
python3 scripts/e2e_demo.py
```

追加演示“结果未知 → 自动核实”（场景 6、7，约 2 分钟）。transfer-service 需要额外带上缩短核实等待时间的参数：

```bash
java -jar ctb-transfer-service/target/ctb-transfer-service-0.1.0-SNAPSHOT.jar --ctb.transfer.fault-injection-enabled=true \
     --ctb.transfer.reconcile.min-age-seconds=40 --ctb.transfer.reconcile.interval-ms=5000
python3 scripts/e2e_demo.py --reconcile
```

追加演示“日终清算对账”（场景 8-10，约 1 分钟；场景 9 会用 `docker exec` 临时改动 B 行数据库再恢复）。这里关闭定时核实，让对账自己去推进“处理中”的转账单：

```bash
java -jar ctb-transfer-service/target/ctb-transfer-service-0.1.0-SNAPSHOT.jar --ctb.transfer.fault-injection-enabled=true \
     --ctb.transfer.reconcile.enabled=false --ctb.transfer.reconcile.min-age-seconds=40
python3 scripts/e2e_demo.py --recon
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

## 跨行转账（Step 3）

### 流程

```mermaid
sequenceDiagram
    participant C as 客户端
    participant T as transfer-service (TM)
    participant TC as Seata TC
    participant A as A 行 (付款)
    participant B as B 行 (收款)
    C->>T: POST /api/transfers (requestId)
    T->>T: 建转账单 INIT（request_id 唯一索引幂等）
    T->>B: 查询收款账户，校验户名
    T->>T: INIT -> PROCESSING
    T->>TC: 开启全局事务，得到 XID
    T->>A: Try：冻结资金（HTTP，请求头带 XID）
    A->>TC: 注册分支 transferOut
    T->>B: Try：登记待入账
    B->>TC: 注册分支 transferIn
    alt 所有 Try 成功
        T->>TC: 全局提交
        TC->>A: Confirm：扣减冻结，借 2011 / 贷 3001
        TC->>B: Confirm：入账，借 3001 / 贷 2011
        T->>T: PROCESSING -> SUCCESS
    else 任一步失败
        T->>TC: 全局回滚
        TC->>A: Cancel：解冻
        TC->>B: Cancel：撤销登记
        T->>T: PROCESSING -> FAILED
    end
```

| 阶段 | 付款行（转出） | 收款行（转入） |
|---|---|---|
| Try | 可用余额充足则冻结（`frozen_amount += amount`），写 PENDING 流水 | 校验账户状态与户名，写 PENDING 流水，**余额不变** |
| Confirm | 余额和冻结金额同时减少，流水 POSTED，借 2011 / 贷 3001 | 余额增加，流水 POSTED，借 3001 / 贷 2011 |
| Cancel | 解冻，流水 CANCELLED | 流水 CANCELLED |

为什么用 TCC 而不是 AT：AT 在一阶段就提交本地事务，全局提交前其他事务可能读到中间状态，而且依赖全局锁；资金场景需要业务层面的“冻结”语义，可用余额要扣除冻结金额，在途资金不能被再次使用。收款行在 Try 阶段不加余额，防止收款人在全局事务回滚之前就把钱花掉。

### 幂等、空回滚、悬挂：手写事务控制表

没有使用 Seata 自带的 `useTCCFence`，而是用 `tcc_branch_log` 表手动实现（`TccBranchGuard`），控制记录与业务操作在同一个本地事务中：

| 阶段 | 控制表中已有记录 | 处理 |
|---|---|---|
| Try | 无 | 插入 TRIED，执行冻结 |
| Try | CANCELLED | **防悬挂**：Cancel 已先执行，拒绝 Try |
| Try | TRIED / CONFIRMED | 重复 Try，忽略 |
| Confirm | TRIED | 执行确认，置 CONFIRMED |
| Confirm | CONFIRMED | **幂等**，直接返回成功 |
| Cancel | 无 | **空回滚**：插入 CANCELLED，直接返回成功（同时挡住迟到的 Try） |
| Cancel | CANCELLED | **幂等**，直接返回成功 |
| Cancel | TRIED | 执行解冻，置 CANCELLED |

`TransferTccIntegrationTest` 用构造的 `BusinessActionContext` 精确控制各阶段的到达顺序，覆盖以上每一行。另有一个并发用例让 30 组 Try 与 Cancel 同时到达，断言无论谁先到，最终都没有残留的冻结资金。

### 结果判定：超时不等于失败

`TransferService` 记录全局事务执行到了哪一步：

- 所有 Try 执行完之前就出现异常：TM 不会发起提交，全局事务必然回滚。即使回滚请求没送到 TC，TC 也会在超时后回滚，所以可以直接判定为 **FAILED**。
- Try 全部完成，异常出现在提交阶段：提交请求可能已被 TC 接收，结果未知，保持 **PROCESSING** 并记录 xid，由核实任务向两家银行查询后推进（见下一节）。
- 一旦全局事务决定提交，转账即为 **SUCCESS**，由 TC 负责重试 Confirm 直到成功。所以 Confirm/Cancel 只能“成功”或“可重试的失败”，不能有业务性失败。

### 结果未知的转账单：核实与推进（Step 4）

`TransferReconciler` 定时扫描在 INIT / PROCESSING 停留超过 `min-age-seconds`（默认 60 秒，必须大于 30 秒的全局事务超时）的转账单，向两家银行查询这笔转账的流水状态（`GET /api/tcc/transfers/{transferNo}?direction=D|C`），按以下规则推进：

| 付款行 / 收款行流水 | 判定 | 理由 |
|---|---|---|
| 一方 POSTED、一方 CANCELLED | 保持 PROCESSING，告警人工处理 | 不应出现，说明资金状态不一致 |
| 任一方 POSTED | SUCCESS | Confirm 只会在全局提交后发生；另一方即使仍是 PENDING，TC 也会继续重试 |
| 任一方 CANCELLED | FAILED | Cancel 只会在全局回滚后发生 |
| 两方都是 NONE | FAILED | 已超过全局事务超时，TC 必然已回滚，迟到的 Try 也无法再注册分支 |
| 有 PENDING，没有二阶段结果 | 暂不处理 | TC 还在推进二阶段 |
| 转账单停在 INIT | FAILED | 还没调用过任何银行就中断了 |

也可以手动触发：`POST /api/transfers/{transferNo}/reconcile`，规则相同，停留时间不足时不处理。状态推进都是条件更新（`WHERE status = 原状态`），多个实例同时核实也不会重复推进。

**为什么不直接问 Seata TC？** TC 只保存进行中的全局事务，事务结束后会话就被删除，再查只能得到 `Finished`。端到端演示里，场景 6（已提交）和场景 7（已回滚）向 TC 查询得到的都是 `Finished`，分不清结果。所以以两家银行的流水为准，TC 状态只写进日志辅助排查。

用于演示的故障注入（`X-Fault-Injection` 请求头，需开启 `ctb.transfer.fault-injection-enabled`）：

| 取值 | 模拟的情况 | 转账单 | 核实后 |
|---|---|---|---|
| `AFTER_TRIES` | 两个 Try 都成功后、提交前抛异常 | FAILED | — |
| `COMMIT_RESPONSE_LOST` | 全局事务已提交，但 TM 没收到结果 | PROCESSING | SUCCESS |
| `TIMEOUT_AFTER_TRIES` | Try 全部完成后卡住 35 秒，超过全局事务超时 | PROCESSING | FAILED |

`TIMEOUT_AFTER_TRIES` 场景里，Seata 的 TM 在提交前发现事务已超时，于是改为回滚（`client detected transaction timeout before commit, so change to rollback`）。这种情况的结果其实是确定的，但代码统一按“提交阶段异常 → 结果未知”交给核实任务处理：宁可多等一轮，也不在没有确认的情况下宣布结果。

### 手写控制表 vs Seata TCC Fence

Seata 自带的 TCC Fence（`useTCCFence = true`，表 `tcc_fence_log`）解决的是同样三个问题。下表对比依据 Seata 2.1.0 的源码（`SpringFenceHandler`、`SpringFenceConfig`）：

| | 本项目 `TccBranchGuard` | Seata TCC Fence |
|---|---|---|
| 控制表 | `tcc_branch_log`（另有 `biz_no` 便于按业务单号排查） | `tcc_fence_log` |
| 状态 | TRIED / CONFIRMED / CANCELLED | 1 TRIED / 2 COMMITTED / 3 ROLLBACKED / 4 SUSPENDED |
| 空回滚 | Cancel **先插入** CANCELLED，插入成功即空回滚 | 先 `SELECT ... FOR UPDATE`，查不到再插入 SUSPENDED |
| 事务隔离级别 | 显式设为 READ COMMITTED（不加间隙锁） | 默认 `TransactionTemplate`，即数据库默认的 REPEATABLE READ |
| 历史记录清理 | `TccBranchLogCleaner`：定期删除超过 7 天、已结束的记录 | 内置清理任务，删除已结束（状态 2/3/4）的记录 |
| 跨行路由保护 | 二阶段校验上下文中的银行代码 | 无（与业务无关） |
| 接入成本 | 需要自己写、自己测 | 加一个注解参数、建一张表、配置数据源 |

Seata Fence 的空回滚处理方式和本项目第一版相同。第一版在 REPEATABLE READ 下的并发测试中出现过间隙锁死锁（见下文“踩过的坑”）。如果改用 Seata Fence，建议用 `concurrentTryAndCancelNeverLeakFrozenFunds` 这类并发用例验证一遍，再决定是否需要调整数据源的隔离级别。

关于 Redis：路线图里原本计划用 Redis 做防重复提交，最后没有做。幂等的依据是数据库唯一索引（`transfer_order.request_id`、`account_txn` 的 `(biz_no, account_id, direction)`），它们已经在并发测试中验证过。Redis 只能挡住一部分重复请求，挡不住的仍然要靠唯一索引，引入它只会多一个需要保持一致的组件。等到请求量大到唯一索引冲突本身成为瓶颈时再考虑。

### 踩过的坑

1. **死锁**：最初 Cancel 用 `SELECT ... FOR UPDATE` 查询一条不存在的控制记录。在 REPEATABLE READ 下这会加间隙锁，而不同分支的 `(xid, branch_id)` 在索引上相邻，多组 Try 与 Cancel 互相等待间隙锁，造成死锁。并发测试复现了这个问题。修复：Cancel 改为“先插入”（插入成功即空回滚，撞唯一索引再加锁读取），并让控制事务使用 READ COMMITTED。
2. **二阶段拿不到 Try 的参数**：`@BusinessActionContextParameter` 最初只标在接口参数上，Seata 代理拦截的是实现类的方法，读不到这些注解，导致 Confirm/Cancel 的上下文为空、一直失败重试。修复：在实现类参数上标注。已经注册到 TC 的分支上下文无法补救，只能人工处理，所以生产环境必须监控 TC 的重试告警。
3. **同名资源的路由**：A、B 两行运行同一份代码，向 TC 注册的资源名相同。原实例连接断开时，TC 可能把二阶段请求转给同名资源的其他应用。`TccBranchGuard` 会校验上下文里的银行代码，不属于本行就返回失败，让 TC 稍后重试，避免在错误的银行里做一次“空回滚”，导致冻结资金永远得不到释放。上面第 2 个坑正是被这道校验拦住的。
4. **`Set.of` 遇到重复元素会抛异常**：核实任务最初用 `Set.of(付款行状态, 收款行状态)` 做判断，两边状态相同（例如都是 NONE）时直接抛 `IllegalArgumentException`，导致这类转账单永远核实不了。单元测试发现了这个问题，已改为 `List.of`。
5. **对账时当场推进成功的转账单没有计入当批**：最初的写法先查出当日成功的转账单，再在勾对剩余银行记录时调用核实任务推进“处理中”的转账单。端到端演示里，一笔提交响应丢失的转账在对账时被推进为成功，批次却显示 2 笔 130 元，实际是 3 笔 150 元，轧差也少了 20。单元测试没覆盖到，因为测试只断言了差错状态。修复：先推进，再加载成功转账单，并在测试里补上笔数和轧差的断言。

## 日终对账（Step 5）

转账成功不等于账一定对：程序 bug、人工改库、二阶段迟迟不完成、提交响应丢失，都可能让平台和银行的记录对不上。日终对账每天凌晨对前一天的数据做一次全面核对，分两层。

### 第一层：银行内部检查（各行自己做）

`GET /api/recon/internal-check`，返回每一项发现的问题：

| 检查项 | 含义 |
|---|---|
| 试算平衡 | 所有科目借方合计 = 贷方合计 |
| 总分核对 | 2011 吸收存款科目余额（总账）= 全部账户余额之和（分户账） |
| 流水与分录 | 每条已入账流水恰好有一借一贷、金额相等的分录；未入账流水没有分录；没有找不到流水的分录 |
| 余额与流水 | 每个账户的余额 = 该账户全部已入账流水的轧差 |
| 冻结与待入账 | 每个账户的冻结金额 = 该账户 PENDING 转出流水之和 |
| 长时间待入账 | PENDING 超过 10 分钟的流水（TCC 二阶段迟迟没完成） |

总分核对只能发现“总数不对”，余额与流水核对能定位到具体账户。演示场景 9 把 B 行一个账户余额改大 1 元，两项同时报警：`总分不符；余额与流水不符 [账户 6220000200000001 余额 20071，流水轧差 20070]`。

`GET /api/recon/clearing-statement?date=` 返回当日的跨行清算对账单：每笔已入账的跨行转账明细、转出合计、转入合计，以及 3001 清算资金往来科目当日的发生净额，并检查科目净额 = 转出 − 转入。

### 第二层：平台清算对账（transfer-service）

`POST /api/recon/clearing?date=` 生成一个对账批次，逐笔勾对“平台当日成功的转账单”和“两家银行当日的清算明细”：

| 差错类型 | 场景 | 级别 / 处理 |
|---|---|---|
| `MISSING_AT_PAYER` / `MISSING_AT_PAYEE` | 平台成功，付款行 / 收款行没有入账 | 错误，人工处理 |
| `AMOUNT_MISMATCH` | 两边都有，金额不同 | 错误，人工处理 |
| `POSTED_WITHOUT_ORDER` | 银行有入账，平台没有这笔转账单 | 错误，人工处理 |
| `POSTED_BUT_ORDER_NOT_SUCCESS` | 银行有入账，平台转账单不是成功 | 处理中的：调用 Step 4 的核实任务推进，成功即**自动处理**；已失败的：错误，人工处理 |
| `CROSS_DAY` | 双方都已入账，但日期不同（如 23:59:59 完成，次日入账） | 提示，不影响对账结果 |
| `BANK_INTERNAL_CHECK_FAILED` | 某行内部检查未通过 | 错误 |
| `BANK_GL_INCONSISTENT` | 某行 3001 科目净额与清算明细轧差不符 | 错误 |

没有待处理的错误时批次为 `BALANCED`，否则为 `UNBALANCED`。差错可以人工处理（`POST /api/recon/discrepancies/{id}/resolve {"note": "..."}`），处理后重新计算批次状态；也可以修复数据后重新对账，查询（`GET /api/recon/clearing?date=`）取最新批次。

批次同时给出轧差结果：A→B 合计、B→A 合计、A 行应付 B 行的净额。真实的跨行清算就是按净额划拨的：演示中 A→B 120、B→A 30，只需要 A 行给 B 行划 90，而不是逐笔划 150。

### 几个设计取舍

- **日期口径统一用数据库时间**。平台按 `finished_at`，银行按 `posted_at`，都由 SQL 的 `NOW(3)` 写入；对账日期也取数据库的 `CURDATE()`。应用服务器和数据库时区不同（本项目里 JVM 是 UTC、MySQL 是 +08:00）时，用 Java 的 `LocalDateTime.now()` 会把同一笔交易分到不同日期。
- **为什么平台成功的转账单在当日对账单里找不到时，还要再单笔查一次**：对账单只包含当日入账的记录，单笔查询能区分“跨日入账”（提示）和“真的没入账”（错误）。
- **先推进“处理中”的转账单，再加载成功转账单**：否则当场推进成功的转账单不计入本批笔数和轧差（见“踩过的坑”第 5 条）。
- **调用银行失败时不生成批次**：只拿到一家银行的数据就出结果，比没有结果更危险。定时任务失败会打 `[ALERT]` 日志，等待人工重跑。
- **定时任务**：`ClearingReconJob` 每天 00:30（北京时间）对前一天对账，`ctb.recon.cron` 可配置。多实例部署需要分布式锁或交给 XXL-Job 一类的调度平台单点触发；重复执行只会多生成一个批次，不影响结果。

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
- [x] **Step 3** 跨行转账（Seata TCC）：Try 冻结 / Confirm 扣减入账 / Cancel 解冻；手写事务控制表处理幂等、空回滚、悬挂；端到端演示与故障注入
- [x] **Step 4** 结果未知的转账单按两行流水核实并推进；提交响应丢失、全局事务超时两种故障演示；TCC 控制表定期清理；与 Seata TCC Fence 对比
- [x] **Step 5** 日终对账：银行内部检查（试算、总分、流水与分录、余额与流水、冻结与待入账）；平台与两行清算明细逐笔勾对、轧差；差错登记、自动处理与人工处理；每日定时任务
- [ ] **Step 6** 压测与资金守恒验证（JMeter）；RocketMQ 事务消息方案对比
