package com.campus.file.image;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import javax.imageio.ImageWriter;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.ImageOutputStream;

/**
 * 图片处理：长边缩放、缩略图、水印。
 *
 * <p>用 JDK 自带 ImageIO + Graphics2D 实现，不引 thumbnailator：本机 Maven 仓库无该构件且外网不通
 * （见 pom.xml 注释），引依赖会让模块无法构建。
 *
 * <p>能力边界（重要，不要对外承诺超出下列范围）：
 * <ul>
 *   <li>可解码格式取决于 JRE 内置 ImageIO：JPEG/PNG/GIF/BMP 可读；<b>WebP 无法解码</b>。
 *       白名单里的 webp 会原样入库、不生成缩略图，返回的 thumbUrl 为空 —— 这是降级不是故障。</li>
 *   <li>输出统一 JPEG（带 alpha 的图会先铺白底），质量 0.85，不保留原格式。</li>
 *   <li>缩放用双线性插值；图很小（长边已不足上限）时不放大。</li>
 * </ul>
 */
public class ImageProcessor {

    private static final Logger log = LoggerFactory.getLogger(ImageProcessor.class);

    private static final float JPEG_QUALITY = 0.85f;

    /** 处理结果；任一字段为 null 表示该产物未生成。 */
    public static final class Result {
        public final byte[] main;
        public final byte[] thumb;
        public final String mainExt;
        public final boolean decoded;

        Result(byte[] main, byte[] thumb, String mainExt, boolean decoded) {
            this.main = main;
            this.thumb = thumb;
            this.mainExt = mainExt;
            this.decoded = decoded;
        }
    }

    private final int maxEdge;
    private final int thumbSize;
    private final String watermarkText;

    public ImageProcessor(int maxEdge, int thumbSize, String watermarkText) {
        this.maxEdge = maxEdge;
        this.thumbSize = thumbSize;
        this.watermarkText = watermarkText == null ? "" : watermarkText.trim();
    }

    /**
     * 处理一张图片。
     *
     * @return 无法解码时返回 {@code decoded=false} 且 main 为原始字节，调用方应原样入库
     */
    public Result process(byte[] original) {
        BufferedImage src = read(original);
        if (src == null) {
            log.debug("图片无法解码（可能是 WebP 或损坏），原样保存 size={}", original.length);
            return new Result(original, null, null, false);
        }
        BufferedImage scaled = scaleToMaxEdge(src);
        if (!watermarkText.isEmpty()) {
            scaled = watermark(scaled, watermarkText);
        }
        byte[] main = writeJpeg(scaled);
        byte[] thumb = null;
        try {
            BufferedImage t = scaleToExact(src, thumbSize);
            thumb = writeJpeg(t);
        } catch (RuntimeException e) {
            log.warn("缩略图生成失败，跳过：{}", e.getMessage());
        }
        return new Result(main, thumb, "jpg", true);
    }

    static BufferedImage read(byte[] bytes) {
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
            if (img == null) {
                return null;
            }
            // 统一转成可绘制的 RGB 画布，避免后续 Graphics2D 在对某些色彩模型时报错
            BufferedImage rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, img.getWidth(), img.getHeight());
            g.drawImage(img, 0, 0, null);
            g.dispose();
            return rgb;
        } catch (IOException e) {
            return null;
        }
    }

    BufferedImage scaleToMaxEdge(BufferedImage src) {
        int w = src.getWidth();
        int h = src.getHeight();
        int longest = Math.max(w, h);
        if (maxEdge <= 0 || longest <= maxEdge) {
            return src;
        }
        double ratio = (double) maxEdge / longest;
        return scaleTo(src, Math.max(1, (int) Math.round(w * ratio)), Math.max(1, (int) Math.round(h * ratio)));
    }

    BufferedImage scaleToExact(BufferedImage src, int size) {
        if (size <= 0) {
            return src;
        }
        double ratio = (double) size / Math.max(src.getWidth(), src.getHeight());
        int w = Math.max(1, (int) Math.round(src.getWidth() * ratio));
        int h = Math.max(1, (int) Math.round(src.getHeight() * ratio));
        return scaleTo(src, w, h);
    }

    private BufferedImage scaleTo(BufferedImage src, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    /**
     * 右下角半透明水印。
     *
     * <p>字号按图宽自适应（宽/22，下限 12px），位置留 3% 边距。
     * 水印是"可见标识"而非防篡改手段，不追求抗裁剪。
     */
    BufferedImage watermark(BufferedImage src, String text) {
        BufferedImage copy = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = copy.createGraphics();
        g.drawImage(src, 0, 0, null);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        int fontSize = Math.max(12, src.getWidth() / 22);
        g.setFont(new Font("Microsoft YaHei", Font.PLAIN, fontSize));
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.38f));
        g.setColor(Color.WHITE);
        int textWidth = g.getFontMetrics().stringWidth(text);
        int x = Math.max(4, src.getWidth() - textWidth - Math.max(8, src.getWidth() / 33));
        int y = Math.max(fontSize + 4, src.getHeight() - Math.max(8, src.getHeight() / 33));
        // 深色描边保证在浅色与深色背景上都可读
        g.setColor(new Color(0, 0, 0, 90));
        g.drawString(text, x + 1, y + 1);
        g.setColor(Color.WHITE);
        g.drawString(text, x, y);
        g.dispose();
        return copy;
    }

    static byte[] writeJpeg(BufferedImage img) {
        try {
            Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
            if (!writers.hasNext()) {
                throw new IllegalStateException("JRE 未提供 JPEG 编码器");
            }
            ImageWriter writer = writers.next();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (ImageOutputStream ios = ImageIO.createImageOutputStream(bos)) {
                writer.setOutput(ios);
                ImageWriteParam param = writer.getDefaultWriteParam();
                if (param.canWriteCompressed()) {
                    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    param.setCompressionQuality(JPEG_QUALITY);
                }
                writer.write(null, new javax.imageio.IIOImage(img, null, null), param);
            } finally {
                writer.dispose();
            }
            return bos.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("JPEG 编码失败", e);
        }
    }
}
