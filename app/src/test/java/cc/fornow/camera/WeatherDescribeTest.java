package cc.fornow.camera;

import static org.junit.Assert.*;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/**
 * 天气文字判定：以天气代码为主（0/1/2/3 = 晴/晴间多云/多云/阴），
 * 云量只在代码缺失时兜底——大晴天云量报到 60% 也不能印「阴」；
 * 雷暴不能被「此刻没在下雨」抹掉；真下雪的才说雪。
 */
@RunWith(RobolectricTestRunner.class)
public class WeatherDescribeTest {

    /** {温度, 代码, 降水, 雨, 雪, 云量} */
    private static float[] d(float t, int code, float precip, float rain, float snow, float cloud) {
        return new float[]{t, code, precip, rain, snow, cloud};
    }

    @Test
    public void clearSkyStaysClearEvenWithHighCloudCover() {
        // 现场眼睛看到是大晴天，云量字段却报到 60% 以上：以前会印成「阴」
        assertTrue(WeatherFetcher.describe(d(12f, 0, 0f, 0f, 0f, 68f)).startsWith("晴"));
        assertTrue(WeatherFetcher.describe(d(12f, 1, 0f, 0f, 0f, 90f)).startsWith("晴间多云"));
        // 代码自己就是阴，就照代码印
        assertTrue(WeatherFetcher.describe(d(12f, 3, 0f, 0f, 0f, 10f)).startsWith("阴"));
    }

    @Test
    public void thunderNotHiddenByZeroPrecip() {
        assertTrue(WeatherFetcher.describe(d(26f, 95, 0f, 0f, 0f, 8f)).startsWith("雷阵雨"));
        assertTrue(WeatherFetcher.describe(d(18f, 96, 0f, 0f, 0f, 90f)).startsWith("雷暴冰雹"));
        assertTrue(WeatherFetcher.describe(d(30f, 99, 0f, 0f, 0f, 60f)).startsWith("雷暴冰雹"));
    }

    @Test
    public void rainAndSnowFollowTheCode() {
        assertTrue(WeatherFetcher.describe(d(20f, 65, 4f, 4f, 0f, 90f)).startsWith("大雨"));
        assertTrue(WeatherFetcher.describe(d(22f, 61, 0.2f, 0.2f, 0f, 10f)).startsWith("小雨"));
        assertTrue(WeatherFetcher.describe(d(-2f, 71, 0.4f, 0f, 0.4f, 99f)).startsWith("小雪"));
        // 0.5℃ 下着 4mm 的雨：说「雨夹雪」，不能说「中雪」
        assertTrue(WeatherFetcher.describe(d(0.5f, 61, 4f, 4f, 0f, 99f)).startsWith("雨夹雪"));
        // 代码说下雪，可零上、没降水没降雪：不能把晴天印成「小雪」
        assertFalse(WeatherFetcher.describe(d(9f, 71, 0f, 0f, 0f, 5f)).startsWith("小雪"));
    }

    @Test
    public void cloudCoverOnlyWhenCodeMissing() {
        assertTrue(WeatherFetcher.describe(d(25f, -1, 0f, 0f, 0f, 8f)).startsWith("晴"));
        assertTrue(WeatherFetcher.describe(d(25f, -1, 0f, 0f, 0f, 80f)).startsWith("阴"));
        assertTrue(WeatherFetcher.describe(d(3f, 45, 0f, 0f, 0f, 20f)).startsWith("雾"));
    }
}
