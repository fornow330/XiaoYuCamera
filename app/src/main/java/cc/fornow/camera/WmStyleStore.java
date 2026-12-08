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
        /** 版式：engineering 工程卡 / clock 时间地点 / attendance 考勤 / custom 自定义 / duty 执勤 / stopwatch 秒表 */
        public String template = WmConfig.TPL_ENGINEERING;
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
                        .put("template", template)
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
            s.template = o.optString("template", WmConfig.TPL_ENGINEERING);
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

        // 1 工程记录（原质量检查的位置）
        Style eng = new Style();
        eng.name = "工程记录";
        eng.project = WmConfig.DEF_PROJECT;
        eng.area = WmConfig.DEF_AREA;
        eng.content = WmConfig.DEF_CONTENT;
        eng.unit = WmConfig.DEF_UNIT;
        eng.rowsJson = WmConfig.jsonOf(WmConfig.defaultRows());
        eng.widthRatio = 0.32f;
        eng.template = WmConfig.TPL_ENGINEERING;
        out.add(eng);

        // 2 质量检查：工程卡，不显示天气
        Style qa = new Style();
        qa.name = "质量检查";
        qa.project = WmConfig.DEF_PROJECT;
        qa.area = WmConfig.DEF_AREA;
        qa.content = WmConfig.DEF_CONTENT;
        qa.unit = WmConfig.DEF_UNIT;
        List<WmConfig.Row> rq = WmConfig.defaultRows();
        rq.get(4).show = false;
        qa.rowsJson = WmConfig.jsonOf(rq);
        qa.widthRatio = 0.34f;
        qa.template = WmConfig.TPL_ENGINEERING;
        out.add(qa);

        // 3 时间地点：大时间 + 日期星期 + 天气 + 地点
        Style clock = new Style();
        clock.name = "时间地点";
        clock.project = WmConfig.DEF_PROJECT;
        clock.area = WmConfig.DEF_AREA;
        clock.content = WmConfig.DEF_CONTENT;
        clock.unit = WmConfig.DEF_UNIT;
        clock.showLogo = false;
        clock.showProject = false;
        clock.showUnit = false;
        List<WmConfig.Row> rc = new ArrayList<>();
        rc.add(new WmConfig.Row(WmConfig.ID_TIME, "拍摄时间", true));
        rc.add(new WmConfig.Row(WmConfig.ID_WEATHER, "天气", true));
        rc.add(new WmConfig.Row(WmConfig.ID_LOC, "经纬度", true));
        clock.rowsJson = WmConfig.jsonOf(rc);
        clock.widthRatio = 0.46f;
        clock.template = WmConfig.TPL_CLOCK;
        out.add(clock);

        // 4 考勤打卡
        Style att = new Style();
        att.name = "考勤打卡";
        att.project = "";
        att.area = "";
        att.content = "";
        att.unit = "";
        att.showLogo = false;
        att.showProject = false;
        att.showUnit = false;
        List<WmConfig.Row> ra = new ArrayList<>();
        ra.add(new WmConfig.Row(WmConfig.ID_TIME, "拍摄时间", true));
        ra.add(new WmConfig.Row(WmConfig.ID_LOC, "经纬度", true));
        att.rowsJson = WmConfig.jsonOf(ra);
        att.widthRatio = 0.44f;
        att.template = WmConfig.TPL_ATTENDANCE;
        out.add(att);

        // 5 执勤记录
        Style duty = new Style();
        duty.name = "执勤记录";
        duty.project = "执勤记录";
        duty.area = WmConfig.DEF_AREA;
        duty.content = WmConfig.DEF_CONTENT;
        duty.unit = "";
        duty.showLogo = false;
        duty.showUnit = false;
        List<WmConfig.Row> rd = new ArrayList<>();
        rd.add(new WmConfig.Row(WmConfig.ID_AREA, "施工区域", true));
        rd.add(new WmConfig.Row(WmConfig.ID_CONTENT, "施工内容", true));
        rd.add(new WmConfig.Row(WmConfig.ID_TIME, "拍摄时间", true));
        rd.add(new WmConfig.Row(WmConfig.ID_LOC, "经纬度", true));
        duty.rowsJson = WmConfig.jsonOf(rd);
        duty.widthRatio = 0.38f;
        duty.template = WmConfig.TPL_DUTY;
        out.add(duty);

        // 6 秒表
        Style sw = new Style();
        sw.name = "秒表";
        sw.project = "";
        sw.area = "";
        sw.content = "";
        sw.unit = "";
        sw.showLogo = false;
        sw.showProject = false;
        sw.showUnit = false;
        List<WmConfig.Row> rs = new ArrayList<>();
        rs.add(new WmConfig.Row(WmConfig.ID_TIME, "拍摄时间", true));
        rs.add(new WmConfig.Row(WmConfig.ID_CONTENT, "施工内容", true));
        rs.add(new WmConfig.Row(WmConfig.ID_LOC, "经纬度", true));
        sw.rowsJson = WmConfig.jsonOf(rs);
        sw.widthRatio = 0.44f;
        sw.template = WmConfig.TPL_STOPWATCH;
        out.add(sw);

        // 7 自定义
        Style cu = new Style();
        cu.name = "自定义";
        cu.project = "自定义标题";
        cu.area = WmConfig.DEF_AREA;
        cu.content = WmConfig.DEF_CONTENT;
        cu.unit = "";
        cu.showLogo = false;
        cu.showUnit = false;
        List<WmConfig.Row> rcu = WmConfig.defaultRows();
        rcu.get(0).show = false;
        rcu.get(1).show = false;
        rcu.get(2).show = false;
        rcu.get(4).show = false;
        cu.rowsJson = WmConfig.jsonOf(rcu);
        cu.widthRatio = 0.40f;
        cu.template = WmConfig.TPL_CUSTOM;
        out.add(cu);

        // 8 纯留痕
        Style pure = new Style();
        pure.name = "纯留痕";
        pure.project = "";
        pure.area = "";
        pure.content = "";
        pure.unit = WmConfig.DEF_UNIT;
        pure.showProject = false;
        List<WmConfig.Row> rp = new ArrayList<>();
        rp.add(new WmConfig.Row(WmConfig.ID_TIME, "拍摄时间", true));
        pure.rowsJson = WmConfig.jsonOf(rp);
        pure.widthRatio = 0.22f;
        pure.template = WmConfig.TPL_ENGINEERING;
        out.add(pure);

        return out;
    }

    /** 一次性把新增的内置模板补进老用户的样式库，并统一老样式名 */
    private static void migrateBuiltin(Context ctx, List<Style> list) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        if (sp.getBoolean("builtinV3", false)) return;
        for (Style s : list) {
            if ("常规巡检".equals(s.name)) s.name = "工程记录";
            else if ("质量问题".equals(s.name)) s.name = "质量检查";
            if (s.template == null || s.template.isEmpty()) s.template = WmConfig.TPL_ENGINEERING;
        }
        for (Style builtin : defaults()) {
            boolean has = false;
            for (Style s : list) {
                if (s.name != null && s.name.equals(builtin.name)) { has = true; break; }
            }
            if (!has) list.add(builtin);
        }
        sp.edit().putBoolean("builtinV3", true).apply();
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
        s.template = cfg.template == null ? WmConfig.TPL_ENGINEERING : cfg.template;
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
        cfg.template = s.template == null ? WmConfig.TPL_ENGINEERING : s.template;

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
