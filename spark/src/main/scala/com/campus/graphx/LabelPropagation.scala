package com.campus.graphx

import org.apache.spark.graphx.{Graph, TripletFields, VertexId, VertexRDD}

/**
 * 标签传播（Label Propagation Algorithm）—— GraphX 没有内置实现，这里用
 * {@code aggregateMessages} 逐轮迭代实现。
 *
 * <p><b>为什么不用 Pregel</b>：Pregel 的消息类型是单一值 A，用它做"众数"需要把
 * 频次表塞进消息并自定义 merge，类型推断容易出错且不易读；而 aggregateMessages 的
 * 消息类型本来就可以是频次表（Map[VertexId, Int]），语义更直白。
 *
 * <p><b>可复现</b>（项目负责人审查标准）—— 钉死两条规则，全程无随机：
 * <ol>
 *   <li>初始标签 = 顶点自身 id；</li>
 *   <li>邻居标签取"频次最高者"，同频时取<b>标签值最小者</b>。
 *       这条规则与 graph-service 内置 {@code LabelPropagationCalculator} 完全一致，
 *       因此 Spark 版与 JVM 版可对拍。</li>
 * </ol>
 *
 * <p>{@code seed} 仅写入日志便于追溯；当前实现不含任何随机来源。
 */
object LabelPropagation {

  /** 邻居标签频次表：label -> 出现次数 */
  private type Freq = Map[VertexId, Int]

  /**
   * @param graph         无向化后的图（边权不使用）
   * @param maxIterations 最大迭代次数（架构 §6.2 规定 10）
   * @param seed          随机种子（固定 20260101，仅记录日志）
   * @return 顶点 id -> 社群代表顶点 id
   */
  def run(graph: Graph[Double, Double], maxIterations: Int, seed: Long): Graph[VertexId, Double] = {
    println("[lpa] seed=" + seed + " maxIterations=" + maxIterations + "（无随机初始化，结果确定）")

    // 初始标签 = 顶点自身 id
    var labels: Graph[VertexId, Double] = graph.mapVertices { case (id, _) => id }
    var iteration = 0
    var changed = true

    while (iteration < maxIterations && changed) {
      iteration += 1

      // 双向发送：把自己的标签发给邻居，消息类型是"单条频次"
      val messages: VertexRDD[Freq] = labels.aggregateMessages[Freq](
        ctx => {
          // 双方标签已一致时不再传播，加快收敛
          if (ctx.srcAttr != ctx.dstAttr) {
            ctx.sendToDst(Map(ctx.srcAttr -> 1))
            ctx.sendToSrc(Map(ctx.dstAttr -> 1))
          }
        },
        // 合并两份频次表
        (a: Freq, b: Freq) => {
          var merged = a
          b.foreach { case (label, count) =>
            merged = merged.updated(label, merged.getOrElse(label, 0) + count)
          }
          merged
        },
        TripletFields.All
      )

      // 顶点更新：频次最高者；同频取标签最小者（与 JVM 实现同一规则）
      val updated: Graph[VertexId, Double] = labels.outerJoinVertices(messages) {
        (_, oldLabel, freqOpt: Option[Freq]) =>
          freqOpt match {
            case Some(freq) if freq.nonEmpty =>
              val maxCount = freq.values.max
              freq.filter { case (_, c) => c == maxCount }.keys.min
            case _ => oldLabel
          }
      }

      // 收敛判定：任一顶点标签变化则继续
      changed = updated.vertices.join(labels.vertices)
        .filter { case (_, (current, previous)) => current != previous }
        .count() > 0L

      labels = updated
      // 未持久化的中间图每轮会被重算，小图（2 万节点）可接受；大图请在调用方 cache
      if (iteration % 5 == 0) {
        println("[lpa] 已迭代 " + iteration + " 轮，仍有变化=" + changed)
      }
    }

    println("[lpa] 收敛于第 " + iteration + " 轮（上限 " + maxIterations + "）")
    labels
  }
}
