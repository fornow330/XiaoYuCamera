package cc.fornow.camera;

import android.content.ContentValues;
import android.content.ContentUris;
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

    /**
     * 这条路径是否真落在本相簿目录（或其子目录）里。
     * <p>
     * 查库一律只按 {@code LIKE '%小羽水印相机%'} 做粗筛（省得全表扫），但那样也会把
     * 「小羽水印相机备份」「小羽水印相机2」这类前缀相近的目录一起兜进来：别的目录里
     * 的照片会混进「我的照片」，删除后又因为同名判定成「还在」，台账里那条永远清不掉。
     * 所以取到路径后再按整段目录名判一次：必须出现 {@code /小羽水印相机} 且其后紧跟
     * 路径分隔符（或直接到结尾），才算这一级目录。
     * <p>
     * 兼容三种写法：RELATIVE_PATH（{@code Pictures/小羽水印相机/}，或带子目录
     * {@code Pictures/小羽水印相机/项目A/}）、老系统的 DATA（绝对路径含文件名）、
     * 以及个别设备把 RELATIVE_PATH 补成不带尾斜杠的写法。
     */
    public static boolean inOurAlbum(String path) {
        if (path == null || path.isEmpty()) return false;
        String p = path.replace('\\', '/');
        String key = "/" + ALBUM;
        int at = p.indexOf(key);
        while (at >= 0) {
            // key 自带前导斜杠，命中处就是目录分隔符；ALBUM 之后必须紧跟分隔符或到结尾，
            // 「…/小羽水印相机备份/」这种前缀相近的目录就落不进来
            int next = at + key.length();
            if (next >= p.length() || p.charAt(next) == '/') return true;
            at = p.indexOf(key, at + 1);
        }
        // RELATIVE_PATH 恰好就是「小羽水印相机」（没有 Pictures 前缀、没有尾斜杠）
        return p.equals(ALBUM);
    }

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
        // 名字为空在老系统上会直接崩：new File(dir, null) 抛 NullPointerException，
        // 调用方拿不到「保存失败」，照片就静默丢了。这里补一个带时间的默认名。
        if (fileName == null || fileName.trim().isEmpty()) {
            fileName = "小羽水印_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss",
                    java.util.Locale.US).format(new java.util.Date()) + ".jpg";
        }
        String folder = (subDir == null || subDir.trim().isEmpty()) ? ALBUM : ALBUM + "/" + subDir;

        if (Build.VERSION.SDK_INT >= 29) {
            // 同一秒连拍会撞名，相册里系统会自己改成「xxx (1).jpg」，
            // 而台账存的是没改之前的名字，点开就变成另一张照片。这里先把名字定死。
            String finalName = uniqueName(ctx, folder, fileName);
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, finalName);
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + folder);
            v.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri uri = ctx.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) return null;
            boolean done = false;
            try {
                // 自动关闭：以前存储满时 compress 抛异常，这个流就一直开着，
                // 后面 finally 又把这条记录删了，fd 却漏在那儿
                try (OutputStream os = ctx.getContentResolver().openOutputStream(uri)) {
                    if (os == null) throw new Exception("openOutputStream failed");
                    // compress 存储满/编码失败时返回 false 但不抛异常：
                    // 以前不看返回值，相册里就留下打不开的空图，台账还记了一条
                    if (!bmp.compress(Bitmap.CompressFormat.JPEG, quality, os)) {
                        throw new Exception("jpeg compress failed");
                    }
                    os.flush();
                }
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
            writeExif(ctx, uri, nameTimeMs(finalName));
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
                boolean found = false;
                for (int i = 1; i < 1000; i++) {
                    File t = new File(dir, base + "_" + i + ext);
                    if (!t.exists()) {
                        f = t;
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    // 0~999 这些序号都被占了：以前 f 还是原来那个已有文件，
                    // 接着 FileOutputStream 直接把用户相册里那张老照片覆盖掉、再写成新图，
                    // 老照片就永久没了。这里改用毫秒时间戳岔开，保证一定不覆盖任何已有文件。
                    long stamp = System.currentTimeMillis();
                    int n = 0;
                    do {
                        f = new File(dir, base + "_" + stamp + (n == 0 ? "" : "_" + n) + ext);
                        n++;
                    } while (f.exists() && n < 100);
                }
            }
            // 老系统这条以前没有 try-with-resources：存储满时 compress 抛异常，
            // 流不关、半张图留在相册里，点开就是「文件已损坏」
            try (FileOutputStream fos = new FileOutputStream(f)) {
                // 同 API29 那条：compress 失败只返回 false 不抛异常，必须自己判
                if (!bmp.compress(Bitmap.CompressFormat.JPEG, quality, fos)) {
                    throw new Exception("jpeg compress failed");
                }
                fos.flush();
            } catch (Exception e) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                throw e;
            }
            try {
                androidx.exifinterface.media.ExifInterface exif = new androidx.exifinterface.media.ExifInterface(f);
                // 用真实落盘的文件名取时间：撞名加了「_1」或走了时间戳兜底时，
                // 请求的名字和最终名字不是一个，按请求名取时间就会写错拍摄时刻
                applyExif(exif, nameTimeMs(f.getName()));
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
    /**
     * 相簿目录里已经有同名文件时加 _1、_2…，保证「请求的名字」就是「最终的名字」。
     * <p>
     * 整个「查库判重 + 定名」必须互斥：连拍时两张照片可能几乎同时走到这里
     * （保存走的是两条池线程，快门间隔 850ms，而一张图的编码+EXIF 落盘就可能超过 900ms），
     * 两边的判重都查在对方 insert 之前，就会定出同一个名字；系统随后把后者改成
     * 「xxx (1).jpg」，台账记的还是原名，点开就变成另一张照片。
     */
    private static synchronized String uniqueName(Context ctx, String folder, String fileName) {
        if (fileName == null || fileName.isEmpty()) return fileName;
        String base = fileName, ext = "";
        int dot = fileName.lastIndexOf('.');
        if (dot > 0) {
            base = fileName.substring(0, dot);
            ext = fileName.substring(dot);
        }
        String cur = base + ext;
        // 这里承诺的是「请求的名字就是最终的名字」：以前是 for 循环，第 199 号存在时
        // 循环体已把 cur 换成 base_199 却没再查一次，直接把一个已存在的名字返回去，
        // 系统随后给这张改名成「xxx (1).jpg」，台账记的名字和相簿里的又对不上。
        // 改成先查再定，序号用尽就改用毫秒时间戳岔开，和老系统那条口径一致
        int i = 0;
        while (existsInAlbum(ctx, folder, cur)) {
            i++;
            if (i < 200) {
                cur = base + "_" + i + ext;
            } else {
                long stamp = System.currentTimeMillis();
                cur = base + "_" + stamp + ext;
                int k = 0;
                while (existsInAlbum(ctx, folder, cur) && k < 100) {
                    cur = base + "_" + stamp + "_" + (++k) + ext;
                }
                break;
            }
        }
        return cur;
    }

    private static boolean existsInAlbum(Context ctx, String folder, String name) {
        // 相册里 RELATIVE_PATH 存的是「Pictures/目录/」，末尾那个斜杠有早有晚。
        // 以前用 =? 精确比对 "Pictures/目录"，只要系统多存了一个斜杠就永远查不到，
        // 同名判断失效 → 同一秒连拍照样被系统改名（「xxx (1).jpg」），台账就记错名字了。
        String want = (Environment.DIRECTORY_PICTURES + "/" + folder).replace('\\', '/');
        if (want.endsWith("/")) want = want.substring(0, want.length() - 1);
        // 查的时候就把目录带上：只按文件名查会把别的目录里的同名照片一起捞回来，
        // 再在 Java 端逐行比目录，多出一堆无关行。目录用两种斜杠形态精确比对，
        // 不用 LIKE——项目简称里可能带下划线，LIKE 里它是单字符通配符，会匹配到别的目录
        try (android.database.Cursor c = ctx.getContentResolver().query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Images.Media._ID, MediaStore.Images.Media.RELATIVE_PATH},
                MediaStore.Images.Media.DISPLAY_NAME + "=? AND ("
                        + MediaStore.Images.Media.RELATIVE_PATH + "=? OR "
                        + MediaStore.Images.Media.RELATIVE_PATH + "=?)",
                new String[]{name, want + "/", want}, null)) {
            if (c == null) return false;
            while (c.moveToNext()) {
                String rel = c.getString(1);
                if (rel == null) continue;
                String norm = rel.replace('\\', '/');
                if (norm.endsWith("/")) norm = norm.substring(0, norm.length() - 1);
                if (norm.equals(want)) return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 本相簿里现有的全部文件名，一次查完。
     * 相簿页「我的照片」「删照片后回查」和台账「这条记录的照片还在不在」过去各写了一份
     * 几乎一样的查库代码，口径漂移过一次（改了相簿那边、忘了台账那边）。
     * 现在只留这一处，谁要用都从这里拿。
     * <p>
     * 返回 {@code null} 表示这次没查成（相册服务异常、权限刚被收回）：调用方必须按
     * 「不确定」处理——当成空集会被理解成「照片全被删了」。
     */
    public static java.util.HashSet<String> albumNames(Context ctx) {
        java.util.HashSet<String> out = new java.util.HashSet<>();
        android.database.Cursor c = null;
        boolean ok = false;
        try {
            String col = Build.VERSION.SDK_INT >= 29
                    ? MediaStore.Images.Media.RELATIVE_PATH
                    : MediaStore.Images.Media.DATA;
            c = ctx.getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Images.Media.DISPLAY_NAME, col},
                    col + " LIKE ?", new String[]{"%" + ALBUM + "%"}, null);
            if (c != null) {
                while (c.moveToNext()) {
                    // SQL 只做 LIKE 粗筛，这里按整段目录名再判一次；
                    // 路径列为空时按「在本相簿」处理，少判一次只会多留一条，不会误删
                    String path = c.getString(1);
                    if (path != null && !path.isEmpty() && !inOurAlbum(path)) continue;
                    String n = c.getString(0);
                    if (n != null && !n.isEmpty()) out.add(n);
                }
                ok = true;
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        return ok ? out : null;
    }

    /**
     * 在本相簿里按文件名定位那张照片（台账「打开照片」「分享照片」用）。
     * 只按文件名查会把别的目录里的同名照片一起捞回来，所以带上目录条件粗筛，
     * 再按整段目录名（{@link #inOurAlbum}）在 Java 端精确判一次。
     *
     * @param uncertain 可为 null；传长度为 1 的 boolean[] 时回填「这次查询没成功」，
     *                  调用方据此按「不确定」处理，而不是当成「照片不存在」
     */
    public static Uri findInAlbum(Context ctx, String name, boolean[] uncertain) {
        if (name == null || name.isEmpty()) return null;
        android.database.Cursor c = null;
        // 29 起用 VOLUME_EXTERNAL：跨卷（SD 卡里也放过照片的）才找得到；老系统没有这个卷概念
        Uri base = Build.VERSION.SDK_INT >= 29
                ? MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        try {
            String col = Build.VERSION.SDK_INT >= 29
                    ? MediaStore.MediaColumns.RELATIVE_PATH : MediaStore.MediaColumns.DATA;
            c = ctx.getContentResolver().query(base,
                    new String[]{MediaStore.MediaColumns._ID, col},
                    MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + col + " LIKE ?",
                    new String[]{name, "%" + ALBUM + "%"},
                    MediaStore.MediaColumns.DATE_ADDED + " DESC");
            if (c != null) {
                while (c.moveToNext()) {
                    String path = c.getString(1);
                    if (path != null && !path.isEmpty() && !inOurAlbum(path)) continue;
                    return ContentUris.withAppendedId(base, c.getLong(0));
                }
            }
        } catch (Throwable t) {
            if (uncertain != null && uncertain.length > 0) uncertain[0] = true;
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    /**
     * 从相片路径里取出「项目」这一层目录名。
     * Pictures/小羽水印相机/项目A/xxx.jpg → 项目A；直接放在根目录 → 空串。
     * 照片按项目分子目录存，相簿里全混在一起时按项目筛要靠它。
     */
    public static String subOf(String path) {
        if (path == null || path.isEmpty()) return "";
        String p = path.replace('\\', '/');
        // 必须按整段目录名匹配：只找 "/小羽水印相机" 会把 "小羽水印相机备份/项目A" 也当成我们的相簿，
        // 取出来是「备份」这种假项目名
        int at = p.indexOf("/" + ALBUM + "/");
        if (at < 0) return "";
        String rest = p.substring(at + 1 + ALBUM.length());
        if (rest.startsWith("/")) rest = rest.substring(1);
        if (rest.isEmpty()) return "";
        int slash = rest.indexOf('/');
        // 没有下一层斜杠说明这段就是文件名（老系统 DATA 列是整段绝对路径，末段是名字）
        if (slash < 0) return "";
        String sub = rest.substring(0, slash);
        if (sub.contains(".")) return "";
        return sub;
    }

    /** 回查这张图在相册里的真实文件名（万一系统还是改了名，就用它，别让台账记错） */
    public static String displayNameOf(Context ctx, Uri uri) {
        if (uri == null) return null;
        try (android.database.Cursor c = ctx.getContentResolver().query(uri,
                new String[]{MediaStore.Images.Media.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 存进去以后这张图到底叫什么：新系统查相册，老系统取文件路径名 */
    public static String actualName(Context ctx, Uri uri) {
        if (uri == null) return null;
        try {
            if (Build.VERSION.SDK_INT >= 29) return displayNameOf(ctx, uri);
            String p = uri.getPath();
            if (p != null) return new File(p).getName();
        } catch (Throwable ignored) {
        }
        return null;
    }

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
        // 机型必须写真机子的：以前写死「小羽水印相机」，换机拍的照片在 EXIF 里分不出是谁拍的
        exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_MAKE,
                (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim()));
        exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_MODEL,
                (Build.MODEL == null ? "" : Build.MODEL.trim()));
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
