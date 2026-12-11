package com.campus.graph.controller;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.common.R;
import com.campus.graph.service.OrderStoryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 接单闭环写接口（docs/API契约.md §4.11 发布/接单/完成/评价）。
 *
 * <p>与只读的 {@code /api/graph/recommend/match} 配套：匹配告诉前端"推给谁"，
 * 这里负责"真的发出去、真的接、真的完成、真的评价"。缺了这一半，接单页只能看不能做。
 *
 * <p>入参用 Map 而不是一堆 DTO：这套接口的字段与场景事件体一一对应，将来随场景扩展会变；
 * 写成 DTO 等于把"当前事件体有哪些字段"再固化一份到编译期，配置改了还要发版。
 * 取值校验集中在 {@link OrderStoryService}，控制器只做类型提取（与
 * {@code GraphAdminController} 的 replay/reset-failed 同一写法）。
 *
 * <p>鉴权：会话级（登录即可）。谁发布、谁接单由请求体里的 requesterId/workerId 声明，
 * 网关已按 X-User-Id 做数据范围控制；这里不额外挂内部令牌——接单是业务动作，
 * 不是运维操作，前端必须能直接调。
 */
@RestController
@RequestMapping("/api/graph/order")
public class OrderController {

    private final OrderStoryService orderService;

    public OrderController(OrderStoryService orderService) {
        this.orderService = orderService;
    }

    /** 发布任务。 */
    @PostMapping("/publish")
    public R<Map<String, Object>> publish(@RequestBody Map<String, Object> body) {
        return R.ok(orderService.publish(
                text(body, "taskId"),
                text(body, "requesterId"),
                text(body, "skillCode"),
                number(body, "budget"),
                text(body, "areaCode"),
                number(body, "lng"),
                number(body, "lat"),
                // 内容字段：前端可选填，不传时服务端按空串落库
                text(body, "title"),
                text(body, "description"),
                text(body, "occurredAt")));
    }

    /** 接单。 */
    @PostMapping("/accept")
    public R<Map<String, Object>> accept(@RequestBody Map<String, Object> body) {
        return R.ok(orderService.accept(
                text(body, "taskId"),
                text(body, "workerId"),
                number(body, "quotePrice"),
                text(body, "occurredAt")));
    }

    /** 完成。 */
    @PostMapping("/complete")
    public R<Map<String, Object>> complete(@RequestBody Map<String, Object> body) {
        return R.ok(orderService.complete(
                text(body, "taskId"),
                text(body, "workerId"),
                integer(body, "costSeconds"),
                text(body, "finishedAt")));
    }

    /** 评价。 */
    @PostMapping("/review")
    public R<Map<String, Object>> review(@RequestBody Map<String, Object> body) {
        return R.ok(orderService.review(
                text(body, "taskId"),
                text(body, "reviewerRole"),
                text(body, "reviewerId"),
                text(body, "workerId"),
                integer(body, "stars"),
                integer(body, "punctual"),
                integer(body, "attitude"),
                text(body, "occurredAt")));
    }

    /** 取消。 */
    @PostMapping("/cancel")
    public R<Map<String, Object>> cancel(@RequestBody Map<String, Object> body) {
        return R.ok(orderService.cancel(
                text(body, "taskId"),
                text(body, "requesterId"),
                text(body, "reason"),
                text(body, "occurredAt")));
    }

    /** 任务当前状态：前端刷新后据此决定按钮可用性，不必再猜。 */
    @GetMapping("/{taskId}/status")
    public R<Map<String, Object>> status(@PathVariable String taskId) {
        return R.ok(orderService.status(taskId));
    }

    // ------------------------------------------------------------------ 取值

    private static String text(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 数值提取。字符串数字也接受：前端表单与 curl 传的都是字符串，
     * 一律拒绝会让"控制台能跑、页面报错"变成常态。
     */
    private static Double number(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Double.valueOf(text);
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, key + " 必须是数值，当前 " + text);
        }
    }

    private static Integer integer(Map<String, Object> body, String key) {
        Double value = number(body, key);
        if (value == null) {
            return null;
        }
        if (value != Math.rint(value)) {
            throw new BizException(ErrorCode.PARAM_INVALID, key + " 必须是整数，当前 " + value);
        }
        return value.intValue();
    }
}
