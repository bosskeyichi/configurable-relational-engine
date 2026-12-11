package com.campus.user.service;

import com.campus.common.api.ErrorCode;
import com.campus.common.exception.BizException;
import com.campus.user.dto.PortraitWeightsVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 画像权重（API 契约 §2.9，项目负责人确认 Q-D2）：权威源 Nacos {@code campus.portrait.weights}，{@code @RefreshScope} 热刷。
 *
 * <p>默认值 = ADR-08 公式：潜力 = 成绩 0.40 + 借阅 0.20 + 选课广度 0.20 + 社团 0.10 + 荣誉 0.10。
 */
@Service
@RefreshScope
public class PortraitWeightService {

    private static final Logger log = LoggerFactory.getLogger(PortraitWeightService.class);

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Value("${campus.portrait.weights.version:v1}")
    private String version;

    @Value("${campus.portrait.weights.potential.score:0.40}")
    private double score;
    @Value("${campus.portrait.weights.potential.borrow:0.20}")
    private double borrow;
    @Value("${campus.portrait.weights.potential.courseBreadth:0.20}")
    private double courseBreadth;
    @Value("${campus.portrait.weights.potential.club:0.10}")
    private double club;
    @Value("${campus.portrait.weights.potential.honor:0.10}")
    private double honor;

    @Value("${campus.portrait.weights.activity.login:0.30}")
    private double actLogin;
    @Value("${campus.portrait.weights.activity.consume:0.25}")
    private double actConsume;
    @Value("${campus.portrait.weights.activity.borrow:0.25}")
    private double actBorrow;
    @Value("${campus.portrait.weights.activity.libGate:0.20}")
    private double actLibGate;

    @Value("${campus.portrait.weights.thresholds.veryHigh:0.8}")
    private double veryHigh;
    @Value("${campus.portrait.weights.thresholds.high:0.6}")
    private double high;
    @Value("${campus.portrait.weights.thresholds.medium:0.4}")
    private double medium;
    @Value("${campus.portrait.weights.thresholds.low:0.2}")
    private double low;

    /** 当前生效权重。 */
    public PortraitWeightsVO current() {
        PortraitWeightsVO vo = new PortraitWeightsVO();
        vo.setVersion(version);
        Map<String, Double> potential = new LinkedHashMap<>();
        potential.put("score", score);
        potential.put("borrow", borrow);
        potential.put("courseBreadth", courseBreadth);
        potential.put("club", club);
        potential.put("honor", honor);
        vo.setPotential(potential);

        Map<String, Double> activity = new LinkedHashMap<>();
        activity.put("login", actLogin);
        activity.put("consume", actConsume);
        activity.put("borrow", actBorrow);
        activity.put("libGate", actLibGate);
        vo.setActivity(activity);

        Map<String, Double> thresholds = new LinkedHashMap<>();
        thresholds.put("veryHigh", veryHigh);
        thresholds.put("high", high);
        thresholds.put("medium", medium);
        thresholds.put("low", low);
        vo.setThresholds(thresholds);
        vo.setAppliedAt(LocalDateTime.now().format(TS));
        return vo;
    }

    /**
     * 校验权重合法性：潜力五项之和必须 = 1.00（契约 §2.9），活跃度同理。
     *
     * @return 校验通过返回 true
     */
    public static boolean isValidPotentialSum(Map<String, Double> potential) {
        requireFiveKeys(potential);
        return Math.abs(sum(potential) - 1.0) < 1e-6;
    }

    public static boolean isValidActivitySum(Map<String, Double> activity) {
        if (activity == null || activity.size() != 4) {
            return false;
        }
        return Math.abs(sum(activity) - 1.0) < 1e-6;
    }

    private static double sum(Map<String, Double> map) {
        return map.values().stream().mapToDouble(Double::doubleValue).sum();
    }

    private static void requireFiveKeys(Map<String, Double> potential) {
        if (potential == null || !potential.keySet().containsAll(
                java.util.Set.of("score", "borrow", "courseBreadth", "club", "honor"))) {
            throw new BizException(ErrorCode.PARAM_INVALID, "potential 必须包含 score/borrow/courseBreadth/club/honor");
        }
    }
}
