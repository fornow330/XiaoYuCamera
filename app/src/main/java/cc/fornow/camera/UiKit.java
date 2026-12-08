package cc.fornow.camera;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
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

    public static void padDp(Context c, View v, float l, float t, float r, float b) {
        v.setPadding(dpi(c, l), dpi(c, t), dpi(c, r), dpi(c, b));
    }

    public static void margin(ViewGroup.LayoutParams lp, Context c, float l, float t, float r, float b) {
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ((ViewGroup.MarginLayoutParams) lp).setMargins(dpi(c, l), dpi(c, t), dpi(c, r), dpi(c, b));
        }
    }

    public static View divider(Context c, int color) {
        View v = new View(c);
        v.setBackgroundColor(color);
        v.setLayoutParams(new LinearLayout.LayoutParams(MATCH, Math.max(1, dpi(c, 0.6f))));
        return v;
    }

    public static View spacer(Context c, float h) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(MATCH, dpi(c, h)));
        return v;
    }

    public static TextView chevron(Context c) {
        TextView t = text(c, "›", 18, 0xFFC7CDD5, false);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    public static int blend(int base, int alpha) {
        return Color.argb(Math.round(255 * alpha), Color.red(base), Color.green(base), Color.blue(base));
    }
}