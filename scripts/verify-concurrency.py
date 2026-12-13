# -*- coding: utf-8 -*-
"""
约练并发验收脚本（阶段 D）

场景：同一场次容量 10，30 个不同用户通过启动闸门同时预约。
期望：恰好 10 个成功、20 个明确的名额冲突、0 个意外异常；
      对账 occupied=10，CONFIRMED/CHECKED_IN 记录数=10。

并发正确性不是压测：这里只断言结果分布与最终一致性，不产出 QPS。

用法：D:/python/python.exe scripts/verify-concurrency.py [base_url]
"""
import glob
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import urllib.request
import urllib.error
import pathlib

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:18083"

ROOT = pathlib.Path(__file__).resolve().parent.parent
def _find_mysql():
    """优先环境变量 MYSQL_CLIENT，其次 PATH，最后常见安装路径。"""
    candidates = [
        os.environ.get("MYSQL_CLIENT"),
        shutil.which("mysql"),
        *(str(x) for x in glob.glob(r"C:/Program Files/MySQL/MySQL Server */bin/mysql.exe")),
        "/usr/bin/mysql",
        "/usr/local/bin/mysql",
    ]
    for c in candidates:
        if c and os.path.exists(c):
            return c
    return "mysql"


MYSQL = _find_mysql()
CONFIG = ROOT / "app/src/main/resources/application-dev.yaml"

CAPACITY = 10
USERS = 30
PHONE_PREFIX = "13900000"
TEST_SESSION_ID = 900
# 单独给「同一用户并发重复提交」用的场次：
# 必须有富余名额，否则 5 次请求会因满员而全部 409，测不到"重复预约"这条规则
SOLO_SESSION_ID = 901
SOLO_CAPACITY = 5

OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))
results = []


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


def call(method, path, body=None, token=None, timeout=60):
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
        return e.code, None
    except Exception as e:  # 网络层异常单独统计，不能算作业务冲突
        return -1, str(e)


def check(name, condition, detail):
    results.append((name, bool(condition), detail))
    print(("PASS  " if condition else "FAIL  ") + name + "  |  " + str(detail))


# ---------- 准备：清理上次残留 + 建一个容量 10 的测试场次 ----------
run_sql("yuelian_dev",
        "DELETE FROM tb_booking WHERE session_id = %d;" % TEST_SESSION_ID)
run_sql("yuelian_dev",
        "DELETE FROM tb_lesson_session WHERE id = %d;" % TEST_SESSION_ID)
run_sql("yuelian_dev",
        "INSERT INTO tb_lesson_session (id, venue_id, title, capacity, occupied, "
        "signup_start, signup_end, start_at, end_at, status, created_at, updated_at) "
        "VALUES (%d, 1001, '并发验收场次（容量 10）', %d, 0, "
        "NOW() - INTERVAL 1 DAY, NOW() + INTERVAL 1 DAY, "
        "NOW() + INTERVAL 2 DAY, NOW() + INTERVAL 2 DAY + INTERVAL 1 HOUR, "
        "'PUBLISHED', NOW(), NOW());" % (TEST_SESSION_ID, CAPACITY))

# 同一用户并发测试专用场次（容量充足，不会因满员干扰）
run_sql("yuelian_dev",
        "DELETE FROM tb_booking WHERE session_id = %d;" % SOLO_SESSION_ID)
run_sql("yuelian_dev",
        "DELETE FROM tb_lesson_session WHERE id = %d;" % SOLO_SESSION_ID)
run_sql("yuelian_dev",
        "INSERT INTO tb_lesson_session (id, venue_id, title, capacity, occupied, "
        "signup_start, signup_end, start_at, end_at, status, created_at, updated_at) "
        "VALUES (%d, 1001, '同用户并发验收场次（容量 %d）', %d, 0, "
        "NOW() - INTERVAL 1 DAY, NOW() + INTERVAL 1 DAY, "
        "NOW() + INTERVAL 2 DAY, NOW() + INTERVAL 2 DAY + INTERVAL 1 HOUR, "
        "'PUBLISHED', NOW(), NOW());" % (SOLO_SESSION_ID, SOLO_CAPACITY, SOLO_CAPACITY))

# ---------- 30 个用户登录，拿到各自的 token ----------
tokens = []
for i in range(1, USERS + 1):
    phone = PHONE_PREFIX + "%03d" % i
    status, payload = call("POST", "/user/code?phone=" + phone)
    code = (payload or {}).get("data")
    status, payload = call("POST", "/user/login", {"phone": phone, "code": str(code)})
    token = (payload or {}).get("data")
    if token:
        tokens.append(token)

check("30 个用户全部登录成功", len(tokens) == USERS, "成功 %d / %d" % (len(tokens), USERS))

# ---------- 启动闸门：所有线程就位后同时发出请求 ----------
barrier = threading.Barrier(len(tokens))
statuses = []
lock = threading.Lock()


def attempt(token):
    barrier.wait()
    status, _ = call("POST", "/sessions/%d/bookings" % TEST_SESSION_ID, token=token)
    with lock:
        statuses.append(status)


threads = [threading.Thread(target=attempt, args=(t,)) for t in tokens]
for t in threads:
    t.start()
for t in threads:
    t.join(timeout=120)

success = statuses.count(201)
conflict = statuses.count(409)
unexpected = [s for s in statuses if s not in (201, 409)]

check("成功数恰好等于容量", success == CAPACITY, "201=%d（容量 %d）" % (success, CAPACITY))
check("其余请求明确为名额冲突", conflict == USERS - CAPACITY, "409=%d" % conflict)
check("没有意外异常", not unexpected, "异常状态: %s" % unexpected)

# ---------- 对账 ----------
out = run_sql("yuelian_dev",
              "SELECT s.capacity, s.occupied, "
              "(SELECT COUNT(*) FROM tb_booking b WHERE b.session_id = s.id "
              " AND b.status IN ('CONFIRMED','CHECKED_IN')) "
              "FROM tb_lesson_session s WHERE s.id = %d;" % TEST_SESSION_ID)
parts = out.split("\t")
check("occupied 等于成功数且不超过容量",
      len(parts) == 3 and int(parts[1]) == CAPACITY and int(parts[1]) <= int(parts[0]),
      "capacity=%s occupied=%s" % (parts[0], parts[1]) if len(parts) == 3 else out)
check("有效预约记录数与 occupied 一致",
      len(parts) == 3 and parts[2] == parts[1],
      "occupied=%s records=%s" % (parts[1], parts[2]) if len(parts) == 3 else out)

# ---------- 同一用户并发重复提交：只占一个名额 ----------
solo_phone = PHONE_PREFIX + "999"
status, payload = call("POST", "/user/code?phone=" + solo_phone)
code = (payload or {}).get("data")
status, payload = call("POST", "/user/login", {"phone": solo_phone, "code": str(code)})
solo_token = (payload or {}).get("data")

solo_statuses = []
solo_barrier = threading.Barrier(5)


def solo_attempt():
    solo_barrier.wait()
    status, _ = call("POST", "/sessions/%d/bookings" % SOLO_SESSION_ID, token=solo_token)
    with lock:
        solo_statuses.append(status)


solo_threads = [threading.Thread(target=solo_attempt) for _ in range(5)]
for t in solo_threads:
    t.start()
for t in solo_threads:
    t.join(timeout=120)

check("同一用户并发提交只有一次成功",
      solo_statuses.count(201) == 1,
      "状态分布: %s（期望 1 个 201、4 个 409）" % solo_statuses)
check("同一用户其余请求均为冲突",
      solo_statuses.count(409) == 4,
      "409 数量=%d" % solo_statuses.count(409))

solo_rows = run_sql("yuelian_dev",
                    "SELECT COUNT(*) FROM tb_booking WHERE session_id = %d "
                    "AND user_id = (SELECT id FROM tb_user WHERE phone = '%s');"
                    % (SOLO_SESSION_ID, solo_phone))
check("同一用户只留一条逻辑记录", solo_rows.strip() == "1", "记录数=%s" % solo_rows)

solo_occupied = run_sql("yuelian_dev",
                        "SELECT occupied FROM tb_lesson_session WHERE id = %d;"
                        % SOLO_SESSION_ID)
check("同一用户只占一个名额", solo_occupied.strip() == "1", "occupied=%s" % solo_occupied)

# ---------- 清理本次测试自建数据 ----------
run_sql("yuelian_dev",
        "DELETE FROM tb_booking WHERE session_id = %d;" % TEST_SESSION_ID)
run_sql("yuelian_dev",
        "DELETE FROM tb_lesson_session WHERE id = %d;" % TEST_SESSION_ID)
run_sql("yuelian_dev", "DELETE FROM tb_booking WHERE session_id = %d;" % SOLO_SESSION_ID)
run_sql("yuelian_dev", "DELETE FROM tb_lesson_session WHERE id = %d;" % SOLO_SESSION_ID)
print("已清理并发测试自建的场次与预约（用户账号保留供你复跑）")

failures = [r for r in results if not r[1]]
print("")
print("合计 %d 项，通过 %d 项，失败 %d 项" % (
    len(results), len(results) - len(failures), len(failures)))
sys.exit(0 if not failures else 1)
