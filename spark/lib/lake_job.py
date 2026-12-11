# -*- coding: utf-8 -*-
"""lake_job 作业元数据上报（Q-E3 失败恢复的落点）。

任何 Spark/Flink/DataX 作业都应包一层 run_with_meta()：
  开始 → lake_job(RUNNING)；成功 → SUCCESS + 行数 + 耗时；失败 → FAILED + 错误摘要 + retry_count。
下游用 GET /api/data/jobs?status=FAILED 就能定位需要补跑的作业。
"""
from __future__ import annotations

import os
import time
import traceback
from contextlib import contextmanager
from datetime import date, datetime
from typing import Iterator

import pymysql

DDL = """
CREATE TABLE IF NOT EXISTS lake_job (
  id BIGINT NOT NULL AUTO_INCREMENT,
  job_name VARCHAR(64) NOT NULL,
  job_type VARCHAR(16) NOT NULL,
  biz_date DATE NOT NULL,
  status VARCHAR(16) NOT NULL,
  start_at DATETIME NULL, end_at DATETIME NULL, duration_ms INT NULL,
  input_rows BIGINT NULL, output_rows BIGINT NULL,
  error VARCHAR(1000) NULL, retry_count TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), KEY idx_job_date (job_name, biz_date), KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
"""


def _conn():
    return pymysql.connect(
        host=os.environ.get("MYSQL_HOST", "127.0.0.1"),
        port=int(os.environ.get("MYSQL_PORT", "3307")),
        user=os.environ.get("MYSQL_USER", "root"),
        password=os.environ.get("MYSQL_PASSWORD", ""),
        database="campus_data", charset="utf8mb4", autocommit=True,
    )


class LakeJobRun:
    def __init__(self, job_name: str, job_type: str = "SPARK", biz_date: str | None = None):
        self.job_name = job_name
        self.job_type = job_type
        self.biz_date = biz_date or date.today().isoformat()
        self.job_id: int | None = None
        self.t0 = time.time()
        self.retry_count = 0

    def start(self) -> None:
        try:
            with _conn() as c, c.cursor() as cur:
                cur.execute(DDL)
                cur.execute(
                    "SELECT COUNT(*) FROM lake_job WHERE job_name=%s AND biz_date=%s AND status='FAILED'",
                    (self.job_name, self.biz_date))
                self.retry_count = int(cur.fetchone()[0])
                cur.execute(
                    "INSERT INTO lake_job(job_name,job_type,biz_date,status,start_at,retry_count) "
                    "VALUES(%s,%s,%s,'RUNNING',%s,%s)",
                    (self.job_name, self.job_type, self.biz_date, datetime.now(), self.retry_count))
                self.job_id = cur.lastrowid
        except Exception as e:  # noqa: BLE001  作业元数据不可用不应阻断计算
            print(f"[lake_job] 上报跳过：{e}")

    def finish(self, status: str, input_rows: int = 0, output_rows: int = 0, error: str = "") -> None:
        if self.job_id is None:
            return
        try:
            with _conn() as c, c.cursor() as cur:
                cur.execute(
                    "UPDATE lake_job SET status=%s,end_at=%s,duration_ms=%s,input_rows=%s,"
                    "output_rows=%s,error=%s WHERE id=%s",
                    (status, datetime.now(), int((time.time() - self.t0) * 1000),
                     input_rows, output_rows, error[:1000], self.job_id))
        except Exception as e:  # noqa: BLE001
            print(f"[lake_job] 落库跳过：{e}")


@contextmanager
def run_with_meta(job_name: str, job_type: str = "SPARK", biz_date: str | None = None) -> Iterator[LakeJobRun]:
    """作业级重试 + 元数据上报。用法：
        with run_with_meta("PortraitBatchJob") as job:
            ... 计算 ...
            job.finish("SUCCESS", input_rows=n_in, output_rows=n_out)
    异常时自动写 FAILED 并重新抛出，交由 reprocess.sh 补跑。
    """
    job = LakeJobRun(job_name, job_type, biz_date)
    job.start()
    try:
        yield job
    except Exception as e:  # noqa: BLE001
        job.finish("FAILED", error=f"{type(e).__name__}: {e}")
        traceback.print_exc()
        raise
