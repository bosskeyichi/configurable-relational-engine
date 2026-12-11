package com.campus.data.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * ODS 与画像表计数/采样查询。
 *
 * <p>表名只来自 {@link #KNOWN_TABLES} 白名单，不从请求参数拼接——COUNT 无法参数化表名，
 * 白名单是唯一安全写法。NL2SQL 另有一层只读视图白名单（ADR-10），两者互不替代。
 */
@Mapper
public interface DataCatalogMapper {

    /** 允许被计数的表（与数据库设计 §4 campus_data 对齐）。 */
    List<String> KNOWN_TABLES = List.of(
            "ods_student", "ods_score", "ods_course", "ods_course_selection",
            "ods_consume", "ods_borrow", "ods_lib_gate",
            "ods_club", "ods_club_member", "ods_dorm", "ods_dorm_assign", "ods_honor",
            "lake_job", "data_quality_report");

    @Select("SELECT COUNT(*) FROM ${table}")
    long countRows(@Param("table") String table);

    @Select("SELECT COUNT(*) FROM dept")
    long countDept();

    @Select("SELECT COUNT(*) FROM major")
    long countMajor();

    @Select("SELECT MAX(created_at) FROM ods_consume")
    LocalDateTime maxConsumeAt();

    @Select("SELECT id, student_id, amount, merchant_type, consume_at FROM ods_consume "
            + "ORDER BY consume_at DESC LIMIT #{limit} OFFSET #{offset}")
    List<Map<String, Object>> latestConsume(@Param("offset") long offset, @Param("limit") long limit);

    @Select("SELECT COUNT(*) FROM ods_consume WHERE student_id = #{studentId}")
    long countConsumeByStudent(@Param("studentId") long studentId);

    @Select("SELECT id, student_id, amount, merchant, merchant_type, consume_at FROM ods_consume "
            + "WHERE student_id = #{studentId} ORDER BY consume_at DESC LIMIT #{limit} OFFSET #{offset}")
    List<Map<String, Object>> consumeByStudent(@Param("studentId") long studentId,
                                             @Param("offset") long offset, @Param("limit") long limit);

    @Select("SELECT student_id, name, gender, dept_id, major_id, class_id, grade, enroll_year "
            + "FROM ods_student WHERE class_id = #{classId} ORDER BY student_id LIMIT #{limit} OFFSET #{offset}")
    List<Map<String, Object>> studentsByClass(@Param("classId") long classId,
                                            @Param("offset") long offset, @Param("limit") long limit);

    @Select("SELECT COUNT(*) FROM ods_student WHERE class_id = #{classId}")
    long countStudentsByClass(@Param("classId") long classId);
}
