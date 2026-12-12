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
        return saveJpegUri(ctx, bmp, fileName, quality, subDir) != null;
    }

    /**
     * 同 saveJpeg，但把写进去的那张图返回出来（批量出图后接着排 PDF 要用）。
     * 失败返回 null。
     */
    public static Uri saveJpegUri(Context ctx, Bitmap bmp, String fileName, int quality, String subDir)
            throws Exception {
        if (bmp == null || bmp.isRecycled()) return null;
        String folder = (subDir == null || subDir.trim().isEmpty()) ? ALBUM : ALBUM + "/" + subDir;

        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + folder);
            v.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri uri = ctx.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) return null;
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
            if (!done) return null;
            // pending 状态没关之前用 "rw" 打开常被系统拒绝，EXIF 写不进去，
            // 拍摄时间就丢了（下次导入只能退回文件名/入库时间）。这里改成关掉 pending 后再写。
            writeExif(ctx, uri, nameTimeMs(fileName));
            return uri;
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), folder);
            if (!dir.exists() && !dir.mkdirs()) return null;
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
            // 老系统这条以前没有 try-with-resources：存储满时 compress 抛异常，
            // 流不关、半张图留在相册里，点开就是「文件已损坏」
            try (FileOutputStream fos = new FileOutputStream(f)) {
                bmp.compress(Bitmap.CompressFormat.JPEG, quality, fos);
                fos.flush();
            } catch (Exception e) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                throw e;
            }
            try {
                androidx.exifinterface.media.ExifInterface exif = new androidx.exifinterface.media.ExifInterface(f);
                applyExif(exif, nameTimeMs(fileName));
                exif.saveAttributes();
            } catch (Throwable ignored) {
            }
            MediaScannerConnection.scanFile(ctx, new String[]{f.getAbsolutePath()},
                    new String[]{"image/jpeg"}, null);
            return Uri.fromFile(f);
        }
    }

    /** 从「小羽水印_20261210_233116.jpg」这样的文件名里取回拍摄时刻，取不到用当前时间 */
    /**
     * 从「小羽水印_20261210_093512.jpg」里取拍摄时刻。
     * 旧写法用 lastIndexOf('_') 截 15 位，但名字里有两个下划线，截出来是「093512.jpg」，
     * 解析必然失败、回落到保存时刻，EXIF 里的拍摄时间就一直差几十秒。改成认 yyyyMMdd_HHmmss 这整段。
     */
    private static long nameTimeMs(String fileName) {
        if (fileName != null && !fileName.isEmpty()) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(\\d{8})_(\\d{6})").matcher(fileName);
            String tag = null;
            while (m.find()) tag = m.group(1) + "_" + m.group(2);
            if (tag != null) {
                try {
                    java.text.SimpleDateFormat f =
                            new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US);
                    f.setLenient(false);
                    java.util.Date d = f.parse(tag);
                    if (d != null) return d.getTime();
                } catch (Throwable ignored) {
                }
            }
        }
        return System.currentTimeMillis();
    }

    private static void applyExif(androidx.exifinterface.media.ExifInterface exif, long ms) {
        String dt = new java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US)
                .format(new java.util.Date(ms));
        exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME_ORIGINAL, dt);
        exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME, dt);
        exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME_DIGITIZED, dt);
        exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_MAKE, "fornow");
        exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_MODEL, "小羽水印相机");
        exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_SOFTWARE, "小羽水印相机");
        // 写进去的图已经是正的，方向显式标成 NORMAL，免得个别机型的图库再自己转一次
        exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                String.valueOf(androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL));
    }

    /**
     * 给刚写入相册的 JPEG 补 EXIF：照片拷到电脑、发到微信里也能看到拍摄时间。
     * 失败就放弃，不影响照片本身。
     */
    private static void writeExif(Context ctx, Uri uri, long ms) {
        try (android.os.ParcelFileDescriptor pfd =
                     ctx.getContentResolver().openFileDescriptor(uri, "rw")) {
            if (pfd == null) return;
            androidx.exifinterface.media.ExifInterface exif =
                    new androidx.exifinterface.media.ExifInterface(pfd.getFileDescriptor());
            applyExif(exif, ms);
            exif.saveAttributes();
        } catch (Throwable ignored) {
        }
    }
}
