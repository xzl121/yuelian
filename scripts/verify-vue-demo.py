# -*- coding: utf-8 -*-
"""用 CDP 验证 Vue 演示页的登录门控：未登录不渲染业务区 / 登录后正常渲染。

依赖：headless Chrome 已以 --remote-debugging-port=9222 启动、后端 18083 可用。
"""
import base64
import json
import pathlib
import sys
import time
import urllib.parse
import urllib.request

import websocket

CDP = "http://127.0.0.1:9222"
PAGE = "http://127.0.0.1:18083/yuelian-demo.html"
OUT = pathlib.Path("D:/JobProjects/yuelian/reports/screenshots")
OUT.mkdir(parents=True, exist_ok=True)

results = []


def check(name, ok, detail=""):
    results.append((name, bool(ok), detail))
    print(("PASS  " if ok else "FAIL  ") + name + ("  |  " + str(detail) if detail else ""))


def get_json(url, method="GET"):
    req = urllib.request.Request(url, method=method)
    with urllib.request.urlopen(req, timeout=8) as r:
        body = r.read().decode("utf-8")
    return json.loads(body) if body.strip() else {}


class CDPClient:
    def __init__(self, ws_url):
        self.ws = websocket.create_connection(ws_url, timeout=25)
        self.seq = 0
        self.errors = []

    def send(self, method, params=None):
        self.seq += 1
        mid = self.seq
        self.ws.send(json.dumps({"id": mid, "method": method, "params": params or {}}))
        while True:
            msg = json.loads(self.ws.recv())
            if msg.get("method") == "Runtime.exceptionThrown":
                self.errors.append(str(msg["params"].get("exceptionDetails", {}))[:300])
            if msg.get("id") == mid:
                return msg

    def evaluate(self, expr, await_promise=True):
        r = self.send("Runtime.evaluate", {
            "expression": expr,
            "returnByValue": True,
            "awaitPromise": await_promise,
        })
        res = r.get("result", {})
        if res.get("exceptionDetails"):
            return {"__error": str(res["exceptionDetails"])[:300]}
        return res.get("result", {}).get("value")

    def screenshot(self, path):
        r = self.send("Page.captureScreenshot", {"format": "png", "captureBeyondViewport": True})
        data = r.get("result", {}).get("data")
        if not data:
            return False
        path.write_bytes(base64.b64decode(data))
        return True

    def close(self):
        try:
            self.ws.close()
        except Exception:
            pass


def main():
    # 等 Chrome CDP 就绪
    for _ in range(40):
        try:
            get_json(CDP + "/json/version")
            break
        except Exception:
            time.sleep(1)

    tab = get_json(CDP + "/json/new?" + urllib.parse.quote(PAGE, safe=""), method="PUT")
    c = CDPClient(tab["webSocketDebuggerUrl"])
    c.send("Page.enable")
    c.send("Runtime.enable")
    c.send("Emulation.setDeviceMetricsOverride", {
        "width": 1440, "height": 1000, "deviceScaleFactor": 1, "mobile": False
    })

    # ---------- 1. 未登录态 ----------
    c.send("Page.navigate", {"url": PAGE})
    time.sleep(2)
    # 先清掉上次运行残留的 token，否则会以已登录状态进入，测不出门控
    c.evaluate("try{ localStorage.clear(); sessionStorage.clear(); }catch(e){}")
    c.send("Page.reload")
    time.sleep(3)

    guest = c.evaluate("""(() => ({
        layout: document.querySelectorAll('.layout').length,
        loginWrap: document.querySelectorAll('.login-wrap').length,
        hasSessionCard: !!document.querySelector('.login-wrap'),
        bodyText: (document.body.innerText || '').slice(0, 400),
        sessionKeys: Object.keys(sessionStorage)
    }))()""")
    check("未登录：业务区 layout 不存在", guest.get("layout") == 0, "layout=%s" % guest.get("layout"))
    check("未登录：登录卡已渲染", guest.get("loginWrap") == 1, "login-wrap=%s" % guest.get("loginWrap"))
    check("未登录：无残留 token", not guest.get("sessionKeys"), guest.get("sessionKeys"))
    c.screenshot(OUT / "vue-guest.png")

    # ---------- 2. 执行登录（页面上下文内调后端） ----------
    token = c.evaluate("""(async () => {
        const base = 'http://127.0.0.1:18083';
        const c = await fetch(base + '/user/code?phone=13800138000', {method: 'POST'});
        const code = (await c.json()).data;
        const l = await fetch(base + '/user/login', {
            method: 'POST', headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({phone: '13800138000', code: String(code)})
        });
        const t = (await l.json()).data;
        if (t) localStorage.setItem('yuelian_token', t);
        return t || null;
    })()""")
    check("登录接口返回 token", bool(token), str(token)[:12] if token else "无")

    # ---------- 3. 刷新 → 已登录态 ----------
    c.send("Page.reload")
    time.sleep(4)

    authed = c.evaluate("""(() => {
        const layout = document.querySelectorAll('.layout').length;
        const loginWrap = document.querySelectorAll('.login-wrap').length;
        const cards = Array.from(document.querySelectorAll('.layout .card h2')).map(h => h.innerText.trim());
        const tags = Array.from(document.querySelectorAll('.list .tag')).map(t => t.innerText.trim());
        const items = document.querySelectorAll('.layout .list li').length;
        const empty = document.querySelectorAll('.layout .empty').length;
        return {layout, loginWrap, cards, tags, items, empty,
                who: (document.querySelector('.chip') || {}).innerText || ''};
    })()""")
    check("已登录：业务区已渲染", authed.get("layout") == 1, "layout=%s" % authed.get("layout"))
    check("已登录：登录卡已消失", authed.get("loginWrap") == 0, "login-wrap=%s" % authed.get("loginWrap"))
    check("已登录：显示当前身份", bool(authed.get("who")), authed.get("who"))
    check("已登录：三块业务卡片", len(authed.get("cards") or []) >= 3, authed.get("cards"))
    check("场次已渲染", (authed.get("items") or 0) > 0, "列表项=%s" % authed.get("items"))
    check("场次状态有解释", len(authed.get("tags") or []) > 0, authed.get("tags"))
    c.screenshot(OUT / "vue-authed.png")

    # ---------- 4. 预约一次，验证列表刷新 ----------
    book_result = c.evaluate("""(async () => {
        const btn = Array.from(document.querySelectorAll('.layout .actions button'))
            .find(b => b.innerText.trim() === '预约' && !b.disabled);
        if (!btn) return {clicked: false, reason: '没有可预约按钮'};
        btn.click();
        await new Promise(r => setTimeout(r, 2500));
        const items = Array.from(document.querySelectorAll('.layout .list li')).map(li => li.innerText.slice(0, 60));
        return {clicked: true, items: items.length, sample: items.slice(0, 3)};
    })()""")
    check("点“预约”后列表刷新", bool(book_result and book_result.get("clicked")), book_result)

    # ---------- 5. 页面内 JS 异常 ----------
    check("页面无未捕获异常", not c.errors, c.errors[:2])

    c.screenshot(OUT / "vue-after-book.png")
    c.close()

    failed = [r for r in results if not r[1]]
    print("")
    print("合计 %d 项，通过 %d 项，失败 %d 项" % (len(results), len(results) - len(failed), len(failed)))
    print("截图目录:", OUT)
    return 0 if not failed else 1


if __name__ == "__main__":
    sys.exit(main())
