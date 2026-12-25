package cc.fornow.camera;

import android.content.Context;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * 水印样式包（ZIP）：把「全部样式 + 当前设置 + 自定义 logo + 一页说明」打成一个包，
 * 一台机器调好，整个队发过去各自导入，不用每台手机手工配一遍。
 *
 * 为什么不是原来的单个 .json：json 只能带样式，logo 得另外用微信发图，
 * 而且对方不知道该怎么导、导完会不会覆盖自己的。包里那份说明把这两件事写清楚。
 */
public class StylePack {

    public static final String ENTRY_JSON = "水印样式.json";
    public static final String ENTRY_NOTE = "导入说明.txt";
    public static final String ENTRY_LOGO = "logo.png";

    /** 单个条目上限：logo 与 json 都按这个卡，超出整份不带（截断会得到一张坏图） */
    private static final int MAX_LOGO = 4 << 20;

    /** 解包结果；json 为空表示这个包里没有能用的样式 */
    public static class R {
        public String json;
        public byte[] logo;
        public String err;
    }

    /** 魔数判断：ZIP 头就是 "PK\003\004"（空包也会是 PK\005\006） */
    public static boolean isZip(byte[] data) {
        return data != null && data.length > 4 && data[0] == 'P' && data[1] == 'K';
    }

    public static byte[] build(Context ctx, WmConfig cfg) throws Exception {
        String json = WmStyleStore.exportText(ctx, cfg);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bo)) {
            z.setLevel(java.util.zip.Deflater.BEST_SPEED);
            putText(z, ENTRY_JSON, json);
            putText(z, ENTRY_NOTE, note(ctx, cfg));
            File logo = new File(ctx.getFilesDir(), "logo_custom.png");
            // 自定义 logo 是用户自己的图，要原样放进去（LogoStore 存的时候已经缩到 512 长边）。
            // 以前固定只读前 1MB：超过 1MB 的 png 会被截成半截写进包里，对方导入时这张图
            // 根本解不出来，还以为是自己选错了图。宁可整份不带，也不能带一张坏图
            if (logo.exists() && logo.length() > 0 && logo.length() <= MAX_LOGO) {
                byte[] buf = new byte[(int) logo.length()];
                int n = 0;
                try (FileInputStream in = new FileInputStream(logo)) {
                    int got;
                    while (n < buf.length && (got = in.read(buf, n, buf.length - n)) > 0) n += got;
                }
                if (n == buf.length) {
                    z.putNextEntry(new ZipEntry(ENTRY_LOGO));
                    z.write(buf, 0, n);
                    z.closeEntry();
                }
            }
        }
        return bo.toByteArray();
    }

    private static void putText(ZipOutputStream z, String name, String text) throws Exception {
        z.putNextEntry(new ZipEntry(name));
        z.write(text == null ? new byte[0] : text.getBytes("UTF-8"));
        z.closeEntry();
    }

    private static String note(Context ctx, WmConfig cfg) {
        int styles;
        try {
            styles = WmStyleStore.load(ctx).size();
        } catch (Throwable t) {
            styles = 0;
        }
        String fp = SealKey.fingerprint();
        return "小羽水印相机 · 水印样式包\n"
                + "导出时间：" + new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date()) + "\n"
                + "版本：" + BuildConfig.VERSION_NAME + "（versionCode " + BuildConfig.VERSION_CODE + "）\n"
                + "样式套数：" + styles + "\n"
                + (fp.isEmpty() ? "" : "本机签名公钥指纹：" + fp + "\n")
                + "\n包里有什么：\n"
                + "  " + ENTRY_JSON + "  全部样式方案 + 当前这套水印设置\n"
                + "  " + ENTRY_LOGO + "       本机设过自定义 logo 才有，没设过就没有这个文件"
                + "（logo 文件超过 4MB 时也不带，避免发出半截坏图）\n"
                + "  " + ENTRY_NOTE + "  就是这页说明\n"
                + "\n怎么用（批量部署）：\n"
                + "  1. 把这个 zip 发给同事、发到项目群里；\n"
                + "  2. 对方打开小羽水印相机 →「水印编辑 → 导入水印设置」→ 选中这个 zip"
                + "（旧版导出的单个 .json 也照样能导）；\n"
                + "  3. 同名样式会先比对内容：完全一样就跳过，不一样就把导入的那套另存为「原名（导入）」，"
                + "不会覆盖对方本机改过的；\n"
                + "  4. 导入完会自动套用内容最全的一套，回到相机页就能直接拍。\n"
                + "\n注意：包里只有水印样式和 logo，没有照片、视频和台账；"
                + "工程的锁定/归档状态、天气与定位都不会随包同步。\n";
    }

    /** 解包：找 .json 当样式、找 logo.png 当 logo；解不开时 err 里带原因 */
    public static R unpack(byte[] data) {
        R r = new R();
        if (!isZip(data)) {
            r.err = "不是 zip";
            return r;
        }
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry e;
            String fallbackJson = null;
            byte[] fallbackLogoBytes = null;
            while ((e = z.getNextEntry()) != null) {
                String name = e.getName() == null ? "" : e.getName();
                // 只认包内一层：有人把整个文件夹压进来时，名字里带路径，按结尾判断就够。
                // 但包里可能不止一个 .json（别家工具打了 version.json 之类），
                // 先认包里写的「水印样式.json」，认不到才退回「第一个像样的 json」
                String base = name;
                int sl = base.lastIndexOf('/');
                if (sl >= 0) base = base.substring(sl + 1);
                if (base.endsWith(".json")) {
                    String txt = readAll(z, 4 << 20);
                    if (ENTRY_JSON.equals(base)) {
                        if (r.json == null) r.json = txt;
                    } else if (fallbackJson == null && txt != null && txt.contains("\"styles\"")) {
                        fallbackJson = txt;
                    }
                } else if (base.endsWith(".png")) {
                    byte[] b = readAllBytes(z, 4 << 20);
                    if (ENTRY_LOGO.equals(base)) {
                        if (r.logo == null) r.logo = b;
                    } else if (fallbackLogoBytes == null) {
                        fallbackLogoBytes = b;
                    }
                }
                z.closeEntry();
            }
            if (r.json == null) r.json = fallbackJson;
            if (r.logo == null) r.logo = fallbackLogoBytes;
        } catch (Throwable t) {
            if (r.json == null) {
                r.err = t.getMessage() == null ? "这个 zip 打不开" : t.getMessage();
                return r;
            }
            // json 已经读到了，logo 那一项坏了不影响导入样式
        }
        if (r.json == null) r.err = "包里没有水印样式.json";
        return r;
    }

    private static String readAll(ZipInputStream z, int limit) throws Exception {
        byte[] b = readAllBytes(z, limit);
        return b == null ? null : new String(b, "UTF-8");
    }

    private static byte[] readAllBytes(ZipInputStream z, int limit) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = z.read(buf)) > 0) {
            bo.write(buf, 0, n);
            if (bo.size() > limit) throw new Exception("包里的文件过大");
        }
        return bo.toByteArray();
    }
}
