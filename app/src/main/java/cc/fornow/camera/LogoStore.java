package cc.fornow.camera;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;

import java.io.File;
import java.io.FileOutputStream;

/** 水印 Logo（默认内置，可被用户替换） */
public class LogoStore {

    private static Bitmap cached;

    /** Logo 最终只画到卡片里几十像素的方框，按 512 长边解码就够，原图直接解码大 PNG 会吃掉几十 MB 内存 */
    private static final int MAX_SIDE = 512;

    public static synchronized Bitmap load(Context c) {
        if (cached != null && !cached.isRecycled()) return cached;
        try {
            File custom = new File(c.getFilesDir(), "logo_custom.png");
            if (custom.exists()) {
                Bitmap b = decodeScaled(custom.getAbsolutePath());
                if (b != null) { cached = b; return b; }
            }
        } catch (Throwable ignored) {}
        // 默认用 App 自己的图标，不再依赖内置的示例 logo
        try {
            android.graphics.drawable.Drawable d =
                    c.getPackageManager().getApplicationIcon(c.getPackageName());
            int size = 192;
            Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(b);
            d.setBounds(0, 0, size, size);
            d.draw(cv);
            cached = b;
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 先读尺寸算采样率，别把整张原图读进内存 */
    private static Bitmap decodeScaled(String path) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, bounds);
        int sample = 1;
        int longSide = Math.max(bounds.outWidth, bounds.outHeight);
        while (longSide / sample > MAX_SIDE) sample *= 2;
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inSampleSize = sample;
        return BitmapFactory.decodeFile(path, opt);
    }

    public static boolean saveCustom(Context c, Bitmap bmp) {
        try {
            // 存盘前先缩到 512 长边：原图几 MB 的 PNG 写进去，读的时候又得缩，白白占空间
            Bitmap out = bmp;
            int lw = bmp.getWidth(), lh = bmp.getHeight();
            int longSide = Math.max(lw, lh);
            if (longSide > MAX_SIDE) {
                float k = (float) MAX_SIDE / longSide;
                out = Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(lw * k)),
                        Math.max(1, Math.round(lh * k)), true);
            }
            File f = new File(c.getFilesDir(), "logo_custom.png");
            // 用自动关闭：以前 compress 抛异常时这个流就漏了，反复换 Logo 会攒下一堆 fd
            try (FileOutputStream fos = new FileOutputStream(f)) {
                out.compress(Bitmap.CompressFormat.PNG, 100, fos);
                fos.flush();
            }
            if (out != bmp && !out.isRecycled()) out.recycle();
            cached = null;
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void reset(Context c) {
        File f = new File(c.getFilesDir(), "logo_custom.png");
        if (f.exists()) f.delete();
        cached = null;
    }
}