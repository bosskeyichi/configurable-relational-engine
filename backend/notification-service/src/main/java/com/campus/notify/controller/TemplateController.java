package com.campus.notify.controller;

import com.campus.notify.common.BizException;
import com.campus.notify.common.ErrorCode;
import com.campus.notify.common.R;
import com.campus.notify.config.NotifyProperties;
import com.campus.notify.domain.NoticeTemplate;
import com.campus.notify.service.TemplateService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 模板管理（契约 §7.7）。写操作要求 ADMIN 或内部令牌。 */
@RestController
@RequestMapping("/api/admin/notify")
public class TemplateController {

    private final TemplateService templateService;
    private final NotifyProperties props;

    public TemplateController(TemplateService templateService, NotifyProperties props) {
        this.templateService = templateService;
        this.props = props;
    }

    /**
     * 模板列表。
     *
     * <p>每条带 {@code sceneTerms}：这次标题用的术语来自场景配置还是兜底。
     * 没有这个字段，运维看到标题无法判断「是按配置渲染的」还是「配置没接上、用了兜底」——
     * 两者在界面上长得一模一样，而 t15 的教训正是这种「看起来正常」的静默降级。
     */
    @GetMapping("/templates")
    public R<List<Map<String, Object>>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (NoticeTemplate t : templateService.list()) {
            Map<String, Object> item = new java.util.LinkedHashMap<>();
            item.put("templateCode", t.getTemplateCode());
            item.put("title", t.getTitle());
            item.put("content", t.getContent());
            item.put("channels", t.getChannels());
            item.put("source", t.getSource());
            item.put("updatedAt", t.getUpdatedAt());
            com.campus.notify.service.SceneTemplateTerminology.Terms terms =
                    templateService.termsOf(t.getTemplateCode());
            Map<String, Object> sceneTerms = new java.util.LinkedHashMap<>();
            sceneTerms.put("source", terms.source());
            sceneTerms.put("values", terms.values());
            sceneTerms.put("degraded", terms.degraded());
            sceneTerms.put("stale", terms.stale());
            if (terms.degradeReason() != null) {
                sceneTerms.put("degradeReason", terms.degradeReason());
            }
            item.put("sceneTerms", sceneTerms);
            out.add(item);
        }
        return R.ok(out);
    }

    /**
     * 更新模板。契约要求"改后写 Nacos，动态刷新无需重启"。
     *
     * <p>入参兼容单条对象与数组：前端可能一次提交整表，逐个处理比让前端拆成 N 次请求更实际。
     */
    @PutMapping("/templates")
    public R<List<NoticeTemplate>> update(@RequestBody Object body,
                                          @RequestHeader(value = "X-User-Role", required = false) String role,
                                          @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        if (!"ADMIN".equalsIgnoreCase(role == null ? "" : role)
                && (token == null || !token.equals(props.getSend().getInternalToken()))) {
            throw new BizException(ErrorCode.NO_PERMISSION, "修改模板需要 ADMIN 或内部令牌");
        }
        List<NoticeTemplate> results = new ArrayList<>();
        if (body instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    results.add(templateService.update(fromMap(m)));
                }
            }
        } else if (body instanceof Map<?, ?> m) {
            results.add(templateService.update(fromMap(m)));
        } else {
            throw new BizException(ErrorCode.PARAM_INVALID, "请求体应为模板对象或模板数组");
        }
        return R.ok(results);
    }

    private NoticeTemplate fromMap(Map<?, ?> m) {
        Object code = m.get("templateCode");
        if (code == null || String.valueOf(code).isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "templateCode 不能为空");
        }
        NoticeTemplate t = new NoticeTemplate();
        t.setTemplateCode(String.valueOf(code));
        t.setTitle(m.get("title") == null ? "" : String.valueOf(m.get("title")));
        t.setContent(m.get("content") == null ? "" : String.valueOf(m.get("content")));
        Object channels = m.get("channels");
        List<String> list = new ArrayList<>();
        if (channels instanceof List<?> cl) {
            for (Object o : cl) {
                if (o != null) {
                    list.add(String.valueOf(o).trim().toUpperCase());
                }
            }
        }
        t.setChannels(list);
        return t;
    }
}
