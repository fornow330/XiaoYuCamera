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

    private static final Typeface BOLD = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
    private static final Typeface NORMAL = Typeface.DEFAULT;

    private static final Paint P = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final RectF R = new RectF();

    /** 当前这一帧生效的配色（draw 已用 synchronized(P) 串起来，静态复用是安全的） */
    private static final RectF LAYER = new RectF();
    // 每帧都会用到的临时矩形：预览是逐帧重画的，别每帧 new 四个对象喂 GC
    private static final RectF R2 = new RectF();
    private static final RectF R3 = new RectF();
    private static final RectF R4 = new RectF();
    private static final RectF R5 = new RectF();
    /** 复用路径对象：执勤卡顶部的单侧圆角每帧都要重建 */
    private static final android.graphics.Path PATH = new android.graphics.Path();
    /** 角标图标用的另一条路径（和 PATH 分开，别互相冲掉） */
    private static final android.graphics.Path ICON = new android.graphics.Path();

    private static int curPrim = 0xFF3C79D6;
    private static int curAcc = 0xFFFFC83D;

    /* ---------------- 时间解析（缓存一帧） ---------------- */

    private static String tKey;
    private static String tTime, tTimeSec, tDate, tWeek, tWeather;

    /**
     * 时间格式一次建好复用：视频加水印是逐帧画，水印时间每秒都在变，
     * 进度条那一行每帧都要重新解析一次时间。以前每帧新建 5 个 SimpleDateFormat
     * （解析 2 个 + 格式化 3 个 + 星期 1 个），1080p/30fps 录一小时就是十万帧、
     * 五十多万次对象创建，GC 一直打断渲染，成片偶尔掉帧。
     * 这些实例只在 parseTime 里用，而 parseTime 只由 drawInner 调用，
     * drawInner 整段在 synchronized (P) 里，单线程使用，线程安全性不变。
     */
    private static final SimpleDateFormat SDF_IN1 = new SimpleDateFormat("yyyy.MM.dd HH:mm:ss", Locale.CHINA);
    private static final SimpleDateFormat SDF_IN2 = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);
    private static final SimpleDateFormat SDF_HM = new SimpleDateFormat("HH:mm", Locale.CHINA);
    private static final SimpleDateFormat SDF_HMS = new SimpleDateFormat("HH:mm:ss", Locale.CHINA);
    private static final SimpleDateFormat SDF_DATE = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA);
    private static final SimpleDateFormat SDF_U = new SimpleDateFormat("u", Locale.US);
    private static final String[] WEEK_NAMES =
            {"星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"};

    private static void parseTime(String timeStr) {
        String k = timeStr == null ? "" : timeStr;
        if (k.equals(tKey)) return;
        tKey = k;
        tTime = "00:00";
        tTimeSec = "00:00:00";
        tDate = "";
        tWeek = "";
        try {
            // parse 会改写 SDF 内部状态，用完必须清掉 lenient/位置，否则下一次换个格式仍按上一次的规矩解析
            Date d = null;
            try {
                d = SDF_IN1.parse(k);
            } catch (Throwable ignored) {
            }
            if (d == null) {
                try {
                    d = SDF_IN2.parse(k);
                } catch (Throwable ignored) {
                }
            }
            if (d != null) {
                tTime = SDF_HM.format(d);
                tTimeSec = SDF_HMS.format(d);
                tDate = SDF_DATE.format(d);
                String w = "";
                try {
                    int u = Integer.parseInt(SDF_U.format(d));
                    if (u >= 1 && u <= 7) w = WEEK_NAMES[u - 1];
                } catch (Throwable ignored) {
                }
                tWeek = w;
            }
        } catch (Throwable ignored) {
        } finally {
            SDF_IN1.setLenient(true);
            SDF_IN2.setLenient(true);
        }
    }


    /** 横版条：左色块写「施工记录」，右侧白底两行时间地点 */
    private static void banner(Canvas c, RectF r, float cs, WmConfig cfg) {
        float leftW = r.width() * 0.30f;
        P.setStyle(Paint.Style.FILL);
        // 白底也吃「卡底浓度」：这一套是白卡+色块，不跟着调的话，用户在这套版式上
        // 调浓度会一点反应都没有，以为滑杆坏了
        P.setColor(0xFFFFFF | (((cfg.cardAlpha > 0 ? cfg.cardAlpha : 0xFF) & 0xFF) << 24));
        c.drawRoundRect(r, cs * 0.012f, cs * 0.012f, P);
        P.setColor(curPrim);
        RectF lf = R2;
        lf.set(r.left, r.top, r.left + leftW, r.bottom);
        c.drawRoundRect(lf, cs * 0.012f, cs * 0.012f, P);
        P.setColor(curPrim);
        c.drawRect(r.left + leftW - cs * 0.02f, r.top, r.left + leftW, r.bottom, P);

        P.setColor(Color.WHITE);
        P.setTypeface(BOLD);
        P.setTextSize(cs * 0.055f);
        c.drawText("施工记录", r.left + cs * 0.028f, r.centerY() + cs * 0.020f, P);

        float x = r.left + leftW + cs * 0.025f;
        P.setTextSize(cs * 0.052f);
        P.setColor(0xFF17181A);
        P.setTypeface(BOLD);
        c.drawText((tDate + " " + tTime).trim(), x, r.top + cs * 0.072f, P);

        P.setTypeface(NORMAL);
        P.setTextSize(cs * 0.045f);
        P.setColor(0xFF5C636D);
        // 「区域」「地点」各受编辑页那一栏的开关控制：关掉的栏不印
        String la = cfg.rowShown(WmConfig.ID_AREA) ? nz(cfg.area).trim() : "";
        String ll = cfg.rowShown(WmConfig.ID_LOC) ? nz(cfg.loc) : "";
        String l2 = la.isEmpty() ? ll : (ll.isEmpty() ? la : la + "  " + ll);
        if (!l2.isEmpty()) c.drawText(ell(P, l2, r.right - x - cs * 0.02f), x,
                r.top + cs * 0.135f, P);
    }

    /** 极简：无底框，白字加淡描边，只有时间和地点 */
    private static void minimal(Canvas c, RectF r, float cs, WmConfig cfg) {
        float x = r.left + cs * 0.02f;
        float y = r.top + cs * 0.02f;
        P.setStyle(Paint.Style.FILL);
        P.setTypeface(BOLD);
        P.setTextSize(cs * 0.13f);
        // 极简没有底框，字直接压在照片上：浅色背景配白字、深色背景配深字都会糊成一片。
        // 只加一层投影不够，这里按主色亮度换成真正的描边（先描一圈对比色再填字）
        int pr = (curPrim >> 16) & 0xFF, pg = (curPrim >> 8) & 0xFF, pb = curPrim & 0xFF;
        float lum = (0.299f * pr + 0.587f * pg + 0.114f * pb) / 255f;
        int outline = lum > 0.6f ? 0xE6000000 : 0xE6FFFFFF;
        y += (P.descent() - P.ascent());
        P.setStyle(Paint.Style.STROKE);
        P.setStrokeWidth(cs * 0.0045f);
        P.setColor(outline);
        c.drawText(tTime, x, y, P);
        P.setStyle(Paint.Style.FILL);
        P.setColor(curPrim);
        c.drawText(tTime, x, y, P);

        P.setTypeface(NORMAL);
        P.setTextSize(cs * 0.045f);
        y += cs * 0.048f * 1.0f;
        // 地点行同理：先描边再填字，雪地/白墙这类浅背景上也认得出来
        String l = (tDate + "  " + (cfg.rowShown(WmConfig.ID_LOC) ? nz(cfg.loc) : "")).trim();
        String ls = ell(P, l, r.width() - cs * 0.04f);
        float ly = y + P.descent() * 1.2f;
        P.setStyle(Paint.Style.STROKE);
        P.setStrokeWidth(cs * 0.0028f);
        P.setColor(0xE6000000);
        c.drawText(ls, x, ly, P);
        P.setStyle(Paint.Style.FILL);
        P.setColor(0xFFE8EAEE);
        c.drawText(ls, x, ly, P);
    }

    /** 徽章：左侧黄色圆章 + 右侧时间/地点白字 */
    private static void badge(Canvas c, RectF r, float cs, WmConfig cfg) {
        P.setStyle(Paint.Style.FILL);
        P.setColor(curPrim);
        c.drawRoundRect(r, cs * 0.014f, cs * 0.014f, P);

        float d = cs * 0.075f;
        RectF cir = R3;
        cir.set(r.left + cs * 0.016f, r.centerY() - d / 2f,
                r.left + cs * 0.016f + d, r.centerY() + d / 2f);
        P.setColor(curAcc);
        c.drawCircle(cir.centerX(), cir.centerY(), d / 2f, P);
        P.setColor(0xFF17181A);
        P.setTypeface(BOLD);
        P.setTextSize(cs * 0.032f);
        P.setTextAlign(Paint.Align.CENTER);
        c.drawText("留痕", cir.centerX(), cir.centerY() + cs * 0.011f, P);
        P.setTextAlign(Paint.Align.LEFT);

        float x = cir.right + cs * 0.022f;
        P.setColor(Color.WHITE);
        P.setTextSize(cs * 0.058f);
        c.drawText(tTimeSec, x, r.centerY() - cs * 0.006f, P);
        P.setTypeface(NORMAL);
        P.setTextSize(cs * 0.038f);
        P.setColor(0xFFB7BDC7);
        String l = (tDate + "  " + (cfg.rowShown(WmConfig.ID_LOC) ? nz(cfg.loc) : "")).trim();
        c.drawText(ell(P, l, r.right - x - cs * 0.02f), x, r.centerY() + cs * 0.045f, P);
    }

    /** 双色块：上半黑底写项目，下半黄底写时间地点 */
    private static void duo(Canvas c, RectF r, float cs, WmConfig cfg) {
        float topH = r.height() * 0.48f;
        P.setStyle(Paint.Style.FILL);
        P.setColor(curPrim);
        RectF top = R4;
        top.set(r.left, r.top, r.right, r.top + topH);
        c.drawRoundRect(top, cs * 0.012f, cs * 0.012f, P);
        P.setColor(curPrim);
        c.drawRect(r.left, r.top + topH - cs * 0.02f, r.right, r.top + topH, P);

        // 下半块也跟着「卡底浓度」走：只让上半块变淡、下半块仍是实心黄，
        // 调浓度时看着像两块颜色没对上
        int acc2 = curAcc & 0x00FFFFFF;
        if (cfg.cardAlpha > 0) acc2 |= (cfg.cardAlpha & 0xFF) << 24;
        P.setColor(acc2);
        RectF bot = R5;
        bot.set(r.left, r.top + topH, r.right, r.bottom);
        c.drawRoundRect(bot, cs * 0.012f, cs * 0.012f, P);
        P.setColor(acc2);
        c.drawRect(r.left, r.top + topH, r.right, r.top + topH + cs * 0.02f, P);

        P.setTypeface(BOLD);
        P.setTextSize(cs * 0.052f);
        P.setColor(Color.WHITE);
        String head = nz(cfg.project).trim();
        if (head.isEmpty()) head = "工程记录";   // 固定版式标题，不再拿别的栏目凑
        c.drawText(ell(P, head, r.width() - cs * 0.05f), r.left + cs * 0.026f,
                r.top + topH * 0.62f, P);

        P.setTextSize(cs * 0.042f);
        P.setColor(0xFF17181A);
        P.setTypeface(BOLD);
        // 下半块两行：日期时间靠下贴边，地点排在它上面。
        // 原来这幅算的基线是 bottom-0.03 和 bottom-0.025，两行几乎压在一条线上，
        // 印出来日期和地点糊成一团
        c.drawText((tDate + " " + tTimeSec).trim(), r.left + cs * 0.026f,
                r.bottom - cs * 0.020f, P);
        P.setTextSize(cs * 0.032f);
        P.setColor(0xFF4A4636);
        P.setTypeface(NORMAL);
        String l = cfg.rowShown(WmConfig.ID_LOC) ? nz(cfg.loc) : "";
        if (!l.isEmpty()) {
            c.drawText(ell(P, l, r.width() - cs * 0.05f), r.left + cs * 0.026f,
                    r.bottom - cs * 0.068f, P);
        }
    }

    /** 卡片右下角的半透明校验码（执勤/考勤/自定义版式） */
    private static void drawVerifyCode(Canvas c, RectF r, float cs, WmConfig cfg) {
        String code = cfg.verifyCode;
        if (code == null || code.isEmpty()) return;
        float size = Math.max(cs * 0.030f, 11f);
        P.setStyle(Paint.Style.FILL);
        P.setTypeface(NORMAL);
        P.setTextSize(size);
        P.setTextAlign(Paint.Align.RIGHT);
        // 卡底色偏亮时白字看不见，换深色字
        int pr = (curPrim >> 16) & 0xFF, pg = (curPrim >> 8) & 0xFF, pb = curPrim & 0xFF;
        float lum = (0.299f * pr + 0.587f * pg + 0.114f * pb) / 255f;
        P.setColor(lum > 0.62f ? 0xFF202124 : 0xFFFFFFFF);
        // setColor 会连带把 alpha 设成不透明，所以半透明必须放在设置颜色之后
        P.setAlpha(0xCC);
        float x = r.right - cs * 0.022f;
        float y = r.bottom - cs * 0.012f - P.descent();
        c.drawText(code, x, y, P);
        // 共享画笔，画完把状态复位，别把后面的绘制带歪
        P.setTextAlign(Paint.Align.LEFT);
        P.setAlpha(255);
        P.setColor(Color.WHITE);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /* ---------------- 角标图标（纯 Path 绘制，不引入图片资源） ---------------- */

    /** 时钟：圆环 + 时针分针 + 顶部小柄 */
    private static void glyphClock(Canvas c, float cx, float cy, float rad, int col) {
        P.setStyle(Paint.Style.STROKE);
        P.setStrokeWidth(Math.max(1f, rad * 0.16f));
        P.setColor(col);
        c.drawCircle(cx, cy, rad, P);
        c.drawLine(cx, cy, cx, cy - rad * 0.55f, P);
        c.drawLine(cx, cy, cx + rad * 0.48f, cy + rad * 0.28f, P);
        P.setStyle(Paint.Style.FILL);
        c.drawRect(cx - rad * 0.18f, cy - rad * 1.28f, cx + rad * 0.18f, cy - rad * 1.02f, P);
    }

    /** 盾牌：上宽下尖，里面一条竖纹 */
    private static void glyphShield(Canvas c, float cx, float cy, float rad, int col) {
        ICON.reset();
        ICON.moveTo(cx - rad * 0.85f, cy - rad * 0.85f);
        ICON.lineTo(cx + rad * 0.85f, cy - rad * 0.85f);
        ICON.lineTo(cx + rad * 0.62f, cy + rad * 0.42f);
        ICON.lineTo(cx, cy + rad * 1.05f);
        ICON.lineTo(cx - rad * 0.62f, cy + rad * 0.42f);
        ICON.close();
        P.setStyle(Paint.Style.STROKE);
        P.setStrokeWidth(Math.max(1f, rad * 0.2f));
        P.setColor(col);
        c.drawPath(ICON, P);
        P.setStyle(Paint.Style.FILL);
    }

    /** 秒表：表盘 + 顶部按钮 + 指针 */
    private static void glyphStopwatch(Canvas c, float cx, float cy, float rad, int col) {
        P.setStyle(Paint.Style.STROKE);
        P.setStrokeWidth(Math.max(1f, rad * 0.16f));
        P.setColor(col);
        c.drawCircle(cx, cy + rad * 0.12f, rad * 0.82f, P);
        c.drawLine(cx, cy + rad * 0.12f, cx, cy - rad * 0.42f, P);
        c.drawLine(cx, cy + rad * 0.12f, cx + rad * 0.38f, cy + rad * 0.34f, P);
        P.setStyle(Paint.Style.FILL);
        c.drawRect(cx - rad * 0.22f, cy - rad * 1.05f, cx + rad * 0.22f, cy - rad * 0.78f, P);
    }

    /**
     * 时间地点版式最后一行（天气 + 地点）是否真有内容要印。
     * measure 与 draw 必须用同一个判断：以前高度一律按「三行」算，
     * 用户把天气和地点两栏都关掉（或都没填）时，卡片底部就白空一整行高。
     */
    private static boolean clockHasLine3(WmConfig cfg) {
        if (cfg == null) return true;
        String w = cfg.rowShown(WmConfig.ID_WEATHER) ? nz(cfg.weather).trim() : "";
        String l = cfg.rowShown(WmConfig.ID_LOC) ? nz(cfg.loc).trim() : "";
        return !w.isEmpty() || !l.isEmpty();
    }

    /** 考勤版的「地点」行：开关开着就占一行（地点空时那行印「现场拍摄」占位） */
    private static boolean attendLocRow(WmConfig cfg) {
        return cfg != null && cfg.rowShown(WmConfig.ID_LOC);
    }

    /** 「地点」这一行是否真要印文字：开关开着且填了内容（空的就别留一行白） */
    private static boolean hasLocLine(WmConfig cfg) {
        return cfg != null && cfg.rowShown(WmConfig.ID_LOC) && !nz(cfg.loc).trim().isEmpty();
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

    /**
     * 大字号的真实行高系数。draw 里 y 往上推的是 (descent - ascent)，
     * 而 Android 默认字体这个值约等于字号的 1.16 倍（ascent 0.927 + descent 0.244，
     * 等宽字体也在 1.15 上下）。measure 以前直接拿字号当行高，每种版式都少算了
     * 1~4%，累积下来卡片底边比文字紧一圈，字号越大越容易贴着卡边。
     */
    private static final float LH = 1.16f;
    private static final float LH10 = 0.10f * LH;
    private static final float LH15 = 0.15f * LH;

    public static Watermark.Metrics measure(float W, float H, WmConfig cfg) {
        Watermark.Metrics m = new Watermark.Metrics();
        float cs = Math.max(30f, baseOf(W, H) * cfg.widthRatio);
        m.totalW = cs;
        String tpl = cfg.template == null ? WmConfig.TPL_ENGINEERING : cfg.template;

        switch (tpl) {
            // 高度按绘制里真实的起始偏移 + 行距累加（原来的 1.75×3 行算法比实际画的多出 0.1cs，
            // 卡片底下会白空一大截，看着像字体没对齐）
            case WmConfig.TPL_CLOCK: {
                // 第三行不印时不留那一行高（否则卡片底部白空，像字体没对齐）
                float h3 = clockHasLine3(cfg) ? 0.055f * 1.6f : 0f;
                m.totalH = cs * (0.02f + LH15 + 0.055f * 1.45f + h3 + 0.055f * 1.1f + 0.02f);
                break;
            }
            case WmConfig.TPL_ATTENDANCE: {
                // 地点那一行（连「行前偏移」）完全跟开关走：draw 里 showLoc=false 时
                // 两次 y += 都不执行，而这里以前恒留了一次 0.055*1.7，
                // 关掉「地点」栏之后卡片底下就白空一条大缝
                float hl = attendLocRow(cfg) ? 0.055f * 1.7f : 0f;
                m.totalH = cs * (0.02f + LH10 + 0.055f * 0.55f + hl + hl
                        + 0.042f * 1.1f + 0.022f);
                break;
            }
            case WmConfig.TPL_CUSTOM: {
                float hl = hasLocLine(cfg) ? 0.050f * 1.7f : 0f;
                m.totalH = cs * (0.02f + 0.075f * LH + 0.052f * 0.75f + hl + 0.050f * 1.1f + 0.02f);
                break;
            }
            case WmConfig.TPL_DUTY: {
                float hl = hasLocLine(cfg) ? 0.052f * 1.75f : 0f;
                m.totalH = cs * (0.105f + 0.012f + 0.052f * LH + 0.052f * 0.75f
                        + hl + 0.052f * 1.1f + 0.018f);
                break;
            }
            case WmConfig.TPL_STOPWATCH:
                m.totalH = cs * (0.018f + LH10 + 0.05f * 0.7f + 0.05f * 1.8f + 0.048f * 1.1f + 0.02f);
                break;
            case WmConfig.TPL_BANNER:
                m.totalW = cs * 1.10f;
                m.totalH = cs * 0.17f;
                break;
            case WmConfig.TPL_MINIMAL:
                m.totalW = cs * 0.78f;
                m.totalH = cs * (0.02f + 0.13f * LH + 0.048f * 1.0f + 0.045f * 1.2f + 0.02f);
                break;
            case WmConfig.TPL_BADGE:
                m.totalW = cs * 0.86f;
                m.totalH = cs * 0.115f;
                break;
            case WmConfig.TPL_DUO:
                m.totalW = cs * 0.92f;
                m.totalH = cs * 0.20f;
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
        // 卡片比画面还宽/还高时（版式拉得很宽 + 文字很长），上下界会倒过来，
        // 以前直接取 max 会把卡片顶到画面外，右边/下边被切掉看不见。
        // 这种情况改成居中，超出部分至少两边均分，不至于整块跑到画面外
        left = fitAxis(left, cw, W);
        top = fitAxis(top, ch, H);
        return new RectF(left, top, left + cw, top + ch);
    }

    /** 单轴摆放：放得下就夹在留白内，放不下就居中 */
    private static float fitAxis(float v, float size, float total) {
        float lo = total * 0.008f;
        float hi = total - size - total * 0.008f;
        if (hi < lo) return (total - size) / 2f;   // 放不下：居中，别整块甩出画面
        return Math.max(lo, Math.min(hi, v));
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
        curPrim = WmPalette.primary(cfg);
        curAcc = WmPalette.accent(cfg);
        RectF all = rect(W, H, cfg);
        // 绘制基准必须是「基准宽度 × 比例」，不能用卡片宽度：BANNER/MINIMAL/BADGE/DUO 的卡宽
        // 分别是基准的 1.10/0.78/0.86/0.92 倍，拿卡宽当 cs 会让字号跟着缩，而 measure 的卡高
        // 是按 1.0 倍基准算的——字就比卡小一圈，卡内留出一大条空白（字越小越明显）
        float cs = Math.max(30f, baseOf(W, H) * cfg.widthRatio);
        float op = Math.max(0.05f, Math.min(1f, cfg.opacity));
        int layer = -1;
        if (op < 1f) {
            LAYER.set(all.left - 4f, all.top - 4f, all.right + 4f, all.bottom + 4f);
            layer = canvas.saveLayerAlpha(LAYER, (int) (255 * op), Canvas.ALL_SAVE_FLAG);
        }
        String tpl = cfg.template == null ? WmConfig.TPL_ENGINEERING : cfg.template;
        // 「极简」版式本来就没有底框（白字直接压照片），给它加投影会凭空多出一块灰底
        boolean flat = WmConfig.TPL_MINIMAL.equals(tpl);
        if (!flat) Watermark.cardShadow(canvas, all, cs);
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
            case WmConfig.TPL_BANNER:
                banner(canvas, all, cs, cfg);
                break;
            case WmConfig.TPL_MINIMAL:
                minimal(canvas, all, cs, cfg);
                break;
            case WmConfig.TPL_BADGE:
                badge(canvas, all, cs, cfg);
                break;
            case WmConfig.TPL_DUO:
                duo(canvas, all, cs, cfg);
                break;
            default:
                break;
        }
        if (!flat) Watermark.cardStroke(canvas, all, cs);
        // 执勤 / 考勤 / 自定义（用户自己开）在卡片右下角补一枚小校验码，
        // 尺寸跟前两种卡片一样小、半透明，不挡内容；其余版式这里根本不会执行
        if (!WmConfig.TPL_ENGINEERING.equals(tpl) && WmConfig.printsVerify(cfg)) {
            drawVerifyCode(canvas, all, cs, cfg);
        }
        if (layer >= 0) canvas.restoreToCount(layer);
    }

    /** 时间地点天气：大时间 + 日期星期 + 天气 + 地点，无底框靠描边保持可读 */
    private static void clock(Canvas c, RectF r, float cs, WmConfig cfg) {
        float pad = cs * 0.03f;
        float x = r.left + pad;
        float y = r.top + cs * 0.02f;

        // 半透明深色衬底，避免浅色墙面把白字吃掉
        P.setColor(curPrim);
        P.setStyle(Paint.Style.FILL);
        R.set(r.left - pad * 0.5f, r.top, r.right + pad * 0.5f, r.bottom);
        c.drawRoundRect(R, cs * 0.02f, cs * 0.02f, P);

        // 时间：数字用等宽字体，秒数跳动时「1」和「7」宽度一样，卡片不会跟着一抖一抖
        P.setColor(Color.WHITE);
        P.setTypeface(Typeface.MONOSPACE);
        P.setFakeBoldText(true);
        P.setTextSize(cs * 0.15f);
        float h = (P.descent() - P.ascent());
        y += h;
        c.drawText(tTime, x, y, P);
        P.setFakeBoldText(false);

        // 竖线：只跟大时间这一行等高。以前从卡顶一直画到卡底，正好把下面
        // 「日期 星期」「天气 地点」两行从中截断（「北纬30|69400」那种），像根划痕
        P.setColor(curAcc);
        float dx = x + P.measureText(tTime) + cs * 0.015f;
        R.set(dx, r.top + cs * 0.045f, dx + cs * 0.006f, y - cs * 0.006f);
        c.drawRect(R, P);

        // 右上角一枚时钟角标：这一套的右上一直空着，加个语义图形比纯色块更像专业水印
        glyphClock(c, r.right - cs * 0.052f, r.top + cs * 0.052f, cs * 0.030f, curAcc);
        // 文字限宽跟着角标让出一截，长日期不会被图标压掉
        float lineMaxW = r.width() - pad * 2 - cs * 0.075f;
        // 这里原来只往下挪 0.033cs，而大时间那行本身就有 0.15cs 高、底边还在 y 下面
        // 0.03cs 才收住：日期这行的字上半截直接压在大时间的下半截上（「12:20」压在
        // 「2026.12.27 星期日」的头顶）。行距要给到 0.08cs 才真正错开
        y += cs * 0.055f * 1.45f;
        P.setTypeface(NORMAL);
        P.setTextSize(cs * 0.055f);
        P.setColor(Color.WHITE);
        String line2 = (tDate + " " + tWeek).trim();
        c.drawText(ell(P, line2, lineMaxW), x, y + P.descent() * 1.1f, P);

        // 天气、地点两栏各受编辑页开关控制；两栏都关掉（或都没填）时整行不印，
        // 也不往下走进一行（measure 里同一判断少算这一行高）
        String w = cfg.rowShown(WmConfig.ID_WEATHER) ? nz(cfg.weather) : "";
        String ll = cfg.rowShown(WmConfig.ID_LOC) ? nz(cfg.loc) : "";
        if (clockHasLine3(cfg)) {
            y += cs * 0.055f * 1.6f;
            String line3 = w.isEmpty() ? ll : (ll.isEmpty() ? w : w + "  " + ll);
            c.drawText(ell(P, line3, lineMaxW), x, y + P.descent() * 1.1f, P);
        }
    }

    /** 考勤打卡：黑底卡，时间 + 日期 + 地点 + 不可修改提示 */
    private static void attendance(Canvas c, RectF r, float cs, WmConfig cfg) {
        P.setStyle(Paint.Style.FILL);
        P.setColor(curPrim);
        c.drawRoundRect(r, cs * 0.018f, cs * 0.018f, P);

        float x = r.left + cs * 0.035f;
        float y = r.top + cs * 0.02f;

        P.setColor(Color.WHITE);
        P.setTypeface(Typeface.MONOSPACE);
        P.setFakeBoldText(true);
        P.setTextSize(cs * 0.10f);
        y += (P.descent() - P.ascent());
        c.drawText(tTimeSec, x, y, P);
        P.setFakeBoldText(false);

        // 右上角黄色标签（时间那行把字体换成了等宽，这里要换回粗体，否则标签跟着变细）
        P.setTypeface(BOLD);
        P.setTextSize(cs * 0.042f);
        String tag = "考勤打卡";
        float tw = P.measureText(tag);
        R.set(r.right - tw - cs * 0.07f, r.top + cs * 0.028f,
                r.right - cs * 0.028f, r.top + cs * 0.028f + cs * 0.062f);
        P.setColor(curAcc);
        c.drawRoundRect(R, cs * 0.01f, cs * 0.01f, P);
        P.setColor(0xFF17181A);
        c.drawText(tag, R.left + cs * 0.018f, R.centerY() + P.getTextSize() * 0.35f, P);

        y += cs * 0.055f * 0.55f;
        P.setTypeface(NORMAL);
        P.setTextSize(cs * 0.052f);
        P.setColor(curAcc);
        c.drawText(ell(P, (tDate + " " + tWeek).trim(), r.width() - cs * 0.07f), x,
                y + P.descent() * 1.1f, P);

        // 没拿到地点（没开定位/位置读取失败）时别让这一行空着：
        // 中间空一行看着像文字被裁了，底下还写「时间地点不可修改」，可地点根本没印出来
        boolean showLoc = cfg.rowShown(WmConfig.ID_LOC);
        String loc = showLoc ? nz(cfg.loc).trim() : "";
        // 地点那行不印时别再往下走一整行，否则「时间不可修改」会和卡底隔一条空白
        if (showLoc) y += cs * 0.055f * 1.7f;
        P.setColor(Color.WHITE);
        // 用户把「地点」那一栏关掉就是不想印地点，这时不能拿「现场拍摄」占位——
        // 那等于替人写了个不是地点的地点
        if (showLoc) {
            c.drawText(ell(P, loc.isEmpty() ? "现场拍摄" : loc, r.width() - cs * 0.07f), x,
                    y + P.descent() * 1.1f, P);
        }

        // 地点整行不印时提示语紧跟上一行，不然卡底会多出一条空白
        if (showLoc) y += cs * 0.055f * 1.7f;
        P.setColor(0xFF9AA1AC);
        P.setTextSize(cs * 0.042f);
        // 地点行只要印了东西（哪怕是「现场拍摄」占位）末尾这句就该提地点，
        // 以前只在 loc 非空时这么说，占位那一版印着地点却说「时间不可修改」，前后对不上
        c.drawText(showLoc ? "时间地点不可修改" : "时间不可修改",
                x, y + P.descent() * 1.1f, P);
    }

    /** 自定义：左侧黄竖条 + 标题 + 日期/地点 */
    private static void custom(Canvas c, RectF r, float cs, WmConfig cfg) {
        P.setStyle(Paint.Style.FILL);
        P.setColor(curPrim);
        c.drawRoundRect(r, cs * 0.014f, cs * 0.014f, P);
        P.setColor(curAcc);
        R.set(r.left + cs * 0.022f, r.top + cs * 0.018f,
                r.left + cs * 0.022f + cs * 0.008f, r.bottom - cs * 0.018f);
        c.drawRect(R, P);

        float x = r.left + cs * 0.045f;
        float y = r.top + cs * 0.02f;

        P.setColor(Color.WHITE);
        P.setTypeface(BOLD);
        P.setTextSize(cs * 0.075f);
        y += (P.descent() - P.ascent());
        // 只有版式自己的固定标题，不再用「施工内容」冒充项目名
        String title = nz(cfg.project).trim();
        if (title.isEmpty()) title = "施工记录";
        c.drawText(ell(P, title, r.width() - cs * 0.07f), x, y, P);

        P.setTypeface(NORMAL);
        P.setTextSize(cs * 0.05f);
        P.setColor(0xFFD6D9DE);
        y += cs * 0.052f * 0.75f;
        c.drawText(ell(P, (tDate + " " + tTime).trim(), r.width() - cs * 0.07f), x,
                y + P.descent() * 1.1f, P);

        if (hasLocLine(cfg)) {
            y += cs * 0.052f * 1.7f;
            c.drawText(ell(P, nz(cfg.loc), r.width() - cs * 0.07f), x,
                    y + P.descent() * 1.1f, P);
        }
    }

    /** 执勤：黄头 + 蓝底，内容/时间/地点 */
    private static void duty(Canvas c, RectF r, float cs, WmConfig cfg) {
        float headH = cs * 0.105f;
        P.setStyle(Paint.Style.FILL);
        P.setColor(curPrim);
        R.set(r.left, r.top, r.right, r.bottom);
        c.drawRoundRect(R, cs * 0.018f, cs * 0.018f, P);

        P.setColor(curAcc);
        R.set(r.left, r.top, r.right, r.top + headH);
        // 黄头只有上沿该圆：以前四角都圆，蓝底从黄条的圆角缺口里露出来，
        // 卡片顶上两侧各留一小块蓝色月牙，看着像贴歪了
        float hr = cs * 0.018f;
        float[] headRadii = {hr, hr, hr, hr, 0, 0, 0, 0};
        PATH.reset();
        PATH.addRoundRect(R, headRadii, android.graphics.Path.Direction.CW);
        c.drawPath(PATH, P);

        P.setTextSize(cs * 0.058f);
        P.setTypeface(BOLD);
        P.setColor(0xFF17181A);
        String title = nz(cfg.project).trim();
        if (title.isEmpty()) title = "执勤记录";
        // 黄头右侧一枚盾牌：执勤的语义一眼就出来，标题限宽给它让位
        glyphShield(c, r.right - cs * 0.048f, r.top + headH / 2f, cs * 0.026f, 0xFF17181A);
        c.drawText(ell(P, title, r.width() - cs * 0.12f), r.left + cs * 0.03f,
                r.top + headH / 2f + cs * 0.021f, P);

        float x = r.left + cs * 0.03f;
        float y = r.top + headH + cs * 0.012f;
        P.setTypeface(NORMAL);
        P.setTextSize(cs * 0.052f);
        P.setColor(Color.WHITE);
        // 施工内容为空就空着，别拿「施工区域」冒充，否则照片上印的和台账里填的不是一回事
        String l1 = cfg.rowShown(WmConfig.ID_CONTENT) ? nz(cfg.content).trim() : "";
        y += (P.descent() - P.ascent());
        c.drawText(ell(P, l1, r.width() - cs * 0.06f), x, y, P);
        y += cs * 0.052f * 0.75f;
        // 这一行以前没做省略：卡片拉窄（宽度比 0.10 左右）时日期时间会直接画到卡片外面
        c.drawText(ell(P, (tDate + " " + tTime).trim(), r.width() - cs * 0.06f), x,
                y + P.descent() * 1.1f, P);
        if (hasLocLine(cfg)) {
            y += cs * 0.052f * 1.75f;
            c.drawText(ell(P, nz(cfg.loc), r.width() - cs * 0.06f), x,
                    y + P.descent() * 1.1f, P);
        }
    }

    /** 秒表：等宽数字 + 竖线 + 内容/地点 */
    private static void stopwatch(Canvas c, RectF r, float cs, WmConfig cfg) {
        P.setStyle(Paint.Style.FILL);
        P.setColor(curPrim);
        c.drawRoundRect(r, cs * 0.016f, cs * 0.016f, P);

        float x = r.left + cs * 0.03f;
        float y = r.top + cs * 0.018f;
        P.setColor(Color.WHITE);
        P.setTypeface(Typeface.MONOSPACE);
        P.setTextSize(cs * 0.10f);
        y += (P.descent() - P.ascent());
        c.drawText(tTimeSec, x, y, P);

        // 右上角一枚秒表角标，跟左侧大时间呼应
        glyphStopwatch(c, r.right - cs * 0.048f, r.top + cs * 0.052f, cs * 0.028f, curAcc);
        // 同样只陪大时间这一行：整卡高的竖线会把下面的内容和时间地点劈成两半
        P.setColor(curAcc);
        float dx2 = x + P.measureText(tTimeSec) + cs * 0.014f;
        R.set(dx2, r.top + cs * 0.035f, dx2 + cs * 0.006f, y - cs * 0.006f);
        c.drawRect(R, P);

        P.setTypeface(NORMAL);
        P.setTextSize(cs * 0.048f);
        P.setColor(curAcc);
        y += cs * 0.05f * 0.7f;
        String l1 = cfg.rowShown(WmConfig.ID_CONTENT) ? nz(cfg.content).trim() : "";
        c.drawText(ell(P, l1, r.width() - cs * 0.08f), x, y + P.descent() * 1.1f, P);
        y += cs * 0.05f * 1.8f;
        P.setColor(Color.WHITE);
        String l3 = (tDate + " " + (cfg.rowShown(WmConfig.ID_LOC) ? nz(cfg.loc) : "")).trim();
        c.drawText(ell(P, l3, r.width() - cs * 0.06f), x,
                y + P.descent() * 1.1f, P);
    }
}
