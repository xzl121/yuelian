# -*- coding: utf-8 -*-
"""
中间件旁路能力验证（阶段 3～5）

检查三个旁路是否真的生效，需要应用以对应开关启动：
  --seckill.rocketmq.enabled=true
  --seckill.kafka.enabled=true
  --seckill.elasticsearch.enabled=true

验证点：
  RocketMQ  抢券成功后事件被消费（Redis 计数 yuelian:seckill:event:count 增长）
  Kafka     抢券行为触发埋点并被消费（yuelian:seckill:metric:total 增长）
  ES        场馆全文搜索返回结果（GET /venues/search）

用法：D:/python/python.exe scripts/verify-middleware.py [base_url]
"""
import glob
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
import pathlib

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:18083"
ROOT = pathlib.Path(__file__).resolve().parent.parent
CONFIG = ROOT / "app/src/main/resources/application-dev.yaml"

OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))
results = []


def _redis_cli():
    candidates = [os.environ.get("REDIS_CLI"), shutil.which("redis-cli")]
    candidates += [r"D:/Redis/redis-cli.exe"]
    for c in candidates:
        if c and os.path.exists(c):
            return c
    return "redis-cli"


REDIS = _redis_cli()


def redis_cli(*args):
    try:
        out = subprocess.run([REDIS] + list(args), stdout=subprocess.PIPE,
                             stderr=subprocess.PIPE, timeout=10)
        return out.stdout.decode("utf-8", "ignore").strip()
    except Exception:
        return ""


def call(method, path, body=None, token=None, timeout=20):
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


print("base = " + BASE)

# ---- Redis 侧两个计数器的基线 ----
event_before = int(redis_cli("GET", "yuelian:seckill:event:count") or 0)
metric_before = int(redis_cli("GET", "yuelian:seckill:metric:total") or 0)
print("基线：RocketMQ 事件=%d  Kafka 埋点=%d" % (event_before, metric_before))

# ---- 制造一次抢券（触发两条旁路）----
token = login("13800138999")
check("登录成功", token is not None, "ok" if token else "失败")

order_id = None
if token:
    status, payload = call("POST", "/seckill/9001/orders",
                           {"requestId": uuid.uuid4().hex}, token=token)
    data = (payload or {}).get("data") or {}
    order_id = data.get("orderId")
    check("抢券被受理", status == 201 and order_id, "HTTP %s orderId=%s" % (status, order_id))

# 等异步链路（落库 → 发事件 → 消费；埋点在投递时即发）
time.sleep(6)

# ---- RocketMQ：事件是否被消费 ----
event_after = int(redis_cli("GET", "yuelian:seckill:event:count") or 0)
check("RocketMQ 事务消息已消费", event_after > event_before,
      "事件计数 %d → %d" % (event_before, event_after))
last_event = redis_cli("GET", "yuelian:seckill:event:last")
if last_event:
    check("事件内容含 orderId", "orderId" in last_event, str(last_event)[:80])

# ---- Kafka：埋点是否被消费 ----
metric_after = int(redis_cli("GET", "yuelian:seckill:metric:total") or 0)
check("Kafka 埋点已消费", metric_after > metric_before,
      "埋点计数 %d → %d" % (metric_before, metric_after))

# ---- ES：场馆搜索 ----
status, payload = call("GET", "/venues/search?keyword=" + urllib.parse.quote("瑜伽") + "&size=10")
data = (payload or {}).get("data") if isinstance(payload, dict) else None
check("ES 搜索返回结果", status == 200 and isinstance(data, list) and len(data) > 0,
      "HTTP %s 命中 %s 条" % (status, len(data) if isinstance(data, list) else "N/A"))

status, payload = call("POST", "/venues/search/reindex")
check("ES 索引重建接口可用", status == 200 and (payload or {}).get("success") is True,
      "HTTP %s, %s" % (status, (payload or {}).get("data")))

failures = [r for r in results if not r[1]]
print("")
print("合计 %d 项，通过 %d 项，失败 %d 项" % (
    len(results), len(results) - len(failures), len(failures)))
sys.exit(0 if not failures else 1)
