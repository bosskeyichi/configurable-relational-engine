package com.campus.data.service;

import com.campus.data.dto.DictTableVO;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 数据字典（API 契约 §3.6）：供 ai-service 注入 NL2SQL 提示词。
 *
 * <p>返回的是「可被 AI 查询的表」白名单视图（ADR-10 L2），不是 information_schema 全量：
 * 若直连 information_schema，sys_user（含密码哈希）与各类 *_log 会被 AI 看到并可能生成查询。
 * 因此这里硬编码白名单 + 列注释，与 deploy/lake/db/03-views.sql 的 8 个视图保持同一集合。
 */
@Service
public class DictService {

    public List<DictTableVO> tables() {
        return List.of(
                table("campus_user", "student_portrait", "画像宽表（T+1，ADR-08 加权结果）",
                        col("student_id", "BIGINT", "学号"),
                        col("interest_tags", "VARCHAR", "兴趣标签 Top5，逗号分隔"),
                        col("activity_level", "VARCHAR", "活跃度档位"),
                        col("potential_score", "DECIMAL", "潜力分 0-100"),
                        col("gpa", "DECIMAL", "绩点"),
                        col("data_as_of", "DATETIME", "数据截止时间")),
                table("campus_user", "student_info", "学生基本信息",
                        col("student_id", "BIGINT", "学号"),
                        col("name", "VARCHAR", "姓名"),
                        col("dept_name", "VARCHAR", "院系名"),
                        col("class_name", "VARCHAR", "班级名"),
                        col("grade", "SMALLINT", "年级")),
                table("campus_data", "ods_score", "成绩流水",
                        col("student_id", "BIGINT", "学号"),
                        col("course_name", "VARCHAR", "课程名"),
                        col("term", "VARCHAR", "学期"),
                        col("score", "DECIMAL", "分数"),
                        col("is_fail", "TINYINT", "是否挂科")),
                table("campus_data", "ods_consume", "消费流水",
                        col("student_id", "BIGINT", "学号"),
                        col("amount", "DECIMAL", "金额"),
                        col("merchant_type", "VARCHAR", "商户类型"),
                        col("consume_at", "DATETIME", "消费时间")),
                table("campus_data", "ods_borrow", "借阅流水",
                        col("student_id", "BIGINT", "学号"),
                        col("book_name", "VARCHAR", "书名"),
                        col("category", "VARCHAR", "图书分类"),
                        col("borrow_at", "DATETIME", "借出时间")),
                table("campus_data", "ods_lib_gate", "图书馆入馆记录",
                        col("student_id", "BIGINT", "学号"),
                        col("gate_at", "DATETIME", "入馆时间")),
                table("campus_data", "ods_club_member", "社团成员",
                        col("club_id", "BIGINT", "社团 ID"),
                        col("student_id", "BIGINT", "学号"),
                        col("role", "VARCHAR", "MEMBER/LEADER")),
                table("campus_data", "ods_honor", "竞赛荣誉",
                        col("student_id", "BIGINT", "学号"),
                        col("honor_name", "VARCHAR", "荣誉名"),
                        col("level", "VARCHAR", "NATIONAL/PROVINCE/SCHOOL")));
    }

    private static DictTableVO table(String schema, String table, String comment, DictTableVO.ColumnVO... cols) {
        return new DictTableVO(schema, table, comment, List.of(cols));
    }

    private static DictTableVO.ColumnVO col(String name, String type, String comment) {
        return new DictTableVO.ColumnVO(name, type, comment);
    }
}
