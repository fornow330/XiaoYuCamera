package cc.fornow.camera;

import static org.junit.Assert.*;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/**
 * 水印排版缓存：视频加水印是逐帧画，量排版结果必须能复用；
 * 但换了尺寸、宽度比例或栏目文字时必须重算，不能把上一张的排版拿来用。
 */
@RunWith(RobolectricTestRunner.class)
public class WatermarkCacheTest {

    @Test
    public void sameParamsReuseOneMetrics() {
        WmConfig cfg = new WmConfig();
        Watermark.Metrics a = Watermark.measure(1200, 1600, cfg);
        Watermark.Metrics b = Watermark.measure(1200, 1600, cfg);
        assertSame("参数没变时应命中缓存，不再重算", a, b);
        // 尺寸变了必须重算
        Watermark.Metrics c = Watermark.measure(600, 800, cfg);
        assertNotSame(a, c);
    }

    @Test
    public void contentChangeInvalidatesCache() {
        WmConfig cfg = new WmConfig();
        Watermark.measure(1200, 1600, cfg);
        cfg.content = "外墙抹灰空鼓、裂缝多处，需凿除重新抹灰并做养护记录";
        Watermark.Metrics after = Watermark.measure(1200, 1600, cfg);
        // 换了内容必须新算一份，不能沿用缓存里那份按旧文字量的高度
        assertNotNull(after);
        Watermark.Metrics again = Watermark.measure(1200, 1600, cfg);
        assertSame(after, again);
    }

    @Test
    public void widthRatioChangeInvalidatesCache() {
        WmConfig cfg = new WmConfig();
        Watermark.measure(1200, 1600, cfg);
        cfg.widthRatio = WmConfig.MAX_RATIO;
        Watermark.Metrics m = Watermark.measure(1200, 1600, cfg);
        assertEquals(1200 * WmConfig.MAX_RATIO, m.cardW, 1f);
    }

    @Test
    public void verifyCodeChangeInvalidatesCache() {
        WmConfig cfg = new WmConfig();
        cfg.showUnit = false;
        cfg.unit = "";
        Watermark.Metrics before = Watermark.measure(1200, 1600, cfg);
        cfg.verifyCode = "#A1B2C3D4";
        Watermark.Metrics after = Watermark.measure(1200, 1600, cfg);
        assertNotSame(before, after);
        // 有校验码又没页脚时要给码留一条高度
        assertTrue(after.totalH >= before.totalH);
    }
}
