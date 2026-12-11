package com.campus.user.service;

import com.campus.user.entity.StudentInfo;
import com.campus.user.mapper.StudentInfoMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 学生档案的批量写入。
 *
 * <h3>为什么需要它</h3>
 * 图里灌了 120 个学生节点，档案表却只有 2 条演示账号。大屏的「学生总数」取档案表
 * （权威口径：谁真的在册），于是显示 2，而图里是 120。两个数都是真的，
 * 差别在「有没有建档」——但没有同步手段时，这个差异会一直被读成「大屏算错了」。
 *
 * <h3>边界</h3>
 * 只做 upsert，不删除：按 studentId 存在则更新姓名与院系班级，不存在则插入。
 * 不做物理删除是刻意的——档案是权威数据，误删比少一条严重得多。
 */
@Service
public class StudentArchiveService {

    private static final Logger log = LoggerFactory.getLogger(StudentArchiveService.class);

    private final StudentInfoMapper studentInfoMapper;

    public StudentArchiveService(StudentInfoMapper studentInfoMapper) {
        this.studentInfoMapper = studentInfoMapper;
    }

    /**
     * 批量 upsert。
     *
     * @param rows 每项至少含 studentId 与 name；deptName / className / grade 可选
     * @return 实际写入条数
     */
    @Transactional
    public int upsertAll(List<Map<String, Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return 0;
        }
        List<StudentInfo> toWrite = new ArrayList<>(rows.size());
        LocalDateTime now = LocalDateTime.now();
        for (Map<String, Object> row : rows) {
            Long sid = asLong(row.get("studentId"));
            if (sid == null) {
                continue;
            }
            StudentInfo info = new StudentInfo();
            info.setStudentId(sid);
            info.setName(asString(row.get("name"), "学生" + sid));
            info.setDeptName(asString(row.get("deptName"), null));
            info.setClassName(asString(row.get("className"), null));
            Integer grade = asInt(row.get("grade"));
            info.setGrade(grade);
            Long deptId = asLong(row.get("deptId"));
            info.setDeptId(deptId);
            Long classId = asLong(row.get("classId"));
            info.setClassId(classId);
            info.setCreatedAt(now);
            info.setUpdatedAt(now);
            toWrite.add(info);
        }
        /* 逐条 upsert 而不是批量 INSERT ... ON CONFLICT：
         * 这里的数据量是百级（演示数据），逐条更简单也更容易定位是哪一条失败；
         * 真到了万级再换成批量语句，那时才有性能意义。 */
        int written = 0;
        for (StudentInfo info : toWrite) {
            StudentInfo existing = studentInfoMapper.selectById(info.getStudentId());
            if (existing == null) {
                info.setCreatedAt(now);
                studentInfoMapper.insert(info);
            } else {
                // 只覆盖会变的字段，createdAt 保持原值
                existing.setName(info.getName());
                if (info.getDeptName() != null) existing.setDeptName(info.getDeptName());
                if (info.getClassName() != null) existing.setClassName(info.getClassName());
                if (info.getGrade() != null) existing.setGrade(info.getGrade());
                if (info.getDeptId() != null) existing.setDeptId(info.getDeptId());
                if (info.getClassId() != null) existing.setClassId(info.getClassId());
                existing.setUpdatedAt(now);
                studentInfoMapper.updateById(existing);
            }
            written++;
        }
        log.info("学生档案批量写入完成：提交 {} 条，写入 {} 条", rows.size(), written);
        return written;
    }

    /** 档案总数，供大屏与运维核对「档案与图是否同步」。 */
    public long count() {
        return studentInfoMapper.selectCount(null);
    }

    private static Long asLong(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.longValue();
        try {
            return Long.parseLong(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer asInt(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String asString(Object v, String fallback) {
        if (v == null) return fallback;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? fallback : s;
    }
}
