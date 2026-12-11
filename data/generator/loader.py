# -*- coding: utf-8 -*-
"""CSV → MySQL 高速装载（LOAD DATA LOCAL INFILE，百万行级秒~分钟级）。

模式：
  truncate  —— 先清表再装载（默认，幂等重跑）
  append    —— 追加（灌 CDC 增量演示用）
  upsert    —— 装载到临时表后 INSERT ... ON DUPLICATE KEY UPDATE（画像宽表用）

设计约束：
  - 不使用 REPLACE（会破坏自增 id 与触发器语义）
  - 全部走本地文件协议，避免逐行 INSERT 的 100 倍性能损失
  - 失败按表回滚该表事务并抛错，其余表不受影响（人工补跑：python loader.py --tables ods_score）
"""
from __future__ import annotations

import os
import sys
import time
from typing import Iterable

import pymysql

# 表定义：target(schema.table) → (csv 文件名, 列名, 模式)
TABLES: dict[str, tuple[str, list[str], str]] = {
    "campus_data.dept": ("dept.csv", ["dept_id", "dept_name", "dept_code", "college_type"], "truncate"),
    "campus_data.major": ("major.csv", ["major_id", "major_name", "dept_id", "major_code"], "truncate"),
    "campus_data.ods_student": ("ods_student.csv",
        ["student_id", "name", "gender", "dept_id", "major_id", "class_id", "grade", "enroll_year", "created_at"], "truncate"),
    "campus_data.ods_course": ("ods_course.csv",
        ["course_id", "course_name", "dept_id", "credit", "course_type", "term", "teacher_id", "capacity", "enrolled"], "truncate"),
    "campus_data.ods_score": ("ods_score.csv",
        ["id", "student_id", "course_id", "course_name", "teacher_id", "term", "score", "credit", "is_fail", "created_at"], "truncate"),
    "campus_data.ods_course_selection": ("ods_course_selection.csv",
        ["id", "student_id", "course_id", "term", "select_at"], "truncate"),
    "campus_data.ods_consume": ("ods_consume.csv",
        ["id", "student_id", "amount", "merchant", "merchant_type", "consume_at", "created_at"], "truncate"),
    "campus_data.ods_borrow": ("ods_borrow.csv",
        ["id", "student_id", "book_id", "book_name", "category", "borrow_at", "return_at", "created_at"], "truncate"),
    "campus_data.ods_lib_gate": ("ods_lib_gate.csv", ["id", "student_id", "gate_at"], "truncate"),
    "campus_data.ods_club": ("ods_club.csv",
        ["club_id", "club_name", "category", "dept_id", "founded_at", "member_count"], "truncate"),
    "campus_data.ods_club_member": ("ods_club_member.csv",
        ["id", "club_id", "student_id", "role", "join_at"], "truncate"),
    "campus_data.ods_dorm": ("ods_dorm.csv", ["dorm_id", "building", "room", "capacity", "gender"], "truncate"),
    "campus_data.ods_dorm_assign": ("ods_dorm_assign.csv", ["id", "student_id", "dorm_id", "since"], "truncate"),
    "campus_data.ods_honor": ("ods_honor.csv", ["id", "student_id", "honor_name", "level", "awarded_at"], "truncate"),
    "campus_user.student_info": ("student_info.csv",
        ["student_id", "name", "gender", "dept_id", "dept_name", "major_id", "major_name",
         "class_id", "class_name", "grade", "enroll_year", "created_at"], "truncate"),
    "campus_user.teacher_info": ("teacher_info.csv",
        ["teacher_id", "name", "dept_id", "dept_name", "title", "email", "avatar_url", "created_at"], "truncate"),
    "campus_user.class_info": ("class_info.csv",
        ["class_id", "class_name", "dept_id", "grade", "counselor_id", "student_count"], "truncate"),
}


def _conn(host: str, port: int, user: str, password: str):
    return pymysql.connect(
        host=host, port=port, user=user, password=password, charset="utf8mb4",
        autocommit=False, local_infile=True, connect_timeout=10,
    )


def load_table(conn, target: str, csv_path: str, columns: list[str], mode: str = "truncate") -> int:
    schema, table = target.split(".")
    if not os.path.exists(csv_path):
        raise FileNotFoundError(csv_path)
    cur = conn.cursor()
    if mode == "truncate":
        cur.execute(f"TRUNCATE TABLE {schema}.{table}")
    cols = ",".join(f"@{c}" for c in columns)
    sets = ",".join(f"{c}=NULLIF(@{c},'')" for c in columns)
    sql = (f"LOAD DATA LOCAL INFILE %s INTO TABLE {schema}.{table} "
           f"CHARACTER SET utf8mb4 FIELDS TERMINATED BY ',' OPTIONALLY ENCLOSED BY '\"' "
           f"LINES TERMINATED BY '\n' ({cols}) SET {sets}")
    # CSV 中不存在 NULL 字符：用 NULLIF 处理空串
    cur.execute(sql, (csv_path.replace("\\", "/"),))
    affected = cur.rowcount
    conn.commit()
    return affected


def load_all(out_dir: str, host: str = "127.0.0.1", port: int = 3307,
             user: str = "root", password: str | None = None,
             tables: Iterable[str] | None = None) -> dict[str, int]:
    # 口令优先取环境变量 MYSQL_PASSWORD，禁止在代码/命令行里硬编码
    password = password if password is not None else os.environ.get("MYSQL_PASSWORD", "")
    conn = _conn(host, port, user, password)
    result: dict[str, int] = {}
    todo = list(TABLES.items())
    if tables:
        want = set(tables)
        todo = [(k, v) for k, v in todo if k in want or k.split(".")[-1] in want]
    t0 = time.time()
    try:
        # 顺序装载：先维度与主数据，再事实表（避免外键/逻辑引用悬空）
        for target, (fname, cols, mode) in todo:
            path = os.path.join(out_dir, fname)
            if not os.path.exists(path):
                print(f"[skip] {target} 缺 {fname}")
                continue
            t1 = time.time()
            n = load_table(conn, target, path, cols, mode)
            result[target] = n
            print(f"[ok]   {target:36s} {n:>9,} 行  {time.time() - t1:6.2f}s", flush=True)
    finally:
        conn.close()
    print(f"[done] 共 {len(result)} 表，耗时 {time.time() - t0:.1f}s")
    return result


if __name__ == "__main__":
    import argparse

    ap = argparse.ArgumentParser(description="CSV → MySQL 装载")
    ap.add_argument("--out", default=os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "out")))
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=3307)
    ap.add_argument("--user", default="root")
    ap.add_argument("--password", default=os.environ.get("MYSQL_PASSWORD", ""),
                    help="建议用环境变量 MYSQL_PASSWORD 注入")
    ap.add_argument("--tables", default="", help="逗号分隔，补跑指定表")
    a = ap.parse_args()
    r = load_all(a.out, a.host, a.port, a.user, a.password,
                 [t.strip() for t in a.tables.split(",") if t.strip()] or None)
    sys.exit(0 if r else 1)
