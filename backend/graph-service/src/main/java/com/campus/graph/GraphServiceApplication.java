package com.campus.graph;

import com.campus.graph.config.GraphProperties;
import com.campus.graph.config.TenantProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * graph-service（:8084）—— 图计算与推荐服务。
 *
 * <p>职责边界（见 docs/架构设计.md §2.1 单写者原则 / ADR-07）：
 * <ul>
 *   <li>本服务是 <b>Neo4j 唯一写入者</b>，其他服务只能通过 Kafka {@code campus.graph.sync}
 *       或内部 HTTP {@code POST /api/graph/sync} 提交变更；</li>
 *   <li>不存业务主数据（学生/课程主数据在 user-service / data-service）；</li>
 *   <li>算法结果统一落 {@code campus_graph.algo_result}，供大屏与 G6 消费。</li>
 * </ul>
 */
@SpringBootApplication
@EnableConfigurationProperties({GraphProperties.class, TenantProperties.class})
@EnableScheduling
public class GraphServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(GraphServiceApplication.class, args);
    }
}
