package com.campus.data.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.campus.data.dto.QualityVO;
import com.campus.data.entity.DataQualityReport;
import com.campus.data.mapper.DataQualityReportMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;

/**
 * 数据质量报告查询（API 契约 §3.4）。
 *
 * <p>数据由 spark/jobs/portrait_batch.py 的 8 项校验写入 data_quality_report，
 * 本服务只读。查无记录时返回空 checks 而不是 404：调度失败的日期本就应该「无数据」，
 * 前端据 passCount=0 与 checks 为空能区分「未跑」与「跑了但失败」。
 */
@Service
public class QualityService {

    private final DataQualityReportMapper mapper;

    public QualityService(DataQualityReportMapper mapper) {
        this.mapper = mapper;
    }

    public QualityVO byDate(LocalDate bizDate) {
        List<DataQualityReport> rows = mapper.selectList(new LambdaQueryWrapper<DataQualityReport>()
                .eq(DataQualityReport::getBizDate, bizDate)
                .orderByAsc(DataQualityReport::getCheckCode));

        QualityVO vo = new QualityVO();
        vo.setBizDate(bizDate);
        List<QualityVO.CheckItem> items = rows.stream().map(row -> {
            QualityVO.CheckItem item = new QualityVO.CheckItem();
            item.setCode(row.getCheckCode());
            item.setName(row.getCheckName());
            item.setPassed(row.getPassed() != null && row.getPassed() == 1);
            item.setActual(row.getActual());
            item.setExpected(row.getExpected());
            return item;
        }).toList();
        vo.setChecks(items);
        vo.setPassCount((int) items.stream().filter(QualityVO.CheckItem::isPassed).count());
        vo.setFailCount(items.size() - vo.getPassCount());
        return vo;
    }
}
