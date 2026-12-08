package cc.fornow.camera;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** 闪光灯图标：自绘闪电，颜色随状态变（关=灰） */
public class FlashIcon extends View {

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private int state = 0;   // 0 关 1 拍照闪 2 常亮

    public FlashIcon(Context c) {
        super(c);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF6B7280);
        setClickable(true);
        setFocusable(true);
    }

    public void setState(int s) {
        state = s;
        p.setColor(s == 0 ? 0xFF6B7280 : (s == 2 ? 0xFFFFC83D : 0xFFB9C3D2));
        invalidate();
    }

    public int getState() {
        return state;
    }

    @Override
    protected void onDraw(Canvas cv) {
        super.onDraw(cv);
        float w = getWidth(), h = getHeight();
        float pad = Math.min(w, h) * 0.14f;
        w -= pad * 2;
        h -= pad * 2;
        path.reset();
        path.moveTo(pad + w * 0.60f, pad + h * 0.02f);
        path.lineTo(pad + w * 0.24f, pad + h * 0.56f);
        path.lineTo(pad + w * 0.48f, pad + h * 0.56f);
        path.lineTo(pad + w * 0.38f, pad + h * 0.98f);
        path.lineTo(pad + w * 0.76f, pad + h * 0.42f);
        path.lineTo(pad + w * 0.52f, pad + h * 0.42f);
        path.close();
        cv.drawPath(path, p);
    }
}
