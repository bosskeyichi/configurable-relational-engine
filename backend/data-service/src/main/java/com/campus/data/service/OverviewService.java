package com.campus.data.service;

import com.campus.data.dto.HudiTableVO;
import com.campus.data.dto.OverviewVO;
import com.campus.data.mapper.DataCatalogMapper;
import com.campus.data.mapper.LakeJobMapper;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据概览（API 契约 §3.1）。
 *
 * <p>行数直接 COUNT ODS 表：数据量在百万级、有主键索引，COUNT(*) 走索引扫描约百毫秒；
 * 若后续 ODS 涨到千万级，应改为读 data_quality_report 或缓存，不做实时 COUNT。
 */
@Service
public class OverviewService {

    /** 与 Hudi ODS 层对应的四张表（数据库设计 §11）。 */
    private static final List<String> HUDI_ODS_TABLES =
            List.of("ods_consume", "ods_borrow", "ods_score", "ods_lib_gate");

    private final DataCatalogMapper catalogMapper;
    private final LakeJobMapper lakeJobMapper;

    public OverviewService(DataCatalogMapper catalogMapper, LakeJobMapper lakeJobMapper) {
        this.catalogMapper = catalogMapper;
        this.lakeJobMapper = lakeJobMapper;
    }

    public OverviewVO overview() {
        OverviewVO vo = new OverviewVO();
        vo.setStudentTotal(catalogMapper.countRows("ods_student"));
        vo.setCourseTotal(catalogMapper.countRows("ods_course"));
        vo.setTeacherTotal(0L);        // 教师维度在 campus_user.teacher_info，本库不建冗余表
        vo.setClubTotal(catalogMapper.countRows("ods_club"));

        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : HUDI_ODS_TABLES) {
            counts.put(table, catalogMapper.countRows(table));
        }
        vo.setOdsRowCounts(counts);

        LocalDateTime asOf = catalogMapper.maxConsumeAt();
        vo.setDataAsOf(asOf);

        // lagSeconds 口径：现在 − 最新业务写入时间。Hudi commit 时间更宽松，用业务时间更严格。
        List<HudiTableVO> hudi = new ArrayList<>();
        for (String table : HUDI_ODS_TABLES) {
            long lag = asOf == null ? -1L : Math.max(0L, Duration.between(asOf, LocalDateTime.now()).getSeconds());
            hudi.add(new HudiTableVO(table, counts.getOrDefault(table, 0L), asOf, lag));
        }
        vo.setHudiTables(hudi);
        return vo;
    }
}
