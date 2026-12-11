package com.campus.graph.controller;

import com.campus.graph.common.R;
import com.campus.graph.service.WhoCanHelpService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 问题驱动找人：「谁能帮我」。
 *
 * <p>与「影响力榜」的区别：榜单是按结构指标给人排名，回答「谁显眼」；
 * 这个接口是拿一个具体问题去检索，回答「这件事找谁」，并附可核对的关系证据。
 */
@RestController
@RequestMapping("/api/graph")
public class WhoCanHelpController {

    private final WhoCanHelpService service;

    public WhoCanHelpController(WhoCanHelpService service) {
        this.service = service;
    }

    @GetMapping("/who-can-help")
    public R<Map<String, Object>> whoCanHelp(
            @RequestParam String q,
            @RequestParam(defaultValue = "3") int limit) {
        return R.ok(service.whoCanHelp(q, limit));
    }
}
