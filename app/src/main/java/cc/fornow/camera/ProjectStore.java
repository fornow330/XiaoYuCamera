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

    /** 工程状态：正常 / 锁定（现场已完，只许查不许拍）/ 归档（整包封存） */
    public static final int ST_NORMAL = 0;
    public static final int ST_LOCKED = 1;
    public static final int ST_ARCHIVED = 2;

    public static class P {
        public String name = "";
        public String project = "";
        public String area = "";
        public String unit = "";
        public String content = "";
        public int state = ST_NORMAL;
    }

    /** 解析缓存：prefs 里那串没变就不重复解析。刷新相机提示条、快门守卫、项目下拉
     *  都要问「当前是哪条项目、什么状态」，编辑页打字/连拍时每次都读盘+解 JSON 是白干活 */
    private static String cacheRaw;
    private static List<P> cacheList;

    public static synchronized List<P> load(Context c) {
        String raw = c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null);
        if (raw == null) {
            cacheRaw = null;
            cacheList = null;
            return new ArrayList<>();
        }
        if (cacheList != null && raw.equals(cacheRaw)) return copy(cacheList);
        List<P> out = new ArrayList<>();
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
                p.state = o.optInt("state", ST_NORMAL);
                if (p.state < ST_NORMAL || p.state > ST_ARCHIVED) p.state = ST_NORMAL;
                if (!p.name.trim().isEmpty()) out.add(p);
            }
        } catch (Throwable ignored) {
        }
        cacheRaw = raw;
        cacheList = out;
        return copy(out);
    }

    /** 每次给调用方一份独立的副本：外部改了 P 又忘了 save 时，不能把缓存里的那份悄悄改脏 */
    private static List<P> copy(List<P> src) {
        List<P> out = new ArrayList<>(src.size());
        for (P p : src) {
            P n = new P();
            n.name = p.name;
            n.project = p.project;
            n.area = p.area;
            n.unit = p.unit;
            n.content = p.content;
            n.state = p.state;
            out.add(n);
        }
        return out;
    }

    public static synchronized boolean save(Context c, List<P> list) {
        JSONArray arr = new JSONArray();
        for (P p : list) {
            JSONObject o = new JSONObject();
            try {
                o.put("name", p.name);
                o.put("project", p.project);
                o.put("area", p.area);
                o.put("unit", p.unit);
                o.put("content", p.content);
                o.put("state", p.state);
            } catch (Throwable ignored) {
            }
            arr.put(o);
        }
        String json = arr.toString();
        // 锁定/归档是用户点一下就想立刻生效、而且下次开 App 必须还在的状态。
        // apply() 是异步落盘，点完「锁定」马上被系统杀掉（或拔电池）时，这次写入可能还没
        // 落到磁盘上，再打开就变回「正常工程」，能拍到本不该再拍的工程里。
        // 项目表就这么几十条、几十 KB，commit() 同步写一次代价可以忽略，落盘有保证。
        boolean ok;
        try {
            ok = c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                    .putString(KEY, json).commit();
        } catch (Throwable t) {
            ok = false;   // 存储满 / 目录不可写时 commit 也可能直接抛
        }
        // commit 返回 false = 没落到磁盘。以前不看这个返回值：界面和内存都显示「已锁定」，
        // 重启回到正常工程，用户以为锁住了却还能拍到已经完工的工地。存失败就不动缓存，
        // 让它跟磁盘保持一致，别让「读到的」比「存下的」多一份不存在的状态
        if (ok) {
            cacheRaw = json;
            cacheList = copy(list);
        }
        return ok;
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

    /** 当前水印配置对应的那条项目（匹配顺序和 currentName 一致，先严后宽） */
    public static P current(Context c, WmConfig cfg) {
        return find(load(c), cfg);
    }

    /** 在一份已经读出来的列表里找：先「项目名+单位+区域」全对上，再退回「项目名+单位」 */
    private static P find(List<P> list, WmConfig cfg) {
        if (cfg == null || list == null) return null;
        for (P p : list) {
            if (eq(p.project, cfg.project) && eq(p.unit, cfg.unit) && eq(p.area, cfg.area)) return p;
        }
        // 宽匹配只有在「候选唯一」时才认：同一个项目名+单位下常有多个区域条
        //（一标段的一号楼/二号楼），用户在编辑页手工改过区域时，宽匹配会命中列表里第一条——
        // 那可能是另一个还在施工的工程，点「锁定」就把它锁了、真正要解锁的那条反而解不开。
        // 有多条候选就返回 null（stateOf 当作正常、setState 返回失败让用户先存成项目），
        // 宁可「不认」也不能锁错。
        P only = null;
        int hits = 0;
        for (P p : list) {
            if (eq(p.project, cfg.project) && eq(p.unit, cfg.unit)) {
                if (only == null) only = p;
                hits++;
            }
        }
        return hits == 1 ? only : null;
    }

    /** 当前项目的状态；配置对不上任何项目时算正常（临时改名/手工改字段不该把人锁在门外） */
    public static int stateOf(Context c, WmConfig cfg) {
        P p = current(c, cfg);
        return p == null ? ST_NORMAL : p.state;
    }

    /**
     * 配置对不上具体哪一条，是因为项目表里有好几条同名同单位的（只差施工区域）。
     * 给操作失败的提示用：这种情况让用户先在编辑页把区域存准，别让他以为是项目表丢了。
     */
    public static boolean ambiguous(Context c, WmConfig cfg) {
        if (cfg == null) return false;
        List<P> list = load(c);
        for (P p : list) {
            if (eq(p.project, cfg.project) && eq(p.unit, cfg.unit) && eq(p.area, cfg.area)) return false;
        }
        int hits = 0;
        for (P p : list) {
            if (eq(p.project, cfg.project) && eq(p.unit, cfg.unit)) hits++;
        }
        return hits > 1;
    }

    /** 改当前项目的状态，真改了才返回 true */
    public static boolean setState(Context c, WmConfig cfg, int st) {
        // 必须「读一次、改这一份、存这一份」：load 每次都返回新对象，
        // 改了上一次 load 出来的那条、再把刚读的另一份原样存回去，改动会静默丢掉
        // （锁定按钮看着点了，重进还是正常的）
        List<P> list = load(c);
        P p = find(list, cfg);
        if (p == null) return false;
        if (p.state == st) return true;
        int old = p.state;
        p.state = st;
        // 写不进去就回滚，别留一个「看着锁住了、重启又开了」的状态
        if (!save(c, list)) {
            p.state = old;
            return false;
        }
        return true;
    }

    /** 不能拍的原因；能拍返回空串。拍照/录像/环拍/拼图入口统一问它 */
    public static String blockReason(Context c, WmConfig cfg) {
        P p = current(c, cfg);
        if (p == null) return "";
        if (p.state == ST_LOCKED) return "「" + p.name + "」已锁定：现场已完，只能查不能拍。要接着拍先在切换项目里解锁";
        if (p.state == ST_ARCHIVED) return "「" + p.name + "」已归档：归档的工程不再接收新照片。要接着拍先取消归档";
        return "";
    }

    public static String stateLabel(int st) {
        return st == ST_LOCKED ? "🔒" : st == ST_ARCHIVED ? "📦" : "";
    }
}
