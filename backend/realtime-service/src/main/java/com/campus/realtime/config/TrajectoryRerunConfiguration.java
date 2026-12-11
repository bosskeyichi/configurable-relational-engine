package com.campus.realtime.config;

import com.campus.realtime.repository.TrajectoryRerunDao;
import com.campus.realtime.service.TrajectorySampleSource;
import com.campus.realtime.service.TrajectoryWarningService;
import com.campus.realtime.service.TrajectoryWindowRerunService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 轨迹重跑的依赖装配。
 *
 * <p>采样点来源默认给空实现：本服务没有轨迹时序表，位置数据的真实归属方是位置源与图侧
 * （{@code POSITION_REPORT} 把 lng/lat 写到 Courier 节点属性上）。重跑的结论会进告警表并
 * 推到运营手上，用编造的点算出来的异常比"没有数据"危害大得多——前者看起来像真实发现。
 *
 * <p>接真实来源时在这里换一个 {@link TrajectorySampleSource} 实现即可，
 * 判定与落库逻辑一行不用改。
 */
@Configuration
public class TrajectoryRerunConfiguration {

    @Bean
    public TrajectorySampleSource trajectorySampleSource() {
        return TrajectorySampleSource.empty();
    }

    @Bean
    public TrajectoryWindowRerunService trajectoryWindowRerunService(
            TrajectorySampleSource trajectorySampleSource,
            TrajectoryRerunDao trajectoryRerunDao,
            TrajectoryWarningService trajectoryWarningService,
            ObjectMapper objectMapper) {
        return new TrajectoryWindowRerunService(trajectorySampleSource, trajectoryRerunDao,
                trajectoryWarningService, objectMapper);
    }
}
