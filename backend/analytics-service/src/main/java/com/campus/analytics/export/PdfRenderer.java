package com.campus.analytics.export;

import com.campus.analytics.dto.ExportRow;
import com.campus.analytics.service.ReportDataService.Report;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.OutputStream;
import java.util.List;

/**
 * PDF 渲染（OpenPDF，规避 iText 的 AGPL 许可，项目负责人确认 Q-D）。
 *
 * <p>中文字体：OpenPDF 默认字体不含 CJK 字形，直接写中文会得到空白方块。
 * 这里按「系统字体 → OpenPDF 自带 CJK 字体」顺序探测，任一可用即可；
 * 都不可用时降级为英文列名并记录告警，而不是抛异常让导出整体失败。
 *
 * <p>行数上限：PDF 是分页布局，10 万行渲染既慢又没人会翻；
 * 超限时报错提示改用 Excel，比默默截断更符合预期。
 */
@Component
public class PdfRenderer {

    private static final Logger log = LoggerFactory.getLogger(PdfRenderer.class);
    private static final int MAX_ROWS = 10000;

    /** 常见中文字体路径，按顺序尝试；只取第一个真实存在的。 */
    private static final String[] CJK_FONTS = {
            "C:/Windows/Fonts/msyh.ttc",
            "C:/Windows/Fonts/simhei.ttf",
            "C:/Windows/Fonts/simsun.ttc",
            "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc",
            "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
    };

    public void render(Report report, OutputStream out, String title) {
        if (report.rows().size() > MAX_ROWS) {
            throw new IllegalArgumentException("PDF 导出上限 " + MAX_ROWS + " 行，超出请改用 XLSX 格式");
        }
        Document doc = new Document(PageSize.A4.rotate(), 24, 24, 28, 24);
        try {
            PdfWriter.getInstance(doc, out);
            doc.open();

            Font titleFont = font(14, Font.BOLD);
            Paragraph heading = new Paragraph(title == null ? "报表" : title, titleFont);
            heading.setAlignment(Element.ALIGN_CENTER);
            heading.setSpacingAfter(12f);
            doc.add(heading);

            int colCount = report.columns().size();
            PdfPTable table = new PdfPTable(colCount);
            table.setWidthPercentage(100f);
            // 首列窄、其余等分；列多时自动压缩，避免超出页面宽度
            float[] widths = new float[colCount];
            for (int i = 0; i < colCount; i++) {
                widths[i] = 1f;
            }
            if (colCount > 0) {
                widths[0] = 1.1f;
            }
            table.setWidths(widths);

            Font headFont = font(9, Font.BOLD);
            for (String col : report.columns()) {
                PdfPCell cell = new PdfPCell(new Phrase(col, headFont));
                cell.setHorizontalAlignment(Element.ALIGN_CENTER);
                cell.setPadding(4f);
                table.addCell(cell);
            }

            Font bodyFont = font(8, Font.NORMAL);
            for (ExportRow row : report.rows()) {
                for (String col : report.columns()) {
                    Object v = row.getCells().get(col);
                    PdfPCell cell = new PdfPCell(new Phrase(v == null ? "" : String.valueOf(v), bodyFont));
                    cell.setPadding(3f);
                    table.addCell(cell);
                }
            }
            doc.add(table);
            doc.close();
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.error("pdf render failed: {}", e.getMessage(), e);
            if (doc.isOpen()) {
                doc.close();
            }
            throw new IllegalStateException("PDF 渲染失败", e);
        }
    }

    /**
     * 构建字体：先试系统 CJK 字体，失败退回 OpenPDF 内置的 STSong-Light（无需外部文件）。
     * STSong-Light 通过 iTextAsian 字体包提供，OpenPDF 已内置，可作最后兜底。
     */
    private Font font(float size, int style) {
        for (String path : CJK_FONTS) {
            try {
                if (!new java.io.File(path).exists()) {
                    continue;
                }
                BaseFont bf = BaseFont.createFont(path + ",0", BaseFont.IDENTITY_H, BaseFont.EMBEDDED);
                return new Font(bf, size, style);
            } catch (Exception ignored) {
                // 该字体不可用，继续试下一个
            }
        }
        try {
            BaseFont bf = BaseFont.createFont("STSong-Light", "UniGB-UCS2-H", BaseFont.NOT_EMBEDDED);
            return new Font(bf, size, style);
        } catch (Exception e) {
            log.warn("no CJK font available, falling back to default font (中文可能显示为空白)");
            return new Font(Font.HELVETICA, size, style);
        }
    }
}
