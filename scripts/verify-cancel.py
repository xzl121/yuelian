# -*- coding: utf-8 -*-
"""
约练取消 / 再次预约 / 核销验收脚本（阶段 E）

覆盖：
- 取消成功、重复取消 204、取消后名额返还
- 再次预约成功、重放旧取消 409
- 他人不能取消（404，不暴露存在性）
- 本场馆工作人员核销 200、重复核销 204
- 跨场馆工作人员 403、普通学员 403
- 不存在预约 404

用法：D:/python/python.exe scripts/verify-cancel.py [base_url]
脚本开头重置种子，可重复执行。
"""
import glob
import json
import os
import re
import shutil
import subprocess
import sys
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
SEED = ROOT / "app/sql/003-demo-seed.sql"

STUDENT = "13800000003"    # 演示学员 2003
STAFF_1001 = "13800000001" # 瑜伽馆工作人员 2001
STAFF_1002 = "13800000002" # 攀岩馆工作人员 2002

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


def call(method, path, body=None, token=None):
    req = urllib.request.Request(BASE + path, method=method)
    if token:
        req.add_header("authorization", token)
    data = None
    if body is not None:
        req.add_header("Content-Type", "application/json")
        data = json.dumps(body).encode("utf-8")
    try:
        resp = OPENER.open(req, data, timeout=15)
        raw = resp.read().decode("utf-8")
        return resp.status, (json.loads(raw) if raw.strip() else None)
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8")
        try:
            payload = json.loads(raw) if raw.strip() else None
        except ValueError:
            payload = raw
        return e.code, payload


def check(name, condition, detail):
    results.append((name, bool(condition), detail))
    print(("PASS  " if condition else "FAIL  ") + name + "  |  " + str(detail))


def login(phone):
    status, payload = call("POST", "/user/code?phone=" + phone)
    code = (payload or {}).get("data")
    status, payload = call("POST", "/user/login", {"phone": phone, "code": str(code)})
    return (payload or {}).get("data"), (payload or {}).get("data", {}) if isinstance(payload, dict) else None


def occupied_of(session_id):
    out = run_sql("yuelian_dev",
                  "SELECT occupied FROM tb_lesson_session WHERE id = %d;" % session_id)
    return int(out.splitlines()[0])


# ---- 重置 ----
run_sql("yuelian_dev", SEED.read_text(encoding="utf-8"))
run_sql("yuelian_dev",
        "DELETE FROM tb_booking WHERE session_id IN (1, 9) AND user_id <> 2003;")
print("已重置演示数据\nbase = " + BASE)

student_token, _ = login(STUDENT)
staff_1001_token, _ = login(STAFF_1001)
staff_1002_token, _ = login(STAFF_1002)
check("三个身份登录成功", all([student_token, staff_1001_token, staff_1002_token]), "ok")

# ---- 预约场次 1，取得 booking ----
status, payload = call("POST", "/sessions/1/bookings", token=student_token)
booking = (payload or {}).get("data") or {}
bid, ver = booking.get("id"), booking.get("version")
check("学员预约场次 1", status == 201 and bid, "id=%s version=%s" % (bid, ver))
occupied_after_book = occupied_of(1)

# ---- 取消 ----
status, payload = call("POST", "/bookings/%s/cancel" % bid,
                       {"expectedVersion": ver}, token=student_token)
data = (payload or {}).get("data") or {}
check("取消成功 200 且状态 CANCELLED",
      status == 200 and data.get("status") == "CANCELLED" and data.get("version") == ver + 1,
      "HTTP %s, status=%s version=%s" % (status, data.get("status"), data.get("version")))
cancel_ver = data.get("version")
check("取消后名额返还", occupied_of(1) == occupied_after_book - 1,
      "occupied %s -> %s" % (occupied_after_book, occupied_of(1)))

# ---- 重复取消：204，不再次返还 ----
occupied_before_retry = occupied_of(1)
status, payload = call("POST", "/bookings/%s/cancel" % bid,
                       {"expectedVersion": ver}, token=student_token)
check("重复取消返回 204", status == 204, "HTTP %s" % status)
check("重复取消不再次返还名额", occupied_of(1) == occupied_before_retry,
      "occupied=%s" % occupied_of(1))

# ---- 再次预约 ----
status, payload = call("POST", "/bookings/%s/rebook" % bid,
                       {"expectedVersion": cancel_ver}, token=student_token)
data = (payload or {}).get("data") or {}
check("再次预约成功 200 且 CONFIRMED",
      status == 200 and data.get("status") == "CONFIRMED" and data.get("version") == cancel_ver + 1,
      "HTTP %s, status=%s version=%s" % (status, data.get("status"), data.get("version")))
rebook_ver = data.get("version")

# ---- 重放第一次取消（旧 version）→ 409，且不得改变当前预约 ----
status, payload = call("POST", "/bookings/%s/cancel" % bid,
                       {"expectedVersion": ver}, token=student_token)
check("重放旧取消返回 409", status == 409,
      "HTTP %s, %s" % (status, (payload or {}).get("errorMsg")))
out = run_sql("yuelian_dev",
              "SELECT status, version FROM tb_booking WHERE id = %d;" % bid)
check("重放旧取消未改动预约", out == "CONFIRMED\t%d" % rebook_ver, "DB: " + out)

# ---- 他人不能取消我的预约（按不存在处理）----
status, payload = call("POST", "/bookings/%s/cancel" % bid,
                       {"expectedVersion": rebook_ver}, token=staff_1001_token)
check("他人取消我的预约返回 404", status == 404, "HTTP %s" % status)

# ---- 非法 expectedVersion ----
status, payload = call("POST", "/bookings/%s/cancel" % bid,
                       {"expectedVersion": -1}, token=student_token)
check("非法 expectedVersion 返回 400", status == 400, "HTTP %s" % status)

# ---- 核销：场次 9 的预约属于 2003，瑜伽馆 2001 可核销 ----
out = run_sql("yuelian_dev",
              "SELECT id, version FROM tb_booking WHERE session_id = 9 AND user_id = 2003;")
check9_id, check9_ver = out.split("\t")
status, payload = call("POST", "/bookings/%s/check-in" % check9_id,
                       {"expectedVersion": int(check9_ver)}, token=staff_1001_token)
data = (payload or {}).get("data") or {}
check("本场馆工作人员核销成功 200 且 CHECKED_IN",
      status == 200 and data.get("status") == "CHECKED_IN",
      "HTTP %s, status=%s version=%s" % (status, data.get("status"), data.get("version")))
occupied_before_checkin_retry = occupied_of(9)

# ---- 重复核销 204，名额不变 ----
status, payload = call("POST", "/bookings/%s/check-in" % check9_id,
                       {"expectedVersion": int(check9_ver)}, token=staff_1001_token)
check("重复核销返回 204", status == 204, "HTTP %s" % status)
check("核销不改变名额占用", occupied_of(9) == occupied_before_checkin_retry,
      "occupied=%s" % occupied_of(9))

# ---- 跨场馆工作人员核销 → 403 ----
out = run_sql("yuelian_dev",
              "SELECT id, version FROM tb_booking WHERE session_id = 1 AND user_id = 2003;")
other_id, other_ver = out.split("\t")
status, payload = call("POST", "/bookings/%s/check-in" % other_id,
                       {"expectedVersion": int(other_ver)}, token=staff_1002_token)
check("跨场馆工作人员核销返回 403", status == 403,
      "HTTP %s, %s" % (status, (payload or {}).get("errorMsg")))

# ---- 普通学员核销 → 403 ----
status, payload = call("POST", "/bookings/%s/check-in" % other_id,
                       {"expectedVersion": int(other_ver)}, token=student_token)
check("普通学员核销返回 403", status == 403, "HTTP %s" % status)

# ---- 不存在预约 → 404 ----
status, payload = call("POST", "/bookings/999999/cancel",
                       {"expectedVersion": 0}, token=student_token)
check("不存在预约返回 404", status == 404, "HTTP %s" % status)

# ---- 对账 ----
out = run_sql("yuelian_dev",
              "SELECT s.id, s.occupied, "
              "(SELECT COUNT(*) FROM tb_booking b WHERE b.session_id = s.id "
              " AND b.status IN ('CONFIRMED','CHECKED_IN')) "
              "FROM tb_lesson_session s WHERE s.id IN (1,3,4,5,9) ORDER BY s.id;")
mismatch = [l for l in out.splitlines()
            if len(l.split("\t")) == 3 and l.split("\t")[1] != l.split("\t")[2]]
check("occupied 与有效预约数一致", not mismatch, "对账:\n" + out)

failures = [r for r in results if not r[1]]
print("")
print("合计 %d 项，通过 %d 项，失败 %d 项" % (
    len(results), len(results) - len(failures), len(failures)))
sys.exit(0 if not failures else 1)
