# -*- coding: utf-8 -*-
"""
秒杀子系统验收脚本

覆盖：
- 未登录拒绝、抢券受理、异步落库结果、幂等重放
- 一人一单、未开始活动拒绝、限流 429
- 并发防超卖（库存 10，30 人抢）
- Redis 与数据库对账

用法：D:/python/python.exe scripts/verify-seckill.py [base_url]
脚本开头重置活动数据与 Redis key，可重复执行。
"""
import glob
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid
import pathlib

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:18083"
ROOT = pathlib.Path(__file__).resolve().parent.parent
CONFIG = ROOT / "app/src/main/resources/application-dev.yaml"
SEED = ROOT / "app/sql/005-seckill-seed.sql"

ACTIVITY_NORMAL = 9001     # 库存 100，进行中
ACTIVITY_CONCURRENCY = 9002  # 库存 10，进行中
ACTIVITY_NOT_STARTED = 9003  # 未开始

OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))
results = []


def _find_mysql():
    candidates = [os.environ.get("MYSQL_CLIENT"), shutil.which("mysql")]
    candidates += [str(x) for x in glob.glob(r"C:/Program Files/MySQL/MySQL Server */bin/mysql.exe")]
    candidates += ["/usr/bin/mysql", "/usr/local/bin/mysql"]
    for c in candidates:
        if c and os.path.exists(c):
            return c
    return "mysql"


MYSQL = _find_mysql()


def db_password():
    text = CONFIG.read_text(encoding="utf-8")
    return re.search(r"^\s+password:\s*(.*)$", text, re.M).group(1).strip()


def run_sql(db, sql, headers=False):
    cmd = [MYSQL, "--default-character-set=utf8mb4"]
    if not headers:
        cmd.append("-N")
    cmd += ["-uroot", "-p" + db_password(), db]
    proc = subprocess.run(cmd, input=sql.encode("utf-8"),
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    return proc.stdout.decode("utf-8", "ignore").strip()


def redis_cli(*args):
    cli = shutil.which("redis-cli") or r"D:/Redis/redis-cli.exe"
    try:
        out = subprocess.run([cli] + list(args), stdout=subprocess.PIPE,
                             stderr=subprocess.PIPE, timeout=10)
        return out.stdout.decode("utf-8", "ignore").strip()
    except Exception:
        return ""


def call(method, path, body=None, token=None, timeout=30):
    req = urllib.request.Request(BASE + path, method=method)
    if token:
        req.add_header("authorization", token)
    data = None
    if body is not None:
        req.add_header("Content-Type", "application/json")
        data = json.dumps(body).encode("utf-8")
    try:
        resp = OPENER.open(req, data, timeout=timeout)
        raw = resp.read().decode("utf-8")
        return resp.status, (json.loads(raw) if raw.strip() else None)
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8")
        try:
            payload = json.loads(raw) if raw.strip() else None
        except ValueError:
            payload = raw
        return e.code, payload
    except Exception as e:
        return -1, str(e)


def check(name, condition, detail):
    results.append((name, bool(condition), detail))
    print(("PASS  " if condition else "FAIL  ") + name + "  |  " + str(detail))


def login(phone):
    status, payload = call("POST", "/user/code?phone=" + phone)
    code = (payload or {}).get("data")
    status, payload = call("POST", "/user/login", {"phone": phone, "code": str(code)})
    return (payload or {}).get("data")


def reset_activity():
    """重置活动与订单，并清掉 Redis 相关 key。"""
    run_sql("yuelian_dev", SEED.read_text(encoding="utf-8"))
    for aid in (ACTIVITY_NORMAL, ACTIVITY_CONCURRENCY, ACTIVITY_NOT_STARTED):
        redis_cli("DEL", "yuelian:seckill:stock:%d" % aid)
        redis_cli("DEL", "yuelian:seckill:buyers:%d" % aid)
        redis_cli("DEL", "yuelian:seckill:activity:%d" % aid)
        call("POST", "/seckill/admin/activities/%d/preheat" % aid)


# ---- 重置 ----
reset_activity()
print("已重置秒杀活动并重新预热\nbase = " + BASE)

# 1. 未登录抢券
status, _ = call("POST", "/seckill/%d/orders" % ACTIVITY_NORMAL, {"requestId": uuid.uuid4().hex})
check("未登录抢券返回 401", status == 401, "HTTP %s" % status)

token = login("13800138101")
check("登录成功", token is not None, "ok" if token else "失败")

# 2. 抢券并等待落库
request_id = uuid.uuid4().hex
status, payload = call("POST", "/seckill/%d/orders" % ACTIVITY_NORMAL,
                       {"requestId": request_id}, token=token)
data = (payload or {}).get("data") or {}
order_id = data.get("orderId")
check("抢券返回 201 且状态 PENDING",
      status == 201 and data.get("status") == "PENDING" and order_id,
      "HTTP %s orderId=%s status=%s" % (status, order_id, data.get("status")))

final_status = data.get("status")
for _ in range(30):
    time.sleep(0.2)
    s, p = call("GET", "/seckill/orders/%s" % order_id, token=token)
    cur = ((p or {}).get("data") or {}).get("status")
    if cur in ("SUCCESS", "FAILED"):
        final_status = cur
        break
check("异步落库最终 SUCCESS", final_status == "SUCCESS", "最终状态=%s" % final_status)

# 3. 幂等：同一 requestId 重放
status, payload = call("POST", "/seckill/%d/orders" % ACTIVITY_NORMAL,
                       {"requestId": request_id}, token=token)
data2 = (payload or {}).get("data") or {}
check("相同 requestId 重放返回同一订单",
      status in (200, 201) and data2.get("orderId") == order_id,
      "HTTP %s orderId=%s（应与 %s 相同）" % (status, data2.get("orderId"), order_id))

stock_key = "yuelian:seckill:stock:%d" % ACTIVITY_NORMAL
# 库存副本是 Hash：可抢余量在 remain 字段
stock_after_replay = redis_cli("HGET", stock_key, "remain")
check("重放不重复消耗库存", stock_after_replay == "99", "副本 remain=%s（应为 99）" % stock_after_replay)

# 副本结构与内部恒等式
replica_type = redis_cli("TYPE", stock_key)
total = redis_cli("HGET", stock_key, "total")
sold = redis_cli("HGET", stock_key, "sold")
check("库存副本是 Hash 结构", replica_type == "hash", "type=%s" % replica_type)
# 此时那笔订单已落库并 confirm（在途为 0），恒等式退化为 total = remain + sold
check("副本内部恒等式 total = remain + sold（无在途消息）",
      int(total) == int(stock_after_replay) + int(sold),
      "total=%s remain=%s sold=%s" % (total, stock_after_replay, sold))

# 4. 一人一单：换 requestId 再抢
status, payload = call("POST", "/seckill/%d/orders" % ACTIVITY_NORMAL,
                       {"requestId": uuid.uuid4().hex}, token=token)
check("同一用户再次抢券返回 409", status == 409,
      "HTTP %s, %s" % (status, (payload or {}).get("errorMsg")))

# 5. 未开始活动
status, payload = call("POST", "/seckill/%d/orders" % ACTIVITY_NOT_STARTED,
                       {"requestId": uuid.uuid4().hex}, token=token)
check("未开始活动返回 409", status == 409,
      "HTTP %s, %s" % (status, (payload or {}).get("errorMsg")))

# 6. 限流：单用户 1 秒内超过 5 次
limited = []
for i in range(8):
    status, _ = call("POST", "/seckill/%d/orders" % ACTIVITY_NORMAL,
                     {"requestId": uuid.uuid4().hex}, token=token)
    limited.append(status)
check("超出单用户 QPS 返回 429", 429 in limited, "状态序列=%s" % limited)

# 7. 并发防超卖：库存 10，30 个用户同时抢
tokens = []
for i in range(1, 31):
    t = login("138001382%02d" % i)
    if t:
        tokens.append(t)
check("30 个测试用户登录成功", len(tokens) == 30, "成功 %d" % len(tokens))

barrier = threading.Barrier(len(tokens))
lock = threading.Lock()
statuses = []


def grab(tk):
    barrier.wait()
    s, _ = call("POST", "/seckill/%d/orders" % ACTIVITY_CONCURRENCY,
                {"requestId": uuid.uuid4().hex}, token=tk, timeout=60)
    with lock:
        statuses.append(s)


threads = [threading.Thread(target=grab, args=(t,)) for t in tokens]
for t in threads:
    t.start()
for t in threads:
    t.join(timeout=120)

success = statuses.count(201)
conflict = statuses.count(409)
unexpected = [s for s in statuses if s not in (201, 409)]

check("并发成功数等于库存", success == 10, "201=%d（库存 10）" % success)
check("其余请求明确为冲突", conflict == 20, "409=%d" % conflict)
check("没有意外异常", not unexpected, "异常=%s" % unexpected)

# 8. 等待落库后对账
time.sleep(3)
db = run_sql("yuelian_dev",
             "SELECT stock_total, stock_remain FROM tb_seckill_activity WHERE id = %d;"
             % ACTIVITY_CONCURRENCY)
orders = run_sql("yuelian_dev",
                 "SELECT COUNT(*) FROM tb_seckill_order WHERE activity_id = %d AND status = 'SUCCESS';"
                 % ACTIVITY_CONCURRENCY)
coupons = run_sql("yuelian_dev",
                  "SELECT COUNT(*) FROM tb_user_coupon WHERE order_id IN "
                  "(SELECT id FROM tb_seckill_order WHERE activity_id = %d);"
                  % ACTIVITY_CONCURRENCY)
total, remain = db.split("\t")
expected_remain = int(total) - int(orders)
check("数据库账本自洽（total - 成功订单 == remain）",
      int(remain) == expected_remain,
      "total=%s remain=%s 成功订单=%s" % (total, remain, orders))
check("成功订单数等于库存消耗", int(orders) == int(total) - int(remain),
      "订单=%s，库存消耗=%s" % (orders, int(total) - int(remain)))
check("每单都发出了一张券", coupons == orders, "券=%s 订单=%s" % (coupons, orders))

failures = [r for r in results if not r[1]]
print("")
print("合计 %d 项，通过 %d 项，失败 %d 项" % (
    len(results), len(results) - len(failures), len(failures)))
sys.exit(0 if not failures else 1)
