package cc.fornow.camera;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 非工程卡片的几种版式：时间地点 / 考勤打卡 / 自定义 / 执勤 / 秒表。
 * 尺寸仍按 cs = 画面基准 * widthRatio 缩放，拖动与缩放沿用同一套命中逻辑。
 */
public class WatermarkTemplates {

    private static final int YELLOW = 0xFFFFC83D;
    private static final int DEEP_BLUE = 0xFF2B47A8;

    private static final Paint P = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final RectF R = new RectF();

    /* ---------------- 时间解析（缓存一帧） ---------------- */

    private static String tKey;
    private static String tTime, tTimeSec, tDate, tWeek, tWeather;

    private static void parseTime(String timeStr) {
        String k = timeStr == null ? "" : timeStr;
        if (k.equals(tKey)) return;
        tKey = k;
        tTime = "00:00";
        tTimeSec = "00:00:00";
        tDate = "";
        tWeek = "";
        try {
            SimpleDateFormat in = new SimpleDateFormat("yyyy.MM.dd HH:mm:ss", Locale.CHINA);
            Date d = in.parse(k);
            if (d == null) {
                in = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);
                d = in.parse(k);
            }
            if (d != null) {
                tTime = new SimpleDateFormat("HH:mm", Locale.CHINA).format(d);
                tTimeSec = new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(d);
                tDate = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(d);
                String[] wk = {"星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"};
                String w = "";
                try {
                    w = wk[Integer.parseInt(new SimpleDateFormat("u", Locale.US).format(d)) % 7];
                } catch (Throwable ignored) {
                }
                tWeek = w;
            }
        } catch (Throwable ignored) {
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static float baseOf(float W, float H) {
        return (W > H * 1.25f) ? H * 1.15f : W;
    }

    private static String ell(Paint p, String s, float maxW) {
        if (s == null) return "";
        if (p.measureText(s) <= maxW) return s;
        for (int i = s.length() - 1; i > 0; i--) {
            String t = s.substring(0, i) + "…";
            if (p.measureText(t) <= maxW) return t;
        }
        return "…";
    }

    /* ---------------- 尺寸 ---------------- */

    public static Watermark.Metrics measure(float W, float H, WmConfig cfg) {
        Watermark.Metrics m = new Watermark.Metrics();
        float cs = Math.max(30f, baseOf(W, H) * cfg.widthRatio);
        m.totalW = cs;
        String tpl = cfg.template == null ? WmConfig.TPL_ENGINEERING : cfg.template;

        switch (tpl) {
            case WmConfig.TPL_CLOCK:
                m.totalH = cs * 0.15f * 1.15f + cs * 0.055f * 1.6f + cs * 0.055f * 1.6f + cs * 0.03f;
                break;
            case WmConfig.TPL_ATTENDANCE:
                m.totalH = cs * 0.115f + cs * 0.055f * 1.7f * 3 + cs * 0.05f;
                break;
            case WmConfig.TPL_CUSTOM:
                m.totalH = cs * 0.085f * 1.35f + cs * 0.052f * 1.7f * 2 + cs * 0.045f;
                break;
            case WmConfig.TPL_DUTY:
                m.totalH = cs * 0.105f + cs * 0.052f * 1.75f * 3 + cs * 0.03f;
                break;
            case WmConfig.TPL_STOPWATCH:
                m.totalH = cs * 0.11f * 1.25f + cs * 0.05f * 1.8f * 2 + cs * 0.03f;
                break;
            default:
                m.totalH = cs * 0.30f;
                break;
        }
        return m;
    }

    public static RectF rect(float W, float H, WmConfig cfg) {
        Watermark.Metrics m = measure(W, H, cfg);
        float cw = m.totalW, ch = m.totalH;
        float left, top;
        if (cfg.hasPos()) {
            left = cfg.posX * W - cw / 2f;
            top = cfg.posY * H - ch / 2f;
        } else {
            left = W * 0.026f;
            top = H - H * 0.024f - ch;
        }
        left = Math.max(W * 0.008f, Math.min(left, W - cw - W * 0.008f));
        top = Math.max(H * 0.008f, Math.min(top, H - ch - H * 0.008f));
        return new RectF(left, top, left + cw, top + ch);
    }

    /* ---------------- 绘制 ---------------- */

    public static void draw(Canvas canvas, float W, float H, WmConfig cfg, Bitmap logo, String timeStr) {
        synchronized (P) {
            drawInner(canvas, W, H, cfg, logo, timeStr);
        }
    }

    private static void drawInner(Canvas canvas, float W, float H, WmConfig cfg, Bitmap logo, String timeStr) {
        if (W <= 0 || H <= 0 || cfg == null) return;
        parseTime(timeStr);
        RectF all = rect(W, H, cfg);
        float cs = all.width();
        float op = Math.max(0.05f, Math.min(1f, cfg.opacity));
        int layer = -1;
        if (op < 1f) {
            layer = canvas.saveLayerAlpha(new RectF(all.left - 4f, all.top - 4f,
                    all.right + 4f, all.bottom + 4f), (int) (255 * op), Canvas.ALL_SAVE_FLAG);
        }
        String tpl = cfg.template == null ? WmConfig.TPL_ENGINEERING : cfg.template;
        switch (tpl) {
            case WmConfig.TPL_CLOCK:
                clock(canvas, all, cs, cfg);
                break;
            case WmConfig.TPL_ATTENDANCE:
                attendance(canvas, all, cs, cfg);
                break;
            case WmConfig.TPL_CUSTOM:
                custom(canvas, all, cs, cfg);
                break;
            case WmConfig.TPL_DUTY:
                duty(canvas, all, cs, cfg);
                break;
            case WmConfig.TPL_STOPWATCH:
                stopwatch(canvas, all, cs, cfg);
                break;
            default:
                break;
        }
        if (layer >= 0) canvas.restoreToCount(layer);
    }

    /** 时间地点天气：大时间 + 日期星期 + 天气 + 地点，无底框靠描边保持可读 */
    private static void clock(Canvas c, RectF r, float cs, WmConfig cfg) {
        float pad = cs * 0.03f;
        float x = r.left + pad;
        float y = r.top + cs * 0.02f;

        // 半透明深色衬底，避免浅色墙面把白字吃掉
        P.setColor(0x66000000);
        P.setStyle(Paint.Style.FILL);
        R.set(r.left - pad * 0.5f, r.top, r.right + pad * 0.5f, r.bottom);
        c.drawRoundRect(R, cs * 0.02f, cs * 0.02f, P);

        // 时间
        P.setColor(Color.WHITE);
        P.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        P.setTextSize(cs * 0.15f);
        float h = P.getFontMetrics().descent - P.getFontMetrics().ascent;
        y += h;
        c.drawText(tTime, x, y, P);

        // 竖线
        P.setColor(YELLOW);
        R.set(x + P.measureText(tTime) + cs * 0.015f, r.top + cs * 0.035f,
                x + P.measureText(tTime) + cs * 0.015f + cs * 0.006f, r.bottom - cs * 0.025f);
        c.drawRect(R, P);

        y += cs * 0.055f * 0.6f;
        P.setTypeface(Typeface.DEFAULT);
        P.setTextSize(cs * 0.055f);
        P.setColor(Color.WHITE);
        String line2 = (tDate + " " + tWeek).trim();
        c.drawText(ell(P, line2, r.width() - pad * 2), x, y + P.getFontMetrics().descent * 1.1f, P);

        y += cs * 0.055f * 1.6f;
        String w = nz(cfg.weather);
        String line3 = w.isEmpty() ? nz(cfg.loc) : (w + "  " + nz(cfg.loc)).trim();
        c.drawText(ell(P, line3, r.width() - pad * 2), x, y + P.getFontMetrics().descent * 1.1f, P);
    }

    /** 考勤打卡：黑底卡，时间 + 日期 + 地点 + 不可修改提示 */
    private static void attendance(Canvas c, RectF r, float cs, WmConfig cfg) {
        P.setStyle(Paint.Style.FILL);
        P.setColor(0xE61B1F26);
        c.drawRoundRect(r, cs * 0.018f, cs * 0.018f, P);

        float x = r.left + cs * 0.035f;
        float y = r.top + cs * 0.02f;

        P.setColor(Color.WHITE);
        P.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        P.setTextSize(cs * 0.10f);
        y += P.getFontMetrics().descent - P.getFontMetrics().ascent;
        c.drawText(tTimeSec, x, y, P);

        // 右上角黄色标签
        P.setTextSize(cs * 0.042f);
        String tag = "考勤打卡";
        float tw = P.measureText(tag);
        R.set(r.right - tw - cs * 0.07f, r.top + cs * 0.028f,
                r.right - cs * 0.028f, r.top + cs * 0.028f + cs * 0.062f);
        P.setColor(YELLOW);
        c.drawRoundRect(R, cs * 0.01f, cs * 0.01f, P);
        P.setColor(0xFF17181A);
        c.drawText(tag, R.left + cs * 0.018f, R.centerY() + P.getTextSize() * 0.35f, P);

        y += cs * 0.055f * 0.55f;
        P.setTypeface(Typeface.DEFAULT);
        P.setTextSize(cs * 0.052f);
        P.setColor(0xFFFFD95C);
        c.drawText(ell(P, (tDate + " " + tWeek).trim(), r.width() - cs * 0.07f), x,
                y + P.getFontMetrics().descent * 1.1f, P);

        y += cs * 0.055f * 1.7f;
        P.setColor(Color.WHITE);
        c.drawText(ell(P, nz(cfg.loc), r.width() - cs * 0.07f), x,
                y + P.getFontMetrics().descent * 1.1f, P);

        y += cs * 0.055f * 1.7f;
        P.setColor(0xFF9AA1AC);
        P.setTextSize(cs * 0.042f);
        c.drawText("时间地点不可修改", x, y + P.getFontMetrics().descent * 1.1f, P);
    }

    /** 自定义：左侧黄竖条 + 标题 + 日期/地点 */
    private static void custom(Canvas c, RectF r, float cs, WmConfig cfg) {
        P.setStyle(Paint.Style.FILL);
        P.setColor(0x88000000);
        c.drawRoundRect(r, cs * 0.014f, cs * 0.014f, P);
        P.setColor(YELLOW);
        R.set(r.left + cs * 0.022f, r.top + cs * 0.018f,
                r.left + cs * 0.022f + cs * 0.008f, r.bottom - cs * 0.018f);
        c.drawRect(R, P);

        float x = r.left + cs * 0.045f;
        float y = r.top + cs * 0.02f;

        P.setColor(Color.WHITE);
        P.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        P.setTextSize(cs * 0.075f);
        y += P.getFontMetrics().descent - P.getFontMetrics().ascent;
        String title = nz(cfg.project).trim().isEmpty() ? nz(cfg.content) : cfg.project;
        if (nz(title).trim().isEmpty()) title = "施工记录";
        c.drawText(ell(P, title, r.width() - cs * 0.07f), x, y, P);

        P.setTypeface(Typeface.DEFAULT);
        P.setTextSize(cs * 0.05f);
        P.setColor(0xFFD6D9DE);
        y += cs * 0.052f * 0.75f;
        c.drawText(ell(P, (tDate + " " + tTime).trim(), r.width() - cs * 0.07f), x,
                y + P.getFontMetrics().descent * 1.1f, P);

        y += cs * 0.052f * 1.7f;
        c.drawText(ell(P, nz(cfg.loc), r.width() - cs * 0.07f), x,
                y + P.getFontMetrics().descent * 1.1f, P);
    }

    /** 执勤：黄头 + 蓝底，内容/时间/地点 */
    private static void duty(Canvas c, RectF r, float cs, WmConfig cfg) {
        float headH = cs * 0.105f;
        P.setStyle(Paint.Style.FILL);
        P.setColor(DEEP_BLUE);
        R.set(r.left, r.top, r.right, r.bottom);
        c.drawRoundRect(R, cs * 0.018f, cs * 0.018f, P);

        P.setColor(YELLOW);
        R.set(r.left, r.top, r.right, r.top + headH);
        c.drawRoundRect(R, cs * 0.018f, cs * 0.018f, P);

        P.setTextSize(cs * 0.058f);
        P.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        P.setColor(0xFF17181A);
        String title = nz(cfg.project).trim();
        if (title.isEmpty()) title = "执勤记录";
        c.drawText(ell(P, title, r.width() - cs * 0.06f), r.left + cs * 0.03f,
                r.top + headH / 2f + cs * 0.021f, P);

        float x = r.left + cs * 0.03f;
        float y = r.top + headH + cs * 0.012f;
        P.setTypeface(Typeface.DEFAULT);
        P.setTextSize(cs * 0.052f);
        P.setColor(Color.WHITE);
        String l1 = nz(cfg.content).trim().isEmpty() ? nz(cfg.area) : cfg.content;
        y += P.getFontMetrics().descent - P.getFontMetrics().ascent;
        c.drawText(ell(P, l1, r.width() - cs * 0.06f), x, y, P);
        y += cs * 0.052f * 0.75f;
        c.drawText((tDate + " " + tTime).trim(), x, y + P.getFontMetrics().descent * 1.1f, P);
        y += cs * 0.052f * 1.75f;
        c.drawText(ell(P, nz(cfg.loc), r.width() - cs * 0.06f), x,
                y + P.getFontMetrics().descent * 1.1f, P);
    }

    /** 秒表：等宽数字 + 竖线 + 内容/地点 */
    private static void stopwatch(Canvas c, RectF r, float cs, WmConfig cfg) {
        P.setStyle(Paint.Style.FILL);
        P.setColor(0xCC0E1116);
        c.drawRoundRect(r, cs * 0.016f, cs * 0.016f, P);

        float x = r.left + cs * 0.03f;
        float y = r.top + cs * 0.018f;
        P.setColor(Color.WHITE);
        P.setTypeface(Typeface.MONOSPACE);
        P.setTextSize(cs * 0.10f);
        y += P.getFontMetrics().descent - P.getFontMetrics().ascent;
        c.drawText(tTimeSec, x, y, P);

        P.setColor(YELLOW);
        R.set(x + P.measureText(tTimeSec) + cs * 0.014f, r.top + cs * 0.03f,
                x + P.measureText(tTimeSec) + cs * 0.014f + cs * 0.006f, r.bottom - cs * 0.03f);
        c.drawRect(R, P);

        P.setTypeface(Typeface.DEFAULT);
        P.setTextSize(cs * 0.048f);
        P.setColor(0xFFFFD95C);
        y += cs * 0.05f * 0.7f;
        String l1 = nz(cfg.content).trim().isEmpty() ? nz(cfg.area) : cfg.content;
        c.drawText(ell(P, l1, r.width() - cs * 0.08f), x, y + P.getFontMetrics().descent * 1.1f, P);
        y += cs * 0.05f * 1.8f;
        P.setColor(Color.WHITE);
        c.drawText(ell(P, (tDate + " " + nz(cfg.loc)).trim(), r.width() - cs * 0.06f), x,
                y + P.getFontMetrics().descent * 1.1f, P);
    }
}
