package cc.fornow.camera;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 水印样式方案：把「栏目表 + 项目信息 + 尺寸位置」存成多套模板，随时切换。
 * 检查问题、天气、自定义栏目的填写内容属于现场信息，切换样式时保持当前内容。
 */
public class WmStyleStore {

    private static final String PREF = "wm_styles";
    private static final String KEY = "list";

    public static class Style {
        public String name = "";
        public String project = "";
        public String area = "";
        public String content = "";
        public String unit = "";
        public boolean showLogo = true;
        public boolean showProject = true;
        public boolean showUnit = true;
        /** 栏目表（含顺序、显示开关、名称） */
        public String rowsJson = "";
        public float widthRatio = WmConfig.DEF_RATIO;
        public float posX = -1f;
        public float posY = -1f;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("name", name)
                        .put("project", project)
                        .put("area", area)
                        .put("content", content)
                        .put("unit", unit)
                        .put("showLogo", showLogo)
                        .put("showProject", showProject)
                        .put("showUnit", showUnit)
                        .put("rows", rowsJson)
                        .put("widthRatio", widthRatio)
                        .put("posX", posX)
                        .put("posY", posY);
            } catch (Throwable ignored) {
            }
            return o;
        }

        public static Style fromJson(JSONObject o) {
            Style s = new Style();
            s.name = o.optString("name", "");
            s.project = o.optString("project", WmConfig.DEF_PROJECT);
            s.area = o.optString("area", WmConfig.DEF_AREA);
            s.content = o.optString("content", WmConfig.DEF_CONTENT);
            s.unit = o.optString("unit", WmConfig.DEF_UNIT);
            s.showLogo = o.optBoolean("showLogo", true);
            s.showProject = o.optBoolean("showProject", true);
            s.showUnit = o.optBoolean("showUnit", true);
            s.rowsJson = o.optString("rows", "");
            if (s.rowsJson.isEmpty()) {
                // 老样式只有四个开关，按开关还原栏目表
                List<WmConfig.Row> rows = WmConfig.defaultRows();
                rows.get(0).show = o.optBoolean("showArea", true);
                rows.get(2).show = o.optBoolean("showProblem", true);
                rows.get(3).show = o.optBoolean("showTime", true);
                rows.get(4).show = o.optBoolean("showWeather", true);
                s.rowsJson = WmConfig.jsonOf(rows);
            }
            s.widthRatio = (float) o.optDouble("widthRatio", WmConfig.DEF_RATIO);
            s.posX = (float) o.optDouble("posX", -1);
            s.posY = (float) o.optDouble("posY", -1);
            // 老版本默认 20%，升到 32%
            if (o.optBoolean("w32", false) == false && s.widthRatio <= WmConfig.OLD_DEF_RATIO + 0.011f) {
                s.widthRatio = WmConfig.DEF_RATIO;
            }
            if (s.name.trim().isEmpty()) s.name = "样式";
            return s;
        }

        /** 取可用的栏目表（解析失败则回退默认） */
        public List<WmConfig.Row> rows() {
            List<WmConfig.Row> rows = WmConfig.parseRows(rowsJson);
            return rows.isEmpty() ? WmConfig.defaultRows() : rows;
        }
    }

    /** 内置三套，首次使用即有东西可切 */
    public static List<Style> defaults() {
        List<Style> out = new ArrayList<>();

        Style a = new Style();
        a.name = "常规巡检";
        a.project = WmConfig.DEF_PROJECT;
        a.area = WmConfig.DEF_AREA;
        a.content = WmConfig.DEF_CONTENT;
        a.unit = WmConfig.DEF_UNIT;
        a.rowsJson = WmConfig.jsonOf(WmConfig.defaultRows());
        a.widthRatio = 0.32f;
        out.add(a);

        Style b = new Style();
        b.name = "质量问题";
        b.project = WmConfig.DEF_PROJECT;
        b.area = WmConfig.DEF_AREA;
        b.content = WmConfig.DEF_CONTENT;
        b.unit = WmConfig.DEF_UNIT;
        List<WmConfig.Row> rb = WmConfig.defaultRows();
        rb.get(4).show = false; // 质量问题不显示天气
        b.rowsJson = WmConfig.jsonOf(rb);
        b.widthRatio = 0.34f;
        out.add(b);

        Style c = new Style();
        c.name = "纯留痕";
        c.project = "";
        c.area = "";
        c.content = "";
        c.unit = WmConfig.DEF_UNIT;
        c.showProject = false;
        List<WmConfig.Row> rc = new ArrayList<>();
        WmConfig.Row t = new WmConfig.Row(WmConfig.ID_TIME, "拍摄时间", true);
        rc.add(t);
        c.rowsJson = WmConfig.jsonOf(rc);
        c.widthRatio = 0.22f;
        out.add(c);

        // 安全隐患：区域 + 问题 + 时间 + 定位
        Style d = new Style();
        d.name = "安全隐患";
        d.project = WmConfig.DEF_PROJECT;
        d.area = WmConfig.DEF_AREA;
        d.content = WmConfig.DEF_CONTENT;
        d.unit = WmConfig.DEF_UNIT;
        List<WmConfig.Row> rd = WmConfig.defaultRows();
        rd.get(1).show = false; // 不显示施工内容
        d.rowsJson = WmConfig.jsonOf(rd);
        d.widthRatio = 0.34f;
        out.add(d);

        // 材料进场：内容 + 时间 + 天气 + 定位
        Style e = new Style();
        e.name = "材料进场";
        e.project = WmConfig.DEF_PROJECT;
        e.area = WmConfig.DEF_AREA;
        e.content = WmConfig.DEF_CONTENT;
        e.unit = WmConfig.DEF_UNIT;
        List<WmConfig.Row> re = WmConfig.defaultRows();
        re.get(2).show = false; // 无检查问题
        e.rowsJson = WmConfig.jsonOf(re);
        e.widthRatio = 0.34f;
        out.add(e);

        // 进度记录：区域 + 内容 + 时间 + 天气
        Style f = new Style();
        f.name = "进度记录";
        f.project = WmConfig.DEF_PROJECT;
        f.area = WmConfig.DEF_AREA;
        f.content = WmConfig.DEF_CONTENT;
        f.unit = WmConfig.DEF_UNIT;
        List<WmConfig.Row> rf = WmConfig.defaultRows();
        rf.get(2).show = false; // 无检查问题
        rf.get(4).show = false; // 无定位
        f.rowsJson = WmConfig.jsonOf(rf);
        f.widthRatio = 0.32f;
        out.add(f);

        return out;
    }

    /** 一次性把新增的内置模板补进老用户的样式库 */
    private static void migrateBuiltin(Context ctx, List<Style> list) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        if (sp.getBoolean("builtinV2", false)) return;
        for (Style builtin : defaults()) {
            boolean has = false;
            for (Style s : list) {
                if (s.name != null && s.name.equals(builtin.name)) { has = true; break; }
            }
            if (!has) list.add(builtin);
        }
        sp.edit().putBoolean("builtinV2", true).apply();
        save(ctx, list);
    }

    public static List<Style> load(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY, null);
        List<Style> out = new ArrayList<>();
        if (raw != null) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) out.add(Style.fromJson(o));
                }
            } catch (Throwable ignored) {
            }
        }
        if (out.isEmpty()) {
            out = defaults();
            save(ctx, out);
        } else {
            migrateBuiltin(ctx, out);
        }
        return out;
    }

    public static void save(Context ctx, List<Style> list) {
        JSONArray arr = new JSONArray();
        for (Style s : list) {
            JSONObject o = s.toJson();
            try {
                o.put("w32", true);
            } catch (Throwable ignored) {
            }
            arr.put(o);
        }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(KEY, arr.toString()).apply();
    }

    public static Style fromConfig(WmConfig cfg, String name) {
        Style s = new Style();
        s.name = name;
        s.project = cfg.project;
        s.area = cfg.area;
        s.content = cfg.content;
        s.unit = cfg.unit;
        s.showLogo = cfg.showLogo;
        s.showProject = cfg.showProject;
        s.showUnit = cfg.showUnit;
        s.rowsJson = cfg.rowsJson();
        s.widthRatio = cfg.widthRatio;
        s.posX = cfg.posX;
        s.posY = cfg.posY;
        return s;
    }

    /** 套用样式：栏目结构与顺序跟着样式走，检查问题/天气/自定义栏目内容保留当前值 */
    public static void applyTo(Style s, WmConfig cfg) {
        cfg.project = s.project;
        cfg.area = s.area;
        cfg.content = s.content;
        cfg.unit = s.unit;
        cfg.showLogo = s.showLogo;
        cfg.showProject = s.showProject;
        cfg.showUnit = s.showUnit;
        cfg.widthRatio = s.widthRatio;
        cfg.posX = s.posX;
        cfg.posY = s.posY;
        cfg.styleName = s.name;

        List<WmConfig.Row> target = s.rows();
        List<WmConfig.Row> merged = new ArrayList<>();
        for (WmConfig.Row t : target) {
            WmConfig.Row n = new WmConfig.Row(t.id, t.label, t.show);
            WmConfig.Row old = cfg.findRow(t.id);
            n.value = old != null ? old.value : t.value;
            merged.add(n);
        }
        // 当前有、样式里没有的自定义栏目：保留下来，接在末尾
        for (WmConfig.Row old : cfg.rows) {
            if (!old.isCustom()) continue;
            boolean exists = false;
            for (WmConfig.Row m : merged) if (m.id.equals(old.id)) { exists = true; break; }
            if (!exists) {
                WmConfig.Row n = new WmConfig.Row(old.id, old.label, old.show);
                n.value = old.value;
                merged.add(n);
            }
        }
        cfg.rows = merged;
    }

    /** 全部样式导出成 JSON 文本 */
    public static String exportText(Context ctx) {
        List<Style> list = load(ctx);
        org.json.JSONArray arr = new org.json.JSONArray();
        for (Style st : list) arr.put(st.toJson());
        return arr.toString();
    }

    /** 导入样式文本，返回新增条数；同名的自动改名，不覆盖现有 */
    public static int importText(Context ctx, String text) {
        if (text == null) return 0;
        List<Style> list = load(ctx);
        int added = 0;
        try {
            org.json.JSONArray arr = new org.json.JSONArray(text.trim());
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Style st = Style.fromJson(o);
                if (st.name == null || st.name.trim().isEmpty()) st.name = "导入样式";
                st.name = uniqueName(list, st.name);
                list.add(st);
                added++;
            }
        } catch (Throwable t) {
            return -1;
        }
        if (added > 0) save(ctx, list);
        return added;
    }

    public static Style find(List<Style> list, String name) {
        if (name == null) return null;
        for (Style s : list) if (s.name.equals(name)) return s;
        return null;
    }

    /** 拖动改位置/大小后，把当前样式的尺寸位置同步回去 */
    public static void updateLayout(Context ctx, WmConfig cfg) {
        List<Style> list = load(ctx);
        Style s = find(list, cfg.styleName);
        if (s == null) return;
        s.widthRatio = cfg.widthRatio;
        s.posX = cfg.posX;
        s.posY = cfg.posY;
        save(ctx, list);
    }

    /** 改了栏目（增删/排序/改名/开关）后，把栏目表同步回当前样式 */
    public static void updateRows(Context ctx, WmConfig cfg) {
        List<Style> list = load(ctx);
        Style s = find(list, cfg.styleName);
        if (s == null) return;
        s.rowsJson = cfg.rowsJson();
        save(ctx, list);
    }

    public static void remove(Context ctx, String name) {
        List<Style> list = load(ctx);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).name.equals(name)) {
                list.remove(i);
                break;
            }
        }
        save(ctx, list);
    }

    /** 新名字重复时自动加序号 */
    public static String uniqueName(List<Style> list, String base) {
        String name = base == null || base.trim().isEmpty() ? "新样式" : base.trim();
        if (find(list, name) == null) return name;
        for (int i = 2; i < 100; i++) {
            String t = name + " " + i;
            if (find(list, t) == null) return t;
        }
        return name + " " + System.currentTimeMillis();
    }
}
