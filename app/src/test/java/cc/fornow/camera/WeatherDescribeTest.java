package cc.fornow.camera;

import static org.junit.Assert.*;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/**
 * 天气文字判定：雷暴不能被「此刻没在下雨」抹成晴/多云，
 * 真下雪的才说雪，云量缺失时退回天气代码。
 */
@RunWith(RobolectricTestRunner.class)
public class WeatherDescribeTest {

    /** {温度, 代码, 降水, 雨, 雪, 云量} */
    private static float[] d(float t, int code, float precip, float rain, float snow, float cloud) {
        return new float[]{t, code, precip, rain, snow, cloud};
    }

    @Test
    public void thunderNotHiddenByZeroPrecip() {
        // 雷阵雨、此刻无降水、云量低：以前会印成「晴 26℃」
        assertTrue(WeatherFetcher.describe(d(26f, 95, 0f, 0f, 0f, 8f)).startsWith("雷阵雨"));
        assertTrue(WeatherFetcher.describe(d(18f, 96, 0f, 0f, 0f, 90f)).startsWith("雷暴冰雹"));
        assertTrue(WeatherFetcher.describe(d(30f, 99, 0f, 0f, 0f, 60f)).startsWith("雷暴冰雹"));
    }

    @Test
    public void rainStillWinsOverCloud() {
        assertTrue(WeatherFetcher.describe(d(20f, 61, 4f, 4f, 0f, 90f)).startsWith("大雨"));
        assertTrue(WeatherFetcher.describe(d(22f, 61, 0.2f, 0.2f, 0f, 10f)).startsWith("小雨"));
    }

    @Test
    public void snowOnlyWhenSnowFalls() {
        assertTrue(WeatherFetcher.describe(d(-2f, 71, 0.4f, 0f, 0.4f, 99f)).startsWith("小雪"));
        // 0.5℃ 下 4mm 的雨不能写成「中雪」
        assertTrue(WeatherFetcher.describe(d(0.5f, 61, 4f, 4f, 0f, 99f)).startsWith("雨夹雪"));
    }

    @Test
    public void cloudCoverFallsBackToCodeWhenMissing() {
        assertTrue(WeatherFetcher.describe(d(25f, 0, 0f, 0f, 0f, -1f)).startsWith("晴"));
        assertTrue(WeatherFetcher.describe(d(3f, 45, 0f, 0f, 0f, 20f)).startsWith("雾"));
    }
}
