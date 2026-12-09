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
        TextView t = text(c, "›", 18, 0xFFC7CDD5, false);
        t.setGravity(Gravity.CENTER);
        return t;
    }

}