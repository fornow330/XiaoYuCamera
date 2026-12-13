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
                int code = (int) tc[1];
                text = (desc(code).isEmpty() ? "" : desc(code) + " ") + Math.round(tc[0]) + "℃";
                post(cb, text, null);
            } catch (Throwable t) {
                post(cb, null, t.getMessage() == null ? "获取失败" : t.getMessage());
            }
        }, "weather").start();
    }

    private static void post(final Cb cb, final String text, final String err) {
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
            String s = String.format(java.util.Locale.US, "%s%.5f %s%.5f",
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
    private static float[] queryTemp(Context ctx, double lat, double lon) {
        try {
            JSONObject o = call("https://api.open-meteo.com/v1/forecast?latitude="
                    + String.format(Locale.US, "%.4f", lat)
                    + "&longitude=" + String.format(Locale.US, "%.4f", lon)
                    + "&current=temperature_2m,weather_code&timezone=Asia%2FShanghai");
            if (o == null) return null;
            JSONObject cur = o.getJSONObject("current");
            return new float[]{(float) cur.getDouble("temperature_2m"),
                    cur.optInt("weather_code", -1)};
        } catch (Throwable t) {
            return null;
        }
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

    public static void markFetched(Context c) {
        c.getSharedPreferences("wm", Context.MODE_PRIVATE).edit()
                .putLong("weatherAt", System.currentTimeMillis()).apply();
    }
}