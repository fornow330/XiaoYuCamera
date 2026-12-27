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
        final int iw = bmp.getWidth(), ih = bmp.getHeight();
        // 工程模板的水印位置是相对坐标系，宽高一转就会跳；先记下到四条边的距离，转完按新边重算
        boolean keepPos = cfg != null && cfg.hasPos()
                && (cfg.template == null || WmConfig.TPL_ENGINEERING.equals(cfg.template));
        float l = 0, t = 0, r = 0, b = 0, nW = iw, nH = ih;
        if (keepPos) {
            RectF card = Watermark.cardRect(iw, ih, cfg);
            float ml = card.left, mt = card.top, mr = iw - card.right, mb = ih - card.bottom;
            switch (kind) {
                case 0:   // 左转 90（逆时针）
                    l = mt; t = mr; r = mb; b = ml;
                    nW = ih; nH = iw;
                    break;
                case 1:   // 右转 90（顺时针）
                    l = mb; t = ml; r = mt; b = mr;
                    nW = ih; nH = iw;
                    break;
                case 2:   // 水平翻转
                    l = mr; t = mt; r = ml; b = mb;
                    break;
                case 3:   // 垂直翻转
                    l = ml; t = mb; r = mr; b = mt;
                    break;
                default:
                    break;
            }
        }

        android.graphics.Matrix m = new android.graphics.Matrix();
        switch (kind) {
            case 0: m.setRotate(-90); break;
            case 1: m.setRotate(90); break;
            case 2: m.setScale(-1, 1); break;
            case 3: m.setScale(1, -1); break;
            default: return;
        }
        try {
            Bitmap out = Bitmap.createBitmap(bmp, 0, 0, iw, ih, m, true);
            if (out == bmp) return;
            Bitmap old = bmp;
            setBmp(out);
            if (old != null && !old.isRecycled()) old.recycle();
        } catch (Throwable t2) {
            return;
        }

        if (keepPos && cfg != null) {
            float cw = nW - l - r;
            float ch = nH - t - b;
            if (cw > 4 && ch > 4) {
                // 卡片宽度是「基准宽度 × 比例」，而基准宽度在横图里是短边的 1.15 倍
                //（见 Watermark.measure：画面比 1.25:1 还宽时 base=H*1.15）。以前一律拿 cw/nW 当比例，
                // 竖图转成横图后基准从 nW 换成了 nH*1.15，水印会一下缩掉一成多，转两次越转越小
                float baseW = (nW > nH * 1.25f) ? nH * 1.15f : nW;
                float ratio = Math.max(WmConfig.MIN_RATIO,
                        Math.min(WmConfig.MAX_RATIO, cw / Math.max(1f, baseW)));
                cfg.widthRatio = ratio;
                // 水印原本贴着画面边、旋转后中心会算到 <0 或 >1：这种值存下去，
                // 下次打开就按「没设过」处理，水印自己跳回默认角落，用户以为位置记不住
                cfg.posX = WmConfig.fixPos((l + cw / 2f) / nW);
                cfg.posY = WmConfig.fixPos((t + ch / 2f) / nH);
                // 转完方向的新尺寸/位置要落盘、也要写回当前样式：以前只改内存里的 cfg，
                // 重启后或切一趟样式回来，水印又跳回转之前的大小和位置
                cfg.save(getContext());
                WmStyleStore.updateLayout(getContext(), cfg);
                invalidate();
            }
        }
    }

    /** 换照片：释放旧预览缓存 */
    public void setBmp(Bitmap b) {
        if (preview != null) {
            preview.recycle();
            preview = null;
        }
        bmp = b;
        // 换照片时把上一张留下的手势/选中态清掉：
        // 不然正在拖水印时换图，下一串触摸事件还按旧状态算，水印会莫名跳一下
        clearSelection();
        resetGesture();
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

    /** 格式化器很贵，曾经每帧 new 一个，拖动水印时白烧 CPU；这里复用并按秒缓存结果 */
    // 同上：预览视图自己一份，不共享 static 格式化器
    private final java.text.SimpleDateFormat TIME_FMT =
            new java.text.SimpleDateFormat("yyyy.MM.dd HH:mm:ss", java.util.Locale.US);
    private String timeTextCache;
    private long timeTextStamp = Long.MIN_VALUE;

    @Override
    protected String timeText() {
        long stamp = time != null ? time.getTime() : (System.currentTimeMillis() / 1000L);
        if (timeTextCache != null && stamp == timeTextStamp) return timeTextCache;
        timeTextStamp = stamp;
        timeTextCache = TIME_FMT.format(time != null ? time : new java.util.Date());
        return timeTextCache;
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
        // 视图比原图还大时不需要缩放：createScaledBitmap 在这种情况下会原样返回 bmp 本身，
        // 一旦把它当作 preview 存下来，后面 setBmp/releasePreview 里的 recycle 就会把原图回收，
        // 接着保存/合成就会抛 recycled bitmap。所以这种情形干脆不留 preview，直接画原图。
        if (pw >= bmp.getWidth() || ph >= bmp.getHeight()) {
            preview = null;
            return;
        }
        try {
            preview = Bitmap.createScaledBitmap(bmp, pw, ph, true);
            if (preview == bmp) preview = null;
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
        // 这里是给外面用的结果，必须每次给新对象：调用方会留着它跟随后一次的结果比对，
        // 复用同一块就成了「两次读到的永远是最后那次的位置」
        RectF r = new RectF();
        Watermark.cardRect(dst.width(), dst.height(), cfg, r);
        r.offset(dst.left, dst.top);
        return r;
    }

    public void releasePreview() {
        if (preview != null && !preview.isRecycled()) preview.recycle();
        preview = null;
    }
}
