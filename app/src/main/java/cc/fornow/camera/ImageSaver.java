package cc.fornow.camera;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/** 把 Bitmap 直接写入系统相册（Pictures/小羽水印相机） */
public class ImageSaver {

    public static final String ALBUM = "小羽水印相机";

    public static boolean saveJpeg(Context ctx, Bitmap bmp, String fileName, int quality) throws Exception {
        return saveJpeg(ctx, bmp, fileName, quality, null);
    }

    /** subDir：相对「小羽水印相机」的子目录，一般就是项目简称 */
    public static boolean saveJpeg(Context ctx, Bitmap bmp, String fileName, int quality, String subDir)
            throws Exception {
        if (bmp == null || bmp.isRecycled()) return false;
        String folder = (subDir == null || subDir.trim().isEmpty()) ? ALBUM : ALBUM + "/" + subDir;

        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + folder);
            v.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri uri = ctx.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) return false;
            boolean done = false;
            try {
                OutputStream os = ctx.getContentResolver().openOutputStream(uri);
                if (os == null) throw new Exception("openOutputStream failed");
                bmp.compress(Bitmap.CompressFormat.JPEG, quality, os);
                os.flush();
                os.close();
                done = true;
            } finally {
                // 失败时把 pending 状态一并清掉，避免相册里留下打不开的空图
                ContentValues finish = new ContentValues();
                finish.put(MediaStore.Images.Media.IS_PENDING, 0);
                ctx.getContentResolver().update(uri, finish, null, null);
                if (!done) ctx.getContentResolver().delete(uri, null, null);
            }
            return done;
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), folder);
            if (!dir.exists() && !dir.mkdirs()) return false;
            // 连拍同秒会重名，老系统这里会直接覆盖掉上一张，撞名就加序号
            File f = new File(dir, fileName);
            if (f.exists()) {
                String base = fileName, ext = "";
                int dot = fileName.lastIndexOf('.');
                if (dot > 0) {
                    base = fileName.substring(0, dot);
                    ext = fileName.substring(dot);
                }
                for (int i = 1; i < 1000; i++) {
                    File t = new File(dir, base + "_" + i + ext);
                    if (!t.exists()) {
                        f = t;
                        break;
                    }
                }
            }
            FileOutputStream fos = new FileOutputStream(f);
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, fos);
            fos.flush();
            fos.close();
            MediaScannerConnection.scanFile(ctx, new String[]{f.getAbsolutePath()},
                    new String[]{"image/jpeg"}, null);
            return true;
        }
    }
}