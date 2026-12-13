# -*- coding: utf-8 -*-
"""
约练预约验收脚本（阶段 C）

覆盖：未登录拒绝、首次预约、重复预约、满员、窗口外、不存在场次、
本人分页、非法分页参数、occupied 与有效预约数对账。

用法：
    D:/python/python.exe scripts/verify-booking.py [base_url]

脚本开头会重新导入 003-demo-seed.sql 重置演示数据，因此可重复执行。
退出码 0 表示全部通过。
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
PHONE = "13800138003"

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

OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))
results = []


def db_password():
    """从本地配置读取口令，不在输出中打印。"""
    text = CONFIG.read_text(encoding="utf-8")
    return re.search(r"^\s+password:\s*(.*)$", text, re.M).group(1).strip()


def run_sql(db, sql, headers=True):
    cmd = [MYSQL, "--default-character-set=utf8mb4"]
    if not headers:
        # -N：不输出列名，便于逐行解析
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


# ---- 重置演示数据，保证可重复 ----
run_sql("yuelian_dev", SEED.read_text(encoding="utf-8"))
run_sql("yuelian_dev", "DELETE FROM tb_booking WHERE user_id IN "
                       "(SELECT id FROM tb_user WHERE phone = '%s');" % PHONE)
print("已重置演示数据\nbase = " + BASE)

# 1. 未登录预约必须 401
status, payload = call("POST", "/sessions/1/bookings")
check("未登录预约返回 401", status == 401, "HTTP %s" % status)

# 2. 登录
status, payload = call("POST", "/user/code?phone=" + PHONE)
code = (payload or {}).get("data")
status, payload = call("POST", "/user/login", {"phone": PHONE, "code": str(code)})
token = (payload or {}).get("data")
check("登录成功", status == 200 and token, "HTTP %s" % status)

# 3. 首次预约可报名场次（id=1，容量 5）
status, payload = call("POST", "/sessions/1/bookings", token=token)
booking = (payload or {}).get("data") or {}
check("首次预约返回 201", status == 201 and booking.get("status") == "CONFIRMED",
      "HTTP %s, id=%s, status=%s, version=%s" % (
          status, booking.get("id"), booking.get("status"), booking.get("version")))

# 4. 同一用户重复预约同一场次：409
status, payload = call("POST", "/sessions/1/bookings", token=token)
check("重复预约返回 409", status == 409, "HTTP %s, %s" % (status, (payload or {}).get("errorMsg")))

# 5. 满员场次（id=4，容量 2 已占 2）
status, payload = call("POST", "/sessions/4/bookings", token=token)
check("满员场次返回 409", status == 409, "HTTP %s, %s" % (status, (payload or {}).get("errorMsg")))

# 6. 报名已截止（id=3）
status, payload = call("POST", "/sessions/3/bookings", token=token)
check("报名已截止返回 409", status == 409, "HTTP %s, %s" % (status, (payload or {}).get("errorMsg")))

# 7. 报名尚未开始（id=2）
status, payload = call("POST", "/sessions/2/bookings", token=token)
check("报名未开始返回 409", status == 409, "HTTP %s, %s" % (status, (payload or {}).get("errorMsg")))

# 8. 暂停发布（id=8）
status, payload = call("POST", "/sessions/8/bookings", token=token)
check("暂停发布场次返回 409", status == 409, "HTTP %s, %s" % (status, (payload or {}).get("errorMsg")))

# 9. 不存在场次：404
status, payload = call("POST", "/sessions/999999/bookings", token=token)
check("不存在场次返回 404", status == 404, "HTTP %s" % status)

# 10. 我的预约分页
status, payload = call("GET", "/bookings/me?page=1&size=10", token=token)
page_data = (payload or {}).get("data") or {}
check("我的预约分页结构正确",
      status == 200 and page_data.get("total") == 1
      and page_data.get("page") == 1 and page_data.get("size") == 10
      and len(page_data.get("items") or []) == 1,
      "total=%s page=%s size=%s items=%s" % (
          page_data.get("total"), page_data.get("page"), page_data.get("size"),
          len(page_data.get("items") or [])))

# 11. 非法分页参数：400
bad = []
for query in ["page=0", "size=0", "size=51", "page=-1"]:
    status, _ = call("GET", "/bookings/me?" + query, token=token)
    bad.append((query, status))
check("非法分页参数返回 400", all(s == 400 for _, s in bad), bad)

# 12. 越界页码：保留 total，items 为空
status, payload = call("GET", "/bookings/me?page=99&size=10", token=token)
page_data = (payload or {}).get("data") or {}
check("越界页码 total 不变且 items 为空",
      status == 200 and page_data.get("total") == 1 and page_data.get("items") == [],
      "total=%s items=%s" % (page_data.get("total"), page_data.get("items")))

# 13. 对账：occupied 必须等于 CONFIRMED + CHECKED_IN 数量
out = run_sql("yuelian_dev",
              "SELECT s.id, s.occupied, "
              "(SELECT COUNT(*) FROM tb_booking b WHERE b.session_id = s.id "
              " AND b.status IN ('CONFIRMED','CHECKED_IN')) "
              "FROM tb_lesson_session s WHERE s.id IN (1,3,4,5) ORDER BY s.id;",
              headers=False)
mismatch = []
for line in out.splitlines():
    parts = line.strip().split("\t")
    if len(parts) == 3 and parts[1] != parts[2]:
        mismatch.append(line)
check("occupied 与有效预约数一致", not mismatch, "对账结果:\n" + out)

failures = [r for r in results if not r[1]]
print("")
print("合计 %d 项，通过 %d 项，失败 %d 项" % (
    len(results), len(results) - len(failures), len(failures)))
sys.exit(0 if not failures else 1)
