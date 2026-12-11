# -*- coding: utf-8 -*-
"""CDC 增量注入器（配合 cdc_ingest.py 演示「写入 → binlog → 入湖」）。

用途
----
演示/联调时需要一个「持续写入」的源，让 CDC 监听器有事件可读，从而量出真实延迟。
本脚本做**可逆的微变更**（对业务字段做 ± 一个极小量，随即还原），因此可反复运行且不改变数据分布。
注意：MySQL 对「值未发生变化」的 UPDATE 不写 binlog（实测 rowcount=0、master status 不变），
所以必须产生真实变更才会触发 binlog ROW 事件。

用法
    python inject_increment.py --seconds 40 --interval 1.0
    python inject_increment.py --tables ods_consume --rows 200
"""
from __future__ import annotations

import argparse
import os
import random
import time
from datetime import datetime

import pymysql


def main() -> int:
    ap = argparse.ArgumentParser(description="CDC 增量注入（无害 UPDATE）")
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=3307)
    ap.add_argument("--user", default="root")
    ap.add_argument("--password", default=os.environ.get("MYSQL_PASSWORD", ""))
    ap.add_argument("--database", default="campus_data")
    ap.add_argument("--tables", default="ods_consume,ods_borrow,ods_lib_gate,ods_score")
    ap.add_argument("--seconds", type=int, default=40, help="持续时长")
    ap.add_argument("--interval", type=float, default=1.0, help="每批间隔（秒）")
    ap.add_argument("--rows", type=int, default=20, help="每表每批更新行数")
    args = ap.parse_args()

    # 每张表：可逆微变更的 SQL 模板（+delta / -delta 成对出现，净变化为 0）
    touch_sql = {
        "ods_consume": ("UPDATE ods_consume SET amount = amount + 0.01 WHERE id = %s",
                        "UPDATE ods_consume SET amount = amount - 0.01 WHERE id = %s"),
        "ods_score": ("UPDATE ods_score SET score = score + 0.01 WHERE id = %s",
                      "UPDATE ods_score SET score = score - 0.01 WHERE id = %s"),
        "ods_borrow": ("UPDATE ods_borrow SET book_name = CONCAT(book_name, ' ') WHERE id = %s",
                       "UPDATE ods_borrow SET book_name = TRIM(book_name) WHERE id = %s"),
        "ods_lib_gate": ("UPDATE ods_lib_gate SET gate_at = gate_at + INTERVAL 1 SECOND WHERE id = %s",
                         "UPDATE ods_lib_gate SET gate_at = gate_at - INTERVAL 1 SECOND WHERE id = %s"),
    }
    tables = [t.strip() for t in args.tables.split(",") if t.strip()]

    conn = pymysql.connect(host=args.host, port=args.port, user=args.user,
                           password=args.password, database=args.database,
                           charset="utf8mb4", autocommit=True)
    cur = conn.cursor()
    bounds: dict[str, int] = {}
    for t in tables:
        cur.execute(f"SELECT MIN(id), MAX(id) FROM {t}")
        lo, hi = cur.fetchone()
        bounds[t] = int(hi or 1)
        print(f"[init] {t}: id in [{lo}, {hi}]")

    rnd = random.Random(20260101)
    t_end = time.time() + args.seconds
    total = 0
    while time.time() < t_end:
        for t in tables:
            plus, minus = touch_sql.get(t, (None, None))
            if plus is None:
                continue
            for _ in range(args.rows):
                i = rnd.randint(1, max(1, bounds[t]))
                cur.execute(plus, (i,))      # 产生 1 个 ROW 事件
                cur.execute(minus, (i,))     # 还原，再产生 1 个 ROW 事件（净变化 0）
                total += 2
        print(f"[{datetime.now().strftime('%H:%M:%S')}] injected {total} row events")
        time.sleep(args.interval)

    cur.execute("SHOW MASTER STATUS")
    print("[done] master status:", cur.fetchone())
    print(f"[done] total {total} row events in {args.seconds}s")
    conn.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
