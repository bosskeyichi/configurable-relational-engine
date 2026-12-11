package com.campus.user.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.common.api.ErrorCode;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.constant.RedisKeys;
import com.campus.common.exception.BizException;
import com.campus.common.web.DataScopeGuard;
import com.campus.common.web.SelfIdResolver;
import com.campus.user.client.GraphClient;
import com.campus.user.client.ModerateClient;
import com.campus.user.dto.ClassmateVO;
import com.campus.user.dto.PortraitTagVO;
import com.campus.user.dto.PortraitVO;
import com.campus.user.dto.UpdateProfileRequest;
import com.campus.user.dto.UserProfileVO;
import com.campus.user.entity.PortraitTag;
import com.campus.user.entity.StudentInfo;
import com.campus.user.entity.StudentPortrait;
import com.campus.user.mapper.PortraitTagMapper;
import com.campus.user.mapper.StudentInfoMapper;
import com.campus.user.mapper.StudentPortraitMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 用户资料与画像（API 契约 §2.1–§2.5、§2.7）。所有单资源访问必须过 {@link DataScopeGuard}（L3）。
 */
@Service
public class UserProfileService {

    private static final Logger log = LoggerFactory.getLogger(UserProfileService.class);

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final StudentInfoMapper studentInfoMapper;
    private final StudentPortraitMapper portraitMapper;
    private final PortraitTagMapper tagMapper;
    private final GraphClient graphClient;
    private final ModerateClient moderateClient;
    private final StringRedisTemplate redisTemplate;
    private final SelfIdResolver selfIdResolver;
    /**
     * 标签展示名来源。为 null 时回落 tag_code（单测直连构造走这条）。
     *
     * <p>为什么不强制注入：标签展示名是旁路展示，缺一个网络依赖不该让每个单测
     * 都被迫起假 HTTP。回落 code 而不是 tag_name，口径仍然只有一个。
     */
    private PortraitTagLabelService tagLabelService;

    public UserProfileService(StudentInfoMapper studentInfoMapper, StudentPortraitMapper portraitMapper,
                              PortraitTagMapper tagMapper, GraphClient graphClient,
                              ModerateClient moderateClient, StringRedisTemplate redisTemplate,
                              SelfIdResolver selfIdResolver) {
        this.studentInfoMapper = studentInfoMapper;
        this.portraitMapper = portraitMapper;
        this.tagMapper = tagMapper;
        this.graphClient = graphClient;
        this.moderateClient = moderateClient;
        this.redisTemplate = redisTemplate;
        this.selfIdResolver = selfIdResolver;
    }

    /** 容器注入标签展示名服务；单测不注入时回落 tag_code。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTagLabelService(PortraitTagLabelService tagLabelService) {
        this.tagLabelService = tagLabelService;
    }

    /** 当前登录者对应的学生业务主键（学生=学号）。 */
    private long myStudentId(UserPrincipal principal) {
        return selfIdResolver.resolve(principal);
    }

    /**
     * §2.1 本人资料：本人返回全量，脱敏交由调用方判断。
     *
     * <p>非学生账号（企业员工 1001、医院医护 7001）没有 studentId 映射，
     * 直接 requireStudent 会抛 40002「学生不存在」，前端「我的档案」就整页报错。
     * 这类账号的资料在账号侧（姓名/账号/角色/场景），不该拿学生表去要求它存在。
     * 判据用「有没有学生映射」而不是「场景是不是校园」：管理员与教师同样没有映射。
     */
    public UserProfileVO me(UserPrincipal principal) {
        long studentId = myStudentIdOrZero(principal);
        if (studentId <= 0) {
            return accountProfile(principal);
        }
        StudentInfo info = studentInfoMapper.selectById(studentId);
        if (info == null) {
            // 有映射但库里没有：这是数据不一致，返回账号级资料并让前端如实显示「未建档」，
            // 不抛 40002 —— 那会把「还没灌演示数据」说成「学生不存在」。
            return accountProfile(principal);
        }
        return toProfile(info, true);
    }

    /** 学生映射；没有映射时返回 0（不抛错，交给调用方决定回退口径）。 */
    private long myStudentIdOrZero(UserPrincipal principal) {
        try {
            return myStudentId(principal);
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    /** 账号级资料：没有学生档案时用它兜底，字段名与 UserProfileVO 一致。 */
    private UserProfileVO accountProfile(UserPrincipal principal) {
        UserProfileVO vo = new UserProfileVO();
        vo.setName(principal.getName());
        vo.setStudentId(null);
        return vo;
    }

    /** §2.2 更新本人资料：签名过敏感词审核（ADR-13）。 */
    public void updateMe(UserPrincipal principal, UpdateProfileRequest request) {
        if (request.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "至少提供一项待更新字段");
        }
        if (request.getSignature() != null && !request.getSignature().isBlank()) {
            List<String> hits = moderateClient.check(request.getSignature());
            if (!hits.isEmpty()) {
                throw new BizException(ErrorCode.STATE_CONFLICT, "签名包含敏感词: " + String.join(",", hits));
            }
        }
        StudentInfo info = requireStudent(myStudentId(principal));
        StudentInfo update = new StudentInfo();
        update.setStudentId(info.getStudentId());
        update.setSignature(request.getSignature());
        update.setPhone(request.getPhone());
        update.setEmail(request.getEmail());
        update.setAvatarUrl(request.getAvatarFileId() == null ? null
                : "/api/files/" + request.getAvatarFileId() + "/url");
        studentInfoMapper.updateById(update);
        redisTemplate.delete(RedisKeys.userInfo(info.getStudentId()));
        log.info("资料已更新 studentId={}", info.getStudentId());
    }

    /** §2.3 查询画像：数据范围校验失败返回 403/30002（不返回空）。 */
    public PortraitVO portrait(UserPrincipal principal, long studentId) {
        StudentInfo info = requireStudent(studentId);
        DataScopeGuard.checkStudent(principal, studentId, info.getClassId(), null, selfIdResolver);
        StudentPortrait portrait = portraitMapper.selectById(studentId);
        if (portrait == null) {
            throw new BizException(ErrorCode.PORTRAIT_NOT_READY);
        }
        PortraitVO vo = new PortraitVO();
        vo.setStudentId(studentId);
        vo.setName(info.getName());
        vo.setDeptName(info.getDeptName());
        vo.setClassName(info.getClassName());
        vo.setActivityLevel(portrait.getActivityLevel());
        vo.setPotentialScore(portrait.getPotentialScore());

        Map<String, BigDecimal> components = new LinkedHashMap<>();
        components.put("score", portrait.getScoreComponent());
        components.put("borrow", portrait.getBorrowComponent());
        components.put("courseBreadth", portrait.getCourseBreadthComponent());
        components.put("club", portrait.getClubComponent());
        components.put("honor", portrait.getHonorComponent());
        vo.setComponents(components);

        vo.setInterestTags(splitTags(portrait.getInterestTags()));
        vo.setCommunityLabel(portrait.getCommunityLabel());

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("gpa", portrait.getGpa());
        metrics.put("failCourseCount", portrait.getFailCourseCount());
        // 金额按契约以字符串返回（§0.1）
        metrics.put("consumeAvg30d", portrait.getConsumeAvg30d() == null
                ? null : portrait.getConsumeAvg30d().setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
        metrics.put("borrowCount90d", portrait.getBorrowCount90d());
        vo.setMetrics(metrics);

        // ADR-09：必须返回数据截止时间
        vo.setDataAsOf(portrait.getDataAsOf() == null ? null : portrait.getDataAsOf().format(TS));
        vo.setAlgoVersion(portrait.getAlgoVersion());
        return vo;
    }

    /**
     * §2.4 画像标签列表：按 weight 降序。
     *
     * <p><b>展示名不走表里的 {@code tag_name}</b>（第十六轮 t34）：那一列是数据不是配置，
     * 用它做展示名会让「改文案要重跑批处理」，也会出现同一份数据在两处叫不同名字。
     * 现在统一走场景配置的 terminology，配置缺失时回落 {@code tag_code}——
     * 不回落历史 {@code tag_name}，避免同一字段两个来源。
     */
    public List<PortraitTagVO> tags(UserPrincipal principal, long studentId) {
        StudentInfo info = requireStudent(studentId);
        DataScopeGuard.checkStudent(principal, studentId, info.getClassId(), null, selfIdResolver);
        List<PortraitTag> tags = tagMapper.selectList(Wrappers.<PortraitTag>lambdaQuery()
                .eq(PortraitTag::getStudentId, studentId)
                .orderByDesc(PortraitTag::getWeight));
        // 批量解析：一次请求里 N 个 code 只取一份快照。
        // tagLabelService 为 null（未接场景配置）时回落 code，不回落历史 tag_name。
        Map<String, String> labels = tagLabelService == null
                ? Map.of()
                : tagLabelService.labelsOf(tags.stream().map(PortraitTag::getTagCode).toList()).values();
        return tags.stream()
                .map(t -> new PortraitTagVO(t.getTagCode(),
                        labels.getOrDefault(t.getTagCode(), t.getTagCode()),
                        t.getWeight()))
                .toList();
    }

    /** §2.5 可能认识的人：Feign 读 graph-service（ADR-07 读多服务允许）。 */
    public List<ClassmateVO> classmates(UserPrincipal principal, int limit) {
        int size = Math.max(1, Math.min(limit, 50));
        long myId = myStudentId(principal);
        List<Map<String, Object>> rows = graphClient.classmates(myId, size);
        if (rows.isEmpty()) {
            // graph-service 未上线时的兜底：同班同学（只读本地库，不写图）
            StudentInfo me = requireStudent(myId);
            if (me.getClassId() == null) {
                return List.of();
            }
            return studentInfoMapper.selectList(Wrappers.<StudentInfo>lambdaQuery()
                            .eq(StudentInfo::getClassId, me.getClassId())
                            .ne(StudentInfo::getStudentId, me.getStudentId())
                            .last("LIMIT " + size))
                    .stream()
                    .map(s -> new ClassmateVO(s.getStudentId(), s.getName(), "同班同学", 0.5))
                    .toList();
        }
        return rows.stream()
                .map(row -> new ClassmateVO(
                        toLong(row.get("studentId")),
                        String.valueOf(row.getOrDefault("name", "")),
                        String.valueOf(row.getOrDefault("reason", "")),
                        toDouble(row.get("similarity"))))
                .toList();
    }

    /** 学生分页的可见性判定（供 §2.7 使用）。 */
    public void checkStudentVisible(UserPrincipal principal, StudentInfo info) {
        DataScopeGuard.checkStudent(principal, info.getStudentId(), info.getClassId(), null, selfIdResolver);
    }

    public StudentInfo requireStudent(long studentId) {
        StudentInfo info = studentInfoMapper.selectById(studentId);
        if (info == null) {
            throw new BizException(ErrorCode.STUDENT_NOT_FOUND);
        }
        return info;
    }

    private static UserProfileVO toProfile(StudentInfo info, boolean self) {
        UserProfileVO vo = new UserProfileVO();
        vo.setStudentId(info.getStudentId());
        vo.setName(info.getName());
        vo.setGender(info.getGender());
        vo.setDeptName(info.getDeptName());
        vo.setMajorName(info.getMajorName());
        vo.setGrade(info.getGrade());
        vo.setClassName(info.getClassName());
        // 手机/邮箱：本人全量，他人脱敏（契约 §2.1）
        vo.setPhone(self ? info.getPhone() : maskPhone(info.getPhone()));
        vo.setEmail(self ? info.getEmail() : maskEmail(info.getEmail()));
        vo.setAvatarUrl(info.getAvatarUrl());
        vo.setSignature(info.getSignature());
        return vo;
    }

    static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    static String maskEmail(String email) {
        if (email == null || !email.contains("@")) {
            return email;
        }
        int at = email.indexOf('@');
        String name = email.substring(0, at);
        return (name.isEmpty() ? "*" : name.charAt(0) + "***") + email.substring(at);
    }

    private static List<String> splitTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    private static Long toLong(Object v) {
        if (v == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Double toDouble(Object v) {
        if (v == null) {
            return null;
        }
        try {
            return Double.parseDouble(String.valueOf(v));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}