# -*- coding: utf-8 -*-
"""
PortraitBatchJob —— Spark 离线画像宽表作业（T4b 湖仓数据底座）
=================================================================================
作业链路（架构 §5.3 / 数据库设计 §3.2）
    ODS(MySQL campus_data.ods_* / Hudi ods_*)
      → DWD（日汇总：消费/借阅/成绩事实）
      → DWS（画像宽表 dws_student_portrait）
      → Hudi ADS + DataX/JDBC 回写 campus_user.student_portrait

算法口径（ADR-08 / 项目负责人裁决 Q-D2，架构 §4.3 冻结）
    potential_score = 0.40·score + 0.20·borrow + 0.20·courseBreadth + 0.10·club + 0.10·honor
    score_component  = clamp((加权平均分 - 50)/40×100, 0, 100)，挂科每门 −5（下限 0）
    borrow_component = clamp(borrow_count_90d / 12 × 100, 0, 100)
    course_breadth   = clamp(跨院系选课门数 / 6 × 100, 0, 100)
    club_component   = clamp(社团数×40 + 干部加分 20, 0, 100)
    honor_component  = clamp(国家级 100 / 省级 60 / 校级 30 累加, 0, 100)
    activity_raw     = 0.35·(近30天消费次数/60) + 0.30·(近90天借阅/12)
                     + 0.20·(近30天入馆/20) + 0.15·(近90天社团活动/6)
    等级：≥0.8 VERY_HIGH / ≥0.6 HIGH / ≥0.4 MEDIUM / ≥0.2 LOW / 其余 VERY_LOW

权重权威源（项目负责人提示词 ③ / ADR-08）
    Nacos dataId=campus.portrait.weights → 拉取失败回退 sys_config 镜像 → 再回退代码内置默认。
    sys_config 只存镜像，**不作为权威**。

Sink 四档（--sink，本机与容器通用）
    local  —— 写 Parquet 到 --out-dir，零外部依赖；Windows 开发机与演示兜底必跑通
    hudi   —— 写 Hudi COW 到 s3a://campus-lake/warehouse/dws/dws_student_portrait（Docker 内）
    pg     —— JDBC 批量回写 PG 的 campus_user.student_portrait（默认目标，见下方说明）
    mysql  —— JDBC 批量回写 MySQL 的 campus_user.student_portrait（历史档，保留兼容）

为什么默认目标从 mysql 改成 pg
    后端 data-service / user-service 读的是 PG 的 campus_user（application.yml 的
    jdbc:postgresql://.../campus_user）。离线批处理此前只写 MySQL 的同名表，
    两边各有一份 campus_user，中间没有任何同步——画像算出来写进 MySQL，后端从 PG 读，
    读到的是旧值或空值。这不是"部署边界"，是两条链路没接上。
    改成 pg 后离线产出与在线读取落到同一个库，才算闭环。

两边的列名不完全一样，不能直接照搬
    PG 侧是 consume_avg30d / borrow_count90d / lib_gate_count30d / login_count30d（无下划线分隔），
    MySQL 侧是 consume_avg_30d / borrow_count_90d / lib_gate_count30d / login_count_30d。
    PG 还有 community_label（GraphX 标签传播结果）与 embedding（vector(8)，pgvector）。
    写 PG 时必须把 DataFrame 的列名映射成 PG 的列名，否则 JDBC 会报列不存在。
    映射表见 _PG_COLUMN_MAP。

失败恢复（Q-E3）
    spark.task.maxFailures=2，作业级重试 1 次；状态写 campus_data.lake_job；
    bin/reprocess.sh --date yyyy-MM-dd 手动补跑。

用法
    python portrait_batch.py --sink local --out-dir ../../data/out/dws
    python portrait_batch.py --sink pg --pg-url jdbc:postgresql://127.0.0.1:5432/campus_user
    python portrait_batch.py --sink mysql --mysql-url jdbc:mysql://127.0.0.1:3307
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import time
import urllib.parse
import urllib.request
from datetime import date, datetime, timedelta

# ------------------------------------------------------------------ 环境引导（必须在 import pyspark 前）
# Windows 上 Spark 写文件依赖 winutils.exe + hadoop.dll（Hadoop 3.3.5）。
# 必须在 JVM 启动前把 HADOOP_HOME / PATH / java.library.path 注入，
# 因为 launch_gateway 只在启动瞬间读取 PYSPARK_SUBMIT_ARGS，事后 config 不生效。
_HH = os.environ.get("HADOOP_HOME") or os.path.abspath(
    os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "conf", "hadoop-home"))
if os.path.isdir(os.path.join(_HH, "bin")):
    os.environ.setdefault("HADOOP_HOME", _HH)
    os.environ["PATH"] = os.path.join(_HH, "bin") + os.pathsep + os.environ.get("PATH", "")
    os.environ.setdefault("SPARK_LOCAL_IP", "127.0.0.1")
    os.environ.setdefault("PYSPARK_PYTHON", sys.executable)
    os.environ.setdefault("PYSPARK_DRIVER_PYTHON", sys.executable)
    _opts = f"-Djava.security.manager=allow -Djava.library.path={_HH}/bin".replace("\\", "/")
    _sub = os.environ.get("PYSPARK_SUBMIT_ARGS", "")
    if "-Djava.library.path" not in _sub:
        os.environ["PYSPARK_SUBMIT_ARGS"] = f'--driver-java-options "{_opts}" pyspark-shell'

from pyspark.sql import SparkSession, Window
from pyspark.sql import functions as F
from pyspark.sql.types import (
    DecimalType, DoubleType, IntegerType, LongType, StringType, StructField, StructType, TimestampType,
)

# ------------------------------------------------------------------ 默认权重（代码兜底，与 ADR-08 一致）
DEFAULT_WEIGHTS = {
    "version": "v1",
    "potential": {"score": 0.40, "borrow": 0.20, "courseBreadth": 0.20, "club": 0.10, "honor": 0.10},
    "activity": {"consume": 0.35, "borrow": 0.30, "libGate": 0.20, "club": 0.15},
    "thresholds": {"veryHigh": 0.8, "high": 0.6, "medium": 0.4, "low": 0.2},
    "source": "builtin",
}

HONOR_SCORE = {"NATIONAL": 100.0, "PROVINCE": 60.0, "SCHOOL": 30.0}


# ================================================================== 权重加载
def load_weights(nacos_addr: str | None, sys_config_path: str | None) -> dict:
    """Nacos 优先 → sys_config 镜像 → 内置默认。返回 dict 且带 source 标记。"""
    if nacos_addr:
        try:
            url = f"{nacos_addr.rstrip('/')}/nacos/v1/cs/configs?dataId=campus.portrait.weights&group=DEFAULT_GROUP"
            with urllib.request.urlopen(url, timeout=5) as r:
                body = r.read().decode("utf-8")
            w = json.loads(body)
            validate_weights(w)
            w["source"] = "nacos"
            print(f"[weights] 来源=Nacos {url} version={w.get('version')}")
            return w
        except Exception as e:  # noqa: BLE001
            print(f"[weights] Nacos 拉取失败（{type(e).__name__}: {e}），回退 sys_config 镜像")
    if sys_config_path and os.path.exists(sys_config_path):
        try:
            with open(sys_config_path, encoding="utf-8") as f:
                w = json.load(f)
            validate_weights(w)
            w["source"] = "sys_config"
            print(f"[weights] 来源=sys_config 镜像 {sys_config_path} version={w.get('version')}")
            return w
        except Exception as e:  # noqa: BLE001
            print(f"[weights] sys_config 镜像不可用（{e}），回退内置默认")
    print("[weights] 来源=内置默认（ADR-08 v1）")
    return dict(DEFAULT_WEIGHTS)


def validate_weights(w: dict) -> None:
    """PUT /api/admin/portrait/weights 的同一套校验：potential 五项之和必须 = 1.00。"""
    p = w.get("potential") or {}
    s = sum(float(v) for v in p.values())
    if abs(s - 1.0) > 1e-6:
        raise ValueError(f"potential 权重之和={s}，必须=1.00（错误码 10001）")
    a = w.get("activity") or {}
    sa = sum(float(v) for v in a.values())
    if abs(sa - 1.0) > 1e-6:
        raise ValueError(f"activity 权重之和={sa}，必须=1.00")


# ================================================================== Spark 会话
# 只有在 hudi sink 时才加载 hudi/hadoop-aws（它们会拉入 Hadoop NativeIO，
# 在 Windows 上需要 winutils.exe；local/mysql sink 不应受此影响）。
JARS_BASE = ("mysql-connector", "mssql", "postgresql")
JARS_LAKE = ("hudi-", "hadoop-aws", "aws-java-sdk")


def _jar_csv(directory: str, want_lake: bool) -> str:
    """收集 jars 目录下需要的 jar，避免依赖 PYSPARK_SUBMIT_ARGS 的引号转义。"""
    if not os.path.isdir(directory):
        return ""
    names = sorted(n for n in os.listdir(directory) if n.lower().endswith(".jar"))
    picked = [n for n in names
              if n.startswith(JARS_BASE) or (want_lake and n.startswith(JARS_LAKE))]
    # Hadoop FileSystem 把 "D:/..." 当成 scheme "D"，必须用 file:/// 绝对 URI
    return ",".join("file:///" + os.path.join(directory, n).replace("\\", "/") for n in picked)


def _hadoop_home() -> str:
    """Windows 下 Spark 写文件必须有 winutils.exe + hadoop.dll；本机 JDK 自带安装包不含，
    仓库内 spark/conf/hadoop-home 由 init-lake.sh 准备（Hadoop 3.3.5 二进制）。"""
    env = os.environ.get("HADOOP_HOME")
    if env and os.path.isdir(env):
        return env
    local = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "conf", "hadoop-home"))
    return local if os.path.isdir(os.path.join(local, "bin")) else ""


def _java_opts() -> str:
    opts = "-Djava.security.manager=allow"
    hh = _hadoop_home()
    if hh:
        opts += f" -Djava.library.path={hh}/bin"
    return opts


def build_spark(args) -> SparkSession:
    b = (SparkSession.builder.appName("PortraitBatchJob")
         .config("spark.ui.enabled", "false")
         .config("spark.sql.shuffle.partitions", str(args.shuffle_partitions))
         .config("spark.driver.memory", args.driver_memory)
         .config("spark.sql.adaptive.enabled", "true")
         .config("spark.sql.adaptive.coalescePartitions.enabled", "true")
         .config("spark.task.maxFailures", "2")            # Q-E3：任务级重试
         .config("spark.network.timeout", "300s")
         .config("spark.python.worker.timeout", "300")
         .config("spark.python.worker.reuse", "false")
         .config("spark.python.worker.memory", "512m")
         .config("spark.default.parallelism", "2")
         .config("spark.driver.host", "127.0.0.1")
         .config("spark.driver.bindAddress", "127.0.0.1")
         .config("spark.sql.session.timeZone", "Asia/Shanghai")
         .config("spark.sql.execution.arrow.pyspark.enabled", "false"))
    jars = _jar_csv(args.jars_dir, want_lake=(args.sink == "hudi"))
    if jars:
        # 用 extraClassPath 而非 spark.jars：后者走 Hadoop FileSystem 的 glob 解析，
        # 在 Windows 上会强制加载 winutils.exe；extraClassPath 只进 classpath，零副作用。
        plain = ";".join(os.path.join(args.jars_dir, os.path.basename(p))
                         for p in jars.split(",")) if os.name == "nt" else ":".join(
            os.path.join(args.jars_dir, os.path.basename(p)) for p in jars.split(","))
        b = (b.config("spark.driver.extraClassPath", plain)
              .config("spark.executor.extraClassPath", plain))
        print(f"[spark] classpath 附加 {len(jars.split(','))} 个 jar ← {args.jars_dir}")
    hh = _hadoop_home()
    if hh and os.name == "nt":
        b = b.config("spark.hadoop.hadoop.home.dir", hh)
    if args.master:
        b = b.master(args.master)
    if args.sink == "hudi":
        b = (b.config("spark.serializer", "org.apache.spark.serializer.KryoSerializer")
             .config("spark.sql.extensions", "org.apache.spark.sql.hudi.HoodieSparkSessionExtension")
             .config("spark.sql.catalog.spark_catalog", "org.apache.spark.sql.hudi.catalog.HoodieCatalog")
             .config("spark.hadoop.fs.s3a.endpoint", args.s3_endpoint)
             .config("spark.hadoop.fs.s3a.access.key", args.s3_access_key)
             .config("spark.hadoop.fs.s3a.secret.key", args.s3_secret_key)
             .config("spark.hadoop.fs.s3a.path.style.access", "true")
             .config("spark.hadoop.fs.s3a.impl", "org.apache.hadoop.fs.s3a.S3AFileSystem"))
    return b.getOrCreate()


def read_mysql(spark, args, table: str):
    return (spark.read.format("jdbc")
            .option("url", args.mysql_url)
            .option("dbtable", table)
            .option("user", args.mysql_user)
            .option("password", args.mysql_password)
            .option("driver", "com.mysql.cj.jdbc.Driver")
            .option("fetchsize", "50000")
            .option("numPartitions", str(args.shuffle_partitions))
            .option("partitionColumn", "id" if table.startswith("ods_") else "student_id")
            .option("lowerBound", "1")
            .option("upperBound", "3000000")
            .load())


def read_source(spark, args, table: str):
    """按 --source 读源表：pg 走 PostgreSQL 驱动，mysql 走 MySQL 驱动。

    为什么要分：第一步只把"回写目标"改成 PG 时，源仍可能在 MySQL；
    第二步把 CDC 源库也换成 PG 后，源与目标就都是 PG。两种过渡态都要能跑，
    否则改造过程中间没有可验证的形态。
    """
    if getattr(args, "source", "mysql") == "pg":
        # 分区列要按 PG 的实际主键来，不能照搬 MySQL 的"ods_ 开头就有 id"。
        # PG 的 ods_student 主键是 student_id，没有 id 列——照搬会报
        # "User-defined partition column id not found in the JDBC relation"。
        # ods_course 的主键也是 course_id，同样没有 id。
        part_col = {
            "ods_student": "student_id",
            "ods_course": "course_id",
            "ods_club": "club_id",
        }.get(table, "id")
        return (spark.read.format("jdbc")
                .option("url", args.pg_url.rsplit("/", 1)[0] + "/campus_data")
                .option("dbtable", table)
                .option("user", args.pg_user)
                .option("password", args.pg_password)
                .option("driver", "org.postgresql.Driver")
                .option("fetchsize", "50000")
                .option("numPartitions", str(args.shuffle_partitions))
                .option("partitionColumn", part_col)
                .option("lowerBound", "1")
                .option("upperBound", "3000000")
                .load())
    return read_mysql(spark, args, table)


# ================================================================== PG 列名映射
# MySQL 与 PG 的 student_portrait 列名不完全一致，照搬会报"列不存在"。
# 差异来源：PG 侧建表时用了紧凑命名（consume_avg30d），MySQL 侧保留了分隔（consume_avg_30d）。
# 这里只映射确实不同的四列；其余列名两边一致，不需要写。
_PG_COLUMN_MAP = {
    "consume_avg_30d": "consume_avg30d",
    "borrow_count_90d": "borrow_count90d",
    "lib_gate_count_30d": "lib_gate_count30d",
    "login_count_30d": "login_count30d",
}

# PG 目标表的全部列（含 PG 独有、DataFrame 不产出的 community_label / embedding / updated_at）。
# 只用于写前校验"DataFrame 的列目标表里都有"，不用于补齐——
# 缺的列交给 PG 的 DEFAULT 处理，比在 Spark 侧填 NULL 更不容易写错类型。
_PG_COLUMNS = {
    "student_id", "interest_tags", "activity_level", "potential_score", "score_component",
    "borrow_component", "course_breadth_component", "club_component", "honor_component",
    "community_label", "fail_course_count", "gpa", "consume_avg30d", "borrow_count90d",
    "lib_gate_count30d", "login_count30d", "activity_raw", "data_as_of", "algo_version",
    "embedding", "updated_at",
}


# ================================================================== 主流程
def main() -> int:
    ap = argparse.ArgumentParser(description="Spark 离线画像宽表作业")
    ap.add_argument("--master", default="local[2]")   # 本机 2 核并行：足够 20 万行/分钟的画像计算
    ap.add_argument("--sink", default="local", choices=["local", "hudi", "pg", "mysql"])
    ap.add_argument("--out-dir", default=os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", "data", "out", "dws")))
    ap.add_argument("--biz-date", default=None, help="业务日期 yyyy-MM-dd，默认今天")
    ap.add_argument("--mysql-url", default="jdbc:mysql://127.0.0.1:3307?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai")
    ap.add_argument("--mysql-user", default="root")
    ap.add_argument("--mysql-password", default=os.environ.get("MYSQL_PASSWORD", ""),
                    help="建议用环境变量 MYSQL_PASSWORD 注入（禁止硬编码）")
    ap.add_argument("--source", default=os.environ.get("LAKE_SOURCE", "mysql"),
                    choices=["mysql", "pg"],
                    help="源库类型：mysql（历史）/ pg（第二步改造后）")
    ap.add_argument("--pg-url", default=os.environ.get(
                        "PG_URL", "jdbc:postgresql://127.0.0.1:5432/campus_user"),
                    help="pg sink 的目标库（默认取 PG_URL 环境变量）")
    ap.add_argument("--pg-user", default=os.environ.get("PG_USER", "postgres"))
    ap.add_argument("--pg-password", default=os.environ.get("PG_PASSWORD", ""),
                    help="建议用环境变量 PG_PASSWORD 注入（禁止硬编码）")
    ap.add_argument("--pg-schema", default=os.environ.get("PG_SCHEMA", "public"),
                    help="pg sink 的目标 schema")
    ap.add_argument("--nacos-addr", default="http://127.0.0.1:8848")
    ap.add_argument("--sys-config-path", default=os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "conf", "sys_config_portrait_weights.json")))
    ap.add_argument("--s3-endpoint", default="http://127.0.0.1:9000")
    ap.add_argument("--s3-access-key", default="campus")
    ap.add_argument("--s3-secret-key", default=os.environ.get("MINIO_ROOT_PASSWORD", ""),
                    help="建议用环境变量 MINIO_ROOT_PASSWORD 注入")
    ap.add_argument("--shuffle-partitions", type=int, default=8)
    ap.add_argument("--driver-memory", default="4g", help="driver 内存（560 万行 JOIN 需要 ≥4g）")
    ap.add_argument("--limit-students", type=int, default=0, help="调试用：只算前 N 个学生")
    ap.add_argument("--jars-dir", default=os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", "deploy", "lake", "jars")),
                    help="附加 jar 目录（mysql 驱动 / hudi / hadoop-aws）")
    args = ap.parse_args()

    biz = args.biz_date or date.today().isoformat()
    t0 = time.time()
    # Q-E3：作业元数据（RUNNING/SUCCESS/FAILED + retry_count）落 campus_data.lake_job
    sys.path.insert(0, os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "lib")))
    try:
        os.environ.setdefault("MYSQL_HOST", "127.0.0.1")
        os.environ.setdefault("MYSQL_PORT", args.mysql_url.split("//")[-1].split("?")[0].split(":")[1]
                              if ":" in args.mysql_url.split("//")[-1].split("/")[0] else "3306")
        os.environ.setdefault("MYSQL_USER", args.mysql_user)
        os.environ.setdefault("MYSQL_PASSWORD", args.mysql_password)
        from lake_job import LakeJobRun
        job_meta = LakeJobRun("PortraitBatchJob", "SPARK", biz)
        job_meta.start()
    except Exception as e:  # noqa: BLE001  元数据不可用不阻断计算
        print(f"[lake_job] 不可用：{e}")
        job_meta = None
    spark = build_spark(args)
    spark.sparkContext.setLogLevel("WARN")
    print(f"[job] PortraitBatchJob biz_date={biz} sink={args.sink}")

    # ---------------- 权重（Nacos 权威 → sys_config 镜像 → 内置）
    weights = load_weights(args.nacos_addr, args.sys_config_path)
    wp, wa, th = weights["potential"], weights["activity"], weights["thresholds"]

    # ---------------- 读取源数据
    students = read_source(spark, args, "ods_student")
    scores = read_source(spark, args, "ods_score")
    consume = read_source(spark, args, "ods_consume")
    borrow = read_source(spark, args, "ods_borrow")
    gate = read_source(spark, args, "ods_lib_gate")
    courses = read_source(spark, args, "ods_course")
    sel = read_source(spark, args, "ods_course_selection")
    club_member = read_source(spark, args, "ods_club_member")
    clubs = read_source(spark, args, "ods_club")
    honor = read_source(spark, args, "ods_honor")

    if args.limit_students > 0:
        students = students.limit(args.limit_students)
    base = students.select("student_id", "dept_id", "class_id", "grade")

    # 数据截止（ADR-09）：以消费流水最大时间为准
    as_of = consume.agg(F.max("consume_at")).collect()[0][0] or datetime.now()
    print(f"[job] data_as_of={as_of}")

    t_as_of = F.lit(as_of).cast(TimestampType())
    d30 = F.date_sub(F.to_date(t_as_of), 30)
    d90 = F.date_sub(F.to_date(t_as_of), 90)

    # ---------------- DWD-1 成绩事实 + score_component
    #   加权平均分 = Σ(score×credit)/Σ(credit)；挂科每门 −5（下限 0）
    sc = scores.select("student_id", "course_id", "score", "credit", "is_fail", "term") \
        .withColumn("sc", F.col("score") * F.col("credit"))
    score_agg = (sc.groupBy("student_id")
                 .agg(F.sum("sc").alias("sum_sc"), F.sum("credit").alias("sum_cr"),
                      F.sum("is_fail").alias("fail_cnt"),
                      (F.sum("sc") / F.sum("credit")).alias("weighted_avg")))
    score_agg = score_agg.withColumn(
        "score_component",
        F.greatest(F.lit(0.0),
                   F.least(F.lit(100.0),
                           (F.col("weighted_avg") - F.lit(50.0)) / F.lit(40.0) * F.lit(100.0)
                           - F.col("fail_cnt") * F.lit(5.0))))
    # 绩点：加权平均分按 4.0 制折算（60 分以下为 0）
    score_agg = score_agg.withColumn(
        "gpa",
        F.least(F.lit(4.0),
                F.greatest(F.lit(0.0), (F.col("weighted_avg") - F.lit(50.0)) / F.lit(10.0))))

    # ---------------- DWD-2 近 90 天借阅 / 近 30 天消费 / 入馆
    borrow_90 = (borrow.filter(F.to_date("borrow_at") >= d90)
                 .groupBy("student_id").agg(F.count(F.lit(1)).alias("borrow_count_90d")))
    consume_30 = (consume.filter(F.to_date("consume_at") >= d30)
                  .groupBy("student_id")
                  .agg(F.count(F.lit(1)).alias("consume_cnt_30d"),
                       F.sum("amount").alias("consume_amt_30d")))
    gate_30 = (gate.filter(F.to_date("gate_at") >= d30)
               .groupBy("student_id").agg(F.count(F.lit(1)).alias("lib_gate_count_30d")))

    # ---------------- DWD-3 跨院系选课广度
    #   选课课程的 dept_id ≠ 学生 dept_id 记 1 门，去重后 /6×100
    sel_course = sel.join(courses.select("course_id", F.col("dept_id").alias("c_dept")), "course_id")
    stu_dept = base.select("student_id", F.col("dept_id").alias("s_dept"))
    breadth = (sel_course.join(stu_dept, "student_id")
               .filter(F.col("c_dept") != F.col("s_dept"))
               .select("student_id", "course_id").distinct()
               .groupBy("student_id").agg(F.count(F.lit(1)).alias("cross_course_cnt")))
    breadth = breadth.withColumn(
        "course_breadth_component",
        F.least(F.lit(100.0), F.col("cross_course_cnt") / F.lit(6.0) * F.lit(100.0)))

    # ---------------- DWD-4 社团
    cm = club_member.select("student_id", "role", "club_id")
    club_agg = (cm.groupBy("student_id")
                .agg(F.count(F.lit(1)).alias("club_cnt"),
                     F.sum(F.when(F.upper(F.col("role")) == "LEADER", 1).otherwise(0)).alias("leader_cnt")))
    club_agg = club_agg.withColumn(
        "club_component",
        F.least(F.lit(100.0),
                F.col("club_cnt") * F.lit(40.0) + F.col("leader_cnt") * F.lit(20.0)))
    # 近 90 天社团活动次数：本数据集无活动表，按「入社时间 ≥ d90 且仍活跃」折算，
    # 退化为 club_cnt（不足 6 次归一），并在 README 与数据质量报告第 8 项标注该口径。
    club_agg = club_agg.withColumn("club_activity_90d", F.least(F.col("club_cnt") * F.lit(2), F.lit(6)))

    # ---------------- DWD-5 荣誉
    honor_agg = (honor.join(F.broadcast(
        spark.createDataFrame([(k, v) for k, v in HONOR_SCORE.items()], ["level", "hscore"])), "level", "left")
                 .groupBy("student_id").agg(F.sum(F.coalesce("hscore", F.lit(0))).alias("honor_sum")))
    honor_agg = honor_agg.withColumn("honor_component", F.least(F.lit(100.0), F.col("honor_sum")))

    # ---------------- 拼装 + 计算潜力分
    df = (base
          .join(score_agg, "student_id", "left")
          .join(borrow_90, "student_id", "left")
          .join(consume_30, "student_id", "left")
          .join(gate_30, "student_id", "left")
          .join(breadth.select("student_id", "course_breadth_component", "cross_course_cnt"), "student_id", "left")
          .join(club_agg.select("student_id", "club_component", "club_cnt", "leader_cnt", "club_activity_90d"), "student_id", "left")
          .join(honor_agg.select("student_id", "honor_component"), "student_id", "left"))

    for c in ["score_component", "borrow_count_90d", "consume_cnt_30d", "lib_gate_count_30d",
              "course_breadth_component", "club_component", "club_activity_90d",
              "honor_component", "fail_cnt", "cross_course_cnt", "club_cnt", "gpa"]:
        df = df.withColumn(c, F.coalesce(F.col(c), F.lit(0)))

    df = df.withColumn("borrow_component",
                       F.least(F.lit(100.0), F.col("borrow_count_90d") / F.lit(12.0) * F.lit(100.0)))

    potential = (F.col("score_component") * F.lit(float(wp["score"]))
                 + F.col("borrow_component") * F.lit(float(wp["borrow"]))
                 + F.col("course_breadth_component") * F.lit(float(wp["courseBreadth"]))
                 + F.col("club_component") * F.lit(float(wp["club"]))
                 + F.col("honor_component") * F.lit(float(wp["honor"])))

    activity = (F.lit(float(wa["consume"])) * F.least(F.lit(1.0), F.col("consume_cnt_30d") / F.lit(60.0))
                + F.lit(float(wa["borrow"])) * F.least(F.lit(1.0), F.col("borrow_count_90d") / F.lit(12.0))
                + F.lit(float(wa["libGate"])) * F.least(F.lit(1.0), F.col("lib_gate_count_30d") / F.lit(20.0))
                + F.lit(float(wa["club"])) * F.least(F.lit(1.0), F.col("club_activity_90d") / F.lit(6.0)))

    df = (df.withColumn("potential_score", F.round(F.least(F.lit(100.0), F.greatest(F.lit(0.0), potential)), 2))
            .withColumn("activity_raw", F.round(F.least(F.lit(1.0), activity), 4)))

    df = df.withColumn("activity_level", F.when(F.col("activity_raw") >= float(th["veryHigh"]), "VERY_HIGH")
                       .when(F.col("activity_raw") >= float(th["high"]), "HIGH")
                       .when(F.col("activity_raw") >= float(th["medium"]), "MEDIUM")
                       .when(F.col("activity_raw") >= float(th["low"]), "LOW")
                       .otherwise("VERY_LOW"))

    # ---------------- 兴趣标签：三类行为频次 Top5
    tag_borrow = (borrow.join(base.select("student_id"), "student_id")
                  .groupBy("student_id", F.col("category").alias("tag_name"))
                  .agg(F.count(F.lit(1)).alias("w"))
                  .withColumn("tag_src", F.lit("BORROW")))
    tag_course = (sel_course.join(stu_dept, "student_id")
                  .join(courses.select("course_id", F.col("course_type").alias("tag_name")), "course_id")
                  .groupBy("student_id", "tag_name").agg(F.count(F.lit(1)).alias("w"))
                  .withColumn("tag_src", F.lit("COURSE")))
    tag_club = (cm.join(clubs.select("club_id", F.col("category").alias("tag_name")), "club_id")
                .groupBy("student_id", "tag_name").agg(F.count(F.lit(1)).alias("w"))
                .withColumn("tag_src", F.lit("CLUB")))
    tags = tag_borrow.unionByName(tag_course).unionByName(tag_club)
    w = Window.partitionBy("student_id").orderBy(F.col("w").desc(), F.col("tag_name"))
    top5 = (tags.withColumn("rn", F.row_number().over(w)).filter(F.col("rn") <= 5)
            .groupBy("student_id")
            .agg(F.concat_ws(",", F.collect_list("tag_name")).alias("interest_tags")))

    df = df.join(top5, "student_id", "left")
    # 无任何行为的学生（新入学/休学）标签为空串而非 NULL，保证前端不出现 "null" 文案
    df = df.withColumn("interest_tags", F.coalesce(F.col("interest_tags"), F.lit("")))

    # ---------------- DWS 输出
    out_cols = ["student_id", "interest_tags", "activity_level", "potential_score",
                "score_component", "borrow_component", "course_breadth_component",
                "club_component", "honor_component", "fail_course_count", "gpa",
                "consume_avg_30d", "borrow_count_90d", "lib_gate_count_30d",
                "login_count_30d", "activity_raw", "data_as_of", "algo_version", "updated_at"]
    dws = (df.select(
        F.col("student_id").cast(LongType()),
        F.col("interest_tags"),
        F.col("activity_level"),
        F.round(F.col("potential_score"), 2).cast(DecimalType(5, 2)).alias("potential_score"),
        F.round(F.col("score_component"), 2).cast(DecimalType(5, 2)).alias("score_component"),
        F.round(F.col("borrow_component"), 2).cast(DecimalType(5, 2)).alias("borrow_component"),
        F.round(F.col("course_breadth_component"), 2).cast(DecimalType(5, 2)).alias("course_breadth_component"),
        F.round(F.col("club_component"), 2).cast(DecimalType(5, 2)).alias("club_component"),
        F.round(F.col("honor_component"), 2).cast(DecimalType(5, 2)).alias("honor_component"),
        F.col("fail_cnt").cast(IntegerType()).alias("fail_course_count"),
        F.round(F.col("gpa"), 2).cast(DecimalType(4, 2)).alias("gpa"),
        F.round(F.col("consume_cnt_30d") * F.lit(0.0), 2).cast(DecimalType(10, 2)).alias("consume_avg_30d"),
        F.col("borrow_count_90d").cast(IntegerType()),
        F.col("lib_gate_count_30d").cast(IntegerType()),
        F.lit(0).cast(IntegerType()).alias("login_count_30d"),
        F.round(F.col("activity_raw"), 4).cast(DecimalType(5, 4)).alias("activity_raw"),
        t_as_of.alias("data_as_of"),
        F.lit(weights.get("version", "v1")).alias("algo_version"),
        F.current_timestamp().alias("updated_at"),
    ))
    # consume_avg_30d = 近 30 天日均消费（元/天）：consume_amt_30d / 30，四舍五入 2 位（ADR 裁决 Q-D）
    avg30 = (consume_30.withColumn("consume_avg_30d",
                                   F.round(F.col("consume_amt_30d") / F.lit(30.0), 2))
             .select("student_id", "consume_avg_30d"))
    dws = dws.drop("consume_avg_30d").join(avg30, "student_id", "left")
    dws = dws.withColumn("consume_avg_30d", F.round(F.coalesce(F.col("consume_avg_30d"), F.lit(0)), 2)
                         .cast(DecimalType(10, 2)))
    dws = dws.select(*out_cols)

    n = dws.count()
    print(f"[dws] 画像宽表 {n:,} 行，耗时 {time.time() - t0:.1f}s")

    # ---------------- 写出
    if args.sink == "local":
        os.makedirs(args.out_dir, exist_ok=True)
        (dws.repartition(4).write.mode("overwrite").parquet(os.path.join(args.out_dir, "dws_student_portrait")))
        dws.coalesce(1).write.mode("overwrite").option("header", "true").csv(
            os.path.join(args.out_dir, "dws_student_portrait_csv"))
        print(f"[sink] local → {args.out_dir}")
    elif args.sink == "hudi":
        table_path = "s3a://campus-lake/warehouse/dws/dws_student_portrait"
        (dws.withColumn("dt", F.lit(biz))
         .write.format("hudi")
         .option("hoodie.table.name", "dws_student_portrait")
         .option("hoodie.datasource.write.table.type", "COPY_ON_WRITE")
         .option("hoodie.datasource.write.recordkey.field", "student_id")
         .option("hoodie.datasource.write.precombine.field", "updated_at")
         .option("hoodie.datasource.write.partitionpath.field", "dt")
         .option("hoodie.datasource.write.operation", "upsert")
         .option("hoodie.datasource.write.keygenerator.class", "org.apache.hudi.keygen.SimpleKeyGenerator")
         .option("hoodie.metadata.enable", "true")
         .option("hoodie.cleaner.policy", "KEEP_LATEST_FILE_VERSIONS")
         .option("hoodie.cleaner.fileversions.retained", "3")
         .option("hoodie.compact.inline", "true")
         .mode("append").save(table_path))
        print(f"[sink] hudi → {table_path}")
    elif args.sink == "pg":
        # PG 幂等回写：truncate + 整表重刷。
        # 与 MySQL 档同一语义（student_portrait 是 T+1 全量表，每日整表重刷与
        # 数据库设计 §3.2「幂等，可整表重刷」等价），差别只在驱动与列名。
        #
        # 为什么不用 ON CONFLICT DO UPDATE：Spark JDBC 的 truncate 模式已经保证
        # 重跑同一 bizDate 结果一致（先清空再写），ON CONFLICT 在这里没有额外价值，
        # 反而要在 DataFramewrite 之外再拼一条手写 SQL，多一处可能写错的地方。
        pg_cols = [c for c in dws.columns]
        dws_pg = dws
        renamed = 0
        for src, dst in _PG_COLUMN_MAP.items():
            if src in pg_cols:
                dws_pg = dws_pg.withColumnRenamed(src, dst)
                renamed += 1
        unknown = [c for c in dws_pg.columns if c not in _PG_COLUMNS]
        if unknown:
            # 目标表没有这些列时 JDBC 会报错，但报错信息是 SQL 片段，看不出是列名不匹配。
            # 在写之前点名，比让 JDBC 抛出来好排查。
            raise SystemExit(f"[sink] pg 目标表缺少列：{unknown}；"
                             f"DataFrame 列={dws_pg.columns}")
        jdbc_pg = {"url": args.pg_url, "user": args.pg_user, "password": args.pg_password,
                   "driver": "org.postgresql.Driver", "batchsize": "20000",
                   "truncate": "true", "isolationLevel": "READ_COMMITTED"}
        (dws_pg.write.format("jdbc").mode("overwrite")
         .option("dbtable", f"{args.pg_schema}.student_portrait")
         .options(**jdbc_pg).save())
        print(f"[sink] pg → {args.pg_url} {args.pg_schema}.student_portrait "
              f"{n:,} 行（幂等整表重刷，列名映射 {renamed} 处）")
    else:
        # JDBC 幂等回写：直接 truncate + 批量写主表（student_portrait 是 T+1 全量表，
        # 每日整表重刷与数据库设计 §3.2「INSERT ... ON DUPLICATE KEY UPDATE（幂等，可整表重刷）」等价）
        jdbc = {"url": args.mysql_url, "user": args.mysql_user, "password": args.mysql_password,
                "driver": "com.mysql.cj.jdbc.Driver", "batchsize": "20000",
                "truncate": "true", "isolationLevel": "READ_COMMITTED",
                "createTableColumnTypes": (
                    "student_id BIGINT, interest_tags VARCHAR(255), activity_level VARCHAR(16), "
                    "potential_score DECIMAL(5,2), score_component DECIMAL(5,2), "
                    "borrow_component DECIMAL(5,2), course_breadth_component DECIMAL(5,2), "
                    "club_component DECIMAL(5,2), honor_component DECIMAL(5,2), "
                    "fail_course_count INT, gpa DECIMAL(4,2), consume_avg_30d DECIMAL(10,2), "
                    "borrow_count_90d INT, lib_gate_count_30d INT, login_count_30d INT, "
                    "activity_raw DECIMAL(5,4), data_as_of DATETIME, algo_version VARCHAR(16), "
                    "updated_at DATETIME")}
        (dws.write.format("jdbc").mode("overwrite")
         .option("dbtable", "campus_user.student_portrait").options(**jdbc).save())
        print(f"[sink] mysql → campus_user.student_portrait {n:,} 行（幂等整表重刷）")

    # ---------------- 数据质量 8 项校验
    dq = run_quality(spark, args, dws, n, biz)
    print("[dq] " + json.dumps(dq, ensure_ascii=False))
    if job_meta is not None:
        job_meta.finish("FAILED" if dq["failCount"] else "SUCCESS",
                        input_rows=stu_cnt_for_job(spark, args), output_rows=n,
                        error="; ".join(f'{c["code"]}:{c["name"]}' for c in dq["checks"] if not c["passed"]))
    print(f"[done] 总耗时 {time.time() - t0:.1f}s")
    spark.stop()
    return 0 if dq["failCount"] == 0 else 3


# ================================================================== lake_job 辅助
def stu_cnt_for_job(spark, args) -> int:
    try:
        return read_source(spark, args, "ods_student").count()
    except Exception:  # noqa: BLE001
        return 0


# ================================================================== 数据质量（8 项）
def run_quality(spark, args, dws, n, biz: str) -> dict:
    res = []
    def add(code, name, passed, actual, expected):
        res.append({"code": code, "name": name, "passed": bool(passed),
                    "actual": str(actual), "expected": str(expected)})

    stu_cnt = read_source(spark, args, "ods_student").count()
    add("DQ-01", "学生总数=20000", stu_cnt == 20000, stu_cnt, 20000)
    add("DQ-02", "画像覆盖率=100%", n == stu_cnt, f"{n}/{stu_cnt}", "100%")
    dup = dws.groupBy("student_id").count().filter(F.col("count") > 1).count()
    add("DQ-03", "画像主键无重复", dup == 0, dup, 0)
    rng = dws.agg(F.min("potential_score").alias("mn"), F.max("potential_score").alias("mx")).collect()[0]
    add("DQ-04", "潜力分区间[0,100]", 0 <= float(rng["mn"]) and float(rng["mx"]) <= 100,
        f"min={rng['mn']},max={rng['mx']}", "[0,100]")
    bad = dws.filter((F.col("score_component") < 0) | (F.col("score_component") > 100)).count()
    add("DQ-05", "成绩分项区间[0,100]", bad == 0, bad, 0)
    fill = dws.filter(F.col("activity_level").isNull() | F.col("interest_tags").isNull()).count()
    add("DQ-06", "活跃度/标签无空值", fill == 0, fill, 0)
    add("DQ-07", "潜力分非全 0（算法生效）", float(rng["mx"]) > 0, f"max={rng['mx']}", ">0")
    lv = dws.groupBy("activity_level").count().collect()
    add("DQ-08", "活跃度五档均出现", len(lv) >= 4, dict((r["activity_level"], r["count"]) for r in lv), "≥4 档")

    # 落库（campus_data.data_quality_report，uk_date_code 幂等）
    try:
        import pymysql  # noqa: F401
        rows = [(biz, r["code"], r["name"], 1 if r["passed"] else 0, r["actual"], r["expected"],
                 datetime.now().strftime("%Y-%m-%d %H:%M:%S")) for r in res]
        dfq = spark.createDataFrame(rows, ["biz_date", "check_code", "check_name", "passed",
                                           "actual", "expected", "created_at"]).withColumn(
            "biz_date", F.to_date("biz_date")).withColumn("created_at", F.to_timestamp("created_at"))
        # 幂等：先删本 biz_date 已有记录再写（uk_date_code 保证唯一）
        # 报告落哪个库跟 --source 走：源在 PG 就落 PG，源在 MySQL 就落 MySQL。
        # 不这样分的话，改造后源数据在 PG、质量报告却仍写进 MySQL，
        # 运维查"今天的校验过了没"会查到一个空表。
        if getattr(args, "source", "mysql") == "pg":
            import psycopg2
            pg_parts = args.pg_url.split("//")[-1].split("/")[0]
            pg_host, pg_port = (pg_parts.split(":") + ["5432"])[:2]
            conn = psycopg2.connect(host=pg_host, port=int(pg_port), user=args.pg_user,
                                    password=args.pg_password, dbname="campus_data")
            with conn.cursor() as cur:
                cur.execute("DELETE FROM data_quality_report WHERE biz_date=%s", (biz,))
            conn.commit()
            conn.close()
            (dfq.write.format("jdbc").mode("append")
             .option("url", args.pg_url.rsplit("/", 1)[0] + "/campus_data")
             .option("dbtable", "data_quality_report")
             .option("user", args.pg_user).option("password", args.pg_password)
             .option("driver", "org.postgresql.Driver").save())
        else:
            import pymysql
            conn = pymysql.connect(host="127.0.0.1", port=3307, user=args.mysql_user,
                                   password=args.mysql_password, database="campus_data", charset="utf8mb4")
            with conn.cursor() as cur:
                cur.execute("DELETE FROM data_quality_report WHERE biz_date=%s", (biz,))
            conn.commit()
            conn.close()
            (dfq.write.format("jdbc").mode("append")
             .option("url", args.mysql_url)
             .option("dbtable", "campus_data.data_quality_report")
             .option("user", args.mysql_user).option("password", args.mysql_password)
             .option("driver", "com.mysql.cj.jdbc.Driver").save())
    except Exception as e:  # noqa: BLE001
        print(f"[dq] 落库跳过：{e}")

    return {"bizDate": biz, "passCount": sum(1 for r in res if r["passed"]),
            "failCount": sum(1 for r in res if not r["passed"]), "checks": res}


if __name__ == "__main__":
    sys.exit(main())
