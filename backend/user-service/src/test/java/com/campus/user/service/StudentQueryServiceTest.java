package com.campus.user.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.campus.common.api.PageResult;
import com.campus.common.auth.DataScope;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.web.DataScopeCondition;
import com.campus.user.dto.StudentItemVO;
import com.campus.user.entity.StudentInfo;
import com.campus.user.entity.StudentPortrait;
import com.campus.user.mapper.StudentInfoMapper;
import com.campus.user.mapper.StudentPortraitMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 学生分页的数据范围单测：辅导员范围为空时不得返回任何学生（防越权泄露）。
 */
@ExtendWith(MockitoExtension.class)
class StudentQueryServiceTest {

    @Mock private StudentInfoMapper studentInfoMapper;
    @Mock private StudentPortraitMapper portraitMapper;

    private StudentQueryService service;

    @BeforeEach
    void setUp() {
        service = new StudentQueryService(studentInfoMapper, portraitMapper);
    }

    private static UserPrincipal counselor() {
        return new UserPrincipal(9001L, "C2021001", "辅导员", List.of("COUNSELOR"),
                List.of("user:student:list"), DataScope.clazz("301"));
    }

    @Test
    @DisplayName("教师授课集合为空 → 立即返回空页，不查库")
    void emptyTeachingSetReturnsEmpty() {
        DataScopeCondition condition = DataScopeCondition.empty();
        condition.setTeachingStudentIds(new java.util.HashSet<Long>());

        PageResult<StudentItemVO> result = service.page(counselor(), condition, 1, 20,
                null, null, null, null, null, null, null);

        assertThat(result.getRecords()).isEmpty();
        assertThat(result.getTotal()).isZero();
    }

    @Test
    @DisplayName("分页插件未生效时 total=0 但有记录，必须用 count 兜底而不是显示 0")
    void totalFallsBackToCountWhenPluginMissing() {
        DataScopeCondition condition = DataScopeCondition.empty();
        condition.setUnrestricted(true);
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<StudentInfo> page =
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 1);
        StudentInfo info = new StudentInfo();
        info.setStudentId(20210001L);
        page.setRecords(List.of(info));
        page.setTotal(0); // 模拟插件缺失：只 LIMIT 不 COUNT
        when(studentInfoMapper.selectPage(any(), any())).thenReturn(page);
        when(studentInfoMapper.selectCount(any())).thenReturn(2L);

        PageResult<StudentItemVO> result = service.page(counselor(), condition, 1, 1,
                null, null, null, null, null, null, null);

        assertThat(result.getTotal()).isEqualTo(2L);
        assertThat(result.getPages()).isEqualTo(2L);
    }

    @Test
    @DisplayName("画像字段透出：activityLevel/potentialScore/failCourseCount/dataAsOf")
    void mapPortraitFields() {
        StudentInfo info = new StudentInfo();
        info.setStudentId(20210001L);
        info.setName("张三");
        info.setDeptName("计算机学院");
        info.setClassName("软工2101");
        info.setClassId(301L);

        StudentPortrait portrait = new StudentPortrait();
        portrait.setStudentId(20210001L);
        portrait.setActivityLevel("HIGH");
        portrait.setPotentialScore(new BigDecimal("78.40"));
        portrait.setFailCourseCount(1);
        portrait.setDataAsOf(LocalDateTime.of(2026, 11, 23, 2, 15));

        IPage<StudentInfo> page = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 20, 1);
        page.setRecords(List.of(info));
        when(studentInfoMapper.selectPage(any(), any())).thenReturn(page);
        when(portraitMapper.selectBatchIds(any())).thenReturn(List.of(portrait));

        DataScopeCondition condition = DataScopeCondition.empty();
        condition.setClassId(301L);

        PageResult<StudentItemVO> result = service.page(counselor(), condition, 1, 20,
                null, null, null, null, null, null, null);

        assertThat(result.getRecords()).hasSize(1);
        StudentItemVO item = result.getRecords().get(0);
        assertThat(item.getActivityLevel()).isEqualTo("HIGH");
        assertThat(item.getPotentialScore()).isEqualByComparingTo("78.40");
        assertThat(item.getDataAsOf()).isEqualTo("2026-11-23 02:15:00");
    }

    @Test
    @DisplayName("潜在分区间过滤生效")
    void filterByPotentialRange() {
        StudentInfo info = new StudentInfo();
        info.setStudentId(20210001L);
        info.setClassId(301L);
        StudentPortrait portrait = new StudentPortrait();
        portrait.setStudentId(20210001L);
        portrait.setPotentialScore(new BigDecimal("50.00"));

        IPage<StudentInfo> page = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 20, 1);
        page.setRecords(List.of(info));
        when(studentInfoMapper.selectPage(any(), any())).thenReturn(page);
        when(portraitMapper.selectBatchIds(any())).thenReturn(List.of(portrait));

        DataScopeCondition condition = DataScopeCondition.empty();
        condition.setClassId(301L);

        PageResult<StudentItemVO> result = service.page(counselor(), condition, 1, 20,
                null, null, null, null, null, new BigDecimal("70"), null);

        assertThat(result.getRecords()).isEmpty();
    }
}
