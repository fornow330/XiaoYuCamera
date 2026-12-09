package cc.fornow.camera;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** 快门按钮：白圆环 + 内实心圆 */
public class ShutterButton extends View {

    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean pressed = false;
    private boolean enabledState = true;

    /** 长按连拍：按住超过 420ms 开始连续拍，松手结束 */
    public interface OnHold {
        void onHoldStart();
        void onHoldEnd();
    }

    private OnHold hold;
    private boolean holdFired = false;
    private final Runnable holdTrigger = () -> {
        if (!enabledState) return;
        holdFired = true;
        if (hold != null) hold.onHoldStart();
    };

    public void setOnHold(OnHold h) {
        hold = h;
    }

    public ShutterButton(Context c) {
        super(c);
        ring.setStyle(Paint.Style.STROKE);
        ring.setColor(0xFFFFFFFF);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFFFFFFFF);
        setClickable(true);
    }

    public void setBtnEnabled(boolean e) {
        enabledState = e;
        invalidate();
    }

    /** 当前是否允许拍照（音量键、定时拍照要据此避免重入） */
    public boolean btnEnabled() {
        return enabledState;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = true;
                holdFired = false;
                invalidate();
                removeCallbacks(holdTrigger);
                postDelayed(holdTrigger, 420);
                return true;
            case MotionEvent.ACTION_MOVE:
                // 手指滑出按钮就不再算长按
                if (!holdFired && (e.getX() < 0 || e.getY() < 0
                        || e.getX() > getWidth() || e.getY() > getHeight())) {
                    removeCallbacks(holdTrigger);
                    pressed = false;
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                pressed = false;
                invalidate();
                removeCallbacks(holdTrigger);
                if (holdFired) {
                    holdFired = false;
                    if (hold != null) hold.onHoldEnd();
                    return true;      // 长按已经拍过，抬手别再补一张
                }
                performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                pressed = false;
                invalidate();
                removeCallbacks(holdTrigger);
                if (holdFired) {
                    holdFired = false;
                    if (hold != null) hold.onHoldEnd();
                }
                return true;
        }
        return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float r = Math.min(w, h) / 2f - UiKit.dp(getContext(), 2);
        ring.setStrokeWidth(UiKit.dp(getContext(), 3.4f));
        ring.setColor(enabledState ? 0xFFFFFFFF : 0x66FFFFFF);
        canvas.drawCircle(cx, cy, r - ring.getStrokeWidth() / 2f, ring);

        float innerR = (r - ring.getStrokeWidth() * 2.4f) * (pressed ? 0.82f : 1f);
        fill.setColor(enabledState ? (pressed ? 0xFFD8D8D8 : 0xFFFFFFFF) : 0x66FFFFFF);
        RectF rf = new RectF(cx - innerR, cy - innerR, cx + innerR, cy + innerR);
        canvas.drawCircle(cx, cy, innerR, fill);
    }
}