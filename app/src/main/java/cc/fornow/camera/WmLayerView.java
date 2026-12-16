package cc.fornow.camera;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * 水印图层基类：负责「拖动改位置 / 拖四角改大小 / 点选显示边框 / 单击进编辑」。
 * 子类只需实现图片区域与时间文本，具体水印绘制仍由 Watermark 负责。
 *
 * 性能：矩形、画笔、坐标数组全部复用，拖动时只重绘水印所在的那块区域。
 */
@android.annotation.SuppressLint("ClickableViewAccessibility")
public class WmLayerView extends View {

    public interface OnWmAction {
        /** 单击水印：进编辑页 */
        void onEditRequested();
        /** 位置/大小变化（用于外部保存与提示） */
        void onLayoutChanged();

        /** 双指捏合，factor>1 放大画面，<1 缩小 */
        void onZoom(float factor);

        /** 长按水印：弹出位置快捷菜单（左上/右上/左下/右下/居中） */
        void onPositionRequested();

        /** 点了水印以外的空白（预览区域），用于相机点按对焦；不关心的页面可以不实现 */
        void onTapEmpty(float x, float y);
    }

    public WmConfig cfg;
    public Bitmap logo;
    private OnWmAction action;

    private static final int NONE = 0, MOVE = 1, SCALE = 2;
    private int mode = NONE;
    private boolean selected = false;
    private boolean dragged = false;
    /** 这次落下点落在空白处，抬手时算「点空白」 */
    private boolean emptyTap = false;

    private float downX, downY;
    private long downAt;
    private float startCenterX, startCenterY;
    private float ratioAspect;
    private float anchorX, anchorY;
    private float dirX = 1f, dirY = 1f;

    private final int touchSlop;
    private final float handleR;
    private final float tipH;

    private final RectF img = new RectF();
    protected final RectF imgBuf = new RectF();
    private final RectF rectBuf = new RectF();
    private final RectF tipBuf = new RectF();
    private final RectF hitBuf = new RectF();
    private final RectF hitCore = new RectF();
    private final RectF frameBuf = new RectF();
    private final RectF dirty = new RectF();
    private final float[] cornerBuf = new float[8];

    private final Paint framePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tipBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tipText = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** 拖动中的吸附提示：0 无、1 居中、2 贴左边/上边、3 贴右边/下边 */
    private int snapX = 0, snapY = 0;
    private final Paint guidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final String TIP = "拖动移动 · 拖四角缩放 · 单击编辑 · 长按摆位";
    private float tipW = -1f;

    public WmLayerView(Context c) {
        super(c);
        touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        handleR = UiKit.dp(c, 11);
        tipH = UiKit.dp(c, 17);
        float stroke = Math.max(1f, UiKit.dp(c, 1.5f));
        framePaint.setColor(0xFF1677FF);
        framePaint.setStyle(Paint.Style.STROKE);
        framePaint.setStrokeWidth(stroke);
        framePaint.setPathEffect(new DashPathEffect(new float[]{UiKit.dp(c, 6), UiKit.dp(c, 4)}, 0));
        handlePaint.setColor(0xFF1677FF);
        handlePaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(Color.WHITE);
        fillPaint.setStyle(Paint.Style.FILL);
        tipBg.setColor(0xE0182030);
        tipBg.setStyle(Paint.Style.FILL);
        tipText.setColor(Color.WHITE);
        tipText.setTextSize(UiKit.dp(c, 10));
        tipText.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        guidePaint.setColor(0xFF1677FF);
        guidePaint.setStyle(Paint.Style.STROKE);
        guidePaint.setStrokeWidth(Math.max(1f, UiKit.dp(c, 1f)));
        guidePaint.setAlpha(200);
    }

    /** 横握取景：水印按横屏坐标系绘制（宽高互换），触摸坐标同步换算 */
    private boolean landscape = false;
    /** 反方向横握（手机顶部朝右）时按 -90° 画，否则左上角会整个颠倒 */
    private boolean landNeg = false;

    public void setLandscape(boolean l) {
        setLandscape(l, false);
    }

    public void setLandscape(boolean l, boolean neg) {
        if (landscape == l && landNeg == neg) return;
        landscape = l;
        landNeg = neg;
        selected = false;
        mode = NONE;
        invalidate();
    }

    /** 逻辑宽度（横握时等于 View 的实际高度） */
    protected int lw() { return landscape ? getHeight() : getWidth(); }

    /** 逻辑高度（横握时等于 View 的实际宽度） */
    protected int lh() { return landscape ? getWidth() : getHeight(); }

    // +90°：screen = (vw - Y, X) → X = screenY, Y = vw - screenX
    // -90°：screen = (Y, vh - X) → X = vh - screenY, Y = screenX
    private float lx(MotionEvent e) {
        if (!landscape) return e.getX();
        return landNeg ? getHeight() - e.getY() : e.getY();
    }

    private float ly(MotionEvent e) {
        if (!landscape) return e.getY();
        return landNeg ? e.getX() : getWidth() - e.getX();
    }

    public void setOnWmAction(OnWmAction a) {
        action = a;
    }

    /** 子类返回图片（或取景画面）在当前 View 坐标里的矩形 */
    protected RectF imageRect() {
        imgBuf.set(0, 0, lw(), lh());
        return imgBuf;
    }

    /** 复用格式化器，按秒缓存，拖动时不再每帧新建一个 SimpleDateFormat */
    // 每个 View 自己一份，别再 static 共享：SimpleDateFormat 不是线程安全的，
    // 以后谁在后台线程读一下时间文本，就会撞出乱七八糟的日期
    private final java.text.SimpleDateFormat TIME_FMT =
            new java.text.SimpleDateFormat("yyyy.MM.dd HH:mm:ss", java.util.Locale.US);
    private String timeTextCache;
    private long timeTextStamp = Long.MIN_VALUE;

    /** 子类提供的图片内时间文本 */
    protected String timeText() {
        long stamp = System.currentTimeMillis() / 1000L;
        if (timeTextCache != null && stamp == timeTextStamp) return timeTextCache;
        timeTextStamp = stamp;
        timeTextCache = TIME_FMT.format(new java.util.Date());
        return timeTextCache;
    }

    /** 实际绘制内容，子类覆盖 */
    protected void drawContent(Canvas canvas) {
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (landscape) {
            canvas.save();
            if (landNeg) {
                canvas.translate(0, getHeight());
                canvas.rotate(-90);
            } else {
                canvas.translate(getWidth(), 0);
                canvas.rotate(90);
            }
        }
        drawContent(canvas);
        if (selected && cfg != null) drawFrame(canvas);
        drawSnapGuides(canvas);
        if (landscape) canvas.restore();
    }

    /** 清掉进行中的手势状态（换图、切版式时用） */
    protected void resetGesture() {
        mode = NONE;
        dragged = false;
        emptyTap = false;
        pinchLock = false;
        pinchLast = -1f;
        snapX = 0;
        snapY = 0;
    }

    /** 外部配置变化后清理选中态 */
    public void clearSelection() {
        if (selected) {
            selected = false;
            invalidate();
        }
    }

    /* ================= 几何 ================= */

    /** 返回内部复用的矩形，勿保存引用 */
    private RectF wmRect() {
        RectF ir = imageRect();
        img.set(ir);
        if (img.width() <= 1 || img.height() <= 1) {
            rectBuf.setEmpty();
            return rectBuf;
        }
        rectBuf.set(Watermark.cardRect(img.width(), img.height(), cfg));
        rectBuf.offset(img.left, img.top);
        return rectBuf;
    }

    private float[] corners(RectF r) {
        cornerBuf[0] = r.left;
        cornerBuf[1] = r.top;
        cornerBuf[2] = r.right;
        cornerBuf[3] = r.top;
        cornerBuf[4] = r.left;
        cornerBuf[5] = r.bottom;
        cornerBuf[6] = r.right;
        cornerBuf[7] = r.bottom;
        return cornerBuf;
    }

    private int hitCorner(float x, float y) {
        RectF r = wmRect();
        if (r.width() <= 0 || r.height() <= 0) return -1;
        float[] cs = corners(r);
        // 半径按卡片大小收：小卡片时四角别把整张卡都占了，否则拖不动位置
        float limit = Math.min(handleR + UiKit.dp(getContext(), 5),
                Math.min(r.width(), r.height()) * 0.22f);
        for (int i = 0; i < 4; i++) {
            float dx = x - cs[i * 2], dy = y - cs[i * 2 + 1];
            if (dx * dx + dy * dy <= limit * limit) return i;
        }
        return -1;
    }

    /* ================= 触摸 ================= */

    /** 双指缩放：上一次两指间距 */
    private float pinchLast = -1f;
    /**
     * 这一串手势里出现了双指。
     * 以前没有这个标记：捏合结束后剩下一根手指，事件回到单指分支，
     * 记着的 mode 还是 MOVE、dragged 还是 false，于是松手就当成「单击水印」跳进编辑页，
     * 或者手指一动就把水印拖走了。捏过一次之后，这串手势就不再管单指动作了。
     */
    private boolean pinchLock = false;

    private boolean handlePinch(MotionEvent e) {
        if (e.getPointerCount() < 2) {
            pinchLast = -1f;
            return false;
        }
        float dx = e.getX(0) - e.getX(1);
        float dy = e.getY(0) - e.getY(1);
        float d = (float) Math.sqrt(dx * dx + dy * dy);
        if (pinchLast > 0 && d > 10 && Math.abs(d - pinchLast) > 6) {
            float f = d / pinchLast;
            if (action != null) action.onZoom(f);
        }
        pinchLast = d;
        return true;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (cfg == null) return false;
        if (e.getPointerCount() >= 2) {
            pinchLock = true;
            return handlePinch(e);
        }
        if (pinchLock) {
            // 双指抬起后还会来一串单指事件：这里只看松手，把状态清干净，不拖动、不触发单击
            if (e.getActionMasked() == MotionEvent.ACTION_UP
                    || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                pinchLock = false;
                pinchLast = -1f;
                mode = NONE;
                dragged = false;
                emptyTap = false;
                if (snapX != 0 || snapY != 0) {
                    snapX = 0;
                    snapY = 0;
                }
                invalidate();
            }
            return true;
        }
        RectF r = wmRect();
        if (r.width() <= 0 || r.height() <= 0) return false;

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                downX = lx(e);
                downY = ly(e);
                downAt = e.getEventTime();
                dragged = false;
                pinchLock = false;
                RectF ir = imageRect();
                img.set(ir);
                // 命中热区：卡片外扩 12dp 都算点到水印（小卡片也按得准）
                hitBuf.set(r);
                float pad = UiKit.dp(getContext(), 12);
                hitBuf.inset(-pad, -pad);
                if (!hitBuf.contains(downX, downY)) {
                    if (selected) {
                        selected = false;
                        invalidate();
                    }
                    // 空白处也接管按下，抬手时交给相机做点按对焦
                    emptyTap = true;
                    mode = NONE;
                    return true;
                }
                emptyTap = false;
                // 卡片核心区一律当拖动；只有边缘一圈靠近四角才是缩放
                int corner = -1;
                if (selected && r.width() > 1 && r.height() > 1) {
                    hitCore.set(r);
                    hitCore.inset(r.width() * 0.22f, r.height() * 0.22f);
                    if (!hitCore.contains(downX, downY)) corner = hitCorner(downX, downY);
                }
                if (corner >= 0) {
                    mode = SCALE;
                    ratioAspect = r.height() / r.width();
                    anchorX = ((corner % 2 == 0 ? r.right : r.left) - img.left) / img.width();
                    anchorY = ((corner < 2 ? r.bottom : r.top) - img.top) / img.height();
                    dirX = (corner % 2 == 0) ? -1f : 1f;
                    dirY = (corner < 2) ? -1f : 1f;
                    if (!selected) {
                        selected = true;
                        invalidate();
                    }
                    break;
                }
                mode = MOVE;
                if (!selected) {
                    selected = true;
                    invalidate();
                }
                // 起点取"实际显示的中心"，不要用存着的 pos（可能被边界夹过，会跳）
                startCenterX = img.width() > 0 ? (r.centerX() - img.left) / img.width() : 0.5f;
                startCenterY = img.height() > 0 ? (r.centerY() - img.top) / img.height() : 0.5f;
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                float dx = lx(e) - downX, dy = ly(e) - downY;
                if (!dragged && Math.abs(dx) + Math.abs(dy) > touchSlop) dragged = true;
                if (emptyTap) break;      // 空白处拖着走不算对焦
                if (!dragged) break;
                dirty.set(wmRect());
                if (mode == MOVE) {
                    float wN = r.width() / img.width(), hN = r.height() / img.height();
                    cfg.posX = clampCenter(startCenterX + dx / img.width(), wN);
                    cfg.posY = clampCenter(startCenterY + dy / img.height(), hN);
                } else if (mode == SCALE) {
                    float tx = (lx(e) - img.left) / img.width();
                    float ty = (ly(e) - img.top) / img.height();
                    float rh = Math.abs(tx - anchorX);
                    float rv = Math.abs(ty - anchorY) * img.height() / Math.max(1f, img.width());
                    float ratio = Math.max(rh, rv);
                    cfg.widthRatio = Math.max(WmConfig.MIN_RATIO, Math.min(WmConfig.MAX_RATIO, ratio));
                    float wN = cfg.widthRatio;
                    float hN = wN * ratioAspect * img.width() / img.height();
                    cfg.posX = clampCenter(anchorX + dirX * wN / 2f, wN);
                    cfg.posY = clampCenter(anchorY + dirY * hN / 2f, hN);
                }
                invalidateWm(dirty);
                updateSnapHints(r);
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (emptyTap) {
                    if (e.getActionMasked() == MotionEvent.ACTION_UP && !dragged && action != null) {
                        action.onTapEmpty(lx(e), ly(e));
                    }
                    emptyTap = false;
                    mode = NONE;
                    dragged = false;
                    return true;
                }
                if ((mode == MOVE || mode == SCALE) && dragged) {
                    // 拖动/缩放后按实际显示位置回写，下次再拖不会跳
                    RectF now = wmRect();
                    if (mode == MOVE && (snapX != 0 || snapY != 0)) {
                        applySnap(now);
                        snapX = 0;
                        snapY = 0;
                        wmRect();   // 让 now 跟着新的 pos 重算，下面的回写才不会把吸附结果盖掉
                        invalidate();
                    }
                    RectF ir = imageRect();
                    if (ir.width() > 1 && ir.height() > 1) {
                        cfg.posX = (now.centerX() - ir.left) / ir.width();
                        cfg.posY = (now.centerY() - ir.top) / ir.height();
                    }
                    cfg.save(getContext());
                    if (action != null) action.onLayoutChanged();
                } else if (mode == MOVE) {
                    // 长按 = 位置快捷菜单；轻点 = 进水印编辑页
                    if (action != null) {
                        if (e.getEventTime() - downAt > 460) action.onPositionRequested();
                        else action.onEditRequested();
                    }
                    invalidate();
                }
                if (snapX != 0 || snapY != 0) {
                    snapX = 0;
                    snapY = 0;
                    invalidate();
                }
                mode = NONE;
                dragged = false;
                break;
            }
        }
        return true;
    }

    /** 拖动中判断是否要吸附：中线 8dp、边缘 10dp 内都给辅助线 */
    private void updateSnapHints(RectF now) {
        RectF ir = imageRect();
        int nx = snapAxis(now.left, now.right, now.centerX(), ir.left, ir.right, ir.centerX(),
                UiKit.dp(getContext(), 8));
        int ny = snapAxis(now.top, now.bottom, now.centerY(), ir.top, ir.bottom, ir.centerY(),
                UiKit.dp(getContext(), 8));
        if (nx != snapX || ny != snapY) {
            snapX = nx;
            snapY = ny;
            // 辅助线画在整屏上，这里只能整层重绘（只在状态切换时发生，不影响每帧）
            invalidate();
        }
    }

    /**
     * @return 0 不吸附、1 居中、2 贴起始边、3 贴结束边
     */
    private int snapAxis(float lo, float hi, float mid, float iLo, float iHi, float iMid,
                         float tol) {
        if (Math.abs(mid - iMid) <= tol) return 1;
        if (Math.abs(lo - iLo) <= tol) return 2;
        if (Math.abs(hi - iHi) <= tol) return 3;
        return 0;
    }

    /** 松手时真正贴上去 */
    private void applySnap(RectF now) {
        RectF ir = imageRect();
        if (ir.width() <= 1 || ir.height() <= 1) return;
        float cx = now.centerX();
        float cy = now.centerY();
        if (snapX == 1) cx = ir.centerX();
        else if (snapX == 2) cx = ir.left + now.width() / 2f;
        else if (snapX == 3) cx = ir.right - now.width() / 2f;
        if (snapY == 1) cy = ir.centerY();
        else if (snapY == 2) cy = ir.top + now.height() / 2f;
        else if (snapY == 3) cy = ir.bottom - now.height() / 2f;
        cfg.posX = clampCenter((cx - ir.left) / ir.width(), now.width() / ir.width());
        cfg.posY = clampCenter((cy - ir.top) / ir.height(), now.height() / ir.height());
    }

    private void drawSnapGuides(Canvas canvas) {
        if (snapX == 0 && snapY == 0) return;
        RectF ir = imageRect();
        if (ir.width() <= 1) return;
        if (snapX != 0) {
            float x = snapX == 1 ? ir.centerX() : (snapX == 2 ? ir.left : ir.right);
            canvas.drawLine(x, 0, x, lh(), guidePaint);
        }
        if (snapY != 0) {
            float y = snapY == 1 ? ir.centerY() : (snapY == 2 ? ir.top : ir.bottom);
            canvas.drawLine(0, y, lw(), y, guidePaint);
        }
    }

    private static float clampCenter(float c, float sizeN) {
        if (sizeN >= 1f) return 0.5f;
        return Math.max(sizeN / 2f, Math.min(1f - sizeN / 2f, c));
    }

    /** 只重绘水印所在的区域（含旧位置），拖动时省掉整屏重绘 */
    private void invalidateWm(RectF oldRect) {
        RectF now = wmRect();
        dirty.set(oldRect);
        dirty.union(now);
        float pad = handleR * 2f + tipH + UiKit.dp(getContext(), 12);
        if (landscape) {
            // 逻辑坐标 → 屏幕坐标（旋转 90° 的反变换），否则重绘区域错位，拖动看起来没反应
            if (landNeg) {
                float vh = getHeight();
                invalidate((int) (dirty.top - pad), (int) (vh - dirty.right - pad),
                        (int) (dirty.bottom + pad), (int) (vh - dirty.left + pad));
            } else {
                float vw = getWidth();
                invalidate((int) (vw - dirty.bottom - pad), (int) (dirty.left - pad),
                        (int) (vw - dirty.top + pad), (int) (dirty.right + pad));
            }
        } else {
            invalidate((int) (dirty.left - pad), (int) (dirty.top - pad),
                    (int) (dirty.right + pad), (int) (dirty.bottom + pad));
        }
    }

    /** 选中态：虚线边框 + 四角手柄 + 操作提示 */
    private void drawFrame(Canvas canvas) {
        RectF r = wmRect();
        if (r.width() <= 0) return;
        frameBuf.set(r.left - handleR * 0.35f, r.top - handleR * 0.35f,
                r.right + handleR * 0.35f, r.bottom + handleR * 0.35f);
        canvas.drawRect(frameBuf, framePaint);

        float[] cs = corners(frameBuf);
        for (int i = 0; i < 4; i++) {
            canvas.drawCircle(cs[i * 2], cs[i * 2 + 1], handleR, handlePaint);
            canvas.drawCircle(cs[i * 2], cs[i * 2 + 1], handleR * 0.72f, fillPaint);
        }

        if (tipW < 0) tipW = tipText.measureText(TIP);
        float tw = tipW;
        float pad = UiKit.dp(getContext(), 5);
        float left = Math.max(2, Math.min(lw() - tw - pad * 2 - 2, frameBuf.centerX() - tw / 2 - pad));
        float top = frameBuf.top - tipH - UiKit.dp(getContext(), 6);
        if (top < 2) top = frameBuf.bottom + UiKit.dp(getContext(), 6);
        tipBuf.set(left, top, left + tw + pad * 2, top + tipH);
        float rad = UiKit.dp(getContext(), 4);
        canvas.drawRoundRect(tipBuf, rad, rad, tipBg);
        canvas.drawText(TIP, tipBuf.left + pad, tipBuf.top + tipH / 2f
                + (tipText.descent() - tipText.ascent()) / 2f - tipText.descent(), tipText);
    }
}
