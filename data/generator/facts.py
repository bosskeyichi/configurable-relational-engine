# -*- coding: utf-8 -*-
"""学生主数据与六类行为事实表生成（numpy 向量化，百万行级）。

设计要点
--------
1. 每个学生带一个「原型」persona，六类行为强度按原型缩放 → 画像分布有区分度（演示可讲）。
2. 所有随机量来自 np.random.default_rng((SEED, stream_id)) → 逐字节可复现。
3. 唯一键约束在生成期就满足：
   - ods_score / ods_course_selection: (student_id, course_id, term) 唯一（按学期×课程抽样且不重复）
   - ods_club_member: (club_id, student_id) 唯一
   - ods_dorm_assign: student_id 唯一
"""
from __future__ import annotations

from datetime import datetime, timedelta
from typing import Any, Iterator

import numpy as np

import gen_config as C


def _rng(stream: int) -> np.random.Generator:
    return np.random.default_rng([C.SEED, stream])


# ------------------------------------------------------------------ 学生主数据
def build_students(classes: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """2 万学生：学号 2022xxxxxx 起始，按班级均摊，附带 persona（内部字段，不落表）。"""
    rng = _rng(1)
    total = C.STUDENT_TOTAL
    personas = rng.choice(len(C.PERSONA_TYPES), size=total, p=C.PERSONA_W)
    rows: list[dict[str, Any]] = []
    n_cls = len(classes)
    base = 2022000000
    for i in range(total):
        cls = classes[i % n_cls]
        grade = cls["grade"]
        sid = base + (grade - 2022) * 100000 + (i // n_cls) * n_cls + (i % n_cls) + 1
        gender = 1 if rng.random() < 0.53 else 2
        rows.append({
            "student_id": int(sid),
            "name": _gen_name(rng, gender),
            "gender": int(gender),
            "dept_id": int(cls["dept_id"]),
            "major_id": 0,            # 由调用方按班级回填
            "class_id": int(cls["class_id"]),
            "grade": int(grade),
            "enroll_year": int(grade),
            "created_at": f"{grade}-09-01 09:00:00",
            "_persona": int(personas[i]),
        })
    return rows


def _gen_name(rng: np.random.Generator, gender: int) -> str:
    from dims import SURNAME, GIVEN
    s = SURNAME[int(rng.integers(0, len(SURNAME)))]
    g = GIVEN[int(rng.integers(0, len(GIVEN)))]
    if rng.random() < 0.4:
        g += GIVEN[int(rng.integers(0, len(GIVEN)))]
    return s + g


def persona_matrix(students: list[dict[str, Any]]) -> np.ndarray:
    """返回 (N, 6) 的行为强度矩阵：列序 = 成绩/消费/借阅/入馆/选课广度/社团。"""
    keys = C.PERSONA_TYPES
    prof = np.array([C.PERSONA_PROFILE[k] for k in keys], dtype=np.float64)
    idx = np.array([s["_persona"] for s in students], dtype=np.int64)
    return prof[idx]


# ------------------------------------------------------------------ 成绩 + 选课
def iter_score_and_selection(
    students: list[dict[str, Any]],
    courses: list[dict[str, Any]],
    target_rows: int,
    batch: int = 200_000,
) -> Iterator[tuple[list[tuple], list[tuple]]]:
    """流式产出 (成绩行, 选课行)。两者一一对应（选课是成绩的前置）。

    策略：按 学期 × 课程 分组，每门课在该学期随机抽 n 个学生（不重复），
          累计到 target_rows 停止。这样天然满足 (student_id, course_id, term) 唯一。
    """
    rng = _rng(2)
    n_stu = len(students)
    pm = persona_matrix(students)
    sid_arr = np.array([s["student_id"] for s in students], dtype=np.int64)
    dept_arr = np.array([s["dept_id"] for s in students], dtype=np.int32)

    # 课程按学期索引
    by_term: dict[str, list[dict[str, Any]]] = {}
    for c in courses:
        by_term.setdefault(c["term"], []).append(c)

    # 每学期每门课的抽样人数（使总量≈target_rows）
    n_terms = len(C.TERMS)
    total_course_terms = sum(len(v) for v in by_term.values())
    per_course = max(1, target_rows // max(1, total_course_terms))
    per_course = min(per_course, n_stu)

    score_rows: list[tuple] = []
    sel_rows: list[tuple] = []
    rid = 1
    for term_idx, term in enumerate(C.TERMS):
        clist = by_term.get(term, [])
        if not clist:
            continue
        y, m = int(term.split("-")[0]), int(term.split("-")[2])
        start = datetime(y, 9 if m == 1 else 2, 20)
        for c in clist:
            k = min(per_course, n_stu)
            # 选课广度：高 persona 的学生更可能跨院系选课
            pick = rng.choice(n_stu, size=k, replace=False)
            cross = rng.random(k) < np.clip(0.18 * pm[pick, 4], 0.02, 0.75)
            pick = np.unique(np.concatenate([pick, pick[cross]]))[:k]
            k = len(pick)
            gains = pm[pick, 0]
            base_score = rng.normal(74.5, 10.5, size=k) * gains
            # 5% 概率挂科（<60），预警原型更高
            fail_mask = rng.random(k) < np.where(gains < 0.8, 0.22, 0.05)
            base_score[fail_mask] = rng.uniform(30, 59.5, size=int(fail_mask.sum()))
            scores = np.clip(base_score, 0, 100).round(2)
            credit = float(c["credit"])
            sel_at = start + timedelta(days=int(c["course_id"] % 20))
            for j in range(k):
                stu = students[int(pick[j])]
                sid = int(stu["student_id"])
                s = float(scores[j])
                score_rows.append((
                    rid, sid, int(c["course_id"]), c["course_name"],
                    int(c["teacher_id"]), term, s, credit, 1 if s < 60 else 0,
                    (sel_at + timedelta(days=110)).strftime("%Y-%m-%d %H:%M:%S"),
                ))
                sel_rows.append((rid, sid, int(c["course_id"]), term,
                                 sel_at.strftime("%Y-%m-%d %H:%M:%S")))
                rid += 1
                if len(score_rows) >= batch:
                    yield score_rows, sel_rows
                    score_rows, sel_rows = [], []
            if rid > target_rows:
                break
        if rid > target_rows:
            break

    if score_rows or sel_rows:
        yield score_rows, sel_rows


# ------------------------------------------------------------------ 消费流水
def iter_consume(students, target_rows: int, batch: int = 200_000) -> Iterator[list[tuple]]:
    """消费流水：近 365 天，频次按 persona 消费强度。金额 2 位小数（ADR 裁决 Q-D）。"""
    rng = _rng(3)
    pm = persona_matrix(students)
    n = len(students)
    base_per = max(1, target_rows // max(1, n))
    weights = np.array(C.MERCHANT_TYPE_W)
    amounts = {
        "CANTEEN": (6.0, 26.0), "SUPERMARKET": (8.0, 88.0),
        "PRINT": (0.5, 12.0), "OTHER": (3.0, 45.0),
    }
    end = datetime.strptime(C.DATA_AS_OF, "%Y-%m-%d %H:%M:%S")
    rid = 1
    buf: list[tuple] = []
    for i in range(n):
        stu = students[i]
        sid = int(stu["student_id"])
        k = max(1, int(round(base_per * float(pm[i, 1]) * rng.uniform(0.75, 1.25))))
        kinds = rng.choice(len(C.MERCHANT_TYPES), size=k, p=weights)
        offs = rng.integers(0, 365 * 86400, size=k)
        for j in range(k):
            mt = C.MERCHANT_TYPES[int(kinds[j])]
            lo, hi = amounts[mt]
            amt = round(float(rng.uniform(lo, hi)), 2)
            ts = end - timedelta(seconds=int(offs[j]))
            buf.append((rid, sid, amt, f"{mt}-{int(rng.integers(1, 30))}号窗口", mt,
                        ts.strftime("%Y-%m-%d %H:%M:%S"), ts.strftime("%Y-%m-%d %H:%M:%S")))
            rid += 1
            if rid > target_rows:
                break
            if len(buf) >= batch:
                yield buf
                buf = []
        if rid > target_rows:
            break
    if buf:
        yield buf


# ------------------------------------------------------------------ 借阅流水
def iter_borrow(students, target_rows: int, batch: int = 200_000) -> Iterator[list[tuple]]:
    rng = _rng(4)
    pm = persona_matrix(students)
    n = len(students)
    base_per = max(1, target_rows // max(1, n))
    end = datetime.strptime(C.DATA_AS_OF, "%Y-%m-%d %H:%M:%S")
    cats = C.BOOK_CATEGORIES
    rid = 1
    buf: list[tuple] = []
    for i in range(n):
        sid = int(students[i]["student_id"])
        k = max(1, int(round(base_per * float(pm[i, 2]) * rng.uniform(0.8, 1.2))))
        # 书虫型更集中在计算机/文学
        cat_idx = rng.integers(0, len(cats), size=k)
        offs = rng.integers(0, 365 * 86400, size=k)
        for j in range(k):
            borrow_at = end - timedelta(seconds=int(offs[j]))
            keep = int(rng.integers(3, 61))
            back_at = borrow_at + timedelta(days=keep)
            cat = cats[int(cat_idx[j])]
            buf.append((rid, sid, int(rng.integers(1, 200000)),
                        f"{cat}类图书-{int(rng.integers(1, 9999)):04d}", cat,
                        borrow_at.strftime("%Y-%m-%d %H:%M:%S"),
                        back_at.strftime("%Y-%m-%d %H:%M:%S"),
                        borrow_at.strftime("%Y-%m-%d %H:%M:%S")))
            rid += 1
            if rid > target_rows:
                break
            if len(buf) >= batch:
                yield buf
                buf = []
        if rid > target_rows:
            break
    if buf:
        yield buf


# ------------------------------------------------------------------ 图书馆入馆
def iter_lib_gate(students, target_rows: int, batch: int = 200_000) -> Iterator[list[tuple]]:
    rng = _rng(5)
    pm = persona_matrix(students)
    n = len(students)
    base_per = max(1, target_rows // max(1, n))
    end = datetime.strptime(C.DATA_AS_OF, "%Y-%m-%d %H:%M:%S")
    rid = 1
    buf: list[tuple] = []
    for i in range(n):
        sid = int(students[i]["student_id"])
        k = max(1, int(round(base_per * float(pm[i, 3]) * rng.uniform(0.8, 1.2))))
        offs = rng.integers(0, 365 * 86400, size=k)
        for j in range(k):
            ts = end - timedelta(seconds=int(offs[j]))
            buf.append((rid, sid, ts.strftime("%Y-%m-%d %H:%M:%S")))
            rid += 1
            if rid > target_rows:
                break
            if len(buf) >= batch:
                yield buf
                buf = []
        if rid > target_rows:
            break
    if buf:
        yield buf


# ------------------------------------------------------------------ 社团成员 / 宿舍分配 / 荣誉
def build_club_member(students, clubs, target_rows: int) -> list[tuple]:
    """(club_id, student_id) 唯一；人均成员数 = target_rows / 学生数。"""
    rng = _rng(6)
    pm = persona_matrix(students)
    n = len(students)
    lan = target_rows / max(1, n)
    rows: list[tuple] = []
    rid = 1
    for i in range(n):
        sid = int(students[i]["student_id"])
        k = int(rng.poisson(max(0.05, lan * float(pm[i, 5]))))
        if k == 0:
            continue
        picked = rng.choice(len(clubs), size=min(k, len(clubs)), replace=False)
        for j, ci in enumerate(picked):
            c = clubs[int(ci)]
            role = "LEADER" if (j == 0 and rng.random() < 0.12) else "MEMBER"
            join_at = (datetime(2022, 9, 1) + timedelta(days=int(rng.integers(0, 1200)))).strftime("%Y-%m-%d")
            rows.append((rid, int(c["club_id"]), sid, role, join_at))
            rid += 1
            if rid > target_rows:
                return rows
    return rows


def build_dorm_assign(students, dorms, target_rows: int) -> list[tuple]:
    """student_id 唯一；按性别分楼栋，床位容量 4 人/间。"""
    rng = _rng(7)
    male = [d for d in dorms if d["gender"] == 1]
    female = [d for d in dorms if d["gender"] == 2]
    rows: list[tuple] = []
    occ: dict[int, int] = {}
    rid = 1
    for s in students:
        pool = male if s["gender"] == 1 else female
        # 轮转 + 少量随机，保证同班/同院系相对聚集
        idx = (rid * 7) % len(pool)
        for _ in range(50):
            d = pool[idx]
            if occ.get(d["dorm_id"], 0) < d["capacity"]:
                break
            idx = (idx + 1) % len(pool)
        d = pool[idx]
        occ[d["dorm_id"]] = occ.get(d["dorm_id"], 0) + 1
        since = f'{s["enroll_year"]}-09-05'
        rows.append((rid, s["student_id"], d["dorm_id"], since))
        rid += 1
        if rid > target_rows:
            break
    return rows


def build_honor(students, target_rows: int) -> list[tuple]:
    """竞赛荣誉：预警型学生不产出荣誉，其余按学业强度加权。"""
    rng = _rng(8)
    pm = persona_matrix(students)
    n = len(students)
    # 用泊松采样代替 round(per)：per<0.5 时 round 会把中小规模档位抹成 0 行
    eligible = max(1, int((pm[:, 0] >= 0.8).sum()))
    lam = target_rows / eligible
    names = ["全国大学生数学建模竞赛", "ACM-ICPC 程序设计竞赛", "蓝桥杯",
             "互联网+创新创业大赛", "挑战杯", "大学生英语竞赛",
             "智能车竞赛", "数学竞赛", "电子设计竞赛", "人工智能应用大赛"]
    rows: list[tuple] = []
    rid = 1
    for i in range(n):
        if pm[i, 0] < 0.8:
            continue
        k = int(rng.poisson(max(0.05, lam * float(pm[i, 0]) / 1.0)))
        for _ in range(k):
            lvl = C.HONOR_LEVELS[int(rng.choice(len(C.HONOR_LEVELS), p=C.HONOR_LEVEL_W))]
            rows.append((rid, int(students[i]["student_id"]),
                         names[int(rng.integers(0, len(names)))], lvl,
                         (datetime(2023, 1, 1) + timedelta(days=int(rng.integers(0, 1400)))).strftime("%Y-%m-%d")))
            rid += 1
            if rid > target_rows:
                return rows
    return rows
