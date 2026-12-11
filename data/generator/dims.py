# -*- coding: utf-8 -*-
"""维度数据构造：院系 / 专业 / 班级 / 教师 / 课程 / 社团 / 宿舍。

全部为确定性构造 + (SEED, 模块名) 派生的独立随机流，保证可复现。
"""
from __future__ import annotations

import random
from datetime import date, timedelta
from typing import Any

import gen_config as C

# ------------------------------------------------------------------ 真实感语料
DEPT_NAMES = [
    ("计算机科学与技术学院", "CS", "工科"),
    ("软件工程学院", "SE", "工科"),
    ("信息与通信工程学院", "ICE", "工科"),
    ("数学与统计学院", "MATH", "理科"),
    ("物理与电子工程学院", "PHY", "理科"),
    ("经济管理学院", "EM", "经管"),
    ("外国语学院", "FL", "文科"),
    ("文学与新闻传播学院", "LIT", "文科"),
    ("机械与电气工程学院", "ME", "工科"),
    ("化学与化工学院", "CHEM", "理科"),
    ("艺术设计学院", "ART", "艺术"),
    ("马克思主义学院", "MARX", "文科"),
]

MAJOR_NAMES = {
    "CS": ["计算机科学与技术", "人工智能", "数据科学与大数据技术", "网络工程"],
    "SE": ["软件工程", "物联网工程", "区块链工程"],
    "ICE": ["通信工程", "电子信息工程", "信息安全"],
    "MATH": ["数学与应用数学", "统计学", "信息与计算科学"],
    "PHY": ["物理学", "应用物理学", "光电信息科学与工程"],
    "EM": ["工商管理", "会计学", "金融学", "市场营销", "物流管理"],
    "FL": ["英语", "日语", "翻译"],
    "LIT": ["汉语言文学", "新闻学", "广告学"],
    "ME": ["机械设计制造及其自动化", "电气工程及其自动化", "车辆工程"],
    "CHEM": ["化学", "应用化学", "材料化学"],
    "ART": ["视觉传达设计", "环境设计", "数字媒体艺术"],
    "MARX": ["思想政治教育"],
}

COURSE_SUFFIX = [
    ("高等数学", "必修"), ("线性代数", "必修"), ("概率论与数理统计", "必修"),
    ("大学英语", "必修"), ("大学物理", "必修"), ("程序设计基础", "必修"),
    ("数据结构", "必修"), ("操作系统", "必修"), ("计算机网络", "必修"),
    ("数据库系统原理", "必修"), ("软件工程导论", "必修"), ("算法设计与分析", "必修"),
    ("机器学习", "选修"), ("深度学习", "选修"), ("自然语言处理", "选修"),
    ("大数据技术原理", "选修"), ("分布式系统", "选修"), ("云计算导论", "选修"),
    ("Python 数据分析", "选修"), ("Web 前端开发", "选修"),
    ("中国近现代史纲要", "公选"), ("马克思主义基本原理", "公选"),
    ("大学体育", "公选"), ("创新创业基础", "公选"), ("艺术鉴赏", "公选"),
    ("心理健康教育", "公选"), ("形势与政策", "公选"), ("劳动教育", "公选"),
]

SURNAME = "赵钱孙李周吴郑王冯陈褚卫蒋沈韩杨朱秦尤许何吕施张孔曹严华金魏陶姜戚谢邹喻柏水窦章云苏潘葛奚范彭郎鲁韦昌马苗凤花方俞任袁柳"
GIVEN = "伟芳娜秀敏静丽强磊军洋勇艳杰涛明超秀霞平刚桂英华志强建华文博宇轩浩然子涵雨欣梓萱佳怡思远嘉怡俊杰"

CLUB_NAMES = [
    ("ACM 程序设计协会", "学术"), ("数学建模协会", "学术"), ("人工智能研究社", "科技"),
    ("机器人俱乐部", "科技"), ("开源软件社", "科技"), ("篮球协会", "体育"),
    ("足球协会", "体育"), ("羽毛球协会", "体育"), ("乒乓球协会", "体育"),
    ("跑步俱乐部", "体育"), ("街舞社", "文艺"), ("合唱团", "文艺"),
    ("话剧社", "文艺"), ("摄影协会", "文艺"), ("书法协会", "文艺"),
    ("青年志愿者协会", "公益"), ("环保公益社", "公益"), ("支教服务队", "公益"),
    ("辩论队", "学术"), ("模拟联合国", "学术"),
]


def _rng(tag: str) -> random.Random:
    """派生独立随机流：同一 tag 恒等，互不干扰，保证可复现。"""
    return random.Random(f"{C.SEED}:{tag}")


def build_dept() -> list[dict[str, Any]]:
    rows = []
    for i, (name, code, ctype) in enumerate(DEPT_NAMES, start=1):
        rows.append({
            "dept_id": i, "dept_name": name, "dept_code": code, "college_type": ctype,
        })
    return rows


def build_major(depts: list[dict[str, Any]]) -> list[dict[str, Any]]:
    rows, mid = [], 1
    for d in depts:
        for mname in MAJOR_NAMES.get(d["dept_code"], []):
            rows.append({
                "major_id": mid, "major_name": mname, "dept_id": d["dept_id"],
                "major_code": f'{d["dept_code"]}{mid:03d}',
            })
            mid += 1
    # 补足到 MAJOR_TOTAL
    while len(rows) < C.MAJOR_TOTAL:
        d = depts[len(rows) % len(depts)]
        rows.append({
            "major_id": mid, "major_name": f'{d["dept_name"][:2]}实验班{mid}',
            "dept_id": d["dept_id"], "major_code": f'{d["dept_code"]}{mid:03d}',
        })
        mid += 1
    return rows[: C.MAJOR_TOTAL]


def build_class(depts, majors, teachers) -> list[dict[str, Any]]:
    """班级：每专业每年级 1~2 个班；counselor_id 为辅导员（Q-C2 数据范围核心）。"""
    rng = _rng("class")
    counselors = [t for t in teachers if t["title"] in ("讲师", "副教授")]
    if not counselors:
        counselors = teachers
    rows, cid = [], 1
    for m in majors:
        for grade in range(2022, 2022 + C.GRADE_TOTAL):
            for k in range(rng.choice([1, 1, 2])):
                rows.append({
                    "class_id": cid,
                    "class_name": f'{m["major_name"][:6]}{grade}级{k + 1}班',
                    "dept_id": m["dept_id"],
                    "grade": grade,
                    "counselor_id": counselors[(cid * 7) % len(counselors)]["teacher_id"],
                    "student_count": 0,   # 由生成器回填
                })
                cid += 1
    return rows


def build_teacher() -> list[dict[str, Any]]:
    rng = _rng("teacher")
    titles = ["教授", "副教授", "讲师", "助教"]
    title_w = [0.15, 0.30, 0.40, 0.15]
    rows = []
    for i in range(1, C.TEACHER_TOTAL + 1):
        name = rng.choice(SURNAME) + rng.choice(GIVEN) + (rng.choice(GIVEN) if rng.random() < 0.35 else "")
        rows.append({
            "teacher_id": 10001 + i,
            "name": name,
            "dept_id": (i % C.DEPT_TOTAL) + 1,
            "title": rng.choices(titles, title_w)[0],
            "email": f"t{10001 + i}@campus.edu.cn",
            "avatar_url": f"/avatar/teacher/{10001 + i}.png",
        })
    return rows


def build_course(depts, teachers) -> list[dict[str, Any]]:
    """课程 3000 门：名称在 28 个基础课名上派生，保证 course_id 连续。"""
    rng = _rng("course")
    rows = []
    for i in range(1, C.COURSE_TOTAL + 1):
        base_name, ctype = COURSE_SUFFIX[(i - 1) % len(COURSE_SUFFIX)]
        d = depts[(i * 3) % len(depts)]
        # 只有前 28 门用原课名，其余加院系/序号后缀形成「同一课名的多开」现象
        name = base_name if i <= len(COURSE_SUFFIX) else f"{base_name}({d['dept_code']}{i % 90 + 10})"
        t = teachers[(i * 11) % len(teachers)]
        rows.append({
            "course_id": i,
            "course_name": name,
            "dept_id": d["dept_id"],
            "credit": float(rng.choice([1.0, 1.5, 2.0, 2.5, 3.0, 3.5, 4.0])),
            "course_type": ctype,
            "term": C.TERMS[(i - 1) % len(C.TERMS)],
            "teacher_id": t["teacher_id"],
            "capacity": rng.choice([60, 80, 100, 120, 150, 200]),
            "enrolled": 0,   # 回填
        })
    return rows


def build_club(depts) -> list[dict[str, Any]]:
    rng = _rng("club")
    rows = []
    for i in range(1, C.CLUB_TOTAL + 1):
        base = CLUB_NAMES[(i - 1) % len(CLUB_NAMES)]
        name = base[0] if i <= len(CLUB_NAMES) else f"{base[0]}（{i}）"
        rows.append({
            "club_id": i,
            "club_name": name,
            "category": base[1],
            "dept_id": ((i * 5) % C.DEPT_TOTAL) + 1,
            "founded_at": (date(2010, 1, 1) + timedelta(days=rng.randint(0, 5000))).isoformat(),
            "member_count": 0,   # 回填
        })
    return rows


def build_dorm() -> list[dict[str, Any]]:
    """宿舍 5000 间：20 栋 × 250 间，性别按楼栋划分。"""
    rows = []
    for i in range(1, C.DORM_TOTAL + 1):
        building_idx = (i - 1) // 250
        room_no = (i - 1) % 250
        rows.append({
            "dorm_id": i,
            "building": f"{building_idx + 1}号楼",
            "room": f"{room_no // 25 + 1}{room_no % 25 + 1:02d}",
            "capacity": 4,
            "gender": 1 if building_idx < 10 else 2,   # 1=男 2=女（前10栋男寝）
        })
    return rows
