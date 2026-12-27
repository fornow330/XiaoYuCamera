package cc.fornow.camera;

import static org.junit.Assert.*;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;

@RunWith(RobolectricTestRunner.class)
public class SmokeTest {

    /** 抽检：全黑要报，清晰的纹理不报 */
    @Test
    public void shotCheckFlagsBlackButPassesTexture() {
        Bitmap black = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888);
        Canvas cb = new Canvas(black);
        cb.drawColor(0xFF000000);
        assertNotNull("全黑图应该提示", ShotCheck.check(black));

        Bitmap rich = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888);
        Canvas cr = new Canvas(rich);
        android.graphics.Paint p = new android.graphics.Paint();
        for (int i = 0; i < 320; i += 8) {
            p.setColor(i % 16 == 0 ? 0xFFFFFFFF : 0xFF202020);
            cr.drawRect(i, 0, i + 4, 240, p);
        }
        assertNull("黑白条纹属于清晰画面，不该误报", ShotCheck.check(rich));
    }

    @Test
    public void mainActivityBuildsAndPagesSwitch() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).create().start().resume();
        Activity a = c.get();
        assertNotNull(a);
        View root = a.findViewById(android.R.id.content);
        assertNotNull(root);
        // 逐个页面切换不崩溃
        TextView tab3 = findTab(root, "水印编辑");
        assertNotNull(tab3);
        tab3.performClick();
        TextView tab2 = findTab(root, "加水印");
        assertNotNull(tab2);
        tab2.performClick();
        TextView tab1 = findTab(root, "拍照");
        tab1.performClick();
        c.pause().stop().destroy();
    }

    private int countEditTexts(View v) {
        int n = 0;
        if (v instanceof android.widget.EditText) n++;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) n += countEditTexts(g.getChildAt(i));
        }
        return n;
    }

    private TextView findTab(View root, String text) {
        if (root instanceof TextView && text.contentEquals(((TextView) root).getText())) return (TextView) root;
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                TextView t = findTab(g.getChildAt(i), text);
                if (t != null) return t;
            }
        }
        return null;
    }

    @Test
    public void watermarkAutoscaleAndPosition() {
        WmConfig cfg = new WmConfig();
        // 默认按 1/5 图片宽度缩放
        assertEquals(WmConfig.DEF_RATIO, cfg.widthRatio, 0.0001f);
        for (float w : new float[]{600f, 1080f, 3000f}) {
            Watermark.Metrics m = Watermark.measure(w, w * 4 / 3f, cfg);
            assertEquals("水印宽度应随图片自动缩放", w * WmConfig.DEF_RATIO, m.cardW, 0.5f);
        }
        // 默认位置在左下角
        android.graphics.RectF def = Watermark.cardRect(1200, 1600, cfg);
        assertTrue(def.left < 1200 / 2f);
        assertTrue(def.bottom > 1600 - 1600 * 0.05f);

        // 自定义中心位置生效且不出界
        cfg.posX = 0.5f;
        cfg.posY = 0.5f;
        android.graphics.RectF mid = Watermark.cardRect(1200, 1600, cfg);
        assertEquals(600f, mid.centerX(), 1f);
        assertEquals(800f, mid.centerY(), 1f);

        cfg.posX = 0.98f;
        cfg.posY = 0.02f;
        android.graphics.RectF edge = Watermark.cardRect(1200, 1600, cfg);
        assertTrue("右边界不越界", edge.right <= 1200.5f);
        assertTrue("上边界不越界", edge.top >= -0.5f);

        // 缩放后仍不出界
        cfg.widthRatio = WmConfig.MAX_RATIO;
        android.graphics.RectF big = Watermark.cardRect(1200, 1600, cfg);
        assertTrue(big.right <= 1200.5f);
        assertTrue(big.bottom <= 1600.5f);
    }

    @Test
    public void watermarkMetricsAreSane() {
        WmConfig cfg = new WmConfig();
        Watermark.Metrics m = Watermark.measure(1200, 1600, cfg);
        assertTrue("卡片高度应为正", m.totalH > 0);
        assertTrue("卡片宽度不超过画面", m.totalW <= 1200);
        assertTrue("卡片高度不超过画面", m.totalH <= 1600);
        Bitmap bmp = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bmp);
        Watermark.draw(cv, 1200, 1600, cfg, null, "2026.12.08 10:58:30");
        Watermark.draw(cv, 1200, 1600, cfg, null, "2026.12.08 10:58:30");
        bmp.recycle();
    }

    @Test
    public void stylesCanBeSavedSwitchedAndRemoved() {
        Context ctx = org.robolectric.RuntimeEnvironment.getApplication();
        java.util.List<WmStyleStore.Style> init = WmStyleStore.load(ctx);
        assertTrue("默认应有多套样式", init.size() >= 3);

        WmConfig cfg = new WmConfig();
        cfg.problem = "扫地杆缺失";
        cfg.weather = "小雨 6℃";

        // 另存一套：只留时间一栏
        cfg.showProject = false;
        for (WmConfig.Row r : cfg.rows) r.show = false;
        cfg.rows.get(3).show = true; // 拍摄时间
        cfg.widthRatio = 0.14f;
        WmStyleStore.Style s = WmStyleStore.fromConfig(cfg, "只留时间");
        java.util.List<WmStyleStore.Style> list = WmStyleStore.load(ctx);
        list.add(s);
        WmStyleStore.save(ctx, list);

        java.util.List<WmStyleStore.Style> reloaded = WmStyleStore.load(ctx);
        assertNotNull("新样式应能读回", WmStyleStore.find(reloaded, "只留时间"));

        // 切换回「工程记录」：版式与尺寸跟着变，检查问题与天气保留
        cfg.problem = "扫地杆缺失";
        cfg.weather = "小雨 6℃";
        WmStyleStore.applyTo(WmStyleStore.find(reloaded, "工程记录"), cfg);
        assertTrue(cfg.showProject);
        assertFalse("工程记录按质量检查配置，不带天气栏", cfg.findRow(WmConfig.ID_WEATHER).show);
        assertTrue("工程记录应显示施工区域", cfg.findRow(WmConfig.ID_AREA).show);
        assertEquals(WmConfig.TPL_ENGINEERING, cfg.template);
        assertEquals(0.34f, cfg.widthRatio, 0.001f);
        assertEquals("扫地杆缺失", cfg.problem);
        assertEquals("小雨 6℃", cfg.weather);
        assertEquals("工程记录", cfg.styleName);

        // 重名自动加序号
        assertEquals("只留时间 2", WmStyleStore.uniqueName(reloaded, "只留时间"));

        // 删除
        WmStyleStore.remove(ctx, "只留时间");
        assertNull(WmStyleStore.find(WmStyleStore.load(ctx), "只留时间"));

        // 拖动后回写当前样式的尺寸
        cfg.styleName = "工程记录";
        cfg.widthRatio = 0.33f;
        cfg.posX = 0.7f;
        WmStyleStore.updateLayout(ctx, cfg);
        WmStyleStore.Style again = WmStyleStore.find(WmStyleStore.load(ctx), "工程记录");
        assertEquals(0.33f, again.widthRatio, 0.001f);
        assertEquals(0.7f, again.posX, 0.001f);

        // 栏目：增、排序、删、改名都能存下来并回写到样式
        cfg.styleName = "工程记录";
        WmConfig.Row extra = cfg.addCustomRow("施工班组");
        cfg.setValue(extra, "木工一班");
        java.util.Collections.swap(cfg.rows, 0, 2);
        WmStyleStore.updateRows(ctx, cfg);
        WmConfig back = WmConfig.load(ctx);
        assertEquals("施工班组", cfg.findRow(extra.id).label);
        WmStyleStore.applyTo(WmStyleStore.find(WmStyleStore.load(ctx), "工程记录"), cfg);
        WmConfig.Row custom = cfg.findRow(extra.id);
        assertNotNull("自定义栏目切换样式后应保留", custom);
        assertEquals("木工一班", custom.value);
    }

    @Test
    public void updateSourcesCoverSeveralCdnAndShortCircuit() {
        java.util.List<String> src = UpdateChecker.sources();
        assertTrue("应有多个版本源", src.size() >= 8);
        int gh = 0, cdn = 0;
        for (String u : src) {
            assertTrue("源必须是 https: " + u, u.startsWith("https://"));
            if (u.contains("raw.githubusercontent.com")) gh++;
            if (u.contains("jsdelivr") || u.contains("ghproxy") || u.contains("gh-proxy")
                    || u.contains("ghfast")) cdn++;
        }
        assertTrue("应包含 GitHub 原地址", gh >= 2);
        assertTrue("应包含多个 CDN/代理", cdn >= 5);
        // 竞速不崩：当前版本给一个很高的值，谁也不会「更高」，拿不到就返回 null，
        // 拿到也只能是不高于当前版本的旧值，绝不能当成新版
        UpdateChecker.Info r = UpdateChecker.fetchLatest(999999, 2000);
        if (r != null) assertTrue(r.versionCode <= 999999);
    }

    @Test
    public void draggingMovesWatermarkWithoutChangingSize() {
        Context ctx = org.robolectric.RuntimeEnvironment.getApplication();
        PhotoPreviewView v = new PhotoPreviewView(ctx);
        WmConfig cfg = new WmConfig();
        cfg.widthRatio = 0.32f;
        cfg.posX = 0.5f;
        cfg.posY = 0.5f;
        v.cfg = cfg;
        Bitmap bmp = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888);
        v.setBmp(bmp);
        v.measure(android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(1600, android.view.View.MeasureSpec.EXACTLY));
        v.layout(0, 0, 1080, 1600);

        RectF before = v.cardRect();
        float cx = before.centerX(), cy = before.centerY();
        long t0 = android.os.SystemClock.uptimeMillis();
        v.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0,
                android.view.MotionEvent.ACTION_DOWN, cx, cy, 0));
        v.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 120,
                android.view.MotionEvent.ACTION_MOVE, cx + 120, cy - 100, 0));
        v.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 200,
                android.view.MotionEvent.ACTION_UP, cx + 120, cy - 100, 0));

        assertTrue("向右拖动后中心应右移", cfg.posX > 0.5f);
        assertTrue("向上拖动后中心应上移", cfg.posY < 0.5f);
        assertEquals("拖动不应改变大小", 0.32f, cfg.widthRatio, 0.001f);
        RectF after = v.cardRect();
        assertTrue("水印应跟着走", after.centerX() > before.centerX() + 50);

        // 再按一次起点取实际中心：从当前位置拖回去，不应「跳」一大段
        float cx2 = after.centerX(), cy2 = after.centerY();
        v.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 300,
                android.view.MotionEvent.ACTION_DOWN, cx2, cy2, 0));
        v.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 420,
                android.view.MotionEvent.ACTION_MOVE, cx2 - 30, cy2 + 20, 0));
        v.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 500,
                android.view.MotionEvent.ACTION_UP, cx2 - 30, cy2 + 20, 0));
        RectF again = v.cardRect();
        assertTrue("短距离拖动应只小幅移动", Math.abs(again.centerX() - (cx2 - 30)) < 40);
        bmp.recycle();
    }

    @Test
    public void editPageBuilds() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).create().start().resume();
        Activity a = c.get();
        View root = a.findViewById(android.R.id.content);
        TextView tab = findTab(root, "水印编辑");
        tab.performClick();
        View page = tab.getRootView().findViewById(android.R.id.content);
        assertNotNull(page);
        // 水印编辑页应有行内可编辑输入框（不弹窗直接改）
        int edits = countEditTexts(page);
        assertTrue("编辑页应有行内 EditText", edits >= 4);
        android.view.ViewGroup g = (android.view.ViewGroup) page;
        assertTrue(g.getChildCount() > 0);
    }

    @Test
    public void dirtyRowsFromDragTextAreRepaired() {
        Context ctx = org.robolectric.RuntimeEnvironment.getApplication();
        WmConfig c = WmConfig.load(ctx);
        c.problem = "content";
        for (WmConfig.Row r : c.rows) {
            if (WmConfig.ID_WEATHER.equals(r.id)) r.label = "天气prob";
        }
        c.save(ctx);
        WmConfig back = WmConfig.load(ctx);
        assertEquals("", back.problem);
        for (WmConfig.Row r : back.rows) {
            if (WmConfig.ID_WEATHER.equals(r.id)) assertEquals("天气", r.label);
        }
    }

    @Test
    public void opacityIsSavedAndLoaded() {
        Context ctx = org.robolectric.RuntimeEnvironment.getApplication();
        WmConfig c = WmConfig.load(ctx);
        c.opacity = 0.55f;
        c.save(ctx);
        assertEquals(0.55f, WmConfig.load(ctx).opacity, 0.01f);
        c.opacity = 0.1f;   // 低于下限要被夹住
        c.save(ctx);
        assertEquals(WmConfig.MIN_OPACITY, WmConfig.load(ctx).opacity, 0.01f);
    }

    @Test
    public void transparentWatermarkDrawsWithoutCrash() {
        WmConfig c = WmConfig.load(org.robolectric.RuntimeEnvironment.getApplication());
        c.opacity = 0.5f;
        Bitmap b = Bitmap.createBitmap(1080, 1440, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Watermark.draw(cv, 1080, 1440, c, null, "2026.12.08 13:40:00");
    }

    @Test
    public void geolocationRowIsSaved() {
        Context ctx = org.robolectric.RuntimeEnvironment.getApplication();
        WmConfig c = WmConfig.load(ctx);
        c.loc = "北纬30.69400 东经111.28640 海拔68m";
        c.save(ctx);
        assertEquals(c.loc, WmConfig.load(ctx).loc);
        assertTrue(WmConfig.load(ctx).hasRow(WmConfig.ID_LOC));
    }

    @Test
    public void stylesCanBeExportedAndImported() throws Exception {
        Context ctx = org.robolectric.RuntimeEnvironment.getApplication();
        WmConfig c = WmConfig.load(ctx);
        c.colorPrimary = 0xFF123456;
        c.colorAccent = 0xFF654321;
        c.opacity = 0.52f;
        c.widthRatio = 0.31f;
        c.save(ctx);
        String text = WmStyleStore.exportText(ctx, c);
        assertTrue(text.startsWith("{"));
        assertTrue(text.contains("wm_settings"));
        assertTrue(text.contains("colorPrimary"));
        int[] r = WmStyleStore.importText(ctx, text, c);
        assertTrue("导入条数 " + r[0] + "/" + r[1], r[0] + r[1] > 0);
        // 导入即生效：配色、透明度、宽度都回到导出的那份
        assertEquals(0xFF123456, c.colorPrimary);
        assertEquals(0xFF654321, c.colorAccent);
        assertEquals(0.52f, c.opacity, 0.01f);
        assertEquals(0.31f, c.widthRatio, 0.01f);
        assertEquals(-1, WmStyleStore.importText(ctx, "not json", c)[0]);
        // 再导一次同一份：同名一律覆盖，不再新增重复条目
        int[] again = WmStyleStore.importText(ctx, text, c);
        assertEquals(0, again[0]);
        assertTrue(again[1] > 0);
        // 旧格式（纯样式数组）仍然能吃
        org.json.JSONArray arr = new org.json.JSONArray();
        org.json.JSONObject o = new org.json.JSONObject();
        o.put("name", "老备份");
        arr.put(o);
        assertTrue(WmStyleStore.importText(ctx, arr.toString(), c)[0] > 0);
        assertTrue(WmStyleStore.find(WmStyleStore.load(ctx), "老备份") != null);
    }

    @Test
    public void importAppliesRichestStyle() throws Exception {
        Context ctx = org.robolectric.RuntimeEnvironment.getApplication();
        WmConfig c = WmConfig.load(ctx);
        // A 套：只有一行栏目；B 套：六行且都填了内容；current 只有两行
        java.util.List<WmConfig.Row> rowsA = new java.util.ArrayList<>();
        WmConfig.Row a1 = new WmConfig.Row(WmConfig.ID_AREA, "施工区域", true);
        a1.value = "";
        rowsA.add(a1);

        java.util.List<WmConfig.Row> rowsB = new java.util.ArrayList<>();
        String[][] names = {{WmConfig.ID_AREA, "施工区域"}, {WmConfig.ID_CONTENT, "施工内容"},
                {WmConfig.ID_PROBLEM, "检查问题"}, {WmConfig.ID_TIME, "拍摄时间"},
                {WmConfig.ID_WEATHER, "天气"}, {WmConfig.ID_LOC, "经纬度"}};
        for (String[] n : names) {
            WmConfig.Row r = new WmConfig.Row(n[0], n[1], true);
            r.value = "值-" + n[1];
            rowsB.add(r);
        }

        org.json.JSONObject root = new org.json.JSONObject();
        root.put("type", "wm_settings").put("v", 1);
        org.json.JSONObject cur = new org.json.JSONObject();
        cur.put("name", "当前水印设置");
        cur.put("rows", WmConfig.jsonOf(rowsA));
        root.put("current", cur);
        org.json.JSONArray arr = new org.json.JSONArray();
        arr.put(new org.json.JSONObject().put("name", "A套").put("rows", WmConfig.jsonOf(rowsA)));
        arr.put(new org.json.JSONObject().put("name", "B套").put("rows", WmConfig.jsonOf(rowsB)));
        root.put("styles", arr);

        WmStyleStore.importText(ctx, root.toString(), c);
        // 内容最多的是 B套，导入后应直接用它
        assertEquals("B套", c.styleName);
        assertEquals(6, c.rows.size());
    }

    @Test
    public void inkStrokesBurnWithoutCrash() {
        java.util.List<DrawLayer.Stroke> strokes = new java.util.ArrayList<>();
        DrawLayer.Stroke st = new DrawLayer.Stroke();
        st.pts.add(new float[]{10f, 10f});
        st.pts.add(new float[]{40f, 80f});
        strokes.add(st);
        Bitmap b = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        DrawLayer.burn(c, strokes, new RectF(0f, 0f, 200f, 200f), 400, 400, 200, 200);
        assertTrue(b.getWidth() == 400);
    }

    @Test
    public void everyTemplateMeasuresAndFiltersRows() {
        Context ctx = org.robolectric.RuntimeEnvironment.getApplication();
        java.util.List<WmStyleStore.Style> list = WmStyleStore.defaults();
        assertEquals("默认应有 10 套模板", 10, list.size());
        for (WmStyleStore.Style s : list) {
            WmConfig cfg = WmConfig.load(ctx);
            WmStyleStore.applyTo(s, cfg);
            Watermark.Metrics m = Watermark.measure(1080, 1920, cfg);
            assertTrue(s.name + " 尺寸异常", m.totalW > 20 && m.totalH > 20);
            assertTrue(s.name + " 宽高超出", m.totalW < 1080 && m.totalH < 1920);
            assertTrue(s.name + " 版式未带", cfg.template != null && !cfg.template.isEmpty());
        }
        assertTrue(WmConfig.usedRows(WmConfig.TPL_CLOCK).contains(WmConfig.ID_WEATHER));
        assertTrue(!WmConfig.usedRows(WmConfig.TPL_ATTENDANCE).contains(WmConfig.ID_AREA));
        assertTrue(WmConfig.usedRows(WmConfig.TPL_ENGINEERING).contains(WmConfig.ID_AREA));
    }

    @Test
    public void textAnnotationBurnsWithoutCrash() {
        java.util.List<DrawLayer.Stroke> strokes = new java.util.ArrayList<>();
        DrawLayer.Stroke st = new DrawLayer.Stroke();
        st.text = "扫地杆缺失";
        st.textSize = 30f;
        st.pts.add(new float[]{20f, 60f});
        strokes.add(st);
        Bitmap b = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        DrawLayer.burn(c, strokes, new RectF(0f, 0f, 200f, 200f), 400, 400, 200, 200);
        assertTrue(st.isText());
    }


    @Test
    public void palettePresetsApplyAndPersist() {
        Context ctx = org.robolectric.RuntimeEnvironment.getApplication();
        java.util.List<WmPalette.Preset> list = WmPalette.presets();
        assertTrue("应有多套配色", list.size() >= 6);
        WmConfig cfg = WmConfig.load(ctx);
        // 默认跟模板走
        assertEquals("跟模板默认", WmPalette.label(cfg));
        assertEquals(Watermark.C_THEME, WmPalette.primary(cfg));
        // 选「安全橙」后主/辅色都变，并落盘
        WmPalette.Preset orange = null;
        for (WmPalette.Preset p : list) if ("安全橙".equals(p.name)) orange = p;
        assertNotNull(orange);
        cfg.colorPrimary = orange.primary;
        cfg.colorAccent = orange.accent;
        cfg.save(ctx);
        WmConfig back = WmConfig.load(ctx);
        assertEquals(orange.primary, back.colorPrimary);
        assertEquals(orange.accent, back.colorAccent);
        assertEquals("安全橙", WmPalette.label(back));
        assertEquals(orange.primary, WmPalette.primary(back));
        // 改单个色值即视为自定义
        back.colorAccent = 0xFF00FF00;
        assertEquals("自定义", WmPalette.label(back));
    }

    @Test
    public void everyTemplateDrawsWithCustomPalette() {
        Context ctx = org.robolectric.RuntimeEnvironment.getApplication();
        for (WmStyleStore.Style st : WmStyleStore.defaults()) {
            WmConfig cfg = WmConfig.load(ctx);
            WmStyleStore.applyTo(st, cfg);
            cfg.colorPrimary = 0xF0E8681F;
            cfg.colorAccent = 0xFFFFE08A;
            Bitmap b = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            Watermark.draw(c, 1080, 1920, cfg, null, "2026.12.09 08:31:05");
            Watermark.Metrics m = Watermark.measure(1080, 1920, cfg);
            assertTrue(st.name + " 配色后尺寸异常", m.totalW > 20 && m.totalH > 20);
        }
    }

    /** 文字补录没有照片文件名，以前 add 直接丢掉，补录等于白填 */
    @Test
    public void manualRecordWithoutPhotoIsSavedAndEditable() {
        android.content.Context ctx = RuntimeEnvironment.getApplication();
        RecordStore.clear(ctx);

        RecordStore.Rec r = new RecordStore.Rec();
        r.ts = 1700000000000L;
        r.area = "三层";
        r.content = "梁板钢筋绑扎";
        r.file = "";
        r.src = "manual";
        RecordStore.add(ctx, r);

        java.util.List<RecordStore.Rec> all = RecordStore.list(ctx);
        assertEquals(1, all.size());
        assertFalse(all.get(0).key.isEmpty());

        RecordStore.Rec got = all.get(0);
        got.area = "四层";
        assertTrue("补录记录应该能改", RecordStore.update(ctx, got));
        assertEquals("四层", RecordStore.list(ctx).get(0).area);

        RecordStore.clear(ctx);
    }

    /** 水印锚点：-1/NaN 视作「没设过」，越界值必须夹回 0~1，不能留在外面把水印推出画面 */
    @Test
    public void watermarkAnchorIsClamped() {
        assertEquals(-1f, WmConfig.fixPos(-1f), 0.0001f);
        assertEquals(-1f, WmConfig.fixPos(-0.4f), 0.0001f);
        assertEquals(-1f, WmConfig.fixPos(Float.NaN), 0.0001f);
        assertEquals(0f, WmConfig.fixPos(0f), 0.0001f);
        assertEquals(0.5f, WmConfig.fixPos(0.5f), 0.0001f);
        assertEquals(1f, WmConfig.fixPos(1f), 0.0001f);
        assertEquals(1f, WmConfig.fixPos(5f), 0.0001f);
    }
}
