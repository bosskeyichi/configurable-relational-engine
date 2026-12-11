# -*- coding: utf-8 -*-
"""Flink CDC 链路的「可实测等价物」（T4b）。

为什么需要它
------------
正式链路是 Flink SQL（flink/sql/cdc-to-hudi.sql）跑在 Docker/虚拟机里。但演示机/开发机
不一定时刻有 Kafka+Hudi 集群，因此提供一条**同语义、可实测延迟**的本地链路：
    MySQL binlog（mysql-replication 读 row 事件）
      → 归一化为 campus_data.<table> 的行日志
      → sink：kafka（正式）| parquet（模拟 Hudi ODS 分区）| file（JSONL，离线演示）

产出：每秒写入延迟样本，结束打印 P50/P95/P99 与 SLA 判定（ADR-05：CDC 入湖 P95 ≤ 60s）。

用法
    # 起监听（另开一个终端往 MySQL 里写数据，即 CDC 增量）
    python cdc_ingest.py --sink parquet --seconds 60
    # 正式链路（虚拟机内 Kafka 可用时）
    python cdc_ingest.py --sink kafka --bootstrap your-vm-host:9092 --seconds 600
"""
from __future__ import annotations

import argparse
import json
import os
import statistics
import threading
import time
from datetime import datetime
from typing import Any

TABLES = ("ods_consume", "ods_borrow", "ods_lib_gate", "ods_score")

try:
    from pymysqlreplication import BinLogStreamReader
    from pymysqlreplication.row_event import DeleteRowsEvent, UpdateRowsEvent, WriteRowsEvent
    HAS_CDC = True
except Exception:  # noqa: BLE001
    HAS_CDC = False


# ------------------------------------------------------------------ sink 实现
class ParquetSink:
    """按 dt 分区落 Parquet，模拟 Hudi ODS 的 warehouse/ods/<table>/dt=.../。"""

    def __init__(self, root: str):
        self.root = root
        self.buf: dict[str, list[dict[str, Any]]] = {}

    def write(self, table: str, row: dict[str, Any]) -> None:
        self.buf.setdefault(table, []).append(row)

    def flush(self) -> int:
        import pandas as pd
        n = 0
        for table, rows in self.buf.items():
            if not rows:
                continue
            df = pd.DataFrame(rows)
            df["dt"] = datetime.now().strftime("%Y-%m-%d")
            # 每次 flush 一个 part 文件：与 Hudi 每次 commit 生成一个 file group 语义一致
            part = datetime.now().strftime("%H%M%S%f")
            out = os.path.join(self.root, "warehouse", "ods", table, f"dt={df['dt'].iloc[0]}")
            os.makedirs(out, exist_ok=True)
            df.to_parquet(os.path.join(out, f"part-{part}.parquet"), index=False)
            n += len(rows)
        self.buf.clear()
        return n


class FileSink:
    def __init__(self, path: str):
        self.fh = open(path, "a", encoding="utf-8")
        self.n = 0

    def write(self, table: str, row: dict[str, Any]) -> None:
        self.fh.write(json.dumps({"table": table, **row}, ensure_ascii=False) + "\n")
        self.n += 1

    def flush(self) -> int:
        self.fh.flush()
        os.fsync(self.fh.fileno())
        return self.n


class KafkaSink:
    def __init__(self, bootstrap: str, topic_prefix: str = "campus.cdc."):
        from kafka import KafkaProducer
        self.producer = KafkaProducer(
            bootstrap_servers=bootstrap.split(","),
            value_serializer=lambda v: json.dumps(v, ensure_ascii=False).encode("utf-8"),
            linger_ms=50, acks=1,
        )
        self.prefix = topic_prefix
        self.n = 0

    def write(self, table: str, row: dict[str, Any]) -> None:
        self.producer.send(self.prefix + table.replace("ods_", ""), row)
        self.n += 1

    def flush(self) -> int:
        self.producer.flush()
        return self.n


# ------------------------------------------------------------------ 主循环
def main() -> int:
    ap = argparse.ArgumentParser(description="CDC 入湖实测（binlog → Kafka / Parquet / JSONL）")
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=3307)
    ap.add_argument("--user", default="root")
    ap.add_argument("--password", default=os.environ.get("MYSQL_PASSWORD", ""))
    ap.add_argument("--database", default="campus_data")
    ap.add_argument("--server-id", type=int, default=53001)
    ap.add_argument("--sink", default="parquet", choices=["parquet", "file", "kafka"])
    ap.add_argument("--out", default=os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "out", "cdc")))
    ap.add_argument("--bootstrap", default="127.0.0.1:9092")
    ap.add_argument("--seconds", type=int, default=60, help="采样时长")
    ap.add_argument("--flush-interval", type=float, default=5.0, help="sink 刷盘间隔（秒）")
    ap.add_argument("--report", default="", help="延迟报告输出路径（JSON）")
    args = ap.parse_args()

    if not HAS_CDC:
        print("[cdc] 缺少 mysql-replication：pip install -i https://pypi.tuna.tsinghua.edu.cn/simple mysql-replication")
        return 2

    os.makedirs(args.out, exist_ok=True)
    if args.sink == "parquet":
        sink: Any = ParquetSink(args.out)
    elif args.sink == "file":
        sink = FileSink(os.path.join(args.out, "cdc_rows.jsonl"))
    else:
        sink = KafkaSink(args.bootstrap)

    print(f"[cdc] 监听 {args.database}.{{{','.join(TABLES)}}} binlog → sink={args.sink} "
          f"时长={args.seconds}s")
    stream = BinLogStreamReader(
        connection_settings={"host": args.host, "port": args.port,
                             "user": args.user, "passwd": args.password},
        server_id=args.server_id,
        only_schemas=[args.database],
        only_tables=list(TABLES),
        only_events=[WriteRowsEvent, UpdateRowsEvent, DeleteRowsEvent],
        resume_stream=True,
        blocking=True,
        slave_heartbeat=10,
    )

    lags: list[float] = []
    rows_total = 0
    t_end = time.time() + args.seconds
    t_next_flush = time.time() + args.flush_interval

    # 关键：blocking=True 时若无可读事件，for event in stream 会无限期阻塞在 socket recv 上
    #（心跳事件被 only_events 过滤掉，不会 yield）。用定时线程在到点时关闭 stream 以解除阻塞。
    def _stop() -> None:
        try:
            stream.close()
        except Exception:  # noqa: BLE001  关闭竞态可忽略
            pass

    timer = threading.Timer(args.seconds, _stop)
    timer.daemon = True
    timer.start()
    # 定时线程关闭 socket 会让主线程的 _read_packet 抛异常（ReadTimeout/ValueError/
    # PyMemoryView 等）。这类异常在「已到采样截止时间」的语义下就是正常收尾，必须吞掉，
    # 否则报告永远写不出来（此前卡住的根因）。
    try:
        for event in stream:
            now = time.time()
            table = event.table
            for r in event.rows:
                row = r.get("values") or r.get("after_values") or r.get("before_values") or {}
                op = ("INSERT" if isinstance(event, WriteRowsEvent)
                      else "UPDATE" if isinstance(event, UpdateRowsEvent) else "DELETE")
                rec = {k: (str(v) if not isinstance(v, (int, float, str, type(None))) else v)
                       for k, v in row.items()}
                rec["_op"] = op
                rec["_ts"] = datetime.now().strftime("%Y-%m-%d %H:%M:%S.%f")[:-3]
                rec["ts"] = rec["_ts"]
                sink.write(table, rec)
                rows_total += 1
                # 延迟：binlog 事件时间戳（秒）→ 处理时刻
                ev_ts = getattr(event, "timestamp", None)
                if ev_ts:
                    lags.append(max(0.0, now - float(ev_ts)))
            if time.time() >= t_next_flush:
                sink.flush()
                t_next_flush = time.time() + args.flush_interval
            if time.time() >= t_end:
                break
    except Exception as e:  # noqa: BLE001
        if time.time() >= t_end - 1:
            print(f"[cdc] 采样窗口结束（{type(e).__name__}: {str(e)[:80]}），正常收尾")
        else:
            raise
    finally:
        timer.cancel()
        try:
            stream.close()
        except Exception:  # noqa: BLE001
            pass
        sink.flush()

    report = {"sink": args.sink, "rows": rows_total, "samples": len(lags),
              "windowSec": args.seconds, "finishedAt": datetime.now().isoformat(timespec="seconds")}
    if lags:
        lags_sorted = sorted(lags)
        def pct(p: float) -> float:
            return round(lags_sorted[min(len(lags_sorted) - 1, int(len(lags_sorted) * p))], 3)
        report.update({"p50": pct(0.50), "p95": pct(0.95), "p99": pct(0.99),
                       "max": round(max(lags), 3), "mean": round(statistics.fmean(lags), 3),
                       "slaP95_60s": pct(0.95) <= 60.0})
    print("[cdc] " + json.dumps(report, ensure_ascii=False))
    if args.report:
        os.makedirs(os.path.dirname(args.report), exist_ok=True)
        with open(args.report, "w", encoding="utf-8") as f:
            json.dump(report, f, ensure_ascii=False, indent=2)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
