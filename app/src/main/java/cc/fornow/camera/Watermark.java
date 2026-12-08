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
        /** 卡片本体宽度（不含二维码） */
        public float cardW;
        /** 二维码边长，0 表示不画 */
        public float qrSize;
    }

    /* ---------------- 可复用画笔（按卡片宽度 cs 重建） ---------------- */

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
        List<String> out = wrap(title, project.trim(), Math.max(10f, maxW), 5);
        projKey = key;
        projLines = out;
        return out;
    }

    /* ---------------- 测量 ---------------- */

    public static Metrics measure(float W, float H, WmConfig cfg) {
        if (cfg != null && cfg.template != null
                && !WmConfig.TPL_ENGINEERING.equals(cfg.template)) {
            return WatermarkTemplates.measure(W, H, cfg);
        }
        Metrics m = new Metrics();
        // 横拍时以画面短边为基准，避免水印被拉得过大
        float base = (W > H * 1.25f) ? H * 1.15f : W;
        float cs = Math.max(30f, base * cfg.widthRatio);
        m.cardW = cs;
        float qrAdd = 0f;
        if (cfg.qrOn) {
            // 贴章不能把整张卡挤出画面：宽度不够时按可用空间收，实在放不下就不画
            float gap = cs * 0.022f;
            float avail = W * 0.92f - cs - gap;
            float size = Math.min(Math.max(24f, cs * 0.255f), avail);
            if (size >= 16f) {
                m.qrSize = size;
                qrAdd = size + gap;
            } else {
                m.qrSize = 0f;
            }
        }
        m.totalW = cs + qrAdd;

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

        int rows = cfg.visibleRows().size();
        float rowH = cs * 0.078f;
        float bodyVPad = cs * 0.014f;
        m.bodyH = rows > 0 ? rows * rowH + bodyVPad * 2 : 0;

        m.footH = (cfg.showUnit && cfg.unit != null && !cfg.unit.trim().isEmpty()) ? cs * 0.074f : 0;

        m.totalH = m.headerH + m.bodyH + m.footH;
        return m;
    }

    /** 水印卡片矩形（左上角为画面原点）；有自定义位置时按归一化中心摆放，并保证不出画 */
    public static RectF cardRect(float W, float H, WmConfig cfg) {
        if (cfg != null && cfg.template != null
                && !WmConfig.TPL_ENGINEERING.equals(cfg.template)) {
            return WatermarkTemplates.rect(W, H, cfg);
        }
        Metrics m = measure(W, H, cfg);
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
        return new RectF(left, top, left + cw, top + ch);
    }

    private static float clampRange(float v, float lo, float hi) {
        if (hi < lo) return (hi + lo) / 2f;
        return Math.max(lo, Math.min(hi, v));
    }

    /* ---------------- 绘制 ---------------- */

    public static void draw(Canvas canvas, float W, float H, WmConfig cfg, Bitmap logo, String timeStr) {
        if (W <= 0 || H <= 0 || cfg == null) return;
        if (cfg.template != null && !WmConfig.TPL_ENGINEERING.equals(cfg.template)) {
            WatermarkTemplates.draw(canvas, W, H, cfg, logo, timeStr);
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
        RectF all = cardRect(W, H, cfg);
        float left = all.left;
        float top = all.top;
        float bottom = all.bottom;

        PEN.ensure(cs);

        // 整体透明度：先抠出一层离屏，绘制完再统一合成，避免底色变淡而文字还是实心的
        float op = Math.max(0.05f, Math.min(1f, cfg.opacity));
        int layerAlpha = (int) (255f * op);
        int layer = -1;
        if (layerAlpha < 255) {
            layer = canvas.saveLayerAlpha(
                    new RectF(all.left - 2f, all.top - 2f, all.right + 2f, all.bottom + 2f),
                    layerAlpha, Canvas.ALL_SAVE_FLAG);
        }

        float padX = cs * 0.030f;
        float logoBox = cs * 0.210f;
        float projPx = cs * 0.072f;
        float projLineH = projPx * 1.18f;
        float headerVPad = cs * 0.026f;
        float rowH = cs * 0.078f;
        float bodyVPad = cs * 0.014f;
        float footPx = cs * 0.055f;
        float radius = cs * 0.020f;

        Paint p = PEN.body;

        // 阴影
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x40000000);
        PEN.tmp.set(all.left, all.top + cs * 0.008f, all.right, all.bottom + cs * 0.008f);
        canvas.drawRoundRect(PEN.tmp, radius, radius, p);

        float[] radiiTop = {radius, radius, radius, radius, 0, 0, 0, 0};
        float[] radiiBottom = {0, 0, 0, 0, radius, radius, radius, radius};

        // ---------------- 页眉 ----------------
        float y = top;
        if (m.headerH > 0) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(C_THEME);
            PEN.path.reset();
            PEN.tmp.set(left, y, left + cs, y + m.headerH);
            PEN.path.addRoundRect(PEN.tmp, radiiTop, Path.Direction.CW);
            canvas.drawPath(PEN.path, p);

            float contentTop = y + headerVPad;
            float textLeft = left + padX;
            if (cfg.showLogo && logoBox > 0) {
                PEN.tmp2.set(textLeft, contentTop, textLeft + logoBox, contentTop + logoBox);
                p.setColor(Color.WHITE);
                canvas.drawRoundRect(PEN.tmp2, cs * 0.022f, cs * 0.022f, p);
                if (logo != null && !logo.isRecycled()) {
                    float inset = logoBox * 0.10f;
                    PEN.tmp.set(PEN.tmp2.left + inset, PEN.tmp2.top + inset,
                            PEN.tmp2.right - inset, PEN.tmp2.bottom - inset);
                    p.setFilterBitmap(true);
                    canvas.drawBitmap(logo, null, PEN.tmp, p);
                    p.setFilterBitmap(false);
                }
                textLeft = PEN.tmp2.right + cs * 0.030f;
            }

            if (cfg.showProject) {
                Paint tp = PEN.title;
                float maxW = left + cs - padX - textLeft;
                List<String> lines = linesOfProject(cs, tp, cfg.project, cfg.showLogo);
                if (lines.isEmpty()) {
                    // 缓存宽高不一致时兜底重算
                    lines = wrap(tp, cfg.project.trim(), Math.max(10f, maxW), 5);
                }
                float fmH = tp.descent() - tp.ascent();
                float blockH = lines.size() * projLineH;
                float contentH = m.headerH - headerVPad * 2;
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
                if (vp.measureText(val) > valueMaxW) val = ellipsize(vp, val, valueMaxW);
                float centerY = rowTop + rowH / 2f;
                drawLineCentered(canvas, lp, label, left + padX, centerY);
                drawLineCentered(canvas, vp, val, valueX, centerY);
                rowTop += rowH;
            }
            y += m.bodyH;
        }

        // ---------------- 页脚 ----------------
        if (m.footH > 0) {
            p.setColor(C_THEME);
            PEN.path.reset();
            PEN.tmp.set(left, y, left + cs, y + m.footH);
            PEN.path.addRoundRect(PEN.tmp, radiiBottom, Path.Direction.CW);
            canvas.drawPath(PEN.path, p);

            Paint up = PEN.unit;
            String u = cfg.unit.trim();
            float maxW = cs - padX * 2;
            if (up.measureText(u) > maxW) u = ellipsize(up, u, maxW);
            float fmH = up.descent() - up.ascent();
            float base = y + (m.footH - fmH) / 2f - up.ascent();
            canvas.drawText(u, left + padX, base, up);

            // 右下角校验码：把这个画面和文字内容做一次指纹，改动任何一个字都会变
            if (cfg.verifyCode != null && !cfg.verifyCode.isEmpty()) {
                Paint vp2 = PEN.unit;
                float oldSize = vp2.getTextSize();
                vp2.setTextSize(Math.max(footPx * 0.72f, cs * 0.030f));
                vp2.setTextAlign(Paint.Align.RIGHT);
                vp2.setAlpha(0xCC);
                float vb = y + (m.footH - (vp2.descent() - vp2.ascent())) / 2f - vp2.ascent();
                canvas.drawText(cfg.verifyCode, left + cs - padX, vb, vp2);
                vp2.setTextSize(oldSize);
                vp2.setTextAlign(Paint.Align.LEFT);
                vp2.setAlpha(255);
            }
        }

        // 右侧二维码贴章：扫码即可拿到拍摄时间与校验码，防止只改图不改码
        if (m.qrSize > 0) {
            float qx = left + cs + cs * 0.022f;
            float qy = top + m.totalH - m.qrSize;   // 底边与卡片齐平，读起来像右下角的贴章
            drawQr(canvas, cfg, timeStr, qx, qy, m.qrSize);
        }

        // 外描边
        p.setColor(0x33FFFFFF);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, cs * 0.0025f));
        canvas.drawRoundRect(all, radius, radius, p);
        PEN.resetBody();
        if (layer >= 0) canvas.restoreToCount(layer);
    }

    /* ---------------- 二维码贴章 ---------------- */

    private static Bitmap sQrBmp;
    private static String sQrKey = "";
    private static final Paint QR_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** 扫码内容：拍摄时间 + 防篡改校验码（纯 ASCII，保证码点少、扫得快） */
    public static String qrText(WmConfig cfg, String timeStr) {
        String t = timeStr == null ? "" : timeStr;
        // 统一成 2026-12-09 08:31 这类 16 位，太长的原样截断
        if (t.length() > 16) t = t.substring(0, 16);
        String code = cfg == null || cfg.verifyCode == null ? "" : cfg.verifyCode.trim();
        if (code.isEmpty()) return t;
        if (!code.startsWith("#")) code = "#" + code;
        return t + " " + code;
    }

    private static void drawQr(Canvas canvas, WmConfig cfg, String timeStr, float x, float y, float size) {
        String text = qrText(cfg, timeStr);
        if (text.isEmpty()) return;
        Bitmap bmp = qrBitmap(text, Math.round(size));
        if (bmp == null) return;
        PEN.tmp.set(x, y, x + size, y + size);
        QR_PAINT.setFilterBitmap(false);
        canvas.drawBitmap(bmp, null, PEN.tmp, QR_PAINT);
    }

    /** 生成带静区的二维码位图（按内容+像素尺寸缓存，预览时不重复算） */
    private static synchronized Bitmap qrBitmap(String text, int sizePx) {
        String key = text + "|" + sizePx;
        if (sQrBmp != null && key.equals(sQrKey)) return sQrBmp;
        int[][] mat = QrEncoder.encode(text);
        if (mat == null) return null;
        int n = mat.length;
        int total = n + 4;                       // 左右各 2 模块静区
        int px = Math.max(1, sizePx / total);
        int bmpSize = total * px;
        Bitmap b = Bitmap.createBitmap(bmpSize, bmpSize, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.WHITE);
        Paint p = new Paint();
        p.setColor(Color.BLACK);
        p.setStyle(Paint.Style.FILL);
        for (int yy = 0; yy < n; yy++) {
            for (int xx = 0; xx < n; xx++) {
                if (mat[yy][xx] != 1) continue;
                float l = (xx + 2) * px, t = (yy + 2) * px;
                c.drawRect(l, t, l + px, t + px, p);
            }
        }
        sQrBmp = b;
        sQrKey = key;
        return b;
    }

    private static void drawLineCentered(Canvas c, Paint p, String text, float x, float centerY) {
        if (text == null || text.isEmpty()) return;
        Paint.FontMetrics fm = p.getFontMetrics();
        float base = centerY + (fm.descent - fm.ascent) / 2f - fm.descent;
        c.drawText(text, x, base, p);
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
