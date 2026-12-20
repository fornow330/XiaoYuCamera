package cc.fornow.camera;

import android.graphics.Bitmap;
import android.graphics.Canvas;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
public class InkBoundsTest {

    private void one(String tpl, float ratio, String area, String content, String problem, int w, int h) {
        WmConfig c = new WmConfig();
        c.template = tpl;
        c.project = "杨家湾河道综合治理工程项目部";
        c.area = area;
        c.content = content;
        c.problem = problem;
        c.weather = "小雨夹雪 -2℃";
        c.loc = "北纬30.69400 东经111.28640 海拔56m";
        c.verifyCode = "A1B2C3D4";
        c.widthRatio = ratio;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        new Canvas(b).drawColor(0x00000000);
        Canvas cv = new Canvas(b);
        Watermark.draw(cv, w, h, c, null, "2026.12.20 15:04:05");
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y += 1) {
            for (int x = 0; x < w; x += 1) {
                if ((b.getPixel(x, y) >>> 24) != 0) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        android.graphics.RectF r = Watermark.cardRect(w, h, c);
        System.out.println("INK " + tpl + " ratio=" + ratio + " card=[" + (int) r.left + ","
                + (int) r.top + "," + (int) r.right + "," + (int) r.bottom + "] ink=["
                + minX + "," + minY + "," + maxX + "," + maxY + "]");
        b.recycle();
    }

    @Test
    public void checkAll() {
        String[] tpls = {WmConfig.TPL_ENGINEERING, WmConfig.TPL_CLOCK, WmConfig.TPL_ATTENDANCE,
                WmConfig.TPL_CUSTOM, WmConfig.TPL_DUTY, WmConfig.TPL_STOPWATCH,
                WmConfig.TPL_BANNER, WmConfig.TPL_MINIMAL, WmConfig.TPL_BADGE, WmConfig.TPL_DUO};
        int[] sizes = {1080, 1440, 900};
        for (String t : tpls) {
            for (float ratio : new float[]{0.32f, 0.9f}) {
                one(t, ratio, "三号楼五层东侧楼梯间", "钢筋绑扎验收（隐蔽工程旁站）", "扫地杆缺失、剪刀撑未按方案设置", 1000, 1400);
            }
        }
        // 小图也试一次：缩略图/小图时卡片是否越界
        for (String t : tpls) one(t, 0.32f, "三号楼五层", "钢筋绑扎验收", "扫地杆缺失", 640, 480);
    }
}
