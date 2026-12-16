#!/usr/bin/env python3
"""
跨行转账端到端演示（只依赖 Python 3 标准库）。

前置条件：docker-compose 基础设施已启动，且数据库是刚初始化的状态
（docker compose -f deploy/docker-compose.yml down -v && ... up -d）；
三个服务已启动，transfer-service 带参数 --ctb.transfer.fault-injection-enabled=true。

用法：
  python3 scripts/e2e_demo.py              # 场景 1-5，约几秒
  python3 scripts/e2e_demo.py --reconcile  # 追加场景 6-7（结果未知 -> 核实），约 2 分钟
      需要 transfer-service 额外带参数：
      --ctb.transfer.reconcile.min-age-seconds=40 --ctb.transfer.reconcile.interval-ms=5000
  python3 scripts/e2e_demo.py --recon      # 追加场景 8-10（日终清算对账），约 1 分钟
      需要 transfer-service 额外带参数（关闭定时核实，让对账自己去推进“处理中”的转账单）：
      --ctb.transfer.reconcile.enabled=false --ctb.transfer.reconcile.min-age-seconds=40
      场景 9 会用 docker exec 临时篡改 B 行数据库再恢复
"""
import json, subprocess, sys, time, urllib.request
def call(method, url, body=None, headers=None):
    req = urllib.request.Request(url, method=method, data=json.dumps(body).encode() if body else None,
                                 headers={"Content-Type": "application/json", **(headers or {})})
    return json.load(urllib.request.urlopen(req))
def acct(bank, no):
    d = call("GET", f"http://localhost:{8081 if bank=='A' else 8082}/api/accounts/{no}")["data"]
    return f"{d['customerName']} 余额={d['balance']} 冻结={d['frozenAmount']}"
def transfer(rid, payer, payee, name, amt, fault=None, payer_bank="A", payee_bank="B"):
    r = call("POST", "http://localhost:8080/api/transfers",
             {"requestId": rid, "payerBank": payer_bank, "payerAccountNo": payer, "payeeBank": payee_bank,
              "payeeAccountNo": payee, "payeeName": name, "amount": amt},
             {"X-Fault-Injection": fault} if fault else None)
    d = r["data"]
    print(f"  -> {d['status']}  transferNo={d['transferNo']}  xid={d['xid']}  reason={d['failReason']}")
    return d
A1,A2,A3,B1,B2 = "6210000100000001","6210000100000002","6210000100000003","6220000200000001","6220000200000002"
print("场景1 正常转账：张三(A) -> 赵六(B) 100")
transfer("e2e-1", A1, B1, "赵六", 100); print("  ", acct("A",A1), "|", acct("B",B1))
print("场景2 重复提交同一 requestId")
transfer("e2e-1", A1, B1, "赵六", 100); print("  ", acct("A",A1), "|", acct("B",B1))
print("场景3 故障注入：两个 Try 成功后、提交前抛异常：李四(A) -> 孙七(B) 200")
transfer("e2e-3", A2, B2, "孙七", 200, "AFTER_TRIES"); print("  ", acct("A",A2), "|", acct("B",B2))
print("场景4 付款人余额不足：王五(A, 余额0) -> 赵六(B) 50")
transfer("e2e-4", A3, B1, "赵六", 50); print("  ", acct("A",A3))
print("场景5 收款人户名不符")
transfer("e2e-5", A1, B1, "张冠李戴", 10)
for bank, port in (("A",8081),("B",8082)):
    tb = call("GET", f"http://localhost:{port}/api/ledger/trial-balance")["data"]
    lines = ", ".join(f"{l['glCode']} 借{l['debit']} 贷{l['credit']}" for l in tb["lines"])
    print(f"{bank} 行试算：{lines}  借贷平衡={tb['balanced']} 总分核对={tb['depositReconciled']}")

if "--reconcile" in sys.argv:
    def status(no):
        d = call("GET", f"http://localhost:8080/api/transfers/{no}")["data"]
        return f"{d['status']}  reason={d['failReason']}"
    print()
    print("场景6 提交成功但响应丢失：张三(A) -> 赵六(B) 50")
    t6 = transfer("e2e-6", A1, B1, "赵六", 50, "COMMIT_RESPONSE_LOST")
    print("   资金实际已转移：", acct("A",A1), "|", acct("B",B1))
    print("场景7 Try 后卡住超过全局事务超时（约 35 秒）：李四(A) -> 孙七(B) 80")
    t7 = transfer("e2e-7", A2, B2, "孙七", 80, "TIMEOUT_AFTER_TRIES")
    print("   TC 已超时回滚，冻结已释放：", acct("A",A2), "|", acct("B",B2))
    print("等待核实任务（停留超过 40 秒后，每 5 秒扫描一次）...")
    deadline = time.time() + 90
    while time.time() < deadline:
        time.sleep(5)
        s6, s7 = status(t6["transferNo"]), status(t7["transferNo"])
        if not s6.startswith("PROCESSING") and not s7.startswith("PROCESSING"):
            break
    print("  场景6 核实后：", status(t6["transferNo"]))
    print("  场景7 核实后：", status(t7["transferNo"]))
    for bank, port in (("A",8081),("B",8082)):
        tb = call("GET", f"http://localhost:{port}/api/ledger/trial-balance")["data"]
        print(f"{bank} 行：借贷平衡={tb['balanced']} 总分核对={tb['depositReconciled']}")


if "--recon" in sys.argv:
    def recon(method="POST"):
        r = call(method, "http://localhost:8080/api/recon/clearing")["data"]
        print(f"  对账 {r['bizDate']} 批次{r['batchId']}：{r['status']}  成功转账 {r['orderCount']} 笔 {r['orderAmount']}"
              f"  A→B {r['aToBAmount']}  B→A {r['bToAAmount']}  A 行应付 B 行净额 {r['netAmount']}  待处理差错 {r['errorCount']}")
        for bank, c in r["bankChecks"].items():
            print(f"    {bank} 行内部检查：{'通过' if c['passed'] else '未通过'}")
        for d in r["discrepancies"]:
            print(f"    差错#{d['id']} [{d['severity']}/{d['status']}] {d['type']} {d['transferNo'] or ''} {d['bankCode'] or ''}：{d['detail']}")
        return r
    def mysql(sql):
        subprocess.run(["docker", "exec", "ctb-mysql", "mysql", "-uroot", "-proot123456", "--default-character-set=utf8mb4",
                        "bank_b", "-e", sql], check=True, stderr=subprocess.DEVNULL)
    print()
    print("场景8 反方向转账后对账：赵六(B) -> 张三(A) 30")
    transfer("e2e-8", B1, A1, "张三", 30, payer_bank="B", payee_bank="A")
    recon()
    print("场景9 B 行账户余额被改动（模拟数据被篡改/程序 bug），对账发现后恢复再对账")
    mysql(f"UPDATE account SET balance = balance + 1 WHERE account_no = '{B1}'")
    recon()
    mysql(f"UPDATE account SET balance = balance - 1 WHERE account_no = '{B1}'")
    recon()
    print("场景10 提交成功但响应丢失，转账单停在处理中：张三(A) -> 孙七(B) 20")
    t10 = transfer("e2e-10", A1, B2, "孙七", 20, "COMMIT_RESPONSE_LOST")
    print("  立即对账：转账单停留不足 40 秒，核实任务不处理，记为待处理差错")
    recon()
    print("  等待 45 秒后重新对账：核实两家银行流水后推进为成功，差错自动处理")
    time.sleep(45)
    recon()
    print("  转账单：", call("GET", f"http://localhost:8080/api/transfers/{t10['transferNo']}")["data"]["status"])
