package com.campus.user.service;

import com.campus.common.api.ErrorCode;
import com.campus.common.auth.DataScope;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.exception.BizException;
import com.campus.user.client.GraphClient;
import com.campus.user.client.ModerateClient;
import com.campus.user.dto.PortraitVO;
import com.campus.user.dto.UserProfileVO;
import com.campus.user.entity.StudentInfo;
import com.campus.user.entity.StudentPortrait;
import com.campus.user.mapper.PortraitTagMapper;
import com.campus.user.mapper.StudentInfoMapper;
import com.campus.user.mapper.StudentPortraitMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 画像查询与数据范围越权（Q-C2 / ADR-09）单测。
 */
@ExtendWith(MockitoExtension.class)
class UserProfileServiceTest {

    @Mock private StudentInfoMapper studentInfoMapper;
    @Mock private StudentPortraitMapper portraitMapper;
    @Mock private PortraitTagMapper tagMapper;
    @Mock private GraphClient graphClient;
    @Mock private StringRedisTemplate redisTemplate;

    private final ModerateClient moderateClient = new ModerateClient();
    /**
     * 生产实现见 user-service/src/main/java/com/campus/user/config/StudentSelfIdResolver.java：
     * 只认账号表登记的学号，未绑定就抛 40002。测试直接用生产类，避免"测试替身比生产宽松"
     * 把 A-03 那类靠 account 猜测的实现又放回来。
     */
    private final com.campus.common.web.SelfIdResolver selfIdResolver =
            new com.campus.user.config.StudentSelfIdResolver();
    private UserProfileService service;

    @BeforeEach
    void setUp() {
        service = new UserProfileService(studentInfoMapper, portraitMapper, tagMapper,
                graphClient, moderateClient, redisTemplate, selfIdResolver);
        lenient().when(studentInfoMapper.selectById(anyLong())).thenReturn(student(20210001L, 301L));
    }

    private static StudentInfo student(long id, Long classId) {
        StudentInfo info = new StudentInfo();
        info.setStudentId(id);
        info.setName("张三");
        info.setDeptId(1L);
        info.setDeptName("计算机学院");
        info.setClassId(classId);
        info.setClassName("软工2101");
        info.setGrade(2021);
        info.setPhone("13800001234");
        info.setEmail("zhangsan@edu.cn");
        return info;
    }

    private static StudentPortrait portrait() {
        StudentPortrait p = new StudentPortrait();
        p.setStudentId(20210001L);
        p.setActivityLevel("HIGH");
        p.setPotentialScore(new BigDecimal("78.40"));
        p.setScoreComponent(new BigDecimal("82.00"));
        p.setBorrowComponent(new BigDecimal("66.70"));
        p.setCourseBreadthComponent(new BigDecimal("50.00"));
        p.setClubComponent(new BigDecimal("80.00"));
        p.setHonorComponent(new BigDecimal("60.00"));
        p.setInterestTags("计算机/编程,科幻小说");
        p.setConsumeAvg30d(new BigDecimal("23.5"));
        p.setBorrowCount90d(8);
        p.setFailCourseCount(1);
        p.setGpa(new BigDecimal("3.42"));
        p.setDataAsOf(LocalDateTime.of(2026, 11, 23, 2, 15));
        p.setAlgoVersion("v1");
        return p;
    }

    private static UserPrincipal self(long id) {
        // 学号显式给出：userId 是 auth 自增主键，与学号无关
        return new UserPrincipal(id, "20210001", 20210001L, "张三", List.of("STUDENT"),
                List.of("user:portrait:self"), DataScope.SELF);
    }

    private static UserPrincipal counselor(long classId) {
        return new UserPrincipal(9001L, "C2021001", "辅导员", List.of("COUNSELOR"),
                List.of("user:student:list"), DataScope.clazz(String.valueOf(classId)));
    }

    @Test
    @DisplayName("SELF 按学号解析：自增 id(1) ≠ 学号(20210001) 时学生仍能查自己")
    void selfResolvedByStudentNo() {
        when(portraitMapper.selectById(20210001L)).thenReturn(portrait());
        // principal.userId=1 是 auth 自增主键；学号来自账号表映射，不是从 account 猜出来的
        UserPrincipal p = new UserPrincipal(1L, "20210001", 20210001L, "张三", List.of("STUDENT"),
                List.of("user:portrait:self"), DataScope.SELF);
        PortraitVO vo = service.portrait(p, 20210001L);
        assertThat(vo.getStudentId()).isEqualTo(20210001L);
    }

    @Test
    @DisplayName("学生查自己画像：返回 8 个契约字段，金额转字符串，dataAsOf 必填")
    void portraitSelf() {
        when(portraitMapper.selectById(20210001L)).thenReturn(portrait());

        PortraitVO vo = service.portrait(self(20210001L), 20210001L);

        assertThat(vo.getStudentId()).isEqualTo(20210001L);
        assertThat(vo.getActivityLevel()).isEqualTo("HIGH");
        assertThat(vo.getPotentialScore()).isEqualByComparingTo("78.40");
        assertThat(vo.getComponents()).containsEntry("score", new BigDecimal("82.00"))
                .hasSize(5);
        assertThat(vo.getInterestTags()).containsExactly("计算机/编程", "科幻小说");
        assertThat(vo.getMetrics().get("consumeAvg30d")).isEqualTo("23.50");
        assertThat(vo.getDataAsOf()).isEqualTo("2026-11-23 02:15:00");
        assertThat(vo.getAlgoVersion()).isEqualTo("v1");
    }

    @Test
    @DisplayName("学生查他人画像 → 403/30002（不返回空列表）")
    void portraitOtherStudentForbidden() {
        assertThatThrownBy(() -> service.portrait(self(20210001L), 20210002L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.DATA_SCOPE_FORBIDDEN));
    }

    @Test
    @DisplayName("辅导员查本班学生允许，跨班拒绝")
    void counselorScope() {
        when(portraitMapper.selectById(anyLong())).thenReturn(portrait());
        StudentInfo other = student(20210002L, 302L);
        when(studentInfoMapper.selectById(20210002L)).thenReturn(other);

        assertThat(service.portrait(counselor(301), 20210001L)).isNotNull();

        assertThatThrownBy(() -> service.portrait(counselor(301), 20210002L))
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.DATA_SCOPE_FORBIDDEN));
    }

    @Test
    @DisplayName("画像未产出返回 60004")
    void portraitNotReady() {
        when(portraitMapper.selectById(20210001L)).thenReturn(null);
        assertThatThrownBy(() -> service.portrait(self(20210001L), 20210001L))
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.PORTRAIT_NOT_READY));
    }

    @Test
    @DisplayName("学生不存在返回 40002")
    void studentNotFound() {
        when(studentInfoMapper.selectById(999L)).thenReturn(null);
        assertThatThrownBy(() -> service.portrait(self(999L), 999L))
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.STUDENT_NOT_FOUND));
    }

    @Test
    @DisplayName("手机号与邮箱脱敏规则")
    void masking() {
        assertThat(UserProfileService.maskPhone("13800001234")).isEqualTo("138****1234");
        assertThat(UserProfileService.maskEmail("zhangsan@edu.cn")).isEqualTo("z***@edu.cn");
    }

    @Test
    @DisplayName("签名含敏感词 → 40005（ADR-13）")
    void signatureModeration() {
        var request = new com.campus.user.dto.UpdateProfileRequest();
        request.setSignature("代考包过");
        assertThatThrownBy(() -> service.updateMe(self(20210001L), request))
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.STATE_CONFLICT));
    }

    @Test
    @DisplayName("可能认识的人：图为空时降级同班同学，不抛异常")
    void classmatesFallback() {
        when(graphClient.classmates(anyLong(), anyInt())).thenReturn(List.of());
        when(studentInfoMapper.selectList(org.mockito.ArgumentMatchers.any())).thenReturn(List.of());

        assertThat(service.classmates(self(20210001L), 10)).isEmpty();
    }

    // ------------------------------------------------------------------ A-03 三态

    @Test
    @DisplayName("A-03 学生态·已绑定学号：account 不是学号也能查到自己的资料")
    void studentWithBoundStudentId() {
        // account=zhangsan 完全不是数字，旧实现会退化成 userId=7，查不到任何学生
        UserPrincipal p = new UserPrincipal(7L, "zhangsan", 20210001L, "张三", List.of("STUDENT"),
                List.of("user:profile:read"), DataScope.SELF);

        assertThat(service.me(p).getStudentId()).isEqualTo(20210001L);
    }

    @Test
    @DisplayName("A-03 学生态·未绑定学号：回账号级资料，但绝不拿 account 顶替学号")
    void studentWithoutStudentId() {
        /* 这条守的仍是 A-03 的原始约束：account 是全数字也不许当学号。
         *
         * 行为从「抛 40002」改成了「回账号级资料」，原因是企业员工 1001、医院医护 7001
         * 这类账号本就没有学生映射，直接抛错会让「我的档案」整页报错——
         * 那不是「学生不存在」，是「这个账号不是学生」。
         * 所以断言从「必须抛错」改成「必须不抛错，且 studentId 为 null」：
         * 只要有人拿 account 顶替学号，studentId 就不再是 null，这条会立刻红。 */
        UserPrincipal p = new UserPrincipal(7L, "20210009", null, "李四", List.of("STUDENT"),
                List.of("user:profile:read"), DataScope.SELF);

        UserProfileVO vo = service.me(p);
        assertThat(vo.getStudentId()).isNull();
        assertThat(vo.getName()).isEqualTo("李四");
    }

    @Test
    @DisplayName("A-03 教师态：无学号，SELF 分支不成立，查学生按数据范围判定")
    void teacherWithoutStudentId() {
        UserPrincipal teacher = new UserPrincipal(8L, "10001", null, "李老师", List.of("TEACHER"),
                List.of("user:portrait:read"), DataScope.college("1"));

        // 教师没有学号：查自己的资料回账号级资料，同样不会误拿 userId 当学号
        UserProfileVO self = service.me(teacher);
        assertThat(self.getStudentId()).isNull();
        assertThat(self.getName()).isEqualTo("李老师");
        // 但按院系范围查学生是允许的（授课集合未配置时不额外收窄，见 RISK-SCOPE-01）
        when(portraitMapper.selectById(20210001L)).thenReturn(portrait());
        assertThat(service.portrait(teacher, 20210001L)).isNotNull();
    }

    @Test
    @DisplayName("A-03 管理员态：无学号，ALL 范围查任意学生")
    void adminWithoutStudentId() {
        UserPrincipal admin = new UserPrincipal(1L, "admin", null, "系统管理员", List.of("ADMIN"),
                List.of("user:portrait:read"), DataScope.ALL);

        // 管理员没有「自己的学号」这个概念，查自己回账号级资料（studentId 为 null）
        UserProfileVO adminSelf = service.me(admin);
        assertThat(adminSelf.getStudentId()).isNull();
        assertThat(adminSelf.getName()).isEqualTo("系统管理员");
        // 查学生不受影响
        when(portraitMapper.selectById(20210001L)).thenReturn(portrait());
        assertThat(service.portrait(admin, 20210001L).getStudentId()).isEqualTo(20210001L);
    }
}