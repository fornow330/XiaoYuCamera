package cc.fornow.camera;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/**
 * 自动天气：系统定位（粗略即可）+ open-meteo 免费接口，无 key、无需注册。
 * 输出形如「小雨 5℃」。
 */
public class WeatherFetcher {

    public interface Cb {
        void onResult(String text, boolean ok);
    }

    public static boolean hasPermission(Context c) {
        return c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** 在后台线程执行，回调切回主线程 */
    public static void fetch(final Context ctx, final Cb cb) {
        new Thread(() -> {
            String text = null;
            try {
                if (!hasPermission(ctx)) {
                    post(cb, null, "没有定位权限");
                    return;
                }
                Location loc = lastLocation(ctx);
                if (loc == null) {
                    post(cb, null, "取不到当前位置");
                    return;
                }
                float[] tc = queryTemp(ctx, loc.getLatitude(), loc.getLongitude());
                if (tc == null || Float.isNaN(tc[0])) {
                    post(cb, null, "天气服务连不上");
                    return;
                }
                text = describe(tc);
                post(cb, text, null);
            } catch (Throwable t) {
                post(cb, null, t.getMessage() == null ? "获取失败" : t.getMessage());
            }
        }, "weather").start();
    }

    /** 上一次取失败的原因（没有定位权限 / 取不到当前位置 / 天气服务连不上…）
     *  以前这个 err 参数被直接丢掉，界面只能笼统说「这次没取到天气」，
     *  用户不知道是权限没开还是网络不通，只能干猜 */
    private static volatile String lastErr = "";

    public static String lastError() {
        String s = lastErr;
        return s == null ? "" : s;
    }

    private static void post(final Cb cb, final String text, final String err) {
        lastErr = (text != null || err == null) ? "" : err;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            if (cb != null) cb.onResult(text, text != null);
        });
    }

    /** 经纬度 + 海拔的文字，取不到返回空串 */
    private static volatile String geoCache;
    private static volatile long geoCacheAt;

    /** 只读上次算好的坐标文本，不碰 LocationManager（给快门用，主线程零阻塞） */
    public static String geoTextCached() {
        String s = geoCache;
        return s == null ? "" : s;
    }

    /**
     * 把水印/台账里的「北纬30.12345 东经111.23456 海拔52m」解析回 {纬度, 经度}，解析不出返回 null。
     * 精度只给了三位（大致位置）的也照样能解析——那本来就是「约百米」，地图上定位到街区就够用。
     */
    public static double[] parseGeo(String text) {
        if (text == null || text.isEmpty()) return null;
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                    "([北南])纬\\s*([0-9]+(?:\\.[0-9]+)?)\\s*([东西])经\\s*([0-9]+(?:\\.[0-9]+)?)")
                    .matcher(text);
            if (!m.find()) return null;
            double lat = Double.parseDouble(m.group(2));
            double lng = Double.parseDouble(m.group(4));
            if ("南".equals(m.group(1))) lat = -lat;
            if ("西".equals(m.group(3))) lng = -lng;
            if (lat < -90 || lat > 90 || lng < -180 || lng > 180) return null;
            return new double[]{lat, lng};
        } catch (Throwable t) {
            return null;
        }
    }

    /** 这份坐标文本是什么时候取的（毫秒）；0 表示还没取过 */
    public static long geoStamp() {
        return geoCacheAt;
    }

    /**
     * 换项目/换工地后调用：作废坐标缓存，别把上一个工地的经纬度印到新工地的第一张照片上
     * （warmGeo 的 3 分钟节流只认 geoStamp，不清它就会一直沿用旧坐标）
     */
    public static synchronized void invalidateGeo() {
        geoCache = null;
        geoCacheAt = 0;
    }

    public static synchronized String geoText(Context ctx) {
        // 快门手感优先：3 秒内的定位文本直接复用，不再每次挨个查三个 provider
        long now = System.currentTimeMillis();
        if (geoCache != null && now - geoCacheAt < 3000) return geoCache;
        geoCacheAt = now;
        geoCache = geoTextNow(ctx);
        return geoCache;
    }

    private static String geoTextNow(Context ctx) {
        try {
            if (!hasPermission(ctx)) return "";
            Location l = lastLocation(ctx);
            if (l == null) return "";
            // 定位精度差的时候（用户只给了「大致位置」，误差几百米）不能照样印 5 位小数：
            // 小数点后 5 位看着是「米级」，实际差几百米，甲方按水印核对位置会被误导。
            // 精度拿不到（老系统没这个字段）就按原来的 5 位印；精度 > 100 米只印到 3 位（约 100 米）
            int digits = 5;
            try {
                if (android.os.Build.VERSION.SDK_INT >= 26 && l.hasAccuracy()
                        && l.getAccuracy() > 100f) digits = 3;
            } catch (Throwable ignored) {
            }
            String s = String.format(java.util.Locale.US, "%s%." + digits + "f %s%." + digits + "f",
                    l.getLatitude() >= 0 ? "北纬" : "南纬", Math.abs(l.getLatitude()),
                    l.getLongitude() >= 0 ? "东经" : "西经", Math.abs(l.getLongitude()));
            if (l.hasAltitude()) {
                s += String.format(java.util.Locale.US, " 海拔%.0fm", l.getAltitude());
            }
            return s;
        } catch (Throwable t) {
            return "";
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private static Location lastLocation(Context ctx) {
        try {
            if (!hasPermission(ctx)) return null;   // 没授权就别碰定位接口，免得被系统拒
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return null;
            Location best = null;
            for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER}) {
                try {
                    Location l = lm.getLastKnownLocation(p);
                    if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
                } catch (Throwable ignored) {
                }
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 温度和天气代码一起返回：{温度, 天气代码}。
     * 以前代码写进静态 lastCode，两次刷新并发跑的时候，B 的代码可能被 A 拿去用，
     * 结果水印上出现「暴雨 22℃」这种对不上的组合。现在不再有共享状态。
     */
    /**
     * 取回 {温度, WMO代码, 降水量, 降雨量, 降雪量, 云量}。
     * 只拿 weather_code 会被模型的毛毛雨/阵雨标签带偏：宜昌冬天 2℃ 也报「51 毛毛雨」，
     * 实际上要么是雨夹雪、要么根本没降水。这里把雨/雪/云量一起拿回来自己判。
     */
    private static float[] queryTemp(Context ctx, double lat, double lon) {
        try {
            JSONObject o = call("https://api.open-meteo.com/v1/forecast?latitude="
                    + String.format(Locale.US, "%.4f", lat)
                    + "&longitude=" + String.format(Locale.US, "%.4f", lon)
                    + "&current=temperature_2m,weather_code,precipitation,rain,snowfall,cloud_cover"
                    + "&timezone=Asia%2FShanghai");
            if (o == null) return null;
            JSONObject cur = o.getJSONObject("current");
            return new float[]{
                    (float) cur.getDouble("temperature_2m"),
                    cur.optInt("weather_code", -1),
                    (float) cur.optDouble("precipitation", 0),
                    (float) cur.optDouble("rain", 0),
                    (float) cur.optDouble("snowfall", 0),
                    (float) cur.optDouble("cloud_cover", -1)};
        } catch (Throwable t) {
            return null;
        }
    }

    /** 以天气代码为主判天气（晴/多云/阴 就是代码 0/1/2/3），降水/雪只用于纠正雨夹雪，云量仅在代码缺失时兜底 */
    static String describe(float[] d) {
        float t = d[0];
        int code = (int) d[1];
        float precip = d.length > 2 ? d[2] : 0f;
        float rain = d.length > 3 ? d[3] : 0f;
        float snow = d.length > 4 ? d[4] : 0f;
        float cloud = d.length > 5 ? d[5] : -1f;

        String word = null;
        // 以天气代码为主：code 0/1/2/3 就是气象上的 晴/晴间多云/多云/阴，
        // open-meteo 的云量是模型给的整层覆盖百分比，晴天常报到 50~70%（薄云、高云也算），
        // 按云量自己划「晴≤15 / 多云≤55 / 阴」会把大晴天印成「阴」，跟现场眼睛看到的正好相反。
        // 所以：代码有效就用它，云量只在代码缺失时兜底；降水/雪只用来纠正「雨 ↔ 雨夹雪 ↔ 雪」的写法
        if (code >= 95) {
            // 雷电不用看降水：precipitation/rain 是当前时段累计，雷暴常常这一小时下过一阵、
            // 此刻正好没在下，字段读到 0
            word = desc(code);
        } else if (code >= 0) {   // 0 也是有效代码（晴），缺失时才是 -1
            word = desc(code);
            boolean rainy = (rain >= 0.1f || precip >= 0.1f);
            if (rainy && t <= 1.0f && isRainWord(word)) {
                // 温度到 0℃ 上下还在下：落到地上多半是雨夹雪，比单说「小雨」更贴近现场
                word = "雨夹雪";
            } else if (!rainy && snow < 0.1f && t > 1.0f && isSnowWord(word)) {
                // 代码说下雪，可这一时段既没降水也没降雪、气温还在零上（模型标签带偏），
                // 别把晴天印成「小雪」，交给下面的兜底按实际数据判
                word = null;
            }
        }
        if (word == null || word.isEmpty()) {
            // 兜底：代码缺失（或拿到没定义的代码）时才按降水、雪、云量自己判
            if (snow >= 0.1f || (t <= 1.0f && (rain >= 0.1f || precip >= 0.1f))) {
                if (snow >= 0.1f) {
                    // 只有真下雪才配说「小雪/中雪」：0.5℃ 下着 4mm 的雨，印「中雪」跟眼前完全对不上
                    word = (snow >= 1.5f || precip >= 3f) ? "中雪" : "小雪";
                } else {
                    word = "雨夹雪";
                }
            } else if (rain >= 0.1f || precip >= 0.1f) {
                if (precip >= 3f) word = "大雨";
                else if (precip >= 1f) word = "中雨";
                else word = "小雨";
            } else if (cloud >= 0f) {
                if (cloud <= 15f) word = "晴";
                else if (cloud <= 55f) word = "多云";
                else word = "阴";
            } else {
                word = desc(code);
            }
        }
        String temp = Math.round(t) + "℃";
        return word.isEmpty() ? temp : word + " " + temp;
    }

    private static JSONObject call(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "WatermarkCam/1.0");
            if (conn.getResponseCode() != 200) return null;
            // 读流要自动关闭：读一半网络断了抛异常时，以前这个连接就一直挂着
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                return new JSONObject(sb.toString());
            }
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean isRainWord(String w) {
        return "小雨".equals(w) || "中雨".equals(w) || "大雨".equals(w)
                || "阵雨".equals(w) || "强阵雨".equals(w) || "暴雨".equals(w);
    }

    private static boolean isSnowWord(String w) {
        return "小雪".equals(w) || "中雪".equals(w) || "大雪".equals(w) || "雪粒".equals(w);
    }

    /** WMO 天气代码 -> 中文 */
    public static String desc(int code) {
        switch (code) {
            case 0: return "晴";
            case 1: return "晴间多云";
            case 2: return "多云";
            case 3: return "阴";
            case 45: case 48: return "雾";
            case 51: case 53: case 55: return "毛毛雨";
            case 56: case 57: case 66: case 67: return "冻雨";
            case 61: return "小雨";
            case 63: return "中雨";
            case 65: return "大雨";
            case 71: case 85: return "小雪";
            case 73: case 86: return "中雪";
            case 75: return "大雪";
            case 77: return "雪粒";
            case 80: return "阵雨";
            case 81: return "强阵雨";
            case 82: return "暴雨";
            case 95: return "雷阵雨";
            case 96: case 99: return "雷暴冰雹";
            default: return "";
        }
    }

    /** 天气值的有效期：30 分钟内不重复请求 */
    public static boolean fresh(Context c) {
        long t = c.getSharedPreferences("wm", Context.MODE_PRIVATE).getLong("weatherAt", 0);
        return System.currentTimeMillis() - t < 30L * 60 * 1000;
    }

    /**
     * 把「刚查过天气」的时间戳清掉：下次回到相机页就立刻重新取一次。
     * 用在「用户改了水印信息」这种场景——天气跟版式/项目/文字无关，改完还挂着半小时前的旧
     * 天气，现场温度早变了，印上去就是错的。
     */
    public static void markStale(Context c) {
        c.getSharedPreferences("wm", Context.MODE_PRIVATE).edit()
                .putLong("weatherAt", 0).apply();
    }

    /** 用户把天气栏清空了：这是「我不要天气」，不是「还没取到」，别自动填回来 */
    public static boolean isOff(Context c) {
        return c.getSharedPreferences("wm", Context.MODE_PRIVATE).getBoolean("weatherOff", false);
    }

    public static void setOff(Context c, boolean off) {
        c.getSharedPreferences("wm", Context.MODE_PRIVATE).edit()
                .putBoolean("weatherOff", off).apply();
    }

    public static void markFetched(Context c) {
        c.getSharedPreferences("wm", Context.MODE_PRIVATE).edit()
                .putLong("weatherAt", System.currentTimeMillis()).apply();
    }

    /**
     * 上一次「自动取回来」的天气文字。用来分辨水印栏里的天气是自动填的还是用户手写的：
     * 手写的内容不能被 30 分钟后的自动刷新覆盖掉（工地天气按现场改过，冲掉就得重敲）。
     */
    public static String lastAuto(Context c) {
        return c.getSharedPreferences("wm", Context.MODE_PRIVATE).getString("weatherAuto", "");
    }

    public static void markAuto(Context c, String text) {
        c.getSharedPreferences("wm", Context.MODE_PRIVATE).edit()
                .putString("weatherAuto", text == null ? "" : text).apply();
    }
}