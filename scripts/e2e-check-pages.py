# -*- coding: utf-8 -*-
"""
三场景 + 管理后台的浏览器冒烟检查。

为什么要有这个脚本：接口验证过不代表页面没问题 —— 实测过「接口 code 0、
页面显示无权访问」（角色白名单漏配），也见过「页面能打开但控制台一片 403」
（节点统计接口挂错鉴权通道）。这里用真实浏览器逐页打开，同时收集：
  1. 页面文本里的异常词（无权访问 / 加载失败 / 当前场景不支持…）
  2. console error
  3. HTTP >= 400 的响应

用法：pip install playwright && python -m playwright install msedge
     然后 python scripts/e2e-check-pages.py
输出：_pages_report.json（逐页明细）+ 终端 TOTAL / PROBLEM 与问题项。
"""

import json, time, io
from playwright.sync_api import sync_playwright

BASE = "http://localhost"
OUT = r"D:\\zuoye\\xiang_mu\\_pages_report.json"

PLAN = [
    ("20210001", "学生端", [
        ("student/portrait", "我的画像"), ("student/graph", "知识图谱"),
        ("student/recommend", "智能推荐"), ("student/ai", "AI 助手"),
        ("student/errand", "跑腿代办"), ("messages", "站内消息"),
        ("who-can-help", "谁能帮我"), ("screen", "数据大屏"),
    ]),
    ("1001", "企业端", [
        ("enterprise/profile", "我的档案"), ("enterprise/org", "组织架构"),
        ("enterprise/collab", "项目协作网络"), ("student/graph", "知识图谱"),
        ("student/ai", "AI 助手"), ("messages", "站内消息"),
        ("who-can-help", "谁能帮我"),
    ]),
    ("7001", "医院端", [
        ("hospital/shift", "我的排班"), ("hospital/timeline", "诊疗时间线"),
        ("hospital/conflict", "排班冲突检测"), ("student/graph", "知识图谱"),
        ("student/ai", "AI 助手"), ("messages", "站内消息"),
        ("who-can-help", "谁能帮我"),
    ]),
    ("admin", "管理后台", [
        ("admin/scenes", "场景与跨场景"), ("admin/users", "用户与权限"),
        ("admin/tenants", "租户守卫"), ("admin/students", "学生管理"),
        ("admin/warnings", "预警管理"), ("admin/data", "数据质量"),
        ("admin/audit", "写入审计"), ("admin/settings", "系统设置"),
        ("admin/solutions", "行业解决方案"), ("admin/map", "实时地图"),
        ("admin/orders", "接单闭环"), ("admin/errand", "跑腿代办"),
    ]),
]

BAD_WORDS = ["无权访问", "加载失败", "服务内部错误", "当前场景不支持", "打不开", "请求失败", "服务器内部错误"]

report = []
with sync_playwright() as p:
    browser = p.chromium.launch(headless=True, channel="msedge")
    for account, sysname, pages in PLAN:
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        errs = []
        page.on("console", lambda m: errs.append({"kind": "console", "text": m.text[:160]}) if m.type == "error" else None)
        page.on("response", lambda r: errs.append({"kind": "http", "status": r.status, "url": r.url[:140]}) if r.status >= 400 else None)
        page.goto(BASE + "/#/login", wait_until="networkidle", timeout=60000)
        time.sleep(2)
        try:
            page.locator("input").nth(0).fill(account)
            page.locator("input").nth(1).fill("os.environ['DEMO_PASSWORD']")
            page.get_by_role("button", name=u"登录").first.click()
            time.sleep(7)
        except Exception as e:
            report.append({"system": sysname, "page": "login", "err": str(e)[:100]})
        for path, name in pages:
            print("CHECK", sysname, path, flush=True)
            errs.clear()
            try:
                page.goto(f"{BASE}/#/{path}", wait_until="networkidle", timeout=60000)
                time.sleep(3)
                text = page.locator("body").inner_text()
            except Exception as e:
                report.append({"system": sysname, "page": path, "name": name, "err": str(e)[:100]})
                continue
            report.append({
                "system": sysname, "page": path, "name": name,
                "title": page.title(), "chars": len(text),
                "bad": [w for w in BAD_WORDS if w in text],
                "errors": errs[:8],
            })
        ctx.close()
    browser.close()

io.open(OUT, "w", encoding="utf-8").write(json.dumps(report, ensure_ascii=False, indent=1))
bad = [r for r in report if r.get("bad") or r.get("errors") or r.get("err")]
print("TOTAL", len(report), "PROBLEM", len(bad))
for r in bad:
    print("PROB", r.get("system"), r.get("page"), r.get("bad"), str(r.get("errors"))[:200], r.get("err", ""))
