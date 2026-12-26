package cc.fornow.camera;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** 样式列表里的版式小样：只画色块与文字条，用来一眼区分模板 */
@android.annotation.SuppressLint("ViewConstructor")
public class MiniPreview extends View {

    private final String template;
    private final int prim;
    private final int acc;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    /** 小样内容区（独立于 r，不能是同一个对象） */
    private final RectF box = new RectF();

    public MiniPreview(Context c, String template) {
        this(c, template, null);
    }

    /** 小样按该样式的主色/强调色来画，跟实物配色一致 */
    public MiniPreview(Context c, String template, WmConfig cfg) {
        super(c);
        String tpl = template == null ? WmConfig.TPL_ENGINEERING : template;
        this.template = tpl;
        // 小样一律按不透明画：主色带 alpha（工程蓝本来就是 0xF0），用户再调了「卡底浓度」
        // 之后小样会越来越淡，在浅灰底上看着像样式被改坏了
        int prim = cfg == null ? WmPalette.defaultPrimary(tpl) : WmPalette.primary(cfg);
        int acc = cfg == null ? WmPalette.defaultAccent(tpl) : WmPalette.accent(cfg);
        this.prim = ink(0xFF000000 | (prim & 0x00FFFFFF));
        this.acc = 0xFF000000 | (acc & 0x00FFFFFF);
    }

    /** 主色太浅（比如极简的白）时换深灰，否则小样整块发白看不清 */
    private static int ink(int c) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        float lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f;
        return lum > 0.72f ? 0xFF3A3F47 : c;
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFF2F4F7);
        r.set(0, 0, w, h);
        c.drawRoundRect(r, h * 0.12f, h * 0.12f, p);

        float m = h * 0.10f;
        // box 必须是独立于 r 的另一块矩形：以前写成「RectF box = r」，两个名字指同一个对象，
        // 后面每画一条就 r.set(...)，box 的边界跟着变，小样越画越歪。现在是成员矩形，onDraw 里零分配。
        box.set(m, m, w - m, h - m);
        String t = template;

        if (WmConfig.TPL_CLOCK.equals(t)) {
            p.setColor(prim);
            c.drawRoundRect(box, h * 0.08f, h * 0.08f, p);
            p.setColor(Color.WHITE);
            r.set(box.left + h * 0.08f, box.top + h * 0.10f, box.left + box.width() * 0.55f, box.top + h * 0.32f);
            c.drawRect(r, p);
            p.setColor(acc);
            r.set(box.left + box.width() * 0.60f, box.top + h * 0.12f,
                    box.left + box.width() * 0.62f, box.bottom - h * 0.12f);
            c.drawRect(r, p);
            p.setColor(0xFFB9BFC8);
            r.set(box.left + h * 0.08f, box.bottom - h * 0.30f, box.right - h * 0.10f, box.bottom - h * 0.24f);
            c.drawRect(r, p);
            r.set(box.left + h * 0.08f, box.bottom - h * 0.20f, box.left + box.width() * 0.62f, box.bottom - h * 0.14f);
            c.drawRect(r, p);
        } else if (WmConfig.TPL_ATTENDANCE.equals(t)) {
            p.setColor(prim);
            c.drawRoundRect(box, h * 0.08f, h * 0.08f, p);
            p.setColor(Color.WHITE);
            r.set(box.left + h * 0.08f, box.top + h * 0.10f, box.left + box.width() * 0.50f, box.top + h * 0.28f);
            c.drawRect(r, p);
            p.setColor(acc);
            r.set(box.right - box.width() * 0.26f, box.top + h * 0.10f,
                    box.right - h * 0.06f, box.top + h * 0.22f);
            c.drawRoundRect(r, h * 0.04f, h * 0.04f, p);
            p.setColor(0xFF8C929C);
            r.set(box.left + h * 0.08f, box.top + h * 0.36f, box.right - h * 0.10f, box.top + h * 0.42f);
            c.drawRect(r, p);
            r.set(box.left + h * 0.08f, box.top + h * 0.48f, box.left + box.width() * 0.70f, box.top + h * 0.54f);
            c.drawRect(r, p);
        } else if (WmConfig.TPL_CUSTOM.equals(t)) {
            p.setColor(prim);
            c.drawRoundRect(box, h * 0.08f, h * 0.08f, p);
            p.setColor(acc);
            r.set(box.left + h * 0.06f, box.top + h * 0.10f, box.left + h * 0.085f, box.bottom - h * 0.10f);
            c.drawRect(r, p);
            p.setColor(Color.WHITE);
            r.set(box.left + h * 0.16f, box.top + h * 0.14f, box.left + box.width() * 0.80f, box.top + h * 0.34f);
            c.drawRect(r, p);
            p.setColor(0xFF9FA6B0);
            r.set(box.left + h * 0.16f, box.top + h * 0.44f, box.right - h * 0.10f, box.top + h * 0.52f);
            c.drawRect(r, p);
            r.set(box.left + h * 0.16f, box.top + h * 0.60f, box.left + box.width() * 0.68f, box.top + h * 0.68f);
            c.drawRect(r, p);
        } else if (WmConfig.TPL_DUTY.equals(t)) {
            p.setColor(prim);
            c.drawRoundRect(box, h * 0.08f, h * 0.08f, p);
            p.setColor(acc);
            r.set(box.left, box.top, box.right, box.top + h * 0.26f);
            c.drawRoundRect(r, h * 0.08f, h * 0.08f, p);
            p.setColor(Color.WHITE);
            r.set(box.left + h * 0.08f, box.top + h * 0.38f, box.right - h * 0.10f, box.top + h * 0.46f);
            c.drawRect(r, p);
            r.set(box.left + h * 0.08f, box.top + h * 0.54f, box.left + box.width() * 0.72f, box.top + h * 0.62f);
            c.drawRect(r, p);
            r.set(box.left + h * 0.08f, box.top + h * 0.70f, box.left + box.width() * 0.60f, box.top + h * 0.78f);
            c.drawRect(r, p);
        } else if (WmConfig.TPL_STOPWATCH.equals(t)) {
            p.setColor(prim);
            c.drawRoundRect(box, h * 0.08f, h * 0.08f, p);
            p.setColor(Color.WHITE);
            r.set(box.left + h * 0.08f, box.top + h * 0.10f, box.left + box.width() * 0.56f, box.top + h * 0.30f);
            c.drawRect(r, p);
            p.setColor(acc);
            r.set(box.left + box.width() * 0.60f, box.top + h * 0.08f,
                    box.left + box.width() * 0.62f, box.bottom - h * 0.08f);
            c.drawRect(r, p);
            p.setColor(acc);
            r.set(box.left + h * 0.08f, box.top + h * 0.42f, box.left + box.width() * 0.66f, box.top + h * 0.50f);
            c.drawRect(r, p);
            p.setColor(0xFFC9CED6);
            r.set(box.left + h * 0.08f, box.top + h * 0.60f, box.left + box.width() * 0.72f, box.top + h * 0.68f);
            c.drawRect(r, p);
        } else if (WmConfig.TPL_BANNER.equals(t)) {
            p.setColor(Color.WHITE);
            c.drawRoundRect(box, h * 0.06f, h * 0.06f, p);
            p.setColor(prim);
            r.set(box.left, box.top, box.left + box.width() * 0.32f, box.bottom);
            c.drawRoundRect(r, h * 0.06f, h * 0.06f, p);
            p.setColor(0xFFC9CED6);
            r.set(box.left + box.width() * 0.38f, box.top + h * 0.26f, box.right - h * 0.08f, box.top + h * 0.42f);
            c.drawRect(r, p);
            r.set(box.left + box.width() * 0.38f, box.top + h * 0.54f, box.left + box.width() * 0.80f, box.top + h * 0.68f);
            c.drawRect(r, p);
        } else if (WmConfig.TPL_MINIMAL.equals(t)) {
            p.setColor(prim);
            c.drawRoundRect(box, h * 0.06f, h * 0.06f, p);
            p.setColor(Color.WHITE);
            r.set(box.left + h * 0.08f, box.top + h * 0.22f, box.left + box.width() * 0.62f, box.top + h * 0.48f);
            c.drawRect(r, p);
            p.setColor(0xFFCFD3DA);
            r.set(box.left + h * 0.08f, box.top + h * 0.58f, box.right - h * 0.10f, box.top + h * 0.72f);
            c.drawRect(r, p);
        } else if (WmConfig.TPL_BADGE.equals(t)) {
            p.setColor(prim);
            c.drawRoundRect(box, h * 0.08f, h * 0.08f, p);
            p.setColor(acc);
            c.drawCircle(box.left + h * 0.22f, box.centerY(), h * 0.16f, p);
            p.setColor(Color.WHITE);
            r.set(box.left + h * 0.44f, box.top + h * 0.28f, box.right - h * 0.10f, box.top + h * 0.46f);
            c.drawRect(r, p);
            p.setColor(0xFFB7BDC7);
            r.set(box.left + h * 0.44f, box.top + h * 0.56f, box.left + box.width() * 0.78f, box.top + h * 0.70f);
            c.drawRect(r, p);
        } else if (WmConfig.TPL_DUO.equals(t)) {
            p.setColor(prim);
            r.set(box.left, box.top, box.right, box.top + box.height() * 0.48f);
            c.drawRoundRect(r, h * 0.06f, h * 0.06f, p);
            p.setColor(acc);
            r.set(box.left, box.top + box.height() * 0.48f, box.right, box.bottom);
            c.drawRoundRect(r, h * 0.06f, h * 0.06f, p);
            p.setColor(Color.WHITE);
            r.set(box.left + h * 0.08f, box.top + h * 0.14f, box.right - h * 0.10f, box.top + h * 0.26f);
            c.drawRect(r, p);
            p.setColor(0xFF4A4636);
            r.set(box.left + h * 0.08f, box.top + box.height() * 0.62f, box.right - h * 0.14f, box.top + box.height() * 0.72f);
            c.drawRect(r, p);
        } else {
            p.setColor(0xFFFFFFFF);
            c.drawRoundRect(box, h * 0.06f, h * 0.06f, p);
            p.setColor(prim);
            r.set(box.left, box.top, box.right, box.top + h * 0.22f);
            c.drawRoundRect(r, h * 0.06f, h * 0.06f, p);
            p.setColor(0xFFE9EBEE);
            r.set(box.left, box.top + h * 0.26f, box.right, box.bottom - h * 0.16f);
            c.drawRect(r, p);
            p.setColor(0xFFB7BCC4);
            for (int i = 0; i < 3; i++) {
                r.set(box.left + h * 0.08f, box.top + h * 0.30f + i * h * 0.13f,
                        box.left + box.width() * 0.72f, box.top + h * 0.34f + i * h * 0.13f);
                c.drawRect(r, p);
            }
            p.setColor(prim);
            r.set(box.left, box.bottom - h * 0.14f, box.right, box.bottom);
            c.drawRoundRect(r, h * 0.06f, h * 0.06f, p);
        }
    }

    /** 版式的中文名 */
    public static String label(String template) {
        if (template == null) return "工程卡";
        switch (template) {
            case WmConfig.TPL_CLOCK: return "时间地点";
            case WmConfig.TPL_ATTENDANCE: return "考勤";
            case WmConfig.TPL_CUSTOM: return "自定义";
            case WmConfig.TPL_DUTY: return "执勤";
            case WmConfig.TPL_STOPWATCH: return "秒表";
            case WmConfig.TPL_BANNER: return "横版条";
            case WmConfig.TPL_MINIMAL: return "极简";
            case WmConfig.TPL_BADGE: return "徽章";
            case WmConfig.TPL_DUO: return "双色块";
            default: return "工程卡";
        }
    }
}
