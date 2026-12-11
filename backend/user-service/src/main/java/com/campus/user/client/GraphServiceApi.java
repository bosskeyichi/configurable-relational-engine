package com.campus.user.client;

import com.campus.common.api.R;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;

/**
 * graph-service 只读 Feign 接口。
 */
/**
 * graph-service 只读接口。
 *
 * <p>{@code url} 必须给：只写 {@code name} 时 Feign 走服务发现（LoadBalancer），
 * 没有注册中心（Nacos 关闭）的环境下每次调用都要先等发现失败再降级——
 * 实测 {@code /api/users/me/classmates} 耗时 **7.2 秒**，而直连 graph 只要 7 毫秒。
 * 用户看到的是「画像加载很慢」，根因在这里。
 *
 * <p>{@code url} 从 {@code campus.user.scene.graph-base-url} 读，默认 localhost:8084。
 * 容器部署时用环境变量 {@code GRAPH_SERVICE_URL} 覆盖成服务名即可，
 * 那时也可以改回纯 name 走发现——两种模式由配置决定，不写死在注解里。
 */
@FeignClient(name = "graph-service", url = "${campus.user.scene.graph-base-url:http://127.0.0.1:8084}",
        path = "/api/graph", dismiss404 = true)
public interface GraphServiceApi {

    @GetMapping("/recommend/classmates")
    R<List<Map<String, Object>>> classmates(@RequestParam("studentId") long studentId,
                                            @RequestParam("limit") int limit);
}
