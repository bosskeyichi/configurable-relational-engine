package com.campus.graphx

import org.apache.spark.graphx.{Edge, Graph, PartitionStrategy}
import org.apache.spark.rdd.RDD
import org.apache.spark.sql.{Row, SparkSession}
import org.apache.spark.sql.types._
import org.apache.spark.storage.StorageLevel

/**
 * Spark GraphX 图算法主作业（full 档）。
 *
 * <p>三个算法与 docs/架构设计.md §6.2 一一对应：
 * <ol>
 *   <li><b>PageRank</b>：课程影响力，tol=1e-6、resetProb=0.15（即阻尼 0.85，
 *       与 graph-service 内置实现数学等价，可对拍）；</li>
 *   <li><b>标签传播 LPA</b>：学生社群发现，seed 固定 20260101 保证可复现；</li>
 *   <li><b>连通图 WCC</b>：只取 TAKES 边，保留 ≥3 人的分量。</li>
 * </ol>
 *
 * <p>提交示例：
 * <pre>
 * spark-submit --master local[4] --driver-memory 2g \
 *   --class com.campus.graphx.GraphXJob graphx-jobs.jar \
 *   --mode all --biz-date 2026-01-01 \
 *   --mysql-url jdbc:mysql://mysql:3306 --mysql-user root --mysql-password os.environ['MYSQL_PASSWORD']
 * </pre>
 */
object GraphXJob {

  /** 与 campus_graph.algo_result 表结构一一对应 */
  private val AlgoSchema: StructType = StructType(Seq(
    StructField("algo_type", StringType, nullable = false),
    StructField("target_type", StringType, nullable = false),
    StructField("target_id", LongType, nullable = false),
    StructField("label", StringType, nullable = true),
    StructField("score", DoubleType, nullable = true),
    StructField("component_id", LongType, nullable = true),
    StructField("rank_no", IntegerType, nullable = true),
    StructField("biz_date", DateType, nullable = false),
    StructField("algo_version", StringType, nullable = false)
  ))

  def main(args: Array[String]): Unit = {
    val params = parseArgs(args)
    val mode = params.getOrElse("mode", "all")
    val bizDateStr = params.getOrElse("biz-date", java.time.LocalDate.now().toString)
    val jdbcUrl = params.getOrElse("mysql-url", "jdbc:mysql://localhost:3306")
    val user = params.getOrElse("mysql-user", "root")
    val pwd = params.getOrElse("mysql-password", "os.environ['MYSQL_PASSWORD']")
    val iterations = params.getOrElse("iterations", "20").toInt
    val damping = params.getOrElse("damping", "0.85").toDouble
    val lpaIterations = params.getOrElse("lpa-iterations", "10").toInt
    val lpaSeed = params.getOrElse("lpa-seed", "20260101").toLong
    val topN = params.getOrElse("top-n", "100").toInt

    val ss = SparkSession.builder()
      .appName("graphx-job-" + mode + "-" + bizDateStr)
      .config("spark.serializer", "org.apache.spark.serializer.KryoSerializer")
      .config("spark.sql.shuffle.partitions", "8")
      .getOrCreate()
    ss.sparkContext.setLogLevel("WARN")

    try {
      val takes = GraphDataLoader.takesEdges(ss, jdbcUrl, user, pwd)
        .persist(StorageLevel.MEMORY_AND_DISK)
      val edgeCount = takes.count()
      if (edgeCount == 0L) {
        println("[graphx] 警告：TAKES 边为空，请先执行数据生成任务（data-service 模拟数据）")
        return
      }
      println("[graphx] TAKES 边数 = " + edgeCount)

      if (mode == "all" || mode == "pagerank") {
        runPageRank(ss, takes, jdbcUrl, user, pwd, bizDateStr, iterations, damping, topN)
      }
      if (mode == "all" || mode == "lpa") {
        runLpa(ss, takes, jdbcUrl, user, pwd, bizDateStr, lpaIterations, lpaSeed)
      }
      if (mode == "all" || mode == "wcc") {
        runWcc(ss, takes, jdbcUrl, user, pwd, bizDateStr)
      }
    } finally {
      ss.stop()
    }
  }

  // ---------------------------------------------------------------- PageRank

  private def runPageRank(ss: SparkSession, takes: RDD[Edge[Double]],
                          jdbcUrl: String, user: String, pwd: String, bizDate: String,
                          iterations: Int, damping: Double, topN: Int): Unit = {
    println("[graphx] PageRank tol=1e-6 resetProb=" + (1.0 - damping) + "（等价阻尼 " + damping + "）")
    val g: Graph[Double, Double] = Graph.fromEdges(takes, 0.0)
      .partitionBy(PartitionStrategy.RandomVertexCut)
    // GraphX 签名：pageRank(tol, resetProb)；resetProb = 1 - damping
    val pr = g.pageRank(1.0e-6, 1.0 - damping)
    val rows = pr.vertices
      .filter { case (id, _) => GraphDataLoader.isCourse(id) }
      .map { case (id, score) => (GraphDataLoader.decode(id)._2, score) }
      .sortBy(_._2, ascending = false)
      .zipWithIndex()
      .filter { case (_, idx) => idx < topN }
      .map { case ((courseId, score), idx) =>
        Row("PAGERANK", "COURSE", Long.box(courseId), null, Double.box(score), null,
          Int.box((idx + 1).toInt), java.sql.Date.valueOf(bizDate), "v1")
      }
      .collect()
    write(ss, rows, jdbcUrl, user, pwd, "PAGERANK", bizDate)
  }

  // ---------------------------------------------------------------- LPA

  private def runLpa(ss: SparkSession, takes: RDD[Edge[Double]],
                     jdbcUrl: String, user: String, pwd: String, bizDate: String,
                     maxIterations: Int, seed: Long): Unit = {
    // 无向化：把 (src,dst) 规范化后去重，避免 A->B 与 B->A 被当成两条不同边
    val undirected = takes
      .map(e => if (e.srcId < e.dstId) e else Edge(e.dstId, e.srcId, e.attr))
      .distinct()
    val g = Graph.fromEdges(undirected, 0.0).partitionBy(PartitionStrategy.RandomVertexCut)
    println("[graphx] LPA maxIterations=" + maxIterations + " seed=" + seed)
    val lpa = LabelPropagation.run(g, maxIterations, seed)
    val rows = lpa.vertices
      .filter { case (id, _) => GraphDataLoader.isStudent(id) }
      .map { case (id, label) => (label, GraphDataLoader.decode(id)._2) }
      .groupByKey()
      .flatMap { case (label, members) =>
        val cid = Long.box(label)
        members.map(sid => Row("LPA", "STUDENT", Long.box(sid), label.toString, null, cid, null,
          java.sql.Date.valueOf(bizDate), "v1"))
      }
      .collect()
    write(ss, rows, jdbcUrl, user, pwd, "LPA", bizDate)
  }

  // ---------------------------------------------------------------- WCC

  private def runWcc(ss: SparkSession, takes: RDD[Edge[Double]],
                     jdbcUrl: String, user: String, pwd: String, bizDate: String): Unit = {
    val g = Graph.fromEdges(takes, 0L)
    val wcc = g.connectedComponents()
    val rows = wcc.vertices
      .filter { case (id, _) => GraphDataLoader.isStudent(id) }
      .map { case (id, componentId) => (componentId, GraphDataLoader.decode(id)._2) }
      .groupByKey()
      .filter { case (_, members) => members.size >= 3 }
      .flatMap { case (componentId, members) =>
        val cid = Long.box(componentId)
        members.map(sid => Row("WCC", "STUDENT", Long.box(sid), null, null, cid, null,
          java.sql.Date.valueOf(bizDate), "v1"))
      }
      .collect()
    write(ss, rows, jdbcUrl, user, pwd, "WCC", bizDate)
  }

  // ---------------------------------------------------------------- 公共

  private def write(ss: SparkSession, rows: Array[Row], jdbcUrl: String, user: String,
                    pwd: String, algoType: String, bizDate: String): Unit = {
    if (rows.isEmpty) {
      println("[graphx] " + algoType + " 无结果，跳过写库")
      return
    }
    val df = ss.createDataFrame(ss.sparkContext.parallelize(rows.toSeq, 1), AlgoSchema)
    GraphDataLoader.writeAlgoResult(df, jdbcUrl, user, pwd, algoType, bizDate)
    println("[graphx] " + algoType + " 已写入 campus_graph.algo_result，共 " + rows.length
      + " 行，biz_date=" + bizDate)
  }

  private def parseArgs(args: Array[String]): Map[String, String] = {
    args.sliding(2, 2).collect {
      case Array(k, v) if k.startsWith("--") => k.drop(2) -> v
    }.toMap
  }
}
