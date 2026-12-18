package cc.fornow.camera;

import android.content.Context;
import android.graphics.Canvas;
import android.os.Handler;
import android.os.Looper;
import android.graphics.RectF;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 拍照取景时的实时水印层：每 500ms 刷新一次时间，可拖动/缩放 */
public class WatermarkView extends WmLayerView {

    /** 拍照页面用实时时间；加水印预览页传入照片本身的拍摄时间 */
    public Date fixedTime = null;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat fmt = new SimpleDateFormat("yyyy.MM.dd HH:mm:ss", Locale.US);
    private String lastTickText = "";
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            // 只有秒数真的变了才重绘，一秒一次，不再每 500ms 白刷一遍
            String now = timeText();
            if (!now.equals(lastTickText)) {
                lastTickText = now;
                invalidate();
            }
            h.postDelayed(this, 500);
        }
    };

    public WatermarkView(Context c) {
        super(c);
    }

    private String timeTextCache;
    private long timeTextStamp = Long.MIN_VALUE;

    @Override
    protected String timeText() {
        long stamp = fixedTime != null ? fixedTime.getTime() : System.currentTimeMillis() / 1000L;
        if (timeTextCache != null && stamp == timeTextStamp) return timeTextCache;
        timeTextStamp = stamp;
        timeTextCache = fmt.format(fixedTime != null ? fixedTime : new Date());
        return timeTextCache;
    }

    @Override
    protected RectF imageRect() {
        imgBuf.set(0, 0, lw(), lh());
        return imgBuf;
    }

    @Override
    protected void drawContent(Canvas canvas) {
        if (cfg == null) return;
        // 取景框不该出现校验码：cfg 里那串是上一张照片存盘时算的，画面和时间都换了，
        // 印在取景上等于给现场看一串对不上的码。真拍照时才按新画面重算（存盘走 snap 副本）
        String keep = cfg.verifyCode;
        cfg.verifyCode = null;
        try {
            Watermark.draw(canvas, lw(), lh(), cfg, logo, timeText());
        } finally {
            cfg.verifyCode = keep;
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        syncTick();
    }

    @Override
    protected void onDetachedFromWindow() {
        h.removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(android.view.View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        syncTick();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        syncTick();
    }

    /** 只有真正显示时才跑 500ms 刷新的循环，切到别的页面就停，省电 */
    private void syncTick() {
        h.removeCallbacks(tick);
        if (isShown()) h.postDelayed(tick, 500);
    }
}
