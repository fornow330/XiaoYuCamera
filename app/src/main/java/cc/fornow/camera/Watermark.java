package cc.fornow.camera;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 工程水印绘制：严格复刻用户提供的参考图
 * 结构 = 页眉蓝条(白底 Logo 框 + 白色项目名) / 浅灰四行(label：value) / 页脚蓝条(单位)
 *
 * 性能：Paint / 换行结果都做进程级复用，拖动与实时预览不再每帧 new 对象。
 */
public class Watermark {

    public static final int C_THEME = 0xFF3C79D6;
    public static final int C_BODY = 0xFFE9EBEE;
    public static final int C_LABEL = 0xFF17181A;
    public static final int C_VALUE = 0xFF23252A;
    public static final int C_LINE = 0xFFC9CDD4;

    public static class Metrics {
        /** 整块占位宽度（含右侧二维码贴章） */
        public float totalW, totalH, headerH, bodyH, footH;
        /** 没页脚时给校验码单留的一条空白（不然会压在最后一行栏目文字上） */
        public float verifyStripH;
        /** 卡片本体宽度 */
        public float cardW;
    }

    /* ---------------- 可复用画笔（按卡片宽度 cs 重建） ---------------- */

    /** saveLayerAlpha 用的矩形，复用避免每帧分配 */
    private static final RectF LAYER = new RectF();

    private static final class Pens {
        float cs = -1f;
        final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint value = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint title = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint unit = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();
        final RectF tmp = new RectF();
        final RectF tmp2 = new RectF();
        // 卡片整体矩形和两组圆角数组：以前每帧各 new 一次（拖动水印时一秒几十次），
        // 攒下来的垃圾让 GC 频繁打断预览，画面看着一顿一顿的；这里跟着画笔一起复用
        final RectF card = new RectF();
        final float[] radiiTop = new float[8];
        final float[] radiiBottom = new float[8];

        /** 按当前卡片圆角刷新两组圆角数组（上圆下平 / 上平下圆），只改数值不再新建数组 */
        void radii(float r) {
            radiiTop[0] = r; radiiTop[1] = r; radiiTop[2] = r; radiiTop[3] = r;
            radiiTop[4] = 0f; radiiTop[5] = 0f; radiiTop[6] = 0f; radiiTop[7] = 0f;
            radiiBottom[0] = 0f; radiiBottom[1] = 0f; radiiBottom[2] = 0f; radiiBottom[3] = 0f;
            radiiBottom[4] = r; radiiBottom[5] = r; radiiBottom[6] = r; radiiBottom[7] = r;
        }

        void ensure(float csPx) {
            if (Math.abs(csPx - cs) < 0.5f) return;
            cs = csPx;
            float rowPx = csPx * 0.055f;
            label.setColor(C_LABEL);
            label.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            label.setTextSize(rowPx);
            value.setColor(C_VALUE);
            value.setTypeface(Typeface.DEFAULT);
            value.setTextSize(rowPx);
            title.setColor(Color.WHITE);
            title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            title.setTextSize(csPx * 0.072f);
            unit.setColor(Color.WHITE);
            unit.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            unit.setTextSize(csPx * 0.055f);
            projKey = null; // 字号变了，换行缓存失效
        }

        void resetBody() {
            body.setStyle(Paint.Style.FILL);
            body.setColor(Color.WHITE);
        }
    }

    private static final Pens PEN = new Pens();

    /* ---------------- 项目名换行缓存 ---------------- */

    private static String projKey;
    private static List<String> projLines = Collections.emptyList();

    private static List<String> linesOfProject(float cs, Paint title, String project, boolean withLogo) {
        if (project == null || project.trim().isEmpty()) return Collections.emptyList();
        String key = Math.round(cs) + "|" + withLogo + "|" + project;
        if (key.equals(projKey)) return projLines;
        float padX = cs * 0.030f;
        float textStart = padX + (withLogo ? cs * 0.210f + cs * 0.030f : 0f);
        float maxW = cs - padX - textStart;
        List<String> out = wrapCached(title, project.trim(), Math.max(10f, maxW), 5);
        projKey = key;
        projLines = out;
        return out;
    }

    /* ---------------- 测量 ---------------- */

    /** 与 "yyyy.MM.dd HH:mm:ss" 等宽的占位时间，只用于量排版（量出来的行数要和真印的一样） */
    private static final String TIME_SAMPLE = "0000.00.00 00:00:00";

    public static Metrics measure(float W, float H, WmConfig cfg) {
        if (cfg != null && cfg.template != null
                && !WmConfig.TPL_ENGINEERING.equals(cfg.template)) {
            // 模板版式用的是 WatermarkTemplates 里那几支静态画笔（CARD_P/CARD_R 与文字笔）。
            // 视频加水印在后台线程逐帧画、预览在主线程画，两边同时改同一支笔的颜色/字号，
            // 出来的字色与卡片浓度会互相串。统一用 PEN 这把锁（工程卡也是它）串起来
            synchronized (PEN) {
                return WatermarkTemplates.measure(W, H, cfg);
            }
        }
        // 视频加水印是逐帧画：以前每帧都把六个栏目文字整段重新折行量一遍
        // （wrapLines 按字符攒字符串再全串量宽，字段一长就是平方复杂度），
        // 1080p 30fps 下来一半时间花在量同一份排版上。这里按「尺寸 + 全部影响排版的字段」
        // 做个单条缓存，参数没变就直接复用上一次的结果
        // 整段都在这把锁里：量排版要借 PEN 里那几支共享画笔（字号、字体、折行缓存都由它们
        // 决定），而视频加水印在后台线程逐帧 draw、预览在主线程 measure，中间放手去算，
        // 就等于让两边来回改同一支笔的字号：刚量好的折行、刚写进去的缓存，
        // 转身被对面改成别的字号后全部作废，卡片高度还会在两种字号间来回抖
        synchronized (PEN) {
            String key = measureKey(W, H, cfg);
            if (key.equals(measureCacheKey) && measureCache != null) return measureCache;
            // 横拍时以画面短边为基准，避免水印被拉得过大
            float base = (W > H * 1.25f) ? H * 1.15f : W;
            float cs = Math.max(30f, base * cfg.widthRatio);
            Metrics m = measureAt(cs, cfg);
            // 字号拉满再加十几行长文字时，卡片会比照片还高。以前只是把卡片居中，
            // 上下照样被画面裁掉，印出来的最后几行直接没了。这里按画面上限整体收小重排。
            float limH = Math.max(1f, H * 0.94f);
            float limW = Math.max(1f, W * 0.98f);
            for (int i = 0; i < 3 && (m.totalH > limH || m.totalW > limW); i++) {
                float f = Math.min(limH / Math.max(1f, m.totalH), limW / Math.max(1f, m.totalW));
                cs = Math.max(12f, cs * f * 0.97f);
                m = measureAt(cs, cfg);
            }
            measureCacheKey = key;
            measureCache = m;
            return m;
        }
    }

    /** 排版缓存：单条，命中就看参数有没有变；缓存对象只读，调用方都只取字段 */
    private static String measureCacheKey;
    private static Metrics measureCache;

    /** 把所有会改变排版结果的输入串成一个键（时间行用与测量同一份占位时间） */
    private static String measureKey(float W, float H, WmConfig cfg) {
        StringBuilder sb = new StringBuilder(160);
        sb.append(Math.round(W)).append('|').append(Math.round(H)).append('|')
                .append(Math.round(cfg.widthRatio * 1000)).append('|')
                .append(cfg.template).append('|')
                .append(cfg.showProject ? 1 : 0).append(cfg.showLogo ? 1 : 0)
                .append(cfg.showUnit ? 1 : 0).append('|')
                .append(cfg.project).append('|').append(cfg.unit).append('|');
        boolean hasCode = cfg.verifyCode != null && !cfg.verifyCode.isEmpty();
        sb.append(hasCode ? 1 : 0).append('|');
        java.util.List<WmConfig.Row> rows = cfg.visibleRows();
        for (WmConfig.Row r : rows) {
            sb.append(r.label).append('=').append(cfg.valueOf(r, TIME_SAMPLE))
                    .append(';');
        }
        return sb.toString();
    }

    /** 按给定卡片宽度量一遍排版；cardRect/measure 算高度都走这里，收小时重算一次 */
    private static Metrics measureAt(float cs, WmConfig cfg) {
        Metrics m = new Metrics();
        m.cardW = cs;
        m.totalW = cs;

        int projLines;
        synchronized (PEN) {
            PEN.ensure(cs);
            projLines = cfg.showProject
                    ? linesOfProject(cs, PEN.title, cfg.project, cfg.showLogo).size() : 0;
        }

        float logoBox = cs * 0.210f;
        float projPx = cs * 0.072f;
        float projLineH = projPx * 1.18f;
        float headerVPad = cs * 0.026f;

        boolean hasHeader = cfg.showLogo || projLines > 0;
        float textBlockH = projLines * projLineH;
        m.headerH = hasHeader
                ? Math.max(cfg.showLogo ? logoBox : 0, textBlockH) + headerVPad * 2
                : 0;

        java.util.List<WmConfig.Row> vis0 = cfg.visibleRows();
        float rowH = cs * 0.078f;
        float bodyVPad = cs * 0.014f;
        float bodySum = 0f;
        if (!vis0.isEmpty()) synchronized (PEN) {
            // 文字放不下就折行，所以每行占的高度不固定：先按和绘制时完全一样的排版量一遍
            float padX0 = cs * 0.030f;
            Paint lp0 = PEN.label, vp0 = PEN.value;
            float maxLabelW0 = 0f;
            for (WmConfig.Row r : vis0) maxLabelW0 = Math.max(maxLabelW0, lp0.measureText(r.label + "："));
            maxLabelW0 = Math.min(maxLabelW0, cs * 0.46f);
            float valueX0 = padX0 + maxLabelW0 + cs * 0.010f;
            float valueMaxW0 = Math.max(cs * 0.10f, cs - padX0 - valueX0);
            for (WmConfig.Row r : vis0) {
                // 量排版必须用真实长度的占位时间：以前传 "00:00:00"（9 个字符），
                // 而实际印的是 "2026.12.18 08:31:05"（19 个字符）——窄卡片上时间要折成两行，
                // 这里只算了一行，bodyH 就矮一行，照片上最后一行会溢出卡片、压住页脚单位
                String val = cfg.valueOf(r, TIME_SAMPLE);
                int n = wrapLinesCached(vp0, val, valueMaxW0, MAX_VALUE_LINES).size();
                bodySum += rowH * Math.max(1, n);
            }
        }
        m.bodyH = vis0.isEmpty() ? 0 : bodySum + bodyVPad * 2;

        m.footH = (cfg.showUnit && cfg.unit != null && !cfg.unit.trim().isEmpty()) ? cs * 0.074f : 0;

        // 校验码要印在照片上（工程卡片），可单位没填就没有页脚，绘制时只能塞在本体右下角。
        // 不在这里给那串码留出高度，它就会压住最后一行栏目文字；两处都按同一个值留白。
        boolean hasCode = cfg.verifyCode != null && !cfg.verifyCode.isEmpty();
        m.verifyStripH = 0f;
        if (hasCode && m.footH <= 0) {
            if (m.headerH > 0) {
                // 有页眉：印在页眉右下角。页眉加高一条，标题垂直居中后底部自然空出位置
                m.verifyStripH = cs * 0.030f;
                m.headerH += m.verifyStripH;
            } else if (m.bodyH > 0) {
                m.verifyStripH = cs * 0.052f;
                m.bodyH += m.verifyStripH;
            }
        }

        m.totalH = m.headerH + m.bodyH + m.footH;
        return m;
    }

    /** 水印卡片矩形（左上角为画面原点）；有自定义位置时按归一化中心摆放，并保证不出画 */
    public static RectF cardRect(float W, float H, WmConfig cfg) {
        // 显式标成 Metrics：多了个 (…, RectF out) 重载后，裸 null 会变成二义调用
        return cardRect(W, H, cfg, (Metrics) null);
    }

    /**
     * 结果写进调用方给的 out：拖动水印时一秒几十次调用，别每次都 new 一个 RectF 交给 GC。
     * 返回的就是 out 本身。
     */
    public static RectF cardRect(float W, float H, WmConfig cfg, RectF out) {
        return cardRect(W, H, cfg, (Metrics) null, out);
    }

    /** 已算过尺寸时直接传 m，省掉一次 measure（预览拖动时每帧都走这里） */
    private static RectF cardRect(float W, float H, WmConfig cfg, Metrics m) {
        return cardRect(W, H, cfg, m, new RectF());
    }

    /** 结果写进 out 的版本：绘制循环里的矩形跟着画笔复用，不再每帧新建 */
    private static RectF cardRect(float W, float H, WmConfig cfg, Metrics m, RectF out) {
        if (cfg != null && cfg.template != null
                && !WmConfig.TPL_ENGINEERING.equals(cfg.template)) {
            synchronized (PEN) {
                RectF t = WatermarkTemplates.rect(W, H, cfg);
                out.set(t.left, t.top, t.right, t.bottom);
            }
            return out;
        }
        if (m == null) m = measure(W, H, cfg);
        float cw = m.totalW, ch = m.totalH;
        float left, top;
        if (cfg.hasPos()) {
            left = cfg.posX * W - cw / 2f;
            top = cfg.posY * H - ch / 2f;
            left = clampRange(left, W * 0.008f, W - cw - W * 0.008f);
            top = clampRange(top, H * 0.008f, H - ch - H * 0.008f);
        } else {
            left = W * 0.026f;
            top = H - H * 0.024f - ch;
        }
        out.set(left, top, left + cw, top + ch);
        return out;
    }

    private static float clampRange(float v, float lo, float hi) {
        if (hi < lo) return (hi + lo) / 2f;
        return Math.max(lo, Math.min(hi, v));
    }

    /* ---------------- 绘制 ---------------- */

    public static void draw(Canvas canvas, float W, float H, WmConfig cfg, Bitmap logo, String timeStr) {
        if (W <= 0 || H <= 0 || cfg == null) return;
        if (cfg.template != null && !WmConfig.TPL_ENGINEERING.equals(cfg.template)) {
            synchronized (PEN) {
                WatermarkTemplates.draw(canvas, W, H, cfg, logo, timeStr);
            }
            return;
        }
        synchronized (PEN) {
            Metrics m = measure(W, H, cfg);
            if (m.totalH <= 1) return;
            drawLocked(canvas, W, H, cfg, m, logo, timeStr);
        }
    }

    private static void drawLocked(Canvas canvas, float W, float H, WmConfig cfg,
                                   Metrics m, Bitmap logo, String timeStr) {
        float cs = m.cardW;
        PEN.radii(cs * 0.020f);
        // 复用画笔里的矩形，不再每帧新建（拖动水印时一秒几十帧）
        RectF all = cardRect(W, H, cfg, m, PEN.card);
        float left = all.left;
        float top = all.top;
        float bottom = all.bottom;

        PEN.ensure(cs);

        // 整体透明度：先抠出一层离屏，绘制完再统一合成，避免底色变淡而文字还是实心的
        float op = Math.max(0.05f, Math.min(1f, cfg.opacity));
        int layerAlpha = (int) (255f * op);
        int layer = -1;
        if (layerAlpha < 255) {
            LAYER.set(all.left - 2f, all.top - 2f, all.right + 2f, all.bottom + 2f);
            layer = canvas.saveLayerAlpha(LAYER, layerAlpha, Canvas.ALL_SAVE_FLAG);
        }

        float padX = cs * 0.030f;
        float logoBox = cs * 0.210f;
        float projPx = cs * 0.072f;
        float projLineH = projPx * 1.18f;
        float headerVPad = cs * 0.026f;
        float rowH = cs * 0.078f;
        float bodyVPad = cs * 0.014f;
        float footPx = cs * 0.055f;
        float radius = cs * 0.020f;   // 圆角数组已在上面按同一个值刷新过
        int theme = WmPalette.primary(cfg);   // 蓝条颜色可整套换（工程蓝/藏蓝/安全橙…）

        Paint p = PEN.body;

        // 投影：两层叠出「近实远虚」，比原来单层 0x40 的硬影子立体得多
        // （浅色墙面/水泥地上，硬影子看着像给卡片描了条灰边）。
        // 不用 setShadowLayer：视频加水印是逐帧画，软件层模糊每帧都要重算，太贵
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x1A000000);
        PEN.tmp.set(all.left - cs * 0.012f, all.top + cs * 0.012f,
                all.right + cs * 0.012f, all.bottom + cs * 0.030f);
        canvas.drawRoundRect(PEN.tmp, radius * 1.5f, radius * 1.5f, p);
        p.setColor(0x2E000000);
        PEN.tmp.set(all.left + cs * 0.002f, all.top + cs * 0.006f,
                all.right - cs * 0.002f, all.bottom + cs * 0.013f);
        canvas.drawRoundRect(PEN.tmp, radius, radius, p);

        float[] radiiTop = PEN.radiiTop;
        float[] radiiBottom = PEN.radiiBottom;

        // ---------------- 页眉 ----------------
        float y = top;
        if (m.headerH > 0) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(theme);
            PEN.path.reset();
            PEN.tmp.set(left, y, left + cs, y + m.headerH);
            PEN.path.addRoundRect(PEN.tmp, radiiTop, Path.Direction.CW);
            canvas.drawPath(PEN.path, p);

            float contentTop = y + headerVPad;
            float textLeft = left + padX;
            // 没选过 logo 时以前照样画一个白色圆角空方块，每张照片页眉都顶着一块白板，
            // 项目名还被挤在右边一点点宽里折成好几行。没有图就别占位，整条页眉让给标题。
            boolean hasLogo = cfg.showLogo && logoBox > 0 && logo != null && !logo.isRecycled();
            if (hasLogo) {
                // 页眉里还有一条给校验码的空白：logo 跟着标题一起按内容区居中，
                // 否则标题居中上移、logo 还贴着 headerVPad 起，两者顶边错开一条
                float logoTop = contentTop;
                if (m.verifyStripH > 0) {
                    logoTop = contentTop + Math.max(0f,
                            (m.headerH - headerVPad * 2 - m.verifyStripH - logoBox) / 2f);
                }
                PEN.tmp2.set(textLeft, logoTop, textLeft + logoBox, logoTop + logoBox);
                p.setColor(Color.WHITE);
                canvas.drawRoundRect(PEN.tmp2, cs * 0.022f, cs * 0.022f, p);
                float inset = logoBox * 0.10f;
                PEN.tmp.set(PEN.tmp2.left + inset, PEN.tmp2.top + inset,
                        PEN.tmp2.right - inset, PEN.tmp2.bottom - inset);
                p.setFilterBitmap(true);
                canvas.drawBitmap(logo, null, PEN.tmp, p);
                p.setFilterBitmap(false);
                textLeft = PEN.tmp2.right + cs * 0.030f;
            }

            if (cfg.showProject) {
                Paint tp = PEN.title;
                float maxW = left + cs - padX - textLeft;
                // 折行宽度也要跟着 logo 的真实有无走，否则标题宽度和画出来的位置对不上
                List<String> lines = linesOfProject(cs, tp, cfg.project, hasLogo);
                if (lines.isEmpty()) {
                    // 缓存宽高不一致时兜底重算
                    lines = wrapCached(tp, nz(cfg.project).trim(), Math.max(10f, maxW), 5);
                }
                float fmH = tp.descent() - tp.ascent();
                float blockH = lines.size() * projLineH;
                // 页眉底部还留了一条给校验码：标题只在这条之上居中，多行标题（最长 5 行）
                // 以前会一路压到码上，字和码叠成一团
                float contentH = m.headerH - headerVPad * 2 - m.verifyStripH;
                float startY = contentTop + (contentH - blockH) / 2f;
                float base = startY + (projLineH - fmH) / 2f - tp.ascent();
                for (String ln : lines) {
                    canvas.drawText(ln, textLeft, base, tp);
                    base += projLineH;
                }
            }
            y += m.headerH;
        }

        // ---------------- 主体 ----------------
        java.util.List<WmConfig.Row> vis = cfg.visibleRows();
        if (m.bodyH > 0 && !vis.isEmpty()) {
            p.setColor(C_BODY);
            PEN.tmp.set(left, y, left + cs, y + m.bodyH);
            canvas.drawRect(PEN.tmp, p);

            Paint lp = PEN.label;
            Paint vp = PEN.value;

            // 所有栏目的值统一对齐到同一列：取最宽 label
            float maxLabelW = 0f;
            for (WmConfig.Row r : vis) {
                maxLabelW = Math.max(maxLabelW, lp.measureText(r.label + "："));
            }
            maxLabelW = Math.min(maxLabelW, cs * 0.46f);
            float valueX = left + padX + maxLabelW + cs * 0.010f;
            float valueMaxW = Math.max(cs * 0.10f, left + cs - padX - valueX);
            float rowTop = y + bodyVPad;

            for (int i = 0; i < vis.size(); i++) {
                WmConfig.Row r = vis.get(i);
                if (i > 0) {
                    p.setColor(C_LINE);
                    PEN.tmp.set(left + padX, rowTop - bodyVPad * 0.5f,
                            left + cs - padX,
                            rowTop - bodyVPad * 0.5f + Math.max(1f, cs * 0.0035f));
                    canvas.drawRect(PEN.tmp, p);
                }
                String label = r.label + "：";
                if (lp.measureText(label) > maxLabelW) label = ellipsize(lp, label, maxLabelW);
                String val = cfg.valueOf(r, timeStr);
                // 放不下就折成多行，别用「…」把内容吞掉：甲方要对照片上的字，少一个字都对不上
                java.util.List<String> vlines = wrapLinesCached(vp, val, valueMaxW, MAX_VALUE_LINES);
                // 缓存里的列表是共享的，不能就地 add：空值时另建一个本地列表
                if (vlines.isEmpty()) vlines = java.util.Collections.singletonList("");
                float blockH = rowH * vlines.size();
                drawLineCentered(canvas, lp, label, left + padX, rowTop + blockH / 2f);
                for (int k = 0; k < vlines.size(); k++) {
                    if (vlines.get(k).isEmpty()) continue;
                    drawLineCentered(canvas, vp, vlines.get(k), valueX, rowTop + rowH * (k + 0.5f));
                }
                rowTop += blockH;
            }
            y += m.bodyH;
        }

        // ---------------- 页脚 ----------------
        if (m.footH > 0) {
            p.setColor(theme);
            PEN.path.reset();
            PEN.tmp.set(left, y, left + cs, y + m.footH);
            PEN.path.addRoundRect(PEN.tmp, radiiBottom, Path.Direction.CW);
            canvas.drawPath(PEN.path, p);

            Paint up = PEN.unit;
            // 这支笔在校验码那段被改过颜色：没有页脚、码印进主体右下角时设成灰蓝，
            // 不改回来就会带到下一张的页脚——蓝条上压一层灰字，看着像褪色
            up.setColor(Color.WHITE);
            // 手工构造（或别处复制）的配置里 unit 可能是 null，直接 trim 会崩在绘制这一帧
            String u = nz(cfg.unit).trim();
            // 右下角还要印校验码：以前单位名按整条可用宽度算，长单位名（「XX建工集团第X工程有限公司」）
            // 会一路画到码上，两串字叠在一起看不清。这里给码留出宽度再截断
            boolean codeOnFoot = cfg.verifyCode != null && !cfg.verifyCode.isEmpty();
            // 给校验码留多宽以前写死 0.16cs：码按 0.0396cs 字号排开是 9 个字符（含 #），
            // 实际要 0.20cs 出头，长单位名截在 0.16cs 处照样会和码叠在一起。这里先量一遍码宽
            float codePx = Math.max(footPx * 0.72f, cs * 0.030f);
            float codeW = 0f;
            if (codeOnFoot) {
                float oldSz = up.getTextSize();
                up.setTextSize(codePx);
                codeW = up.measureText(cfg.verifyCode) + cs * 0.012f;
                up.setTextSize(oldSz);
            }
            float maxW = cs - padX * 2 - (codeOnFoot ? Math.max(cs * 0.16f, codeW) : 0f);
            if (up.measureText(u) > maxW) u = ellipsize(up, u, maxW);
            float fmH = up.descent() - up.ascent();
            float base = y + (m.footH - fmH) / 2f - up.ascent();
            canvas.drawText(u, left + padX, base, up);

            // 右下角校验码：把这个画面和文字内容做一次指纹，改动任何一个字都会变
            if (cfg.verifyCode != null && !cfg.verifyCode.isEmpty()) {
                Paint vp2 = PEN.unit;
                float oldSize = vp2.getTextSize();
                vp2.setTextSize(codePx);
                vp2.setTextAlign(Paint.Align.RIGHT);
                vp2.setAlpha(0xCC);
                float vb = y + (m.footH - (vp2.descent() - vp2.ascent())) / 2f - vp2.ascent();
                canvas.drawText(cfg.verifyCode, left + cs - padX, vb, vp2);
                vp2.setTextSize(oldSize);
                vp2.setTextAlign(Paint.Align.LEFT);
                vp2.setAlpha(255);
            }
        }

        // 单位没填/关掉「单位」行时没有页脚，校验码就没地方印了。
        // 台账里照样有码，照片上没有，甲方拿册子逐条对就对断——这里补画在卡片右下角内侧。
        if (m.footH <= 0 && cfg.verifyCode != null && !cfg.verifyCode.isEmpty()) {
            Paint vp3 = PEN.unit;
            float oldSize = vp3.getTextSize();
            vp3.setTextSize(Math.max(cs * 0.030f, 11f));
            vp3.setTextAlign(Paint.Align.RIGHT);
            // 注意顺序：setColor 会把 alpha 一起改成颜色自带的值，
            // 以前先 setAlpha(0xCC) 再 setColor，半透明被冲成实心，校验码压在照片上很抢眼
            // 有页眉时印进页眉右下角：放主体右下会压住最后一行栏目文字，拍出来看着像串行
            if (m.headerH > 0) {
                vp3.setColor(0xFFFFFFFF);
                vp3.setAlpha(0xCC);
                // measure 已把页眉加高一条：贴这条空白画在右下角，标题居中后正好在它上面
                float vy = top + m.headerH - cs * 0.010f - vp3.descent();
                canvas.drawText(cfg.verifyCode, left + cs - cs * 0.030f, vy, vp3);
            } else {
                vp3.setColor(0xFF5A6270);
                vp3.setAlpha(0xCC);
                float vy = top + m.bodyH - cs * 0.008f - vp3.descent();
                canvas.drawText(cfg.verifyCode, left + cs - cs * 0.014f, vy, vp3);
            }
            vp3.setColor(Color.WHITE);   // 恢复默认：这支笔本是页脚单位名的白色笔
            vp3.setTextSize(oldSize);
            vp3.setTextAlign(Paint.Align.LEFT);
            vp3.setAlpha(255);
            vp3.setColor(0xFFFFFFFF);
        }

        // 外描边
        p.setColor(0x33FFFFFF);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, cs * 0.0025f));
        canvas.drawRoundRect(all, radius, radius, p);
        PEN.resetBody();
        if (layer >= 0) canvas.restoreToCount(layer);
    }

    /**
     * 版式卡片的投影与描边：WatermarkTemplates 的九种版式共用同一套视觉语言。
     * 用两层半透明圆角矩形模拟投影，不依赖 setShadowLayer（逐帧绘制下模糊开销太大）。
     */
    private static final Paint CARD_P = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final RectF CARD_R = new RectF();

    static void cardShadow(Canvas c, RectF r, float cs) {
        CARD_P.setStyle(Paint.Style.FILL);
        CARD_P.setColor(0x1A000000);
        CARD_R.set(r.left - cs * 0.012f, r.top + cs * 0.012f,
                r.right + cs * 0.012f, r.bottom + cs * 0.030f);
        c.drawRoundRect(CARD_R, cs * 0.021f, cs * 0.021f, CARD_P);
        CARD_P.setColor(0x2E000000);
        CARD_R.set(r.left + cs * 0.002f, r.top + cs * 0.006f,
                r.right - cs * 0.002f, r.bottom + cs * 0.013f);
        c.drawRoundRect(CARD_R, cs * 0.014f, cs * 0.014f, CARD_P);
    }

    /** 卡片一圈极淡的内亮边：深色卡压在浅墙上时，边缘不会糊成一团 */
    static void cardStroke(Canvas c, RectF r, float cs) {
        CARD_P.setStyle(Paint.Style.STROKE);
        CARD_P.setStrokeWidth(Math.max(1f, cs * 0.0025f));
        CARD_P.setColor(0x33FFFFFF);
        CARD_R.set(r.left, r.top, r.right, r.bottom);
        c.drawRoundRect(CARD_R, cs * 0.014f, cs * 0.014f, CARD_P);
    }

    /** 上一支笔的 ascent/descent：同一支笔字号字体都没变时直接沿用。
     *  这里是每一行、每一帧都跑（预览 + 烧录 + 视频逐帧），descent()/ascent() 都是 native 调用，
     *  每行各补两次不划算 */
    private static Paint dlPen;
    private static float dlSize = -1f;
    private static Typeface dlFace;
    private static float dlAsc, dlDesc;

    private static void drawLineCentered(Canvas c, Paint p, String text, float x, float centerY) {
        if (text == null || text.isEmpty()) return;
        float ts = p.getTextSize();
        Typeface face = p.getTypeface();
        if (p != dlPen || ts != dlSize || face != dlFace) {
            dlPen = p;
            dlSize = ts;
            dlFace = face;
            dlAsc = p.ascent();
            dlDesc = p.descent();
        }
        c.drawText(text, x, centerY + (dlDesc - dlAsc) / 2f - dlDesc, p);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String ellipsize(Paint p, String s, float maxW) {
        if (p.measureText(s) <= maxW) return s;
        String ell = "…";
        for (int i = s.length() - 1; i > 0; i--) {
            String t = s.substring(0, i) + ell;
            if (p.measureText(t) <= maxW) return t;
        }
        return ell;
    }

    /** 值最多折几行：再多也只是一张水印卡片，卡片太高就顶出画面了 */
    private static final int MAX_VALUE_LINES = 4;

    /** 按可用宽度把一段文字折成若干行；只有超过 maxLines 时最后一行才补省略号 */
    /**
     * 折行结果缓存。视频加水印是逐帧画，每帧对每个可见行都要把同一段文字重新折一遍
     * （wrap() 是「逐字拼接 + 整串量宽」的平方复杂度，字段一长就明显）。内容、字号、
     * 可用宽度三者都没变时直接复用上一次的折行结果。
     * 缓存返回的列表是共享的，调用方只能读、不能往里加元素。
     */
    private static final Object WRAP_LOCK = new Object();
    private static final java.util.LinkedHashMap<String, java.util.List<String>> WRAP_CACHE =
            new java.util.LinkedHashMap<String, java.util.List<String>>(24, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(
                        java.util.Map.Entry<String, java.util.List<String>> e) {
                    return size() > 64;
                }
            };

    private static String wrapKey(Paint p, String text, float maxW, int maxLines) {
        return ((int) (p.getTextSize() * 100f)) + "|" + ((int) maxW) + "|" + maxLines + "|" + text;
    }

    private static java.util.List<String> wrapLinesCached(Paint p, String text, float maxW, int maxLines) {
        if (text == null || text.isEmpty()) return java.util.Collections.emptyList();
        String key = wrapKey(p, text, maxW, maxLines);
        synchronized (WRAP_LOCK) {
            java.util.List<String> hit = WRAP_CACHE.get(key);
            if (hit != null) return hit;
        }
        java.util.List<String> out = wrapLines(p, text, maxW, maxLines);
        synchronized (WRAP_LOCK) {
            WRAP_CACHE.put(key, out);
        }
        return out;
    }

    private static java.util.List<String> wrapCached(Paint p, String text, float maxW, int maxLines) {
        if (text == null || text.isEmpty()) return java.util.Collections.emptyList();
        String key = "w" + wrapKey(p, text, maxW, maxLines);
        synchronized (WRAP_LOCK) {
            java.util.List<String> hit = WRAP_CACHE.get(key);
            if (hit != null) return hit;
        }
        java.util.List<String> out = wrap(p, text, maxW, maxLines);
        synchronized (WRAP_LOCK) {
            WRAP_CACHE.put(key, out);
        }
        return out;
    }

    private static java.util.List<String> wrapLines(Paint p, String text, float maxW, int maxLines) {
        java.util.List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        if (p.measureText(text) <= maxW) {
            out.add(text);
            return out;
        }
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            String next = cur.toString() + ch;
            if (p.measureText(next) > maxW && cur.length() > 0) {
                out.add(cur.toString());
                cur.setLength(0);
                if (out.size() >= maxLines) {
                    out.set(out.size() - 1,
                            ellipsize(p, out.get(out.size() - 1) + text.substring(i), maxW));
                    return out;
                }
            }
            cur.append(ch);
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    /** 中文逐字换行，超出 maxLines 最后一行省略 */
    private static List<String> wrap(Paint p, String text, float maxW, int maxLines) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            String next = cur.toString() + ch;
            if (p.measureText(next) > maxW && cur.length() > 0) {
                out.add(cur.toString());
                cur.setLength(0);
                if (out.size() == maxLines) {
                    String last = out.get(maxLines - 1);
                    out.set(maxLines - 1, ellipsize(p, last + text.substring(i), maxW));
                    return out;
                }
            }
            cur.append(ch);
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }
}
