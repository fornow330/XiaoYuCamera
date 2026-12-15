package cc.fornow.camera;

import android.graphics.Bitmap;

/**
 * 拍完自动抽检：全黑 / 全白 / 糊片。
 * 只在这张图缩放后的小图上算，几十毫秒，不影响连拍。
 */
public class ShotCheck {

    /** 返回提示文案；没问题返回 null */
    public static String check(Bitmap src) {
        if (src == null) return null;
        Bitmap small = null;
        try {
            // 别把小图放大到 320：拉普拉斯方差会跟着插值一起变高，
            // 本来就糊的小图会被判成「清晰」，糊片提示就永远不出现
            int sw = Math.min(320, src.getWidth());
            int sh = Math.max(1, Math.round(sw * src.getHeight() / (float) src.getWidth()));
            if (sw < 8 || sh < 8) return null;   // 太小了没法判断，别乱报糊
            small = Bitmap.createScaledBitmap(src, sw, sh, false);
            int w = small.getWidth(), h = small.getHeight();
            int[] px = new int[w * h];
            small.getPixels(px, 0, w, 0, 0, w, h);

            // 灰度均值与标准差
            double sum = 0, sum2 = 0;
            for (int v : px) {
                int g = gray(v);
                sum += g;
                sum2 += g * g;
            }
            double n = px.length;
            double mean = sum / n;
            double var = Math.max(0, sum2 / n - mean * mean);
            double std = Math.sqrt(var);

            if (mean < 22 && std < 12) return "这张几乎全黑，是不是遮住了镜头";
            if (mean > 238 && std < 10) return "这张几乎全白，是不是对着强光或墙";

            // 拉普拉斯方差：清晰的图边缘多，糊的图几乎是平的
            double lapSum = 0;
            int lapCount = 0;
            for (int y = 1; y < h - 1; y++) {
                int row = y * w;
                for (int x = 1; x < w - 1; x++) {
                    int c = gray(px[row + x]);
                    int l = gray(px[row + x - 1]);
                    int r = gray(px[row + x + 1]);
                    int u = gray(px[row - w + x]);
                    int d = gray(px[row + w + x]);
                    double lap = 4 * c - l - r - u - d;
                    lapSum += lap * lap;
                    lapCount++;
                }
            }
            double lapVar = lapCount == 0 ? 0 : lapSum / lapCount;
            // 只按边缘能量判断会误报：对着灰墙、白板、电脑屏幕拍时本来就没边缘，
            // 画面里明明有对比（std 不低）却没有一点边缘能量，才是真的糊
            if (lapVar < 4.0 && std > 25) return "这张看着有点糊，走动时容易这样，建议补拍一张";
        } catch (Throwable ignored) {
        } finally {
            if (small != null && small != src) small.recycle();
        }
        return null;
    }

    private static int gray(int c) {
        return (((c >> 16) & 0xFF) * 77 + ((c >> 8) & 0xFF) * 151 + (c & 0xFF) * 28) >> 8;
    }
}
