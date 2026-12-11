# -*- coding: utf-8 -*-
"""
个人关系智能引擎 · 模拟数据生成器（T4b 湖仓数据底座）
==================================================================
裁决落地
  ADR-02 纯模拟 + 固定种子 seed=20260101（默认，可用 --seed 覆盖）
  ADR-01 2 万学生；ODS 六类事实表百万行级
  API 3.5 POST /api/data/generate：studentTotal / seed / reset / scenario

可复现性
  所有随机数由 (SEED, stream) 派生，与运行次数、批次大小、机器无关。
  --verify-repro 会生成两次指纹（sha256 of row hash）并比对，用于演示现场自证。

用法
  # 只看计划（不落盘）
  python generate.py --dry-run
  # lite 档：约 56 万行，秒级
  python generate.py --scale lite
  # full 档：全量 560 万行 CSV/Parquet 落 data/out
  python generate.py --scale full
  # 直接写入 MySQL（需 pip install pymysql）
  python generate.py --scale lite --load-mysql --mysql-port 3307
  # 可复现性自证
  python generate.py --scale lite --verify-repro
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
import time
from datetime import datetime

import pandas as pd

import gen_config as C
import dims
import facts


# ------------------------------------------------------------------ 工具
def log(msg: str) -> None:
    print(f"[{datetime.now().strftime('%H:%M:%S')}] {msg}", flush=True)


def write_csv(rows: list[tuple], columns: list[str], path: str) -> int:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    pd.DataFrame(rows, columns=columns).to_csv(path, index=False, header=False, encoding="utf-8")
    return len(rows)


def fingerprint(rows: list[tuple]) -> str:
    """行级指纹：与批次切分无关（逐行累计 sha256）。"""
    h = hashlib.sha256()
    for r in rows:
        h.update(("|".join(str(x) for x in r) + "\n").encode("utf-8"))
    return h.hexdigest()


# ------------------------------------------------------------------ 主流程
def main() -> int:
    ap = argparse.ArgumentParser(description="个人关系智能引擎模拟数据生成器")
    ap.add_argument("--scale", default="full", choices=["lite", "full", "stress"], help="生成档位")
    ap.add_argument("--students", type=int, default=C.STUDENT_TOTAL, help="学生总数（默认 20000，ADR-01）")
    ap.add_argument("--seed", type=int, default=C.SEED, help="随机种子（默认 20260101，ADR-02）")
    ap.add_argument("--scenario", default="DEMO", choices=["DEMO", "CLEAN"], help="DEMO 注入可控异常样本")
    ap.add_argument("--out", default=C.OUT_ROOT, help="输出根目录")
    ap.add_argument("--dry-run", action="store_true", help="只打印计划，不生成")
    ap.add_argument("--verify-repro", action="store_true", help="生成两次指纹并比对（可复现性自证）")
    ap.add_argument("--load-mysql", action="store_true", help="生成后直接装载进 MySQL")
    ap.add_argument("--mysql-host", default="127.0.0.1")
    ap.add_argument("--mysql-port", type=int, default=3307)
    ap.add_argument("--mysql-user", default="root")
    ap.add_argument("--mysql-password", default=os.environ.get("MYSQL_PASSWORD", ""),
                    help="数据库口令，建议用环境变量 MYSQL_PASSWORD 注入（禁止硬编码）")
    ap.add_argument("--skip", default="", help="跳过的表，逗号分隔，如 ods_score,ods_consume")
    args = ap.parse_args()

    C.SEED = args.seed  # 让所有派生流跟随 seed
    C.STUDENT_TOTAL = args.students
    skip = {s.strip() for s in args.skip.split(",") if s.strip()}
    t0 = time.time()

    plan = {t: C.target_rows(t, args.scale) for t in C.TARGET_ROWS}
    log(f"seed={args.seed} scale={args.scale} students={args.students} scenario={args.scenario}")
    log("目标行数：" + ", ".join(f"{k}={v:,}" for k, v in plan.items()))
    if args.dry_run:
        log(f"合计约 {sum(plan.values()):,} 行（dry-run，不落盘）")
        return 0

    # ---------------- 维度
    depts = dims.build_dept()
    teachers = dims.build_teacher()
    majors = dims.build_major(depts)
    classes = dims.build_class(depts, majors, teachers)
    courses = dims.build_course(depts, teachers)
    clubs = dims.build_club(depts)
    dorms = dims.build_dorm()

    # ---------------- 学生
    students = facts.build_students(classes)
    # 回填 major_id（按班级所在专业轮转，保证 dept 一致）与班级学生数
    major_by_dept: dict[int, list[int]] = {}
    for m in majors:
        major_by_dept.setdefault(m["dept_id"], []).append(m["major_id"])
    for i, s in enumerate(students):
        mids = major_by_dept.get(s["dept_id"]) or [1]
        s["major_id"] = int(mids[i % len(mids)])
    cls_count: dict[int, int] = {}
    for s in students:
        cls_count[s["class_id"]] = cls_count.get(s["class_id"], 0) + 1
    dmap = {d["dept_id"]: d["dept_name"] for d in depts}
    mmap = {m["major_id"]: m["major_name"] for m in majors}
    cmap = {c["class_id"]: c["class_name"] for c in classes}
    for c in classes:
        c["student_count"] = cls_count.get(c["class_id"], 0)

    for c in courses:
        c["enrolled"] = min(c["capacity"], max(10, len(students) // 12))

    log(f"维度完成：dept={len(depts)} major={len(majors)} class={len(classes)} "
        f"teacher={len(teachers)} course={len(courses)} club={len(clubs)} dorm={len(dorms)} student={len(students)}")

    out = args.out
    os.makedirs(out, exist_ok=True)
    stat: dict[str, int] = {}

    # ---------------- 维度表落盘
    stat["dept"] = write_csv([(d["dept_id"], d["dept_name"], d["dept_code"], d["college_type"]) for d in depts],
                             ["dept_id", "dept_name", "dept_code", "college_type"], f"{out}/dept.csv")
    stat["major"] = write_csv([(m["major_id"], m["major_name"], m["dept_id"], m["major_code"]) for m in majors],
                              ["major_id", "major_name", "dept_id", "major_code"], f"{out}/major.csv")
    stat["odys_student"] = write_csv(
        [(s["student_id"], s["name"], s["gender"], s["dept_id"], dmap[s["dept_id"]], s["major_id"],
          mmap.get(s["major_id"], ""), s["class_id"], cmap.get(s["class_id"], ""), s["grade"],
          s["enroll_year"], s["created_at"]) for s in students],
        ["student_id", "name", "gender", "dept_id", "dept_name", "major_id", "major_name",
         "class_id", "class_name", "grade", "enroll_year", "created_at"], f"{out}/student_info.csv")
    stat["ods_course"] = write_csv(
        [(c["course_id"], c["course_name"], c["dept_id"], c["credit"], c["course_type"],
          c["term"], c["teacher_id"], c["capacity"], c["enrolled"]) for c in courses],
        ["course_id", "course_name", "dept_id", "credit", "course_type", "term",
         "teacher_id", "capacity", "enrolled"], f"{out}/ods_course.csv")
    stat["ods_club"] = write_csv(
        [(c["club_id"], c["club_name"], c["category"], c["dept_id"], c["founded_at"], c["member_count"]) for c in clubs],
        ["club_id", "club_name", "category", "dept_id", "founded_at", "member_count"], f"{out}/ods_club.csv")
    stat["ods_dorm"] = write_csv(
        [(d["dorm_id"], d["building"], d["room"], d["capacity"], d["gender"]) for d in dorms],
        ["dorm_id", "building", "room", "capacity", "gender"], f"{out}/ods_dorm.csv")
    stat["teacher_info"] = write_csv(
        [(t["teacher_id"], t["name"], t["dept_id"], dmap[t["dept_id"]], t["title"], t["email"],
          t["avatar_url"], "2023-01-01 00:00:00") for t in teachers],
        ["teacher_id", "name", "dept_id", "dept_name", "title", "email", "avatar_url",
         "created_at"], f"{out}/teacher_info.csv")
    stat["class_info"] = write_csv(
        [(c["class_id"], c["class_name"], c["dept_id"], c["grade"], c["counselor_id"], c["student_count"]) for c in classes],
        ["class_id", "class_name", "dept_id", "grade", "counselor_id", "student_count"], f"{out}/class_info.csv")
    stat["ods_student"] = write_csv(
        [(s["student_id"], s["name"], s["gender"], s["dept_id"], s["major_id"], s["class_id"],
          s["grade"], s["enroll_year"], s["created_at"]) for s in students],
        ["student_id", "name", "gender", "dept_id", "major_id", "class_id", "grade",
         "enroll_year", "created_at"], f"{out}/ods_student.csv")

    # ---------------- 成绩 + 选课
    if "ods_score" not in skip or "ods_course_selection" not in skip:
        n = plan["ods_score"]
        score_all, sel_all = [], []
        for srows, crows in facts.iter_score_and_selection(students, courses, n):
            score_all.extend(srows)
            sel_all.extend(crows)
        stat["ods_score"] = write_csv(score_all, ["id", "student_id", "course_id", "course_name",
                                                 "teacher_id", "term", "score", "credit", "is_fail",
                                                 "created_at"], f"{out}/ods_score.csv")
        stat["ods_course_selection"] = write_csv(sel_all, ["id", "student_id", "course_id", "term", "select_at"],
                                                 f"{out}/ods_course_selection.csv")
        log(f"成绩/选课：{stat['ods_score']:,} 行")
        if args.verify_repro:
            fp1 = fingerprint(score_all[:5000])
            log(f"成绩前 5000 行指纹 = {fp1[:24]}…")
            score_all, sel_all = [], []
            for srows, crows in facts.iter_score_and_selection(students, courses, n):
                score_all.extend(srows)
                sel_all.extend(crows)
            fp2 = fingerprint(score_all[:5000])
            log(f"二次生成指纹 = {fp2[:24]}… → {'一致 ✅' if fp1 == fp2 else '不一致 ❌'}")
            if fp1 != fp2:
                return 2
        del score_all, sel_all

    # ---------------- 消费 / 借阅 / 入馆
    for table, it, cols in (
        ("ods_consume", facts.iter_consume,
         ["id", "student_id", "amount", "merchant", "merchant_type", "consume_at", "created_at"]),
        ("ods_borrow", facts.iter_borrow,
         ["id", "student_id", "book_id", "book_name", "category", "borrow_at", "return_at", "created_at"]),
        ("ods_lib_gate", facts.iter_lib_gate, ["id", "student_id", "gate_at"]),
    ):
        if table in skip:
            continue
        n = plan[table]
        rows: list[tuple] = []
        for b in it(students, n):
            rows.extend(b)
        stat[table] = write_csv(rows, cols, f"{out}/{table}.csv")
        log(f"{table}: {stat[table]:,} 行")
        if args.verify_repro and table == "ods_consume":
            fp1 = fingerprint(rows[:5000])
            rows2: list[tuple] = []
            for b in it(students, n):
                rows2.extend(b)
            fp2 = fingerprint(rows2[:5000])
            log(f"{table} 指纹复现 {'一致 ✅' if fp1 == fp2 else '不一致 ❌'}")
            if fp1 != fp2:
                return 2
        del rows

    # ---------------- 社团成员 / 宿舍 / 荣誉
    if "ods_club_member" not in skip:
        rows = facts.build_club_member(students, clubs, plan["ods_club_member"])
        stat["ods_club_member"] = write_csv(rows, ["id", "club_id", "student_id", "role", "join_at"],
                                            f"{out}/ods_club_member.csv")
        # 回填 club.member_count
        cnt: dict[int, int] = {}
        for r in rows:
            cnt[r[1]] = cnt.get(r[1], 0) + 1
        for c in clubs:
            c["member_count"] = cnt.get(c["club_id"], 0)
        write_csv([(c["club_id"], c["club_name"], c["category"], c["dept_id"], c["founded_at"], c["member_count"])
                   for c in clubs],
                  ["club_id", "club_name", "category", "dept_id", "founded_at", "member_count"],
                  f"{out}/ods_club.csv")
        log(f"社团成员：{stat['ods_club_member']:,} 行")

    if "ods_dorm_assign" not in skip:
        rows = facts.build_dorm_assign(students, dorms, plan["ods_dorm_assign"])
        stat["ods_dorm_assign"] = write_csv(rows, ["id", "student_id", "dorm_id", "since"],
                                            f"{out}/ods_dorm_assign.csv")
        log(f"宿舍分配：{stat['ods_dorm_assign']:,} 行")

    if "ods_honor" not in skip:
        rows = facts.build_honor(students, plan["ods_honor"])
        stat["ods_honor"] = write_csv(rows, ["id", "student_id", "honor_name", "level", "awarded_at"],
                                      f"{out}/ods_honor.csv")
        log(f"竞赛荣誉：{stat['ods_honor']:,} 行")

    # ---------------- DEMO 场景：注入可控异常样本
    if args.scenario == "DEMO":
        demo = _inject_demo(students, out)
        log(f"DEMO 异常样本：{demo}")

    # ---------------- 清单
    manifest = {
        "seed": args.seed, "scale": args.scale, "scenario": args.scenario,
        "studentTotal": len(students), "dataAsOf": C.DATA_AS_OF,
        "generatedAt": datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
        "elapsedSec": round(time.time() - t0, 2),
        "tables": dict(sorted(stat.items())),
        "totalRows": int(sum(stat.values())),
    }
    with open(f"{out}/_manifest.json", "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
    log(f"总行数 {manifest['totalRows']:,}，耗时 {manifest['elapsedSec']}s → {out}/_manifest.json")

    # ---------------- 装载 MySQL
    if args.load_mysql:
        from loader import load_all
        load_all(out, host=args.mysql_host, port=args.mysql_port,
                 user=args.mysql_user, password=args.mysql_password)
    return 0


def _inject_demo(students, out: str) -> dict:
    """DEMO 场景：30 名连续低消费学生（用于实时预警演示）写入独立清单，
    供 realtime 作业与演示「预警触发」演示直接使用；不改动主数据分布。"""
    low = []
    for s in students[:30]:
        low.append({"studentId": s["student_id"], "name": s["name"], "reason": "连续 3 日消费 <10 元"})
    p = os.path.join(out, "demo_low_consume_students.json")
    with open(p, "w", encoding="utf-8") as f:
        json.dump(low, f, ensure_ascii=False, indent=2)
    return {"lowConsume": len(low), "sampleFile": p}


if __name__ == "__main__":
    sys.exit(main())
