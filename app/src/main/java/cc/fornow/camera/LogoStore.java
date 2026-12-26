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

    /** 样式包里带过来的 png 字节：先按 512 长边解码，再走和「用户自己选图」同一条存盘路 */
    public static boolean saveCustomBytes(Context c, byte[] data) {
        if (data == null || data.length == 0) return false;
        Bitmap bmp = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            int longSide = Math.max(bounds.outWidth, bounds.outHeight);
            if (longSide <= 0) return false;
            int sample = 1;
            while (longSide / sample > MAX_SIDE) sample *= 2;
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = sample;
            bmp = BitmapFactory.decodeByteArray(data, 0, data.length, opt);
            if (bmp == null) return false;
            return saveCustom(c, bmp);
        } catch (Throwable t) {
            return false;
        } finally {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
        }
    }

    public static boolean saveCustom(Context c, Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return false;
        Bitmap scaled = null;      // 只有我们自己缩出来的那张才归我们回收
        try {
            // 存盘前先缩到 512 长边：原图几 MB 的 PNG 写进去，读的时候又得缩，白白占空间
            Bitmap out = bmp;
            int lw = bmp.getWidth(), lh = bmp.getHeight();
            int longSide = Math.max(lw, lh);
            if (longSide > MAX_SIDE) {
                float k = (float) MAX_SIDE / longSide;
                out = Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(lw * k)),
                        Math.max(1, Math.round(lh * k)), true);
                if (out == null) return false;
                scaled = out;
            }
            File f = new File(c.getFilesDir(), "logo_custom.png");
            File tmpFile = new File(c.getFilesDir(), "logo_custom.png.tmp");
            // 用自动关闭：以前 compress 抛异常时这个流就漏了，反复换 Logo 会攒下一堆 fd
            try (FileOutputStream fos = new FileOutputStream(tmpFile)) {
                // compress 只返回 false 不抛异常：存坏了下次会回落 App 图标，
                // 但不能再把「已保存」告诉用户
                if (!out.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                    throw new Exception("png compress failed");
                }
                fos.flush();
            }
            // 先写临时文件再改名：写到一半失败时不会把上一张可用的 logo 顶掉
            // 改名本身也可能失败（目标已存在时有些文件系统直接拒绝），以前不看返回值、
            // 一律告诉用户「logo 已更新」，实际还是旧图。失败就把旧文件让开再试一次
            boolean moved = tmpFile.renameTo(f);
            if (!moved) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                moved = tmpFile.renameTo(f);
            }
            if (!moved) return false;
            cached = null;
            return true;
        } catch (Throwable t) {
            // 写到一半失败不要留半截 .tmp：下次换 logo 又会重写，目录里白占一份空间
            try {
                File tmp = new File(c.getFilesDir(), "logo_custom.png.tmp");
                if (tmp.exists()) tmp.delete();
            } catch (Throwable ignored) {
            }
            return false;
        } finally {
            if (scaled != null && !scaled.isRecycled()) scaled.recycle();
        }
    }

    public static void reset(Context c) {
        File f = new File(c.getFilesDir(), "logo_custom.png");
        if (f.exists()) f.delete();
        // 半截的临时文件也清掉，别一直留在私有目录里
        File tmp = new File(c.getFilesDir(), "logo_custom.png.tmp");
        if (tmp.exists()) tmp.delete();
        cached = null;
    }
}