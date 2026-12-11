package com.campus.data.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.campus.data.entity.DataQualityReport;
import com.campus.data.mapper.DataCatalogMapper;
import com.campus.data.mapper.DataQualityReportMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 画像宽表的数据侧口径查询。
 *
 * <p>data-service 连的是 campus_data 独立库，查不到 campus_user.student_portrait（禁跨库 JOIN）。
 * 因此这里返回「画像产出是否就绪」与 ODS 规模，具体画像字段查询由 user-service 提供（API §2.3）。
 *
 * <p>覆盖率取自 data_quality_report 的 DQ-02（Spark 作业写入的「画像覆盖率=100%」），
 * 不重新算一遍：同一个指标两套算法必然会对不上。
 */
@Service
public class PortraitQueryService {

    private final DataQualityReportMapper qualityMapper;
    private final DataCatalogMapper catalogMapper;

    public PortraitQueryService(DataQualityReportMapper qualityMapper, DataCatalogMapper catalogMapper) {
        this.qualityMapper = qualityMapper;
        this.catalogMapper = catalogMapper;
    }

    public Map<String, Object> readiness(LocalDate bizDate) {
        DataQualityReport coverage = qualityMapper.selectOne(new LambdaQueryWrapper<DataQualityReport>()
                .eq(DataQualityReport::getBizDate, bizDate)
                .eq(DataQualityReport::getCheckCode, "DQ-02")
                .last("LIMIT 1"));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("bizDate", bizDate);
        result.put("studentTotal", catalogMapper.countRows("ods_student"));
        result.put("portraitReady", coverage != null && coverage.getPassed() != null && coverage.getPassed() == 1);
        result.put("coverageActual", coverage == null ? null : coverage.getActual());
        result.put("coverageExpected", coverage == null ? "100%" : coverage.getExpected());
        return result;
    }
}
