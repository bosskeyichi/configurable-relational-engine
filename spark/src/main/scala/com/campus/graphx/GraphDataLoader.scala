package com.campus.graphx

import org.apache.spark.graphx.{Edge, VertexId}
import org.apache.spark.rdd.RDD
import org.apache.spark.sql.{DataFrame, SparkSession}

/**
 * 图数据加载与结果落库。
 *
 * <p>输入：直接读 MySQL 的 ODS 表（full 档每日 03:00），无需中间 CSV 落地。
 *
 * <p><b>顶点编号规则</b>：这是本作业最容易踩坑的地方——学生 id 与课程 id 都是小整数，
 * 直接当 VertexId 会互相覆盖。因此按类型加偏移编码，解码时按区间判断类型。
 * Scala 2.12 不支持数字字面量下划线，所以统一用常量表达。
 */
object GraphDataLoader {

  /** 各类型顶点编号偏移量，区间宽度 100 亿，足够容纳 2 万学生 / 3000 课程 */
  private val StudentOffset = 10000000000L
  private val CourseOffset  = 20000000000L
  private val ClubOffset    = 30000000000L
  private val DormOffset    = 40000000000L

  /** 学生-课程选课边（TAKES） */
  def takesEdges(ss: SparkSession, jdbcUrl: String, user: String, pwd: String): RDD[Edge[Double]] = {
    val df = readJdbc(ss, jdbcUrl, user, pwd,
      "(SELECT student_id, course_id FROM campus_data.ods_course_selection) t")
    toEdges(df, "student_id", "course_id", StudentOffset, CourseOffset)
  }

  /** 学生-社团（JOINS） */
  def joinsEdges(ss: SparkSession, jdbcUrl: String, user: String, pwd: String): RDD[Edge[Double]] = {
    val df = readJdbc(ss, jdbcUrl, user, pwd,
      "(SELECT student_id, club_id FROM campus_data.ods_club_member) t")
    toEdges(df, "student_id", "club_id", StudentOffset, ClubOffset)
  }

  /** 学生-宿舍（LIVES_IN），用于室友关系推导 */
  def dormEdges(ss: SparkSession, jdbcUrl: String, user: String, pwd: String): RDD[Edge[Double]] = {
    val df = readJdbc(ss, jdbcUrl, user, pwd,
      "(SELECT student_id, dorm_id FROM campus_data.ods_dorm_assign) t")
    toEdges(df, "student_id", "dorm_id", StudentOffset, DormOffset)
  }

  private def readJdbc(ss: SparkSession, jdbcUrl: String, user: String, pwd: String,
                       dbtable: String): DataFrame = {
    ss.read.format("jdbc")
      .option("url", jdbcUrl)
      .option("dbtable", dbtable)
      .option("user", user)
      .option("password", pwd)
      .option("driver", "com.mysql.cj.jdbc.Driver")
      .load()
  }

  private def toEdges(df: DataFrame, fromCol: String, toCol: String,
                      fromOffset: Long, toOffset: Long): RDD[Edge[Double]] = {
    df.select(fromCol, toCol).rdd
      .map(r => (safeId(r.get(0)), safeId(r.get(1))))
      .filter { case (a, b) => a > 0L && b > 0L }
      .distinct()
      .map { case (a, b) => Edge(fromOffset + a, toOffset + b, 1.0) }
  }

  private def safeId(v: Any): Long = v match {
    case n: Number => n.longValue()
    case s: String => scala.util.Try(s.trim.toLong).getOrElse(-1L)
    case null => -1L
    case other => scala.util.Try(other.toString.trim.toLong).getOrElse(-1L)
  }

  def encodeStudent(id: Long): VertexId = StudentOffset + id
  def encodeCourse(id: Long): VertexId = CourseOffset + id
  def encodeClub(id: Long): VertexId = ClubOffset + id
  def encodeDorm(id: Long): VertexId = DormOffset + id

  /** 顶点 id → (类型, 业务 id) */
  def decode(id: VertexId): (String, Long) = {
    if (id >= DormOffset) ("DORM", id - DormOffset)
    else if (id >= ClubOffset) ("CLUB", id - ClubOffset)
    else if (id >= CourseOffset) ("COURSE", id - CourseOffset)
    else if (id >= StudentOffset) ("STUDENT", id - StudentOffset)
    else ("UNKNOWN", id)
  }

  def isCourse(id: VertexId): Boolean = id >= CourseOffset && id < ClubOffset
  def isStudent(id: VertexId): Boolean = id >= StudentOffset && id < CourseOffset

  /**
   * 结果写 campus_graph.algo_result。
   *
   * <p>幂等：写入前先按 (algo_type, biz_date) 删除，保证同一天重跑得到同一份结果——
   * 这是"算法结果可复现"在存储侧的要求。
   */
  def writeAlgoResult(df: DataFrame, jdbcUrl: String, user: String, pwd: String,
                      algoType: String, bizDate: String): Unit = {
    val conn = java.sql.DriverManager.getConnection(jdbcUrl, user, pwd)
    try {
      val del = conn.prepareStatement(
        "DELETE FROM campus_graph.algo_result WHERE algo_type = ? AND biz_date = ?")
      del.setString(1, algoType)
      del.setString(2, bizDate)
      del.executeUpdate()
      del.close()
    } finally {
      conn.close()
    }
    // DataFrameWriter.jdbc 的第三个参数必须是 java.util.Properties，不能传 Scala Map
    val connProps = new java.util.Properties()
    connProps.setProperty("user", user)
    connProps.setProperty("password", pwd)
    connProps.setProperty("driver", "com.mysql.cj.jdbc.Driver")
    connProps.setProperty("batchsize", "2000")
    df.write.mode("append").jdbc(jdbcUrl, "campus_graph.algo_result", connProps)
  }
}
