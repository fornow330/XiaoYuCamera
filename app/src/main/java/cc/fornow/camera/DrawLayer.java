package cc.fornow.camera;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * 照片上的手写标注层：自由画笔 + 撤销 + 清空 + 颜色。
 * 坐标按 View 记录，烧印时再按 imageRect 映射到照片像素。
 */
@android.annotation.SuppressLint("ClickableViewAccessibility")
public class DrawLayer extends View {

    public static class Stroke {
        public final List<float[]> pts = new ArrayList<>();   // [x,y] 交替
        public int color = 0xFFFF3B30;
        public float width = 6f;
        /** 非空表示这是一条文字标注，pts 里只放一个锚点（左下角） */
        public String text;
        /** 文字字号（View 坐标），烧印时按比例放大 */
        public float textSize = 0f;

        public boolean isText() { return text != null && !text.isEmpty(); }
    }

    private final List<Stroke> strokes = new ArrayList<>();
    private Stroke current;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path pathBuf = new Path();
    private static final Paint TEXT_PEN = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final android.graphics.Typeface TEXT_FACE =
            android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT,
                    android.graphics.Typeface.BOLD);

    /** 只有打开标注模式时才吃触摸，平时让水印能正常拖动 */
    public boolean active = false;

    /** 文字标注模式：点一下画面就回调坐标，由外部弹输入框 */
    public boolean textMode = false;

    public interface OnTextPoint {
        void onTextPoint(float x, float y);
    }

    private OnTextPoint textCb;

    public void setOnTextPoint(OnTextPoint cb) { this.textCb = cb; }
    private int color = 0xFFFF3B30;
    private float widthPx = 6f;

    public DrawLayer(Context c) {
        super(c);
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeJoin(Paint.Join.ROUND);
        pen.setStrokeCap(Paint.Cap.ROUND);
    }

    public void setInk(int color, float widthPx) {
        this.color = color;
        this.widthPx = widthPx;
    }

    public void undo() {
        if (!strokes.isEmpty()) {
            strokes.remove(strokes.size() - 1);
            invalidate();
        }
    }

    public void clearAll() {
        strokes.clear();
        invalidate();
    }

    public List<Stroke> strokes() { return strokes; }

    /**
     * 深拷贝一份笔画：保存照片要在后台线程把标注烧上去，而用户手指可能还在加新笔画、
     * 正在画的这条 pts 还在往后长。直接传 live 列表过去 = 后台遍历着一个正在被主线程改的
     * 列表，轻则烧出来的标注少一截，重则 ArrayList 并发修改把保存线程抛死。
     * 在进后台前、主线程上手还没抬起来时拷一份，后面就只读这份。
     */
    public List<Stroke> snapshot() {
        List<Stroke> out = new ArrayList<>(strokes.size());
        for (Stroke s : strokes) {
            Stroke n = new Stroke();
            n.color = s.color;
            n.width = s.width;
            n.text = s.text;
            n.textSize = s.textSize;
            for (float[] p : s.pts) n.pts.add(new float[]{p[0], p[1]});
            out.add(n);
        }
        return out;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!active) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (textMode) {
                    if (textCb != null) textCb.onTextPoint(e.getX(), e.getY());
                    return true;
                }
                current = new Stroke();
                current.color = color;
                current.width = widthPx;
                current.pts.add(new float[]{e.getX(), e.getY()});
                strokes.add(current);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (current != null) {
                    current.pts.add(new float[]{e.getX(), e.getY()});
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                current = null;
                invalidate();
                return true;
        }
        return super.onTouchEvent(e);
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        for (Stroke s : strokes) drawStroke(c, s, 1f, 0f, 0f, null);
    }

    /** 文字标注：黑描边 + 本色填充，压在照片上才看得清 */
    private static void drawText(Canvas c, Stroke s, float k, float ox, float oy) {
        if (s.pts.isEmpty()) return;
        synchronized (TEXT_PEN) {
            Paint tp = TEXT_PEN;
            tp.setTypeface(TEXT_FACE);
            float size = Math.max(8f, (s.textSize > 0 ? s.textSize : 40f) * k);
            tp.setTextSize(size);
            // 靠右/靠下时自动往回收，别把字画到照片外面
            float w = tp.measureText(s.text);
            float x = s.pts.get(0)[0] * k + ox;
            float y = s.pts.get(0)[1] * k + oy;
            int cw = c.getWidth(), ch = c.getHeight();
            if (cw > 1 && x + w > cw - size * 0.1f) x = Math.max(size * 0.1f, cw - w - size * 0.1f);
            if (ch > 1 && y > ch - size * 0.2f) y = Math.max(size, ch - size * 0.2f);
            if (y < size) y = size;
            tp.setStyle(Paint.Style.STROKE);
            tp.setStrokeWidth(Math.max(1.5f, size * 0.09f));
            tp.setColor(0xFF101318);
            c.drawText(s.text, x, y, tp);
            tp.setStyle(Paint.Style.FILL);
            tp.setColor(s.color);
            c.drawText(s.text, x, y, tp);
        }
    }

    private void drawStroke(Canvas c, Stroke s, float k, float ox, float oy, RectF mapFrom) {
        if (s.isText()) {
            drawText(c, s, k, ox, oy);
            return;
        }
        if (s.pts.size() < 2) {
            if (s.pts.size() == 1) {
                float x = s.pts.get(0)[0], y = s.pts.get(0)[1];
                pen.setColor(s.color);
                pen.setStrokeWidth(s.width * k);
                c.drawCircle(x, y, Math.max(1f, s.width * k / 2f), pen);
            }
            return;
        }
        pathBuf.reset();
        float x0 = s.pts.get(0)[0], y0 = s.pts.get(0)[1];
        pathBuf.moveTo(x0, y0);
        for (int i = 1; i < s.pts.size(); i++) {
            pathBuf.lineTo(s.pts.get(i)[0], s.pts.get(i)[1]);
        }
        pen.setColor(s.color);
        pen.setStrokeWidth(s.width * k);
        c.drawPath(pathBuf, pen);
    }

    /** 把标注烧到照片上：view 坐标 → 照片像素坐标 */
    public static void burn(Canvas photoCanvas, List<Stroke> strokes,
                            RectF imageRect, int photoW, int photoH, int viewW, int viewH) {
        if (strokes == null || strokes.isEmpty() || imageRect == null) return;
        float k = photoW / Math.max(1f, imageRect.width());
        float dx = -imageRect.left * k;
        float dy = -imageRect.top * k;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeCap(Paint.Cap.ROUND);
        Path path = new Path();
        for (Stroke s : strokes) {
            if (s.pts.isEmpty()) continue;
            if (s.isText()) {
                drawText(photoCanvas, s, k, dx, dy);
                continue;
            }
            p.setColor(s.color);
            p.setStrokeWidth(Math.max(1f, s.width * k));
            if (s.pts.size() == 1) {
                float[] q = s.pts.get(0);
                photoCanvas.drawCircle(q[0] * k + dx, q[1] * k + dy,
                        Math.max(1f, s.width * k / 2f), p);
                continue;
            }
            path.reset();
            path.moveTo(s.pts.get(0)[0] * k + dx, s.pts.get(0)[1] * k + dy);
            for (int i = 1; i < s.pts.size(); i++) {
                path.lineTo(s.pts.get(i)[0] * k + dx, s.pts.get(i)[1] * k + dy);
            }
            photoCanvas.drawPath(path, p);
        }
    }
}
