package com.campus.graph.position;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 高德坐标转换。
 *
 * <p>只验算法本身，不验 HTTP 链路——本机没有可用密钥，真实调用未做端到端验证，
 * 这一点在 {@link AmapPositionSource} 的类注释里已如实标注。
 *
 * <p>验证口径是<b>往返一致性</b>：WGS→GCJ→WGS 应当回到原值。
 * 这能抓住系数写错、椭球参数用错、经纬度顺序颠倒这三类常见错误。
 */
class AmapCoordinateTest {

    @Test
    @DisplayName("往返一致：北京天安门附近 WGS→GCJ→WGS 误差 < 1e-6 度（约 0.1 米）")
    void roundTripBeijing() {
        double lng = 116.397428;
        double lat = 39.90923;
        double[] gcj = AmapPositionSource.wgs84ToGcj02(lng, lat);
        double[] back = AmapPositionSource.gcj02ToWgs84(gcj[0], gcj[1]);
        assertEquals(lng, back[0], 1e-6, "经度往返偏差过大");
        assertEquals(lat, back[1], 1e-6, "纬度往返偏差过大");
    }

    @Test
    @DisplayName("往返一致：上海、广州、成都三个纬度带都成立")
    void roundTripMultipleLatitudes() {
        double[][] points = {
                {121.473701, 31.230416}, // 上海
                {113.264385, 23.129112}, // 广州
                {104.066541, 30.572269}  // 成都
        };
        for (double[] p : points) {
            double[] gcj = AmapPositionSource.wgs84ToGcj02(p[0], p[1]);
            double[] back = AmapPositionSource.gcj02ToWgs84(gcj[0], gcj[1]);
            assertEquals(p[0], back[0], 1e-6, "经度往返偏差：" + p[0]);
            assertEquals(p[1], back[1], 1e-6, "纬度往返偏差：" + p[1]);
        }
    }

    @Test
    @DisplayName("国内坐标确实发生偏移，且量级在百米内")
    void offsetIsRealAndReasonable() {
        double lng = 116.397428;
        double lat = 39.90923;
        double[] gcj = AmapPositionSource.wgs84ToGcj02(lng, lat);
        // 偏移必须真实存在：不偏移说明系数没生效，等于没做转换
        assertNotEquals(lng, gcj[0], 1e-9, "经度未偏移");
        // 国内偏移量级是百米级；超过 0.01 度（约 1 公里）说明系数写错
        assertTrue(Math.abs(gcj[0] - lng) < 0.01, "经度偏移量级异常：" + Math.abs(gcj[0] - lng));
        assertTrue(Math.abs(gcj[1] - lat) < 0.01, "纬度偏移量级异常：" + Math.abs(gcj[1] - lat));
    }

    @Test
    @DisplayName("境外坐标不做偏移（GCJ-02 只在国境内生效）")
    void outOfChinaUntouched() {
        // 纽约
        double lng = -74.006;
        double lat = 40.7128;
        double[] out = AmapPositionSource.gcj02ToWgs84(lng, lat);
        assertEquals(lng, out[0], 1e-9, "境外经度不该被偏移");
        assertEquals(lat, out[1], 1e-9, "境外纬度不该被偏移");
    }

    @Test
    @DisplayName("构造期缺密钥直接失败，不静默降级")
    void missingKeyFailsFast() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new AmapPositionSource("AMAP_KEY", "  "));
        assertTrue(e.getMessage().contains("AMAP_KEY"), "错误消息要指出该配哪个环境变量");
    }

    @Test
    @DisplayName("有密钥时 available 为真；无设备清单时 poll 返回空而不是抛错")
    void availableWithKeyAndEmptyPoll() {
        AmapPositionSource src = new AmapPositionSource("AMAP_KEY", "dummy-key-for-unit-test");
        assertTrue(src.available());
        assertTrue(src.poll(10).isEmpty(), "未指定设备时应返回空列表");
    }
}
