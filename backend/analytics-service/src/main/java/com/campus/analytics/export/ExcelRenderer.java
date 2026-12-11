package com.campus.analytics.export;

import com.alibaba.excel.EasyExcel;
import com.alibaba.excel.ExcelWriter;
import com.alibaba.excel.write.metadata.WriteSheet;
import com.campus.analytics.dto.ExportRow;
import com.campus.analytics.service.ReportDataService.Report;
import org.springframework.stereotype.Component;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Excel 渲染（EasyExcel 流式写）。
 *
 * <p>为什么分批 flush：10 万行一次性堆进内存会直接 OOM。
 * 每 5000 行 write 一次，EasyExcel 把已写数据落到磁盘，内存占用与总行数无关（ADR-04）。
 */
@Component
public class ExcelRenderer {

    private static final int BATCH = 5000;

    private int lastRowCount;

    public void render(Report report, OutputStream out) {
        List<List<String>> head = new ArrayList<>();
        for (String col : report.columns()) {
            head.add(List.of(col));
        }

        // 一个 writer 一个 sheet，反复 write 同一 sheet 即为追加，不要重复 build writer
        ExcelWriter writer = EasyExcel.write(out).head(head).build();
        WriteSheet sheet = EasyExcel.writerSheet("report").build();

        List<List<Object>> buffer = new ArrayList<>(BATCH);
        int total = 0;
        try {
            for (ExportRow row : report.rows()) {
                List<Object> line = new ArrayList<>(report.columns().size());
                for (String col : report.columns()) {
                    line.add(row.getCells().get(col));
                }
                buffer.add(line);
                total++;
                if (buffer.size() >= BATCH) {
                    writer.write(buffer, sheet);
                    buffer.clear();
                }
            }
            if (!buffer.isEmpty()) {
                writer.write(buffer, sheet);
            }
        } finally {
            writer.finish();
            this.lastRowCount = total;
        }
    }

    public int lastRowCount() {
        return lastRowCount;
    }
}
