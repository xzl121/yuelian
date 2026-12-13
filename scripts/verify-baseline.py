# -*- coding: utf-8 -*-
"""
约练基线验收脚本（阶段 A）

覆盖：公开场馆读取、未登录拒绝、验证码、登录、身份、退出、旧写入口关闭。

用法：
    D:/python/python.exe scripts/verify-baseline.py [base_url]

退出码 0 表示全部通过，1 表示有失败项。
"""
import json
import sys
import urllib.request
import urllib.error

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:18083"
PHONE = "13800138000"

# 本机环境注入的 HTTP_PROXY 会把 localhost 请求也代理走，必须显式禁用
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))

results = []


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


print("base = " + BASE)

# 1. 公开场馆详情：不需要登录
status, payload = call("GET", "/shop/1001")
check("公开场馆详情 200", status == 200 and payload.get("success") is True,
      "HTTP %s, name=%s" % (status, (payload.get("data") or {}).get("name")))

# 3. 未登录访问 /user/me 必须 401
status, payload = call("GET", "/user/me")
check("未登录 /user/me 返回 401", status == 401, "HTTP %s" % status)

# 4. 匿名写场馆：必须被拒（/shop 本身不在 /shop/** 排除范围内，由登录拦截器兜底返回 401）
status, payload = call("POST", "/shop", {"name": "非法新增", "typeId": 1})
check("匿名新增场馆被拒", status in (401, 403, 404, 405, 400), "HTTP %s" % status)

# 5. 发送验证码（本地演示开关打开时会返回验证码）
status, payload = call("POST", "/user/code?phone=" + PHONE)
code = (payload or {}).get("data") if isinstance(payload, dict) else None
check("发送验证码 200 且返回演示码", status == 200 and code is not None,
      "HTTP %s, code=%s" % (status, code))

# 6. 登录
token = None
if code:
    status, payload = call("POST", "/user/login", {"phone": PHONE, "code": str(code)})
    token = (payload or {}).get("data") if isinstance(payload, dict) else None
    check("登录成功并返回 token", status == 200 and token, "HTTP %s, token=%s..." % (status, (token or "")[:8]))
else:
    check("登录成功并返回 token", False, "上一步未取得验证码")

# 7. 带 token 取身份
if token:
    status, payload = call("GET", "/user/me", token=token)
    uid = (payload.get("data") or {}).get("id") if isinstance(payload, dict) else None
    check("带 token 取身份 200", status == 200 and uid is not None, "HTTP %s, userId=%s" % (status, uid))

# 8. 已登录用户写场馆也必须失败：证明写接口真的被移除，而不是被鉴权挡住
if token:
    status, payload = call("POST", "/shop", {"name": "已登录也不许", "typeId": 1}, token=token)
    check("写场馆接口已移除（404/405）", status in (404, 405), "HTTP %s" % status)

# 9. 退出
if token:
    status, payload = call("POST", "/user/logout", token=token)
    check("退出 200", status == 200, "HTTP %s" % status)

    # 8. 旧 token 必须失效
    status, payload = call("GET", "/user/me", token=token)
    check("退出后旧 token 失效 401", status == 401, "HTTP %s" % status)

failures = [r for r in results if not r[1]]
print("")
print("合计 %d 项，通过 %d 项，失败 %d 项" % (len(results), len(results) - len(failures), len(failures)))
sys.exit(0 if not failures else 1)
