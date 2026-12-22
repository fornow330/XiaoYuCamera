package cc.fornow.camera;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** 点按对焦时的一圈方框：出现 → 轻微收缩 → 淡出 */
public class FocusRing extends View {

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private float cx, cy, side;
    private float alpha = 1f;
    private ValueAnimator anim;

    public FocusRing(Context c) {
        super(c);
    }

    /** 在 (x,y) 处闪一下焦点框 */
    public void flash(float x, float y) {
        cx = x;
        cy = y;
        side = UiKit.dp(getContext(), 64);
        if (anim != null) anim.cancel();
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(900);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            // 前 35% 从 1.35 收到 1.0，之后维持并淡出
            float grow = t < 0.35f ? 1.35f - 0.35f * (t / 0.35f) : 1f;
            side = UiKit.dp(getContext(), 64) * grow;
            alpha = t < 0.6f ? 1f : 1f - (t - 0.6f) / 0.4f;
            invalidate();
        });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator a) {
                alpha = 0f;
                invalidate();
            }
        });
        anim.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        // 页面被移除（切页、重建界面）时动画还挂着：它会继续每帧 invalidate 这个已经不在屏幕上的
        // View，直到 900ms 跑完，期间一直握着 Activity 的引用
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas c) {
        if (alpha <= 0.01f) return;
        float half = side / 2f;
        r.set(cx - half, cy - half, cx + half, cy + half);
        int a = (int) (255 * Math.max(0f, Math.min(1f, alpha)));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(UiKit.dp(getContext(), 1.2f));
        p.setColor(Color.argb(a, 255, 210, 60));
        c.drawRect(r, p);
        // 四个角加粗一点，看得清
        p.setStrokeWidth(UiKit.dp(getContext(), 2.6f));
        float arm = side * 0.22f;
        float l = r.left, t = r.top, rr = r.right, b = r.bottom;
        c.drawLine(l, t, l + arm, t, p);
        c.drawLine(l, t, l, t + arm, p);
        c.drawLine(rr, t, rr - arm, t, p);
        c.drawLine(rr, t, rr, t + arm, p);
        c.drawLine(l, b, l + arm, b, p);
        c.drawLine(l, b, l, b - arm, p);
        c.drawLine(rr, b, rr - arm, b, p);
        c.drawLine(rr, b, rr, b - arm, p);
    }
}
