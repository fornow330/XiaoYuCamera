package cc.fornow.camera;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** 快门按钮：白圆环 + 内实心圆 */
@android.annotation.SuppressLint("ClickableViewAccessibility")
public class ShutterButton extends View {

    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** onDraw 里复用的矩形，别每帧 new */
    private final RectF buf = new RectF();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean pressed = false;
    private boolean enabledState = true;
    /** 录像模式：外环不变，内部是红点；录制中内部变成红色方块 */
    private boolean recMode = false;
    private boolean recording = false;

    /** 长按连拍：按住超过 420ms 开始连续拍，松手结束 */
    public interface OnHold {
        void onHoldStart();
        void onHoldEnd();
    }

    /** dp 换算每帧都要用，构造时算一次就行，省得 onDraw 里反复查 resources */
    private final float dp2, dp34;

    private OnHold hold;
    private boolean holdFired = false;
    /** 手指从按钮上滑出去：这一下算取消，抬手不能再补拍一张 */
    private boolean canceled = false;
    private final Runnable holdTrigger = () -> {
        if (!enabledState || recMode) return;
        holdFired = true;
        if (hold != null) hold.onHoldStart();
    };

    public void setOnHold(OnHold h) {
        hold = h;
    }

    public ShutterButton(Context c) {
        super(c);
        dp2 = UiKit.dp(c, 2);
        dp34 = UiKit.dp(c, 3.4f);
        ring.setStyle(Paint.Style.STROKE);
        ring.setColor(0xFFFFFFFF);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFFFFFFFF);
        setClickable(true);
    }

    /** 切录像模式 / 开录、停录后都要调一次 */
    public void setRecMode(boolean mode, boolean recording) {
        this.recMode = mode;
        this.recording = recording;
        invalidate();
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
        int act = e.getActionMasked();
        // 按钮画成灰的（保存中 / 拼图中 / 这一张没应答的 6 秒保护期）时不再响应新的按下。
        // 但只拦 ACTION_DOWN：按下之后才变灰的那一下，抬手/取消必须照常走完清理。
        // 以前这里整段 return false，抬手事件被吞掉，pressed 和 holdFired 都留着复位不了，
        // 长按连拍就再也收不住（burstHeld 一直真，每 850ms 继续拍）；快门也会一直画成按下态
        if (!enabledState && act == MotionEvent.ACTION_DOWN) return false;
        switch (act) {
            case MotionEvent.ACTION_DOWN:
                pressed = true;
                holdFired = false;
                canceled = false;
                invalidate();
                removeCallbacks(holdTrigger);
                postDelayed(holdTrigger, 420);
                return true;
            case MotionEvent.ACTION_MOVE:
                // 手指滑出按钮就不再算长按
                if (!holdFired && (e.getX() < 0 || e.getY() < 0
                        || e.getX() > getWidth() || e.getY() > getHeight())) {
                    // 滑出去等于放弃这一下：以前只是不连拍，抬手照样按「点一下」拍了一张，
                    // 本来想取消的手势反而多出一张照片
                    removeCallbacks(holdTrigger);
                    pressed = false;
                    canceled = true;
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
                if (canceled) {
                    canceled = false;
                    return true;      // 已经滑出去了，这一下作废
                }
                // 抬手时按钮已经变灰（这张还在存/拼图/6 秒保护期）：只做上面的状态清理，
                // 不再补拍一张，不然灰按钮照样能出片
                if (!enabledState) return true;
                performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                pressed = false;
                canceled = false;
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
    protected void onDetachedFromWindow() {
        // 按钮被移除（重建界面、退到后台）时长按计时器还挂着，
        // 到点会在别处触发连拍；这里一并撤掉并把按下态复位
        removeCallbacks(holdTrigger);
        pressed = false;
        holdFired = false;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float r = Math.min(w, h) / 2f - dp2;
        ring.setStrokeWidth(dp34);
        ring.setColor(enabledState ? 0xFFFFFFFF : 0x66FFFFFF);
        canvas.drawCircle(cx, cy, r - ring.getStrokeWidth() / 2f, ring);

        float innerR = (r - ring.getStrokeWidth() * 2.4f) * (pressed ? 0.82f : 1f);

        if (recMode) {
            // 录像：内部红点，开录后变成红方块（方块略小于圆，留一圈白环）
            int red = enabledState ? 0xFFE60012 : 0x66E60012;
            fill.setColor(red);
            if (recording) {
                float half = innerR * 0.62f;
                buf.set(cx - half, cy - half, cx + half, cy + half);
                canvas.drawRoundRect(buf, half * 0.16f, half * 0.16f, fill);
            } else {
                canvas.drawCircle(cx, cy, innerR, fill);
            }
            return;
        }

        fill.setColor(enabledState ? (pressed ? 0xFFD8D8D8 : 0xFFFFFFFF) : 0x66FFFFFF);
        canvas.drawCircle(cx, cy, innerR, fill);
    }
}