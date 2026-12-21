package cc.fornow.camera;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 多项目：每个项目存一套项目名/施工区域/单位/内容，切换时整组替换 */
public class ProjectStore {

    private static final String PREF = "wm_projects";
    private static final String KEY = "list";

    public static class P {
        public String name = "";
        public String project = "";
        public String area = "";
        public String unit = "";
        public String content = "";
    }

    public static List<P> load(Context c) {
        SharedPreferences sp = c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        List<P> out = new ArrayList<>();
        String raw = sp.getString(KEY, null);
        if (raw == null) return out;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                P p = new P();
                p.name = o.optString("name", "");
                p.project = o.optString("project", "");
                p.area = o.optString("area", "");
                p.unit = o.optString("unit", "");
                p.content = o.optString("content", "");
                if (!p.name.trim().isEmpty()) out.add(p);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static void save(Context c, List<P> list) {
        JSONArray arr = new JSONArray();
        for (P p : list) {
            JSONObject o = new JSONObject();
            try {
                o.put("name", p.name);
                o.put("project", p.project);
                o.put("area", p.area);
                o.put("unit", p.unit);
                o.put("content", p.content);
            } catch (Throwable ignored) {
            }
            arr.put(o);
        }
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(KEY, arr.toString()).apply();
    }

    /** 把配置套到当前水印上 */
    public static void apply(WmConfig cfg, P p) {
        apply(null, cfg, p);
    }

    /**
     * 同上，带 Context 时顺手把「天气 30 分钟不重复请求」的时间戳清掉。
     * 换项目等于换工地：上一个工地取回来的经纬度和天气留着，
     * 新工地拍出来的第一张就会印着旧工地的坐标；不清时间戳天气栏还会空着等半小时。
     */
    public static void apply(Context ctx, WmConfig cfg, P p) {
        String oldProject = cfg.project == null ? "" : cfg.project;
        cfg.project = p.project;
        cfg.area = p.area;
        cfg.unit = p.unit;
        cfg.content = p.content;
        if (!oldProject.equals(p.project == null ? "" : p.project)) {
            cfg.loc = "";
            cfg.weather = "";
            // 坐标文本是进程内缓存的（3 分钟节流）：只清 cfg.loc 不够，
            // 新工地的第一张照片会立刻被旧工地的缓存坐标填回去
            WeatherFetcher.invalidateGeo();
            if (ctx != null) {
                ctx.getSharedPreferences("wm", Context.MODE_PRIVATE).edit()
                        .putLong("weatherAt", 0).apply();
            }
        }
    }

    /** 用当前水印配置生成一个新项目条 */
    public static P fromConfig(WmConfig cfg, String name) {
        P p = new P();
        p.name = name;
        p.project = cfg.project;
        p.area = cfg.area;
        p.unit = cfg.unit;
        p.content = cfg.content;
        return p;
    }

    public static String currentName(Context c, WmConfig cfg) {
        // 两个项目条同名同单位、只是施工区域不同时，只比项目名+单位会返回错的那一条的名字，
        // 编辑页顶上显示的项目条就张冠李戴了
        for (P p : load(c)) {
            if (eq(p.project, cfg.project) && eq(p.unit, cfg.unit) && eq(p.area, cfg.area)) return p.name;
        }
        // 区域也对不上就算了（手工改过区域的情况），退回只比项目+单位
        for (P p : load(c)) {
            if (eq(p.project, cfg.project) && eq(p.unit, cfg.unit)) return p.name;
        }
        return "";
    }

    private static boolean eq(String a, String b) {
        return (a == null ? "" : a).equals(b == null ? "" : b);
    }
}
