package com.campus.file.image;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 图片压缩/缩略图/水印（ADR-14）。断言只看可验证的几何性质，不比像素。 */
class ImageProcessorTest {

    private static byte[] png(int w, int h) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(20, 120, 200));
        g.fillRect(0, 0, w, h);
        g.setColor(Color.ORANGE);
        g.fillOval(w / 4, h / 4, w / 2, h / 2);
        g.dispose();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", bos);
        return bos.toByteArray();
    }

    @Test
    void 超长边应压缩到上限以内() throws IOException {
        ImageProcessor p = new ImageProcessor(1920, 200, "");
        ImageProcessor.Result r = p.process(png(3000, 1000));
        assertTrue(r.decoded);
        BufferedImage out = ImageIO.read(new java.io.ByteArrayInputStream(r.main));
        assertEquals(1920, out.getWidth());
        assertEquals(640, out.getHeight());
    }

    @Test
    void 小图不应被放大() throws IOException {
        ImageProcessor p = new ImageProcessor(1920, 200, "");
        ImageProcessor.Result r = p.process(png(400, 200));
        BufferedImage out = ImageIO.read(new java.io.ByteArrayInputStream(r.main));
        assertEquals(400, out.getWidth());
        assertEquals(200, out.getHeight());
    }

    @Test
    void 应生成规定边长的缩略图() throws IOException {
        ImageProcessor p = new ImageProcessor(1920, 200, "");
        ImageProcessor.Result r = p.process(png(1000, 500));
        assertNotNull(r.thumb);
        BufferedImage t = ImageIO.read(new java.io.ByteArrayInputStream(r.thumb));
        assertEquals(200, t.getWidth());
        assertEquals(100, t.getHeight());
    }

    @Test
    void 加水印后仍应产出可解码的图() throws IOException {
        ImageProcessor p = new ImageProcessor(1920, 200, "Campus");
        ImageProcessor.Result r = p.process(png(800, 600));
        assertNotNull(ImageIO.read(new java.io.ByteArrayInputStream(r.main)));
    }

    @Test
    void 无法解码的字节应原样返回且不给缩略图() {
        ImageProcessor p = new ImageProcessor(1920, 200, "");
        byte[] fake = new byte[]{1, 2, 3, 4, 5};
        ImageProcessor.Result r = p.process(fake);
        assertEquals(false, r.decoded);
        assertEquals(fake.length, r.main.length);
        assertNull(r.thumb);
    }
}
