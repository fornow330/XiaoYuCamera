package cc.fornow.camera;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

public class UiKit {

    public static final int BG = 0xFF101418;
    public static final int PANEL = 0xFF191E25;
    public static final int PANEL2 = 0xFF212831;
    public static final int LINE = 0xFF2C3540;
    public static final int TEXT = 0xFFEDF1F5;
    public static final int SUB = 0xFF8E9AA8;
    public static final int ACCENT = 0xFFFFB300;
    public static final int BLUE = 0xFF2E7BE6;
    public static final int GREEN = 0xFF34C759;

    /* ===== 跟随系统深色模式：下面这些是「取色方法」，不是常量 =====
       界面在 build 时逐次调用，系统切深色后重建页面即生效。 */
    private static volatile boolean night;

    /** 每次页面创建时同步一次系统深色状态 */
    public static void syncTheme(Context c) {
        if (c == null) return;
        int mode = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        night = mode == Configuration.UI_MODE_NIGHT_YES;
    }

    public static boolean isNight() { return night; }

    /** 页面底色 */
    public static int pageBg() { return night ? 0xFF12161B : 0xFFFFFFFF; }
    /** 卡片/行底色 */
    public static int cardBg() { return night ? 0xFF191E25 : 0xFFFFFFFF; }
    /** 斑马纹隔行底色 */
    public static int rowAlt() { return night ? 0xFF1A2027 : 0xFFFAFBFC; }
    /** 正文色 */
    public static int fg() { return night ? 0xFFEDF1F5 : 0xFF17181A; }
    /** 次要文字/提示色 */
    public static int fgSub() { return night ? 0xFF97A3B2 : 0xFF8A919E; }
    /** 分隔线/描边 */
    public static int divider() { return night ? 0xFF2C3540 : 0xFFEDEFF2; }
    /** 浅底小块（筛选项、标签底） */
    public static int chipBg() { return night ? 0xFF212831 : 0xFFF2F4F7; }
    /** 选中态浅蓝底 */
    public static int chipSelBg() { return night ? 0xFF22344D : 0xFFE8F0FF; }
    /** 可点击链接蓝 */
    public static int link() { return night ? 0xFF6FB0FF : 0xFF1677FF; }

    /** 危险/警示红（删除按钮、有问题的记录）：深色底上要提亮一档，
     *  直接用浅色那支 #E8453C 压在 #191E25 上发暗、读不清 */
    public static int danger() { return night ? 0xFFFF7369 : 0xFFE8453C; }

    /** 提示文字色：深色底用白字，浅色底用深字 */
    public static int hintFg() { return night ? 0xFFFFFFFF : 0xFF14171B; }

    /** 提示文字描边阴影，保证压在照片上也看得清 */
    public static int hintShadow() { return night ? 0xCC000000 : 0x99FFFFFF; }

    /**
     * 今天往前推 daysAgo 天那一天的 0 点（daysAgo 传负数就是往后推几天）。
     * 以前各处都是「今天 0 点 - 24 小时」凑昨天/近 7 天：设备时区带夏令时（或手动改过时区）时，
     * 那一天不一定是 24 小时，减出来的区间会少一小时或多一小时，零点前后的记录就漏出/多进一天。
     * 按日历回退整天的天数，跨时区调整也不会错。
     */
    public static long dayStart(int daysAgo) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        if (daysAgo != 0) c.add(java.util.Calendar.DAY_OF_YEAR, -daysAgo);
        return c.getTimeInMillis();
    }

    /**
     * 项目名 → 相簿子目录名。照片和视频都按这个名字分子目录，
     * 以前这段逻辑在 MainActivity 和 VideoWatermark 各写了一份，两边的过滤正则、
     * 括号截断和「按码点截 14 字」都得手工保持同步，改一处漏一处就会出现
     * 照片进「A 项目」、视频进「A 项」两个目录的情况。现在只留这一处。
     */
    public static String albumDirName(String project, int maxCodePoints) {
        String p = project == null ? "" : project;
        int cut = p.indexOf('\uFF08');    // 全角左括号「（」
        if (cut < 0) cut = p.indexOf('(');
        String s = cut > 0 ? p.substring(0, cut) : p;
        // 非法文件名字符与换行/制表符都要去掉：目录名里夹换行，相簿那一条看着就是空白
        s = s.replaceAll("[\\/:*?\"<>|\\r\\n\\t]", "").trim();
        // 按码点截断：直接 substring 会把 emoji 这类代理对劈成半个字符，目录名变乱码
        if (s.codePointCount(0, s.length()) > maxCodePoints) {
            s = s.substring(0, s.offsetByCodePoints(0, maxCodePoints));
        }
        return s;
    }

    public static float dp(Context c, float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    public static int dpi(Context c, float v) {
        return Math.round(dp(c, v));
    }

    public static GradientDrawable round(int color, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    public static GradientDrawable round(int color, float radiusPx, int strokeColor, float strokePx) {
        GradientDrawable g = round(color, radiusPx);
        g.setStroke(Math.max(1, Math.round(strokePx)), strokeColor);
        return g;
    }

    public static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        return t;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lp(int w, int h, int weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    public static int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    public static int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    public static void pad(View v, int l, int t, int r, int b) {
        v.setPadding(l, t, r, b);
    }

    /** 输入框失去焦点就收键盘，避免挡住下面的行 */
    public static void hideImeOnBlur(final View v) {
        if (v == null) return;
        v.setOnFocusChangeListener((view, hasFocus) -> {
            if (!hasFocus) hideIme(view);
        });
    }

    public static void hideIme(View v) {
        try {
            InputMethodManager imm = (InputMethodManager)
                    v.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        } catch (Throwable ignored) {
        }
    }

    public static TextView chevron(Context c) {
        // 以前写死 0xFFC7CDD5：浅色模式下这个灰贴在白底上几乎看不见，
        // 深色模式下又比正文淡太多。跟随主/次文字色，深浅两套都清楚
        TextView t = text(c, "›", 18, fgSub(), false);
        t.setGravity(Gravity.CENTER);
        return t;
    }


    /** 全 App 统一提示：主界面走顶部透明提示，其它页面退回系统 Toast */
    public static void hint(android.content.Context ctx, String msg) {
        if (msg == null || msg.isEmpty()) return;
        if (ctx instanceof MainActivity) {
            ((MainActivity) ctx).showHint(msg);
            return;
        }
        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show();
    }

    /** 顶部居中透明提示条（相册、台账这类二级页面用），返回可复用的 TextView */
    public static TextView topHint(android.app.Activity a, android.view.ViewGroup host) {
        TextView t = text(a, "", 14, hintFg(), true);
        t.setGravity(Gravity.CENTER);
        float den = a.getResources().getDisplayMetrics().density;
        t.setPadding((int) (14 * den), (int) (6 * den), (int) (14 * den), (int) (6 * den));
        t.setBackground(null);
        t.setShadowLayer(3 * den, 0, den, hintShadow());
        t.setVisibility(View.GONE);
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = (int) (10 * den);
        host.addView(t, lp);
        return t;
    }

    /** 异常转给用户看的一句话：绝不让「xxx失败：null」这种看着像程序坏了的提示露出来 */
    public static String err(Throwable t) {
        if (t == null) return "未知错误";
        String m = t.getMessage();
        return m == null || m.trim().isEmpty() ? t.getClass().getSimpleName() : m.trim();
    }
}
