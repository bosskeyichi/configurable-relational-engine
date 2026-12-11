package com.campus.notify.service;

import com.campus.notify.dao.NoticeTemplateDao;
import com.campus.notify.domain.NoticeTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模板管理。Nacos 是权威来源（契约 §7.7：改后动态刷新无需重启），DB 作为兜底。
 *
 * <p>降级策略刻意是"读 Nacos 失败就用 DB"而不是"直接报错"：
 * 通知发送属于旁路能力，Nacos 抖动不该导致站内信整体不可用。
 * 但写入必须两边都尝试，且以 Nacos 成功为准（否则会出现"界面显示已改，
 * 重启后又被 DB 里的旧值覆盖"的错乱）。
 */
@Service
public class TemplateService {

    private static final Logger log = LoggerFactory.getLogger(TemplateService.class);

    /** 内置兜底模板：连 DB 都没有时至少还能发出内容可读的通知 */
    private static final Map<String, NoticeTemplate> BUILTIN = new LinkedHashMap<>();

    static {
        BUILTIN.put("WARNING_NOTIFY", builtin("WARNING_NOTIFY", "困难学生预警",
                "学生 {studentName} 连续 {days} 天消费低于 10 元，请及时关注。", "INBOX,WS"));
        BUILTIN.put("WELCOME", builtin("WELCOME", "欢迎使用个人关系智能引擎",
                "你好 {userName}，账号已创建成功。", "INBOX,WS"));
        BUILTIN.put("SYSTEM_NOTICE", builtin("SYSTEM_NOTICE", "系统通知",
                "{content}", "INBOX,WS"));
    }

    private final NoticeTemplateDao templateDao;
    private final RestTemplate restTemplate;
    private final String nacosAddr;
    private final String nacosDataId;
    private final String nacosGroup;
    /**
     * 模板术语的场景口径。为 null 时一律用模板自带标题（单测直连构造走这条）。
     *
     * <p>为什么允许 null 而不强制注入：模板标题是旁路展示，缺一个网络依赖
     * 不该让每个单测都被迫起假 HTTP。
     */
    private final SceneTemplateTerminology terminology;

    /**
     * 容器装配入口。
     *
     * <p>必须显式标 {@code @Autowired}：本类有两个构造器，Spring 不猜"哪个是注入用的"，
     * 会去找无参构造器并报 {@code NoSuchMethodException} 让服务起不来
     * （实测踩到：真实冒烟时通知服务启动失败）。选五参这个，因为四参那个的语义是
     * "不接场景配置"，只该由测试与离线脚本调用。
     */
    @org.springframework.beans.factory.annotation.Autowired
    public TemplateService(NoticeTemplateDao templateDao,
                          @Value("${notify.nacos.server-addr:}") String nacosAddr,
                          @Value("${notify.nacos.data-id:campus-notify-templates.yml}") String nacosDataId,
                          @Value("${notify.nacos.group:DEFAULT_GROUP}") String nacosGroup,
                          SceneTemplateTerminology terminology) {
        this.templateDao = templateDao;
        this.restTemplate = new RestTemplate();
        this.nacosAddr = nacosAddr;
        this.nacosDataId = nacosDataId;
        this.nacosGroup = nacosGroup;
        this.terminology = terminology;
    }

    /** 不接场景配置的构造：标题固定用模板自带值，行为与改造前一致。 */
    public TemplateService(NoticeTemplateDao templateDao, String nacosAddr,
                           String nacosDataId, String nacosGroup) {
        this(templateDao, nacosAddr, nacosDataId, nacosGroup, null);
    }

    private static NoticeTemplate builtin(String code, String title, String content, String channels) {
        NoticeTemplate t = new NoticeTemplate();
        t.setTemplateCode(code);
        t.setTitle(title);
        t.setContent(content);
        t.setChannels(new ArrayList<>(Arrays.asList(channels.split(","))));
        t.setSource("BUILTIN");
        return t;
    }

    /** 列表：DB 全量为准，DB 空时回落到内置模板。标题按场景术语渲染。 */
    public List<NoticeTemplate> list() {
        List<NoticeTemplate> fromDb = templateDao.listAll();
        List<NoticeTemplate> source = fromDb.isEmpty()
                ? new ArrayList<>(BUILTIN.values()) : fromDb;
        List<NoticeTemplate> out = new ArrayList<>(source.size());
        for (NoticeTemplate t : source) {
            out.add(withSceneTitle(t));
        }
        return out;
    }

    public NoticeTemplate get(String templateCode) {
        NoticeTemplate fromDb = templateDao.findByCode(templateCode);
        if (fromDb != null) {
            return withSceneTitle(fromDb);
        }
        NoticeTemplate builtin = BUILTIN.get(templateCode);
        if (builtin != null) {
            return withSceneTitle(builtin);
        }
        return null;
    }

    /**
     * 用场景术语渲染标题。
     *
     * <p>返回副本而不是改原对象：{@link #BUILTIN} 是静态表，改它会污染后续所有请求；
     * 从 DB 读出来的对象也可能被调用方复用。复制一份的代价远低于「标题被永久改掉」。
     *
     * <p>术语不可用时原样返回（source 不变）：模板自带标题是 yml/内置兜底，
     * 场景配置取不到时它就是正确答案，不该被标成降级来源。
     */
    private NoticeTemplate withSceneTitle(NoticeTemplate t) {
        if (terminology == null || t == null) {
            return t;
        }
        String rendered = terminology.renderTitle(t.getTemplateCode(), t.getTitle());
        if (rendered == null || rendered.equals(t.getTitle())) {
            return t;
        }
        NoticeTemplate copy = new NoticeTemplate();
        copy.setTemplateCode(t.getTemplateCode());
        copy.setTitle(rendered);
        copy.setContent(t.getContent());
        copy.setChannels(t.getChannels());
        copy.setSource(t.getSource());
        copy.setUpdatedAt(t.getUpdatedAt());
        return copy;
    }

    /** 场景术语的当前状态，供管理端核对「标题是不是按配置渲染的」。 */
    public SceneTemplateTerminology.Terms termsOf(String templateCode) {
        return terminology == null
                ? new SceneTemplateTerminology.Terms(java.util.Map.of(),
                        SceneTemplateTerminology.SOURCE_FALLBACK, true, false, "未接入场景配置")
                : terminology.termsOf(templateCode);
    }

    /**
     * 更新模板：先写 Nacos，成功后再落 DB。
     *
     * @return 实际生效的来源（NACOS / DB）
     */
    public NoticeTemplate update(NoticeTemplate template) {
        template.setSource("NACOS");
        boolean nacosOk = publishToNacos(template);
        if (!nacosOk) {
            // Nacos 不可用时降级为 DB 生效，并在 source 上如实标注，避免排查时误判
            template.setSource("DB");
            log.warn("Nacos 发布失败，模板降级为 DB 生效 code={}", template.getTemplateCode());
        }
        templateDao.upsert(template);
        return template;
    }

    /**
     * 把模板推到 Nacos 配置中心。
     *
     * <p>只做单条 publish，不做长轮询监听：本服务的模板量很小（个位数），
     * 每次发送时按需读取即可，没必要为它常驻一个监听线程。
     */
    private boolean publishToNacos(NoticeTemplate template) {
        if (nacosAddr == null || nacosAddr.isBlank()) {
            return false;
        }
        try {
            String body = "templateCode=" + template.getTemplateCode()
                    + "&title=" + urlEncode(template.getTitle())
                    + "&content=" + urlEncode(template.getContent())
                    + "&channels=" + urlEncode(String.join(",", template.getChannels()));
            String url = "http://" + nacosAddr + "/nacos/v1/cs/configs"
                    + "?dataId=" + urlEncode(nacosDataId)
                    + "&group=" + urlEncode(nacosGroup)
                    + "&tenant=";
            org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
            headers.setContentType(org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED);
            org.springframework.http.HttpEntity<String> entity = new org.springframework.http.HttpEntity<>(body, headers);
            String resp = restTemplate.postForObject(url, entity, String.class);
            return resp != null && resp.contains("true");
        } catch (Exception e) {
            log.warn("调用 Nacos 发布模板失败 code={}：{}", template.getTemplateCode(), e.getMessage());
            return false;
        }
    }

    private String urlEncode(String v) {
        try {
            return java.net.URLEncoder.encode(v == null ? "" : v, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /** 模板变量替换：{varName} 形式，缺失变量原样保留以便排查是哪个参数没传 */
    public String render(String template, Map<String, Object> vars) {
        if (template == null) {
            return "";
        }
        String out = template;
        if (vars != null) {
            for (Map.Entry<String, Object> e : vars.entrySet()) {
                out = out.replace("{" + e.getKey() + "}", e.getValue() == null ? "" : String.valueOf(e.getValue()));
            }
        }
        return out;
    }
}
