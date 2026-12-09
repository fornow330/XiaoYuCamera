package cc.fornow.camera;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;

/** 加水印预览：图片等比居中显示 + 水印烧在图片区域内（所见即所得，可拖动/缩放） */
public class PhotoPreviewView extends WmLayerView {

    public Bitmap bmp;
    public java.util.Date time;

    private final RectF dst = new RectF();
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private Bitmap preview;

    public PhotoPreviewView(Context c) {
        super(c);
        setBackgroundColor(0xFF000000);
    }

    /**
     * 手动纠正方向：0 左转 90、1 右转 90、2 水平翻转、3 垂直翻转。
     * 有些机型写进 EXIF 的方向是错的（尤其竖拍带镜像标记的），这里给用户一条纠正的路。
     */
    public void transform(int kind) {
        if (bmp == null) return;
        android.graphics.Matrix m = new android.graphics.Matrix();
        switch (kind) {
            case 0: m.setRotate(-90); break;
            case 1: m.setRotate(90); break;
            case 2: m.setScale(-1, 1); break;
            case 3: m.setScale(1, -1); break;
            default: return;
        }
        try {
            Bitmap out = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (out == bmp) return;
            Bitmap old = bmp;
            setBmp(out);
            if (old != null && !old.isRecycled()) old.recycle();
        } catch (Throwable ignored) {
        }
    }

    /** 换照片：释放旧预览缓存 */
    public void setBmp(Bitmap b) {
        if (preview != null) {
            preview.recycle();
            preview = null;
        }
        bmp = b;
        invalidate();
    }

    @Override
    public void clearSelection() {
        super.clearSelection();
    }

    private void computeDst() {
        if (bmp == null || lw() == 0 || lh() == 0) return;
        float vw = lw(), vh = lh();
        float iw = bmp.getWidth(), ih = bmp.getHeight();
        float scale = Math.min(vw / iw, vh / ih);
        float w = iw * scale, h = ih * scale;
        dst.set((vw - w) / 2f, (vh - h) / 2f, (vw + w) / 2f, (vh + h) / 2f);
    }

    /** 给标注层换算坐标用 */
    public RectF visibleImageRect() { return imageRect(); }

    @Override
    protected RectF imageRect() {
        computeDst();
        imgBuf.set(dst);
        return imgBuf;
    }

    @Override
    protected String timeText() {
        return new java.text.SimpleDateFormat("yyyy.MM.dd HH:mm:ss", java.util.Locale.US)
                .format(time != null ? time : new java.util.Date());
    }

    /** 按视图大小预缩放一张预览位图，拖动水印时不必每帧重采样原图（大图明显省 GPU） */
    private void ensurePreview() {
        if (bmp == null) return;
        int vw = lw(), vh = lh();
        if (vw <= 0 || vh <= 0) return;
        float scale = Math.min((float) vw / bmp.getWidth(), (float) vh / bmp.getHeight());
        int pw = Math.max(1, Math.round(bmp.getWidth() * scale));
        int ph = Math.max(1, Math.round(bmp.getHeight() * scale));
        if (preview != null && preview.getWidth() == pw && preview.getHeight() == ph) return;
        if (preview != null) preview.recycle();
        try {
            preview = Bitmap.createScaledBitmap(bmp, pw, ph, true);
        } catch (Throwable t) {
            preview = null;
        }
    }

    @Override
    protected void drawContent(Canvas canvas) {
        canvas.drawColor(Color.BLACK);
        if (bmp == null) return;
        computeDst();
        ensurePreview();
        Bitmap draw = (preview != null && !preview.isRecycled()) ? preview : bmp;
        canvas.drawBitmap(draw, null, dst, p);
        if (cfg != null) {
            canvas.save();
            canvas.translate(dst.left, dst.top);
            canvas.clipRect(0, 0, dst.width(), dst.height());
            Watermark.draw(canvas, dst.width(), dst.height(), cfg, logo, timeText());
            canvas.restore();
        }
    }

    /** 水印卡片在当前 View 坐标系里的矩形，用于点击命中与高亮 */
    public RectF cardRect() {
        if (bmp == null || cfg == null) return new RectF();
        computeDst();
        RectF r = Watermark.cardRect(dst.width(), dst.height(), cfg);
        r.offset(dst.left, dst.top);
        return r;
    }

    public void releasePreview() {
        if (preview != null && !preview.isRecycled()) preview.recycle();
        preview = null;
    }
}
