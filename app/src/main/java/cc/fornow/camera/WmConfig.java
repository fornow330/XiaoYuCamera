package cc.fornow.camera;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 水印配置（本地持久化）。中间栏目是一张可增删、可排序的行表。 */
public class WmConfig {

    public static final String DEF_PROJECT = "fornow";
    public static final String DEF_AREA = "";
    public static final String DEF_CONTENT = "";
    public static final String DEF_UNIT = "fornow";

    public String project = DEF_PROJECT;
    public String area = DEF_AREA;
    public String content = DEF_CONTENT;
    public String problem = "";
    public String weather = "";
    /** 经纬度 + 海拔，取最近一次定位 */
    public String loc = "";
    public String unit = DEF_UNIT;

    /** 出图时算的防篡改校验码（只在内存里，不落盘） */
    public String verifyCode = "";

    /** 版式模板：engineering 工程卡片 / clock 时间地点 / attendance 考勤 / custom 自定义 / duty 执勤 / stopwatch 秒表 */
    public String template = TPL_ENGINEERING;

    public static final String TPL_ENGINEERING = "engineering", TPL_CLOCK = "clock",
            TPL_ATTENDANCE = "attendance", TPL_CUSTOM = "custom",
            TPL_DUTY = "duty", TPL_STOPWATCH = "stopwatch",
            TPL_BANNER = "banner", TPL_MINIMAL = "minimal",
            TPL_BADGE = "badge", TPL_DUO = "duo";

    /** 某个版式真正会用到的栏目（编辑页只显示这些，避免改了不生效） */
    public static java.util.Set<String> usedRows(String template) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (template == null || TPL_ENGINEERING.equals(template)) {
            for (Row r : defaultRows()) out.add(r.id);
            return out;
        }
        out.add(ID_TIME);
        switch (template) {
            case TPL_CLOCK:
                out.add(ID_WEATHER);
                out.add(ID_LOC);
                break;
            case TPL_ATTENDANCE:
            case TPL_MINIMAL:
            case TPL_BADGE:
                out.add(ID_LOC);
                break;
            case TPL_CUSTOM:
                // 自定义版式照片上只印「项目名 + 日期时间 + 地点」，施工内容并不画上去；
                // 以前把它列在这里，编辑页让人改「施工内容」，改完照片没变化，白改
                out.add(ID_LOC);
                break;
            case TPL_DUTY:
                out.add(ID_CONTENT);
                out.add(ID_LOC);
                break;
            case TPL_STOPWATCH:
                out.add(ID_CONTENT);
                out.add(ID_LOC);
                break;
            case TPL_BANNER:
                out.add(ID_AREA);
                out.add(ID_LOC);
                break;
            case TPL_DUO:
                // 双色块只印项目名、日期时间、地点，施工内容不参与绘制
                out.add(ID_LOC);
                break;
            default:
                out.add(ID_LOC);
                break;
        }
        return out;
    }

    /** 该版式是否用项目名当标题 */
    public static boolean templateUsesTitle(String template) {
        return TPL_CUSTOM.equals(template) || TPL_DUTY.equals(template) || TPL_DUO.equals(template);
    }

    /** 该版式的照片上要不要印校验码 */
    public static boolean printsVerify(WmConfig c) {
        if (c == null) return false;
        String t = c.template == null ? TPL_ENGINEERING : c.template;
        if (TPL_ENGINEERING.equals(t)) return true;       // 工程卡片：页脚右侧本来就有
        if (TPL_DUTY.equals(t)) return true;              // 执勤
        if (TPL_ATTENDANCE.equals(t)) return true;        // 考勤
        if (TPL_CUSTOM.equals(t)) return c.verifyOnPhoto; // 自定义：用户自己选
        return false;                                     // 其余版式一律不印
    }

    /** 该版式是否画单位页脚 */
    /**
     * 编辑页里这一栏的「显示」开关是不是打开着。
     * 工程卡片本来就在 visibleRows() 里过滤；非工程版式是固定排版，以前完全不看这个开关，
     * 拨掉「地点」照片上照样印着地点，看着像开关坏了。现在各版式都按它决定印不印。
     */
    public boolean rowShown(String id) {
        if (id == null) return true;
        if (rows == null) return true;
        for (Row r : rows) if (id.equals(r.id)) return r.show;
        // 这一栏已经被用户从栏目表里删掉了：以前这里回 true，工程卡片有 visibleRows() 过滤看不出来，
        // 但横版条/极简/双色块/徽章这些固定排版的版式会照着「显示」处理，照片上照样印着被删掉的
        // 区域/地点/天气，看着像删除按钮没生效。删了就是不印。
        return false;
    }

    public static boolean templateUsesUnit(String template) {
        return template == null || TPL_ENGINEERING.equals(template);
    }

    /** 当前使用的样式方案名；空串表示这套设置不属于任何已存样式（被删掉或刚恢复默认） */
    public String styleName = "工程记录";

    /** 界面上显示用的样式名：没归属任何样式时显示「自定义」，别让标题栏空一块 */
    public String styleLabel() {
        return styleName == null || styleName.trim().isEmpty() ? "自定义" : styleName.trim();
    }

    public boolean showLogo = true;
    public boolean showProject = true;
    public boolean showUnit = true;
    /** 取景时是否显示九宫格参考线 */
    public boolean gridOn = false;

    /** 自定义版式：照片右下角要不要印校验码（只对「自定义」版式生效，其它版式按版式本身的规定） */
    public boolean verifyOnPhoto = false;
    /**
     * 卡底浓度：0 = 跟配色自带的半透明走；0x22~0xFF 之间则用它当卡底 alpha。
     * 强光下的水泥地、浅色白墙，用户常嫌卡底太浓或太透，给一档能自己调的。
     */
    public int cardAlpha = 0;

    /** 版式配色，0 表示跟当前模板的默认配色走 */
    public int colorPrimary = 0;
    public int colorAccent = 0;

    /** 中间栏目（施工区域 / 施工内容 / 检查问题 / 拍摄时间 / 天气 / 自定义…），顺序即显示顺序 */
    public List<Row> rows = defaultRows();

    /** 水印卡片宽度占画面宽度的比例 */
    public float widthRatio = DEF_RATIO;

    public float posX = -1f;
    public float posY = -1f;

    public static final float DEF_RATIO = 0.32f;
    public float opacity = DEF_OPACITY;
    public static final float DEF_OPACITY = 1.00f;
    public static final float MIN_OPACITY = 0.30f;
    public static final float MAX_OPACITY = 1.00f;

    public static final float MIN_RATIO = 0.10f;
    public static final float MAX_RATIO = 0.90f;
    /** 旧版本默认宽度（用于升级时判断是否为默认值） */
    public static final float OLD_DEF_RATIO = 0.20f;

    public static final String ID_AREA = "area";
    public static final String ID_CONTENT = "content";
    public static final String ID_PROBLEM = "problem";
    public static final String ID_TIME = "time";
    public static final String ID_WEATHER = "weather";
    public static final String ID_LOC = "loc";

    /* ---------------- 栏目行 ---------------- */

    public static class Row {
        public String id = "";
        /** 显示名，不含「：」 */
        public String label = "";
        /** 自定义栏目才用；内置栏目内容存在 cfg 字段里 */
        public String value = "";
        public boolean show = true;

        public Row() {}

        public Row(String id, String label, boolean show) {
            this.id = id;
            this.label = label;
            this.show = show;
        }

        public boolean isCustom() { return id.startsWith("c") && !ID_CONTENT.equals(id); }
        public boolean isTime() { return ID_TIME.equals(id); }
        public boolean isWeather() { return ID_WEATHER.equals(id); }
        public boolean isLoc() { return ID_LOC.equals(id); }
        public boolean readOnly() { return isTime(); }
    }

    public static List<Row> defaultRows() {
        List<Row> rows = new ArrayList<>();
        rows.add(new Row(ID_AREA, "施工区域", true));
        rows.add(new Row(ID_CONTENT, "施工内容", true));
        rows.add(new Row(ID_PROBLEM, "检查问题", true));
        rows.add(new Row(ID_TIME, "拍摄时间", true));
        rows.add(new Row(ID_WEATHER, "天气", true));
        rows.add(new Row(ID_LOC, "经纬度", false));
        return rows;
    }

    public boolean hasRow(String id) {
        for (Row r : rows) if (r != null && id.equals(r.id)) return true;
        return false;
    }

    public List<Row> visibleRows() {
        List<Row> out = new ArrayList<>();
        for (Row r : rows) if (r.show) out.add(r);
        return out;
    }

    /** 取某一行要显示的内容 */
    public String valueOf(Row r, String timeStr) {
        if (r == null) return "";
        if (ID_AREA.equals(r.id)) return nz(area);
        if (ID_CONTENT.equals(r.id)) return nz(content);
        if (ID_PROBLEM.equals(r.id)) return nz(problem);
        if (ID_TIME.equals(r.id)) return nz(timeStr);
        if (ID_WEATHER.equals(r.id)) return nz(weather);
        if (ID_LOC.equals(r.id)) return nz(loc);
        return nz(r.value);
    }

    public void setValue(Row r, String v) {
        if (r == null) return;
        if (v == null) v = "";
        if (ID_AREA.equals(r.id)) area = v;
        else if (ID_CONTENT.equals(r.id)) content = v;
        else if (ID_PROBLEM.equals(r.id)) problem = v;
        else if (ID_WEATHER.equals(r.id)) weather = v;
        else if (ID_LOC.equals(r.id)) loc = v;
        else if (ID_TIME.equals(r.id)) { /* 只读 */ }
        else r.value = v;
    }

    public Row findRow(String id) {
        for (Row r : rows) if (r.id.equals(id)) return r;
        return null;
    }

    /** 新增自定义栏目 */
    public Row addCustomRow(String label) {
        // id 只按毫秒时间戳生成：同一毫秒里连点两下会撞号，之后按 id 定位的拖动/删除会认错行
        long stamp = System.currentTimeMillis();
        String id = "c" + stamp;
        int n = 1;
        while (hasId(id)) {
            id = "c" + stamp + "_" + (n++);
        }
        Row r = new Row(id, label, true);
        rows.add(r);
        return r;
    }

    private boolean hasId(String id) {
        for (Row r : rows) if (id.equals(r.id)) return true;
        return false;
    }

    private static String nz(String s) { return s == null ? "" : s; }

    /* ---------------- 序列化 ---------------- */

    public String rowsJson() {
        return jsonOf(rows);
    }

    public static String jsonOf(List<Row> rows) {
        JSONArray arr = new JSONArray();
        if (rows != null) {
            for (Row r : rows) {
                JSONObject o = new JSONObject();
                try {
                    o.put("id", r.id).put("label", r.label).put("value", r.value).put("show", r.show);
                } catch (Throwable ignored) {
                }
                arr.put(o);
            }
        }
        return arr.toString();
    }

    public static List<Row> parseRows(String json) {
        List<Row> out = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Row r = new Row();
                r.id = o.optString("id", "");
                r.label = o.optString("label", "");
                r.value = o.optString("value", "");
                r.show = o.optBoolean("show", true);
                if (r.id.isEmpty()) continue;
                // 同一份栏目表里出现两条相同 id（导入的样式、被手工改过的 json）时，
                // 按 id 取行只会命中第一条：在第二条输入框里打字，内容落到另一行；
                // 拖动排序也是按 id 找行，拖走的可能不是手指按住的那条。这里直接去重
                boolean dup = false;
                for (Row o2 : out) if (o2.id.equals(r.id)) { dup = true; break; }
                if (dup) continue;
                if (r.label.isEmpty()) r.label = "栏目";
                out.add(r);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /* ---------------- 复制 / 位置 ---------------- */

    /** 快照一份，避免后台烧印时配置被界面改掉 */
    public WmConfig copy() {
        WmConfig c = new WmConfig();
        c.project = project; c.area = area; c.content = content; c.problem = problem;
        c.weather = weather; c.unit = unit;
        c.showLogo = showLogo; c.showProject = showProject; c.showUnit = showUnit;
        c.rows = new ArrayList<>();
        for (Row r : rows) {
            Row n = new Row(r.id, r.label, r.show);
            n.value = r.value;
            c.rows.add(n);
        }
        c.widthRatio = widthRatio; c.posX = posX; c.posY = posY; c.opacity = opacity;
        c.loc = loc; c.gridOn = gridOn; c.verifyOnPhoto = verifyOnPhoto;
        c.colorPrimary = colorPrimary; c.colorAccent = colorAccent;
        c.cardAlpha = cardAlpha;
        c.styleName = styleName;
        c.template = template;
        return c;
    }

    public boolean hasPos() {
        return posX >= 0f && posX <= 1f && posY >= 0f && posY <= 1f;
    }

    public void resetLayout() {
        widthRatio = DEF_RATIO;
        opacity = DEF_OPACITY;
        posX = -1f;
        posY = -1f;
        // 卡底浓度也是「外观默认」的一部分：不在这里清掉，点「恢复默认」之后
        // 卡底还留着上次调的「极淡」，看着像没恢复干净
        cardAlpha = 0;
    }

    /* ---------------- 读写 ---------------- */

    /** 默认栏目名（内置栏目才有） */
    private static String defaultLabel(String id) {
        if (ID_AREA.equals(id)) return "施工区域";
        if (ID_CONTENT.equals(id)) return "施工内容";
        if (ID_PROBLEM.equals(id)) return "检查问题";
        if (ID_TIME.equals(id)) return "拍摄时间";
        if (ID_WEATHER.equals(id)) return "天气";
        return null;
    }

    private static String stripAscii(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch < 128) continue;
            b.append(ch);
        }
        return b.toString().trim();
    }

    private static String stripNonAscii(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= 128) continue;
            b.append(ch);
        }
        return b.toString().trim();
    }

    private boolean isBuiltinId(String v) {
        return ID_AREA.equals(v) || ID_CONTENT.equals(v) || ID_PROBLEM.equals(v)
                || ID_TIME.equals(v) || ID_WEATHER.equals(v);
    }

    /**
     * 自愈：老版本拖动排序时，拖放框里的文字会被 EditText 当成拖放内容插进输入框，
     * 于是出现「天气prob」「检查问题是 content」这类脏数据。这里清掉。
     */
    private void repairDirty(SharedPreferences sp) {
        boolean changed = false;
        for (Row r : rows) {
            String def = defaultLabel(r.id);
            if (def != null && r.label != null && !def.equals(r.label)) {
                String clean = stripAscii(r.label);
                if (clean.equals(def) || clean.isEmpty()) {
                    r.label = def;
                    changed = true;
                }
            }
            // 内置栏目的内容如果恰好是某个内置 id（如 content / problem），说明是被拖放文本污染的
            String v = r.value;
            String idLike = stripNonAscii(v);
            if (v != null && !v.isEmpty() && idLike.equals(v) && isBuiltinId(v)) {
                r.value = "";
                changed = true;
            }
        }
        for (Row r : rows) {
            if (ID_AREA.equals(r.id) && isBuiltinId(area) && !area.isEmpty()) { area = ""; changed = true; }
            if (ID_CONTENT.equals(r.id) && isBuiltinId(content) && !content.isEmpty()) { content = ""; changed = true; }
            if (ID_PROBLEM.equals(r.id) && isBuiltinId(problem) && !problem.isEmpty()) { problem = ""; changed = true; }
            if (ID_WEATHER.equals(r.id) && isBuiltinId(weather) && !weather.isEmpty()) { weather = ""; changed = true; }
        }
        if (changed) {
            sp.edit().putString("rows", rowsJson()).putString("area", area)
                    .putString("content", content).putString("problem", problem)
                    .putString("weather", weather)
                .putString("loc", loc).apply();
        }
    }

    /**
     * 水印锚点位置：-1 表示「没设过，按默认左下角」，其余按 0~1 相对画面。
     * 导入的样式包 / 手改过的 JSON / 老 prefs 里会写出 -0.4、5、NaN 这种值，
     * 直接乘画面宽算 left 会把水印整块挪到画面外，照片上什么都看不到、用户也拖不回来。
     */
    public static float fixPos(float v) {
        if (Float.isNaN(v) || v <= -0.001f) return -1f;
        if (v > 1.0f) return 1f;
        return v;
    }

    public static WmConfig load(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("wm", Context.MODE_PRIVATE);
        WmConfig c = new WmConfig();
        c.project = sp.getString("project", DEF_PROJECT);
        c.area = sp.getString("area", DEF_AREA);
        c.content = sp.getString("content", DEF_CONTENT);
        c.problem = sp.getString("problem", "");
        c.weather = sp.getString("weather", "");
        c.loc = sp.getString("loc", "");
        c.unit = sp.getString("unit", DEF_UNIT);
        if (c.project == null || c.project.trim().isEmpty()) c.project = DEF_PROJECT;
        if (c.area == null) c.area = "";
        if (c.content == null) c.content = "";
        if (c.unit == null || c.unit.trim().isEmpty()) c.unit = DEF_UNIT;
        c.styleName = sp.getString("styleName", "工程记录");
        c.template = sp.getString("template", TPL_ENGINEERING);
        c.showLogo = sp.getBoolean("showLogo", true);
        c.showProject = sp.getBoolean("showProject", true);
        c.showUnit = sp.getBoolean("showUnit", true);
        c.gridOn = sp.getBoolean("gridOn", false);
        c.verifyOnPhoto = sp.getBoolean("verifyOnPhoto", false);
        c.colorPrimary = sp.getInt("colorPrimary", 0);
        c.colorAccent = sp.getInt("colorAccent", 0);
        // 0 = 跟配色默认；其余夹到 0x22~0xFF，手改 prefs 写出 0x1234 或 1 这种值时，
        // 卡底会淡到几乎看不见（或色值溢出到别的通道）
        c.cardAlpha = sp.getInt("cardAlpha", 0);
        if (c.cardAlpha != 0) c.cardAlpha = Math.max(0x22, Math.min(0xFF, c.cardAlpha));

        // 栏目表：老版本只有固定开关，升级时按老开关生成五行
        String rawRows = sp.getString("rows", null);
        List<Row> rows = parseRows(rawRows);
        // 「存过一次空表」（用户把栏目一栏栏删光）和「从来没存过」必须分开：
        // 以前两者都当成升级迁移，删光栏目下次打开又长回默认五行，怎么删都删不掉
        boolean emptiedOnPurpose = rawRows != null && "[]".equals(rawRows.trim());
        if (rows.isEmpty() && !emptiedOnPurpose) {
            rows = defaultRows();
            Row a = rows.get(0), ct = rows.get(1), pb = rows.get(2), tm = rows.get(3), we = rows.get(4);
            if (sp.contains("showArea")) a.show = sp.getBoolean("showArea", true);
            if (sp.contains("showProblem")) pb.show = sp.getBoolean("showProblem", true);
            if (sp.contains("showTime")) tm.show = sp.getBoolean("showTime", true);
            if (sp.contains("showWeather")) we.show = sp.getBoolean("showWeather", true);
            if (sp.contains("showArea") && !sp.getBoolean("showArea", true)) ct.show = false;
        }
        c.rows = rows;

        // 旧版曾内置过具体的项目/单位名，那段一次性迁移已完成，相关字符串也从源码里移除，
        // 仓库里不再出现任何真实项目或公司名称
        c.repairDirty(sp);

        // 旧版本存的是 0.55 宽度、无位置信息：升级后统一换成「左下角」
        if (!sp.getBoolean("layoutV2", false)) {
            c.resetLayout();
            sp.edit().putBoolean("layoutV2", true).apply();
        } else {
            c.widthRatio = Math.max(MIN_RATIO, Math.min(MAX_RATIO, sp.getFloat("widthRatio", DEF_RATIO)));
            c.opacity = Math.max(MIN_OPACITY, Math.min(MAX_OPACITY, sp.getFloat("opacity", DEF_OPACITY)));
            c.posX = fixPos(sp.getFloat("posX", -1f));
            c.posY = fixPos(sp.getFloat("posY", -1f));
        }
        // 默认宽度 20% → 32%：只改没手动调过的那部分用户
        if (!sp.getBoolean("layoutV3", false)) {
            if (c.widthRatio <= OLD_DEF_RATIO + 0.011f) c.widthRatio = DEF_RATIO;
            sp.edit().putBoolean("layoutV3", true).apply();
        }
        return c;
    }

    public void save(Context ctx) {
        ctx.getSharedPreferences("wm", Context.MODE_PRIVATE).edit()
                .putString("project", project)
                .putString("area", area)
                .putString("content", content)
                .putString("problem", problem)
                .putString("weather", weather)
                .putString("loc", loc)
                .putString("unit", unit)
                .putString("styleName", styleName)
                .putString("template", template == null ? TPL_ENGINEERING : template)
                .putString("rows", rowsJson())
                .putBoolean("showLogo", showLogo)
                .putBoolean("showProject", showProject)
                .putBoolean("showUnit", showUnit)
                .putBoolean("gridOn", gridOn)
                .putBoolean("verifyOnPhoto", verifyOnPhoto)
                .putInt("colorPrimary", colorPrimary)
                .putInt("colorAccent", colorAccent)
                .putInt("cardAlpha", cardAlpha)
                .putFloat("widthRatio", widthRatio)
                .putFloat("opacity", opacity)
                .putFloat("posX", posX)
                .putFloat("posY", posY)
                .putBoolean("layoutV2", true)
                .putBoolean("layoutV3", true)
                .apply();
    }
}
