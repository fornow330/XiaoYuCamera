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
public class DrawLayer extends View {

    public static class Stroke {
        public final List<float[]> pts = new ArrayList<>();   // [x,y] 交替
        public int color = 0xFFFF3B30;
        public float width = 6f;
    }

    private final List<Stroke> strokes = new ArrayList<>();
    private Stroke current;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path pathBuf = new Path();

    /** 只有打开标注模式时才吃触摸，平时让水印能正常拖动 */
    public boolean active = false;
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

    public boolean hasInk() { return !strokes.isEmpty(); }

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

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!active) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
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

    private void drawStroke(Canvas c, Stroke s, float k, float ox, float oy, RectF mapFrom) {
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
