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

    public static Bitmap load(Context c) {
        if (cached != null && !cached.isRecycled()) return cached;
        try {
            File custom = new File(c.getFilesDir(), "logo_custom.png");
            if (custom.exists()) {
                Bitmap b = BitmapFactory.decodeFile(custom.getAbsolutePath());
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

    public static boolean saveCustom(Context c, Bitmap bmp) {
        try {
            File f = new File(c.getFilesDir(), "logo_custom.png");
            // 用自动关闭：以前 compress 抛异常时这个流就漏了，反复换 Logo 会攒下一堆 fd
            try (FileOutputStream fos = new FileOutputStream(f)) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                fos.flush();
            }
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