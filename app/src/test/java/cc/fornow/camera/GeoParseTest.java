package cc.fornow.camera;

import static org.junit.Assert.*;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/**
 * 台账里的「北纬30.12345 东经111.23456 海拔52m」要能解析回坐标，台账菜单才敢给
 * 「在地图上查看位置」；解析不出就该返回 null，让菜单不摆这一项，而不是点了报错。
 */
@RunWith(RobolectricTestRunner.class)
public class GeoParseTest {

    @Test
    public void parsesNorthEastWithAltitude() {
        double[] g = WeatherFetcher.parseGeo("北纬30.73412 东经111.28743 海拔52m");
        assertNotNull(g);
        assertEquals(30.73412, g[0], 1e-9);
        assertEquals(111.28743, g[1], 1e-9);
    }

    @Test
    public void southWestBecomesNegative() {
        double[] g = WeatherFetcher.parseGeo("南纬12.5 西经76.25");
        assertNotNull(g);
        assertEquals(-12.5, g[0], 1e-9);
        assertEquals(-76.25, g[1], 1e-9);
    }

    @Test
    public void coarsePrecisionStillParses() {
        // 只给了「大致位置」时水印只印三位小数（约百米），地图定位到街区就够用
        double[] g = WeatherFetcher.parseGeo("北纬30.734 东经111.287 海拔52m");
        assertNotNull(g);
        assertEquals(30.734, g[0], 1e-9);
    }

    @Test
    public void garbageReturnsNull() {
        assertNull(WeatherFetcher.parseGeo(null));
        assertNull(WeatherFetcher.parseGeo(""));
        // 只有地址文字、没有坐标：不解析，菜单也就不会出现「地图上查看位置」
        assertNull(WeatherFetcher.parseGeo("宜昌市伍家岗区XX路"));
        // 坐标越界（手工改过台账）也要判成解析不出，别拿一个能打开但位置离谱的坐标去开地图
        assertNull(WeatherFetcher.parseGeo("北纬95.12345 东经111.23456"));
    }
}
