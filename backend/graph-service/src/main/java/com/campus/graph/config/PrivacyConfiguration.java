package com.campus.graph.config;

import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.engine.SceneConfigLoader;
import com.campus.graph.engine.ScenePrivacy;
import com.campus.graph.engine.SceneRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 隐私能力装配。
 *
 * <p>为什么单独一个配置类而不是让一堆服务各自读 runtime.json：隐私开关是部署维度，
 * 全进程只该有一个取值。各处各读一遍，配置改了之后不同服务在同一时刻可能读到不同结果，
 * 排查时无法判断"到底是没开还是只开了一半"。
 *
 * <p>读不到配置目录（回归场景下 graph-service 允许以枚举基线启动）时给关闭态，
 * 不因为隐私能力缺席就让服务起不来——它默认就不该影响任何既有输出。
 */
@Configuration
public class PrivacyConfiguration {

    private static final Logger log = LoggerFactory.getLogger(PrivacyConfiguration.class);

    @Bean
    public ScenePrivacy scenePrivacy(GraphSceneTypes sceneTypes) {
        SceneRegistry registry = sceneTypes == null ? null : sceneTypes.registryOrNull();
        if (registry == null) {
            return ScenePrivacy.disabled();
        }
        SceneConfigLoader.RuntimeConfig runtime = registry.loader().loadRuntime();
        ScenePrivacy privacy = ScenePrivacy.fromRuntime(runtime);
        if (privacy.perturbEnabled()) {
            log.info("隐私扰动已开启 epsilon={} sensitivity={} 掩码动作={}",
                    runtime.privacy().epsilon(), runtime.privacy().sensitivity(), runtime.privacy().maskAction());
        }
        return privacy;
    }
}
