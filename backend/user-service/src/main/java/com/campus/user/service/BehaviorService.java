package com.campus.user.service;

import com.campus.common.auth.UserPrincipal;
import com.campus.common.constant.KafkaTopics;
import com.campus.common.context.TraceContext;
import com.campus.common.event.BehaviorEvent;
import com.campus.user.dto.BehaviorRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

/**
 * 行为埋点上报（API 契约 §2.6）：同步返回，异步发 Kafka {@code campus.behavior.log}（至多一次，允许丢）。
 *
 * <p>发送失败只记录日志，绝不阻断用户请求。
 */
@Service
public class BehaviorService {

    private static final Logger log = LoggerFactory.getLogger(BehaviorService.class);

    private final KafkaTemplate<String, Object> kafkaTemplate;

    public BehaviorService(KafkaTemplate<String, Object> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    public void report(UserPrincipal principal, BehaviorRequest request) {
        BehaviorEvent event = new BehaviorEvent(principal.getUserId(), request.getAction(),
                request.getTargetType(), request.getTargetId(), System.currentTimeMillis());
        event.setTraceId(TraceContext.getTraceId());
        try {
            kafkaTemplate.send(KafkaTopics.BEHAVIOR_LOG, String.valueOf(principal.getUserId()), event)
                    .whenComplete((result, ex) -> {
                        if (ex != null) {
                            log.warn("行为日志发送失败（不影响业务） userId={} action={} err={}",
                                    principal.getUserId(), request.getAction(), ex.getMessage());
                        }
                    });
        } catch (RuntimeException e) {
            log.warn("行为日志发送失败（不影响业务） userId={} action={} err={}",
                    principal.getUserId(), request.getAction(), e.getMessage());
        }
    }
}
