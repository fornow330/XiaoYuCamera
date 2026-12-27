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
        /** 自定义版式：照片右下角要不要印校验码（其它版式是固定行为，不看这个开关） */
        public boolean verifyOnPhoto = false;
        /** 卡底浓度（0 = 跟配色自带 alpha）；跟样式一起存，切样式回来不会丢 */
        public int cardAlpha = 0;
        /** 栏目表（含顺序、显示开关、名称） */
        public String rowsJson = "";
        /** 版式：engineering 工程卡 / clock 时间地点 / attendance 考勤 / custom 自定义 / duty 执勤 / stopwatch 秒表 */
        public String template = WmConfig.TPL_ENGINEERING;
        public float widthRatio = WmConfig.DEF_RATIO;
        public float opacity = WmConfig.DEF_OPACITY;
        public int colorPrimary = 0;
        public int colorAccent = 0;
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
                        .put("verifyOnPhoto", verifyOnPhoto)
                        .put("cardAlpha", cardAlpha)
                        .put("rows", rowsJson)
                        .put("template", template)
                        .put("widthRatio", widthRatio)
                        .put("posX", posX)
                        .put("posY", posY)
                        .put("opacity", opacity)
                        .put("colorPrimary", colorPrimary)
                        .put("colorAccent", colorAccent)
                        // 导出/导入走这条路：不带这个标记，导入时宽度 ≤33% 的样式会被当成老版本一律拉回 32%
                        .put("w32", true);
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
            s.verifyOnPhoto = o.optBoolean("verifyOnPhoto", false);
            s.cardAlpha = o.optInt("cardAlpha", 0);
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
            s.opacity = (float) o.optDouble("opacity", WmConfig.DEF_OPACITY);
            s.colorPrimary = o.optInt("colorPrimary", 0);
            s.colorAccent = o.optInt("colorAccent", 0);
            s.posX = (float) o.optDouble("posX", -1);
            s.posY = (float) o.optDouble("posY", -1);
            // 老版本默认 20%，升到 32%
            if (o.optBoolean("w32", false) == false && s.widthRatio <= WmConfig.OLD_DEF_RATIO + 0.011f) {
                s.widthRatio = WmConfig.DEF_RATIO;
            }
            if (s.name.trim().isEmpty()) s.name = "样式";
            return s;
        }

        /** 复制一份（缓存用，字段逐个拷） */
        public Style copy() {
            Style s = new Style();
            s.name = name;
            s.project = project;
            s.area = area;
            s.content = content;
            s.unit = unit;
            s.showLogo = showLogo;
            s.showProject = showProject;
            s.showUnit = showUnit;
            s.verifyOnPhoto = verifyOnPhoto;
            s.cardAlpha = cardAlpha;
            s.rowsJson = rowsJson;
            s.template = template;
            s.widthRatio = widthRatio;
            s.opacity = opacity;
            s.colorPrimary = colorPrimary;
            s.colorAccent = colorAccent;
            s.posX = posX;
            s.posY = posY;
            return s;
        }

        /** 取可用的栏目表（解析失败则回退默认） */
        public List<WmConfig.Row> rows() {
            List<WmConfig.Row> rows = WmConfig.parseRows(rowsJson);
            // 和 cfg 那边一样：「这套样式被存成空表」不等于「没有栏目表」。切回一套
            // 只留标题的样式时，以前会凭空补回五行默认栏目
            if (rows.isEmpty() && "[]".equals(rowsJson == null ? "" : rowsJson.trim())) return rows;
            return rows.isEmpty() ? WmConfig.defaultRows() : rows;
        }
    }

    /** 内置三套，首次使用即有东西可切 */
    public static List<Style> defaults() {
        List<Style> out = new ArrayList<>();

        // 唯一一套工程卡（原名质量检查）：蓝条卡片 + 行表
        Style eng = new Style();
        eng.name = "工程记录";
        eng.project = WmConfig.DEF_PROJECT;
        eng.area = WmConfig.DEF_AREA;
        eng.content = WmConfig.DEF_CONTENT;
        eng.unit = WmConfig.DEF_UNIT;
        List<WmConfig.Row> rq = WmConfig.defaultRows();
        rq.get(4).show = false;
        eng.rowsJson = WmConfig.jsonOf(rq);
        eng.widthRatio = 0.34f;
        eng.template = WmConfig.TPL_ENGINEERING;
        out.add(eng);

        // 时间地点：大时间 + 黄竖线 + 日期天气 + 地点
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

        // 考勤打卡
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

        // 执勤记录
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

        // 秒表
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

        // 自定义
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

        // 横版条
        Style ban = new Style();
        ban.name = "横版条";
        ban.project = "";
        ban.area = WmConfig.DEF_AREA;
        ban.content = WmConfig.DEF_CONTENT;
        ban.unit = "";
        ban.showLogo = false;
        ban.showProject = false;
        ban.showUnit = false;
        List<WmConfig.Row> rb = new ArrayList<>();
        rb.add(new WmConfig.Row(WmConfig.ID_AREA, "施工区域", true));
        rb.add(new WmConfig.Row(WmConfig.ID_TIME, "拍摄时间", true));
        rb.add(new WmConfig.Row(WmConfig.ID_LOC, "经纬度", true));
        ban.rowsJson = WmConfig.jsonOf(rb);
        ban.widthRatio = 0.42f;
        ban.template = WmConfig.TPL_BANNER;
        out.add(ban);

        // 极简
        Style min = new Style();
        min.name = "极简";
        min.project = "";
        min.area = "";
        min.content = "";
        min.unit = "";
        min.showLogo = false;
        min.showProject = false;
        min.showUnit = false;
        List<WmConfig.Row> rm = new ArrayList<>();
        rm.add(new WmConfig.Row(WmConfig.ID_TIME, "拍摄时间", true));
        rm.add(new WmConfig.Row(WmConfig.ID_LOC, "经纬度", true));
        min.rowsJson = WmConfig.jsonOf(rm);
        min.widthRatio = 0.46f;
        min.template = WmConfig.TPL_MINIMAL;
        out.add(min);

        // 徽章
        Style bd = new Style();
        bd.name = "徽章";
        bd.project = "";
        bd.area = "";
        bd.content = "";
        bd.unit = "";
        bd.showLogo = false;
        bd.showProject = false;
        bd.showUnit = false;
        List<WmConfig.Row> rbd = new ArrayList<>();
        rbd.add(new WmConfig.Row(WmConfig.ID_TIME, "拍摄时间", true));
        rbd.add(new WmConfig.Row(WmConfig.ID_LOC, "经纬度", true));
        bd.rowsJson = WmConfig.jsonOf(rbd);
        bd.widthRatio = 0.46f;
        bd.template = WmConfig.TPL_BADGE;
        out.add(bd);

        // 双色块
        Style duo = new Style();
        duo.name = "双色块";
        duo.project = WmConfig.DEF_PROJECT;
        duo.area = "";
        duo.content = "";
        duo.unit = "";
        duo.showLogo = false;
        duo.showUnit = false;
        List<WmConfig.Row> rduo = new ArrayList<>();
        rduo.add(new WmConfig.Row(WmConfig.ID_LOC, "经纬度", true));
        rduo.add(new WmConfig.Row(WmConfig.ID_TIME, "拍摄时间", true));
        duo.rowsJson = WmConfig.jsonOf(rduo);
        duo.widthRatio = 0.42f;
        duo.template = WmConfig.TPL_DUO;
        out.add(duo);

        return out;
    }

    /** 一次性整理老样式：合并成一套工程记录，去掉视觉重复的，补齐新版式 */
    /** 补内置样式；真写了盘返回 true（调用方据此别再拿旧串盖掉刚刷新的缓存） */
    private static boolean migrateBuiltin(Context ctx, List<Style> list) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        if (sp.getBoolean("builtinV4", false)) return false;

        // 1) 质量检查 → 工程记录；另一套同名工程记录直接去掉
        Style qa = null;
        int engIdx = -1;
        for (int i = 0; i < list.size(); i++) {
            Style s = list.get(i);
            if ("质量检查".equals(s.name) || "质量问题".equals(s.name)) qa = s;
            if ("工程记录".equals(s.name) || "常规巡检".equals(s.name)) engIdx = i;
        }
        if (qa != null) {
            qa.name = "工程记录";
            if (engIdx >= 0) list.remove(engIdx);
        } else if (engIdx >= 0) {
            list.get(engIdx).name = "工程记录";
        }

        // 2) 去掉视觉重复的内置变体
        String[] drop = {"纯留痕", "安全隐患", "材料进场", "进度记录"};
        for (String dn : drop) {
            for (int i = list.size() - 1; i >= 0; i--) {
                if (dn.equals(list.get(i).name)) list.remove(i);
            }
        }

        for (Style s : list) {
            if (s.template == null || s.template.isEmpty()) s.template = WmConfig.TPL_ENGINEERING;
        }

        // 3) 补齐新版式（同名已存在就不动）
        for (Style builtin : defaults()) {
            boolean has = false;
            for (Style s : list) {
                if (s.name != null && s.name.equals(builtin.name)) { has = true; break; }
            }
            if (!has) list.add(builtin);
        }
        sp.edit().putBoolean("builtinV4", true).apply();
        save(ctx, list);
        return true;
    }

    private static String cacheRaw;
    private static List<Style> cacheList;
    private static long cacheAt;

    /** 浅拷贝一份列表，避免调用方改到缓存里的对象 */
    private static List<Style> copyOf(List<Style> src) {
        List<Style> out = new ArrayList<>(src.size());
        for (Style s : src) out.add(s.copy());
        return out;
    }

    public static List<Style> load(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY, null);
        long now = System.currentTimeMillis();
        // 样式表一般就十来套，但编辑页每次重建都会读一次，短时间内复用解析结果
        if (raw != null && raw.equals(cacheRaw) && cacheList != null && now - cacheAt < 5000) {
            return copyOf(cacheList);
        }
        List<Style> out = new ArrayList<>();
        // parsed = 「这次确实从 raw 里读到过一份完好的样式表」。
        // 以前这里写成 raw == null，判断正好反了：全新安装（raw 为 null）被当成「已解析」，
        // 空的样式列表因此不补默认样式，第一次打开 App 样式列表就是空的，
        // 「选择水印样式」只会提示「还没有样式，去水印编辑页建一个」。
        boolean parsed = false;
        if (raw != null) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) out.add(Style.fromJson(o));
                }
                parsed = true;
            } catch (Throwable ignored) {
            }
        }
        boolean wrote = false;
        // 只有「从来没存过」或「存的串坏了读不出来」才补默认样式。
        // 以前只要解析出来是空表就补：用户把样式一个个删光之后，一进编辑页
        // 那几套默认样式又自己长回来，删也删不掉
        if (out.isEmpty() && !parsed) {
            out = defaults();
            save(ctx, out);
            wrote = true;
        } else if (!out.isEmpty()) {
            // 补过内置样式就算写过盘：save() 已经把新串和新缓存填好了，
            // 下面 if (!wrote) 再拿旧的 raw 盖回去，下次进来还得白解析一遍
            wrote = migrateBuiltin(ctx, out);
        }
        if (!wrote) {
            // 只有真从 raw 解析出来的那份才配当缓存：写了盘的话 save() 已经把新串和新列表填好了，
            // 这里再拿旧的 raw（多半是 null）盖回去，下次进来必然又解析又写盘
            cacheRaw = raw;
            cacheList = copyOf(out);
            cacheAt = System.currentTimeMillis();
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
        // 整表序列化只做一次：以前 putString 和 cacheRaw 各调一次 arr.toString()，
        // 十几套样式×二十来个字段就是两遍，拖动滑杆松手、改个开关都白算一遍
        String json = arr.toString();
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(KEY, json).apply();
        // 写盘同时刷新缓存，省得紧接着又解析一遍
        cacheRaw = json;
        cacheList = copyOf(list);
        cacheAt = System.currentTimeMillis();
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
        s.verifyOnPhoto = cfg.verifyOnPhoto;
        s.cardAlpha = cfg.cardAlpha;
        s.rowsJson = cfg.rowsJson();
        s.widthRatio = cfg.widthRatio;
        s.opacity = cfg.opacity;
        s.colorPrimary = cfg.colorPrimary;
        s.colorAccent = cfg.colorAccent;
        // 卡底浓度也属于外观：不写回样式，切一趟样式回来刚调的浓度又被盖回去
        s.cardAlpha = cfg.cardAlpha;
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
        // 「自定义版式印不印校验码」以前不跟着样式走：切到另一套自定义样式时状态是上一套留下的，
        // 用户看不出为什么这次印/不印，导出的样式也丢了这个开关
        cfg.verifyOnPhoto = s.verifyOnPhoto;
        cfg.cardAlpha = s.cardAlpha;
        // 导入/老样式里的宽度可能缺键或被手改成 0、超大：0 会让水印缩到只剩 30px 看不清，
        // 太大又会整块出画面，这里按和设置页一样的范围夹一次
        cfg.widthRatio = Math.max(WmConfig.MIN_RATIO, Math.min(WmConfig.MAX_RATIO, s.widthRatio));
        // 上限同样要夹：导入的样式/手改过的 JSON 里 opacity 可能写成 1.5，
        // 存进 cfg 之后透明度滑杆（按 opacity 算 progress）就指在最右端却收不回来
        cfg.opacity = s.opacity <= 0 ? WmConfig.DEF_OPACITY
                : Math.min(WmConfig.MAX_OPACITY, s.opacity);
        cfg.colorPrimary = s.colorPrimary;
        cfg.colorAccent = s.colorAccent;
        // 样式包可能来自别人的导出、也可能被手改过：位置按画面相对坐标夹一次，
        // 否则 posX 写成 5 或 -0.4 时水印整块落在画面外
        cfg.posX = WmConfig.fixPos(s.posX);
        cfg.posY = WmConfig.fixPos(s.posY);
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

    /** 导出成 JSON 文本：当前正在用的水印设置 + 全部样式方案 */
    public static String exportText(Context ctx, WmConfig cfg) {
        List<Style> list = load(ctx);
        org.json.JSONObject root = new org.json.JSONObject();
        org.json.JSONArray arr = new org.json.JSONArray();
        for (Style st : list) arr.put(st.toJson());
        try {
            Style cur = cfg == null ? null : fromConfig(cfg, "当前水印设置");
            root.put("app", "小羽水印相机")
                    .put("type", "wm_settings")
                    .put("v", 1);
            if (cur != null) root.put("current", cur.toJson());
            root.put("styles", arr);
        } catch (Throwable t) {
            return arr.toString();
        }
        return root.toString();
    }

    /**
     * 导入水印设置，规则是「同名先比对内容」：
     * - 本地没有这个名字 → 直接新增；
     * - 本地有且内容完全一样 → 跳过，不新增不覆盖；
     * - 本地有但内容不同 → 本地那套原样保留，导入的另存为「原名（导入）」。
     * 返回 {新增条数, 因完全相同跳过的条数}，解析失败返回 {-1, 0}。
     * 导入完成默认套用这次新增里「内容最多」的一套。
     */
    public static int[] importText(Context ctx, String text, WmConfig cfg) {
        int[] fail = {-1, 0};
        if (text == null) return fail;
        List<Style> list = load(ctx);
        int[] cnt = {0, 0};
        java.util.List<Style> fresh = new java.util.ArrayList<>();
        try {
            String raw = text.trim();
            if (raw.startsWith("{")) {
                org.json.JSONObject root = new org.json.JSONObject(raw);
                org.json.JSONArray arr = root.optJSONArray("styles");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        org.json.JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        Style got = mergeOne(list, Style.fromJson(o), cnt);
                        if (got != null) fresh.add(got);
                    }
                }
                org.json.JSONObject curObj = root.optJSONObject("current");
                if (curObj != null) {
                    Style st = Style.fromJson(curObj);
                    String localName = cfg != null && cfg.styleName != null ? cfg.styleName.trim() : "";
                    Style old = localName.isEmpty() ? null : find(list, localName);
                    if (old != null && sameContent(old, st)) {
                        cnt[1]++;
                    } else {
                        st.name = uniqueName(list,
                                old != null ? localName + "（导入）" : "导入的水印设置");
                        list.add(st);
                        cnt[0]++;
                        fresh.add(st);
                    }
                }
            } else {
                org.json.JSONArray arr = new org.json.JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    Style got = mergeOne(list, Style.fromJson(o), cnt);
                    if (got != null) fresh.add(got);
                }
            }
        } catch (Throwable t) {
            return fail;
        }
        if (cnt[0] > 0) {
            save(ctx, list);
            // 默认应用这次新增里「内容最多」的那一套：栏目多、填了内容的多的优先
            Style best = null;
            int bestScore = -1;
            for (Style st : fresh) {
                int sc = richness(st);
                if (sc > bestScore) {
                    bestScore = sc;
                    best = st;
                }
            }
            if (best != null && cfg != null) applyTo(best, cfg);
        }
        return cnt;
    }

    /** 单套合并：本地没有就新增；内容一样就跳过；内容不同则本地保留、导入版另存「原名（导入）」 */
    private static Style mergeOne(List<Style> list, Style st, int[] cnt) {
        if (st.name == null || st.name.trim().isEmpty()) st.name = "导入样式";
        else st.name = st.name.trim();
        Style old = find(list, st.name);
        if (old != null) {
            if (sameContent(old, st)) {
                cnt[1]++;
                return null;
            }
            st.name = uniqueName(list, st.name + "（导入）");
        } else {
            st.name = uniqueName(list, st.name);
        }
        list.add(st);
        cnt[0]++;
        return st;
    }

    /** 两套样式内容是否完全一致（用于判断本地有没有改过） */
    static boolean sameContent(Style a, Style b) {
        if (a == null || b == null) return false;
        return eq(a.project, b.project) && eq(a.area, b.area) && eq(a.content, b.content)
                && eq(a.unit, b.unit)
                && a.showLogo == b.showLogo && a.showProject == b.showProject && a.showUnit == b.showUnit
                && a.verifyOnPhoto == b.verifyOnPhoto
                && eq(a.template, b.template)
                && Math.abs(a.widthRatio - b.widthRatio) < 0.0005f
                && Math.abs(a.opacity - b.opacity) < 0.0005f
                && a.colorPrimary == b.colorPrimary && a.colorAccent == b.colorAccent
                && a.cardAlpha == b.cardAlpha
                && Math.abs(a.posX - b.posX) < 0.0005f && Math.abs(a.posY - b.posY) < 0.0005f
                && rowsKey(a).equals(rowsKey(b));
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    /** 栏目表的对比键：id/名称/显示/内容，顺序也参与比较 */
    private static String rowsKey(Style s) {
        StringBuilder sb = new StringBuilder();
        try {
            for (WmConfig.Row r : s.rows()) {
                sb.append(r.id).append('|').append(r.label).append('|').append(r.show ? 1 : 0)
                        .append('|').append(r.value).append('\n');
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    /** 样式「内容丰富度」：显示中的栏目数 × 100 + 已填内容行数 × 10 + 单位是否填了 */
    private static int richness(Style s) {
        int shown = 0, filled = 0;
        try {
            for (WmConfig.Row r : s.rows()) {
                if (r.show) shown++;
                if (r.value != null && !r.value.trim().isEmpty()) filled++;
            }
        } catch (Throwable ignored) {
        }
        boolean unit = s.unit != null && !s.unit.trim().isEmpty();
        return shown * 100 + filled * 10 + (unit ? 1 : 0);
    }

    /** 用 s 的内容覆盖 target，保留 target 原来的名字与序号 */
    private static void copyInto(Style target, Style s) {
        target.project = s.project;
        target.area = s.area;
        target.content = s.content;
        target.unit = s.unit;
        target.showLogo = s.showLogo;
        target.showProject = s.showProject;
        target.showUnit = s.showUnit;
        // 「照片上印校验码」也是样式内容的一部分（sameContent 就在比这一项）：
        // 这里漏掉的话，按内容覆盖时开关会留着目标那份旧值，跟刚覆盖进来的样式对不上
        target.verifyOnPhoto = s.verifyOnPhoto;
        target.cardAlpha = s.cardAlpha;
        target.rowsJson = s.rowsJson;
        target.template = s.template;
        target.widthRatio = s.widthRatio;
        target.opacity = s.opacity;
        target.colorPrimary = s.colorPrimary;
        target.colorAccent = s.colorAccent;
        target.posX = s.posX;
        target.posY = s.posY;
    }

    public static Style find(List<Style> list, String name) {
        if (name == null) return null;
        for (Style s : list) if (s.name.equals(name)) return s;
        return null;
    }

    /** 拖动改位置/大小后，把当前样式的尺寸位置同步回去 */
    public static void updateLayout(Context ctx, WmConfig cfg) {
        List<Style> list = load(ctx);
        Style s = ensureStyle(list, cfg);
        if (s == null) return;
        s.widthRatio = cfg.widthRatio;
        s.posX = cfg.posX;
        s.posY = cfg.posY;
        save(ctx, list);
    }

    /** 改了配色/透明度后把这两项同步回当前样式：以前只存进了 cfg，切一趟样式回来，
     *  刚调好的颜色和透明度都被样式里的旧值盖回去了 */
    public static void updateLook(Context ctx, WmConfig cfg) {
        List<Style> list = load(ctx);
        Style s = ensureStyle(list, cfg);
        if (s == null) return;
        s.opacity = cfg.opacity;
        s.colorPrimary = cfg.colorPrimary;
        s.colorAccent = cfg.colorAccent;
        // 「照片上印校验码」也是外观开关：不写回样式的话，切一趟样式回来又被旧值盖掉
        s.verifyOnPhoto = cfg.verifyOnPhoto;
        save(ctx, list);
    }

    /** 找当前样式；名字对不上（导入/改过名/样式被删）就按当前设置补建一条，别让改动谁都没记住 */
    private static Style ensureStyle(List<Style> list, WmConfig cfg) {
        if (cfg.styleName == null || cfg.styleName.trim().isEmpty()) return null;
        Style s = find(list, cfg.styleName);
        if (s == null) {
            s = fromConfig(cfg, cfg.styleName.trim());
            cfg.styleName = s.name;
            list.add(s);
        }
        return s;
    }

    /**
     * 项目名/单位/logo 的「显示」开关也是样式的一部分。
     * 以前这几个开关只写 cfg：关掉「显示单位」拍几张，切到别的样式再切回来，
     * 样式里存着旧值，开关自己又打开了，照片上单位又印出来——用户以为开关没生效。
     */
    public static void updateFlags(Context ctx, WmConfig cfg) {
        List<Style> list = load(ctx);
        Style s = ensureStyle(list, cfg);
        if (s == null) return;
        s.showLogo = cfg.showLogo;
        s.showProject = cfg.showProject;
        s.showUnit = cfg.showUnit;
        save(ctx, list);
    }

    /** 改了栏目（增删/排序/改名/开关）后，把栏目表同步回当前样式 */
    public static void updateRows(Context ctx, WmConfig cfg) {
        // 没归属任何样式（样式被删掉、或刚恢复默认）就只存在 cfg 里，别凭空补建一条
        if (cfg.styleName == null || cfg.styleName.trim().isEmpty()) return;
        List<Style> list = load(ctx);
        // 以前这里直接 return：样式名对不上（比如从别处导入、或改过名）时，
        // 栏目改了却谁都没记住，下次切样式回来改动就白做了。现在补建一条同名的。
        Style s = ensureStyle(list, cfg);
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
