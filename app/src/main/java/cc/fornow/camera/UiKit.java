package cc.fornow.camera;

import android.content.Context;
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