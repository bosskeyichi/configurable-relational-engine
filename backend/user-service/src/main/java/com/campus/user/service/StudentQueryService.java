package com.campus.user.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.campus.common.api.ErrorCode;
import com.campus.common.api.PageResult;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.exception.BizException;
import com.campus.common.web.DataScopeCondition;
import com.campus.common.web.DataScopeFilter;
import com.campus.user.dto.StudentItemVO;
import com.campus.user.entity.StudentInfo;
import com.campus.user.entity.StudentPortrait;
import com.campus.user.mapper.StudentInfoMapper;
import com.campus.user.mapper.StudentPortraitMapper;
import org.springframework.stereotype.Service;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 学生分页（API 契约 §2.7）：L3 数据范围由 {@link DataScopeFilter} 自动注入。
 */
@Service
public class StudentQueryService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final StudentInfoMapper studentInfoMapper;
    private final StudentPortraitMapper portraitMapper;
    private final com.campus.common.web.SelfIdResolver selfIdResolver;

    /** 单测用：不注入解析器时按「自增主键即业务主键」处理。 */
    public StudentQueryService(StudentInfoMapper studentInfoMapper, StudentPortraitMapper portraitMapper) {
        this(studentInfoMapper, portraitMapper, com.campus.common.web.SelfIdResolver.DEFAULT);
    }

    /** 两个构造器并存时 Spring 无法自动选择，必须显式标注生产用构造器。 */
    @org.springframework.beans.factory.annotation.Autowired
    public StudentQueryService(StudentInfoMapper studentInfoMapper, StudentPortraitMapper portraitMapper,
                               com.campus.common.web.SelfIdResolver selfIdResolver) {
        this.studentInfoMapper = studentInfoMapper;
        this.portraitMapper = portraitMapper;
        this.selfIdResolver = selfIdResolver;
    }

    /**
     * 分页查询。scopeCondition 由切面填充：辅导员→class_id，教师→院系+授课集合，管理员→无限制，学生→自身。
     */
    @DataScopeFilter(selfSupported = false)
    public PageResult<StudentItemVO> page(UserPrincipal principal, DataScopeCondition scopeCondition,
                                          long page, long size, String keyword, Long deptId, Long classId,
                                          Integer grade, String activityLevel,
                                          java.math.BigDecimal minPotential, java.math.BigDecimal maxPotential) {
        LambdaQueryWrapper<StudentInfo> wrapper = Wrappers.<StudentInfo>lambdaQuery()
                .eq(keyword != null && !keyword.isBlank(), StudentInfo::getName, keyword)
                .eq(deptId != null, StudentInfo::getDeptId, deptId)
                .eq(classId != null, StudentInfo::getClassId, classId)
                .eq(grade != null, StudentInfo::getGrade, grade)
                .orderByAsc(StudentInfo::getStudentId);

        if (!scopeCondition.isUnrestricted()) {
            if (scopeCondition.getClassId() != null) {
                wrapper.eq(StudentInfo::getClassId, scopeCondition.getClassId());
            }
            if (scopeCondition.getCollegeId() != null) {
                wrapper.eq(StudentInfo::getDeptId, scopeCondition.getCollegeId());
            }
            if (scopeCondition.getSelfId() != null) {
                // 切面填的是 SelfIdResolver 解析后的业务主键（学生=学号）
                wrapper.eq(StudentInfo::getStudentId, scopeCondition.getSelfId());
            }
            if (scopeCondition.hasTeachingFilter()) {
                if (scopeCondition.getTeachingStudentIds().isEmpty()) {
                    return PageResult.of(List.of(), 0L, page, size);
                }
                wrapper.in(StudentInfo::getStudentId, scopeCondition.getTeachingStudentIds());
            }
        }

        IPage<StudentInfo> infoPage = studentInfoMapper.selectPage(Page.of(page, size), wrapper);
        List<StudentInfo> infos = infoPage.getRecords();
        if (infos.isEmpty()) {
            return PageResult.of(List.of(), infoPage.getTotal(), page, size);
        }
        /* 分页插件未生效时 selectPage 只做 LIMIT 不做 COUNT，total 恒为 0，
         * records 却有数据——大屏「学生总数」与分页器据此显示 0/0 页。
         * 用同一 wrapper 显式 count 兜底，保证 total 与记录同源。 */
        long total = infoPage.getTotal();
        if (total <= 0) {
            /* count 不能带排序：PG 会把 ORDER BY 的列要求写进 GROUP BY，
             * 直接复用带 orderByAsc 的 wrapper 会报 "student_id 必须出现在 GROUP BY"。 */
            LambdaQueryWrapper<StudentInfo> countWrapper = Wrappers.<StudentInfo>lambdaQuery()
                    .eq(keyword != null && !keyword.isBlank(), StudentInfo::getName, keyword)
                    .eq(deptId != null, StudentInfo::getDeptId, deptId)
                    .eq(classId != null, StudentInfo::getClassId, classId)
                    .eq(grade != null, StudentInfo::getGrade, grade);
            if (!scopeCondition.isUnrestricted()) {
                if (scopeCondition.getClassId() != null) countWrapper.eq(StudentInfo::getClassId, scopeCondition.getClassId());
                if (scopeCondition.getCollegeId() != null) countWrapper.eq(StudentInfo::getDeptId, scopeCondition.getCollegeId());
                if (scopeCondition.getSelfId() != null) countWrapper.eq(StudentInfo::getStudentId, scopeCondition.getSelfId());
                if (scopeCondition.hasTeachingFilter() && !scopeCondition.getTeachingStudentIds().isEmpty()) {
                    countWrapper.in(StudentInfo::getStudentId, scopeCondition.getTeachingStudentIds());
                }
            }
            total = studentInfoMapper.selectCount(countWrapper);
        }
        List<Long> ids = infos.stream().map(StudentInfo::getStudentId).toList();
        Map<Long, StudentPortrait> portraits = portraitMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(StudentPortrait::getStudentId, Function.identity(), (a, b) -> a));

        List<StudentItemVO> items = infos.stream()
                .map(info -> toItem(info, portraits.get(info.getStudentId())))
                .filter(item -> !Boolean.FALSE.equals(matchesPortraitFilter(item, activityLevel, minPotential, maxPotential)))
                .toList();
        return PageResult.of(items, total, page, size);
    }

    /** 学生本人档案（数据范围已在 Service 层校验）。 */
    public StudentInfo requireById(long studentId) {
        StudentInfo info = studentInfoMapper.selectById(studentId);
        if (info == null) {
            throw new BizException(ErrorCode.STUDENT_NOT_FOUND);
        }
        return info;
    }

    private static boolean matchesPortraitFilter(StudentItemVO item, String activityLevel,
                                                 java.math.BigDecimal min, java.math.BigDecimal max) {
        if (activityLevel != null && !activityLevel.isBlank()) {
            if (item.getActivityLevel() == null || !activityLevel.equalsIgnoreCase(item.getActivityLevel())) {
                return false;
            }
        }
        if (min != null && (item.getPotentialScore() == null || item.getPotentialScore().compareTo(min) < 0)) {
            return false;
        }
        return max == null || (item.getPotentialScore() != null && item.getPotentialScore().compareTo(max) <= 0);
    }

    private static StudentItemVO toItem(StudentInfo info, StudentPortrait portrait) {
        StudentItemVO vo = new StudentItemVO();
        vo.setStudentId(info.getStudentId());
        vo.setName(info.getName());
        vo.setDeptName(info.getDeptName());
        vo.setClassName(info.getClassName());
        if (portrait != null) {
            vo.setActivityLevel(portrait.getActivityLevel());
            vo.setPotentialScore(portrait.getPotentialScore());
            vo.setFailCourseCount(portrait.getFailCourseCount());
            vo.setDataAsOf(portrait.getDataAsOf() == null ? null : portrait.getDataAsOf().format(TS));
        }
        return vo;
    }
}