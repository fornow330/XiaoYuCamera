package cc.fornow.camera;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 照片台账：每拍一张就往本地追加一条记录，之后可以导成 CSV（Excel 直接打开），
 * 也能让 PDF 报告按每张照片自己的拍摄信息出页，而不是全用最后一组配置。
 */
public class RecordStore {

    private static final String FILE = "records.jsonl";

    /** 一条留痕记录 */
    public static class Rec {
        /** 只有搜索用：七个字段的小写拼接缓存，不进 json */
        public transient String lowText;
        /** 老记录没有 verify 时按字段现算的校验码，算一次就存这儿；改过文字要清空重算 */
        public transient String codeCache;
        /** codeCache 是按哪一串原文算出来的：原文没变就复用，列表反复绑定同一行不必再算 SHA */
        public transient String codeRaw;
        public long ts;
        public String project = "";
        public String unit = "";
        public String area = "";
        public String content = "";
        public String problem = "";
        public String loc = "";
        public String weather = "";
        public String verify = "";
        /** 设备私钥对原文（尺寸+时间+六个字段）的签名：证明这条是这台机器写的、事后没改过 */
        public String sig = "";
        public String file = "";
        /** 唯一键：补录记录没有文件名，改记录时靠它定位 */
        public String key = "";
        public int w, h;
        /** cam 现场拍 / add 相册补加水印 */
        public String src = "cam";

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("ts", ts);
                o.put("project", project);
                o.put("unit", unit);
                o.put("area", area);
                o.put("content", content);
                o.put("problem", problem);
                o.put("loc", loc);
                o.put("weather", weather);
                o.put("verify", verify);
                o.put("sig", sig);
                o.put("file", file);
                o.put("key", key);
                o.put("w", w);
                o.put("h", h);
                o.put("src", src);
            } catch (Throwable ignored) {
            }
            return o;
        }

        static Rec from(JSONObject o) {
            Rec r = new Rec();
            r.ts = o.optLong("ts", 0);
            r.project = o.optString("project", "");
            r.unit = o.optString("unit", "");
            r.area = o.optString("area", "");
            r.content = o.optString("content", "");
            r.problem = o.optString("problem", "");
            r.loc = o.optString("loc", "");
            r.weather = o.optString("weather", "");
            r.verify = o.optString("verify", "");
            r.sig = o.optString("sig", "");
            r.file = o.optString("file", "");
            r.key = o.optString("key", "");
            if (r.key.isEmpty()) {
                // 老数据没有 key，用时间+内容算一个稳定的，读写都不受影响
                r.key = "t" + r.ts + "-" + Integer.toHexString((r.area + "|" + r.content).hashCode());
            }
            r.w = o.optInt("w", 0);
            r.h = o.optInt("h", 0);
            r.src = o.optString("src", "cam");
            return r;
        }
    }

    private static File file(Context c) {
        return new File(c.getFilesDir(), FILE);
    }

    /** 撞键时用来岔开的序号（只在本进程内保证递增，键只需要在本机台账里唯一） */
    private static final java.util.concurrent.atomic.AtomicInteger KEY_SEQ =
            new java.util.concurrent.atomic.AtomicInteger();

    /**
     * 台账尾部一段原文（最多 8KB，够放几十条）。撞键只可能发生在「刚刚追加的相邻几条」里
     * （同毫秒同区域同内容的两次补录是连着写进去的），以前为了查这个键是否重复，
     * 每次 add 都走 list(ctx) 把整本台账解析一遍：缓存没热时（比如刚开机拍第一张）就是几 MB
     * 的文件 + 几千行 JSON，白白拖慢这一张的保存。
     */
    private static String tailLines(Context ctx) {
        File f = file(ctx);
        if (!f.exists() || f.length() <= 0) return "";
        long from = Math.max(0, f.length() - 8192);
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            raf.seek(from);
            int n = (int) Math.min(8192, f.length() - from);
            byte[] buf = new byte[n];
            int read = 0;
            while (read < n) {
                int k = raf.read(buf, read, n - read);
                if (k <= 0) break;
                read += k;
            }
            String s = new String(buf, 0, read, StandardCharsets.UTF_8);
            // 从文件中间开始读的第一行必然是半行（还可能切在中文半个字符上），直接丢掉
            if (from > 0) {
                int nl = s.indexOf('\n');
                s = nl >= 0 ? s.substring(nl + 1) : "";
            }
            return s;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 键是否已经出现在这段尾部原文里：key 的值是 hex 加连字符，不含引号，按 JSON 片段直接比就行 */
    private static boolean keyInTail(String tail, String key) {
        return tail != null && !tail.isEmpty() && tail.contains("\"key\":\"" + key + "\"");
    }

    /** 追加一条；返回 false 表示没写进台账（照片已存但台账缺一条，调用方要提示用户） */
    public static synchronized boolean add(Context ctx, Rec r) {
        if (r == null) return false;
        // 文字补录没有照片文件名，以前这里直接 return，补录的记录根本没落盘。
        // 但只填了「检查问题」「地点」「区域」的补录同样有留痕价值，只看文件名+区域+内容
        // 会把这些记录静默丢掉——只要有任何一项文字就算有效
        if (safe(r.file).isEmpty()
                && safe(r.area).trim().isEmpty() && safe(r.content).trim().isEmpty()
                && safe(r.problem).trim().isEmpty() && safe(r.loc).trim().isEmpty()
                && safe(r.weather).trim().isEmpty() && safe(r.project).trim().isEmpty()) return false;
        if (r.key.isEmpty()) {
            r.key = Long.toHexString(System.currentTimeMillis()) + "-"
                    + Integer.toHexString((r.area + "|" + r.content).hashCode());
        }
        // 同一毫秒里连点两次补录、区域和内容还填一样，键就会撞成一个。
        // 改台账是按键找第一条的，改上面那条实际会改到下面那条，所以这里补个序号岔开。
        String tailTxt = tailLines(ctx);
        if (keyInTail(tailTxt, r.key)) {
            r.key = r.key + "-" + KEY_SEQ.incrementAndGet();
            while (keyInTail(tailTxt, r.key)) r.key = r.key + "-" + KEY_SEQ.incrementAndGet();
        }
        // 落盘前用设备密钥签一下：签的就是照片上印校验码用的同一串原文。
        // 只签「有照片尺寸的」——纯文字补录没有照片，签了也证明不了什么；
        // 本机建不出密钥时 sign 返回空串，往下一切照旧（只是没有签名）
        if (safe(r.sig).isEmpty() && r.w > 0 && r.h > 0) {
            r.sig = SealKey.sign(rawText(r.w, r.h, timeText(r.ts),
                    r.project, r.area, r.content, r.problem, r.unit));
        }
        File ledger = file(ctx);
        // 上一次写到一半（进程被杀、断电）会在文件末尾留下半行 JSON：直接把新记录接上去，
        // 两条会粘成一行，读取时整行解析失败被跳过，这张照片就静默地没进台账。
        // 追加前先把结尾补齐换行，宁可多一个空行。
        try {
            if (ledger.exists() && ledger.length() > 0) {
                boolean tailOk = false;
                try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(ledger, "r")) {
                    raf.seek(ledger.length() - 1);
                    tailOk = raf.read() == '\n';
                }
                if (!tailOk) {
                    try (FileOutputStream tail = new FileOutputStream(ledger, true)) {
                        tail.write('\n');
                        tail.flush();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try (FileOutputStream fos = new FileOutputStream(ledger, true)) {
            fos.write((r.toJson().toString() + "\n").getBytes(StandardCharsets.UTF_8));
            fos.flush();
            File f = ledger;
            long stamp = f.length() * 31L + f.lastModified();
            // 缓存还热着就直接插到最前，省掉「拍一张就重新解析几千行」的开销；
            // 补录的时间可能比最新一条更早，那种情况老实作废重读
            if (cache != null) {
                if (cache.isEmpty() || r.ts >= cache.get(0).ts) {
                    cache.add(0, r);
                    cacheStamp = stamp;
                } else {
                    invalidate();
                }
            } else {
                invalidate();
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 这条记录的文字是否还和照片上印的一致。
     * 拍照时 verify 是按「宽高 + 水印时间 + 项目/区域/内容/问题/单位」算的；
     * 之后在台账里改过这些字段，重算出来的就对不上了（照片上印的还是老文字）。
     * 没照片、或本来就没有校验码的记录不算不一致。
     */
    public static boolean consistent(Rec r) {
        if (r == null) return true;
        String now = computeCode(r);
        if (!(r.verify == null || r.verify.isEmpty() || now.isEmpty() || now.equals(r.verify.trim()))) {
            return false;
        }
        // 有签名的还要验签：签名是拍照时对同一串原文签的，文字改过（或签名不是这台机器出的）就验不过
        if (r.w > 0 && r.h > 0 && r.sig != null && !r.sig.isEmpty()) {
            int v = SealKey.verify(rawText(r.w, r.h, timeText(r.ts),
                    r.project, r.area, r.content, r.problem, r.unit), r.sig);
            // v == -1 是本机没有那把钥匙（重装系统/换机/清了 Keystore），证明不了但也不能算被改
            if (v == 0) return false;
        }
        return true;
    }

    /**
     * 签名状态：2 验签通过 / 1 没有签名（老记录或本机不支持）/ 0 验签失败（内容被改过）/ 3 本机验不了
     * 详情页、台账列表按这个如实说，别把「没签名」说成「已验真」。
     */
    public static int sigState(Rec r) {
        if (r == null || r.w <= 0 || r.h <= 0) return 1;
        if (r.sig == null || r.sig.isEmpty()) return 1;
        int v = SealKey.verify(rawText(r.w, r.h, timeText(r.ts),
                r.project, r.area, r.content, r.problem, r.unit), r.sig);
        return v == 1 ? 2 : v == 0 ? 0 : 3;
    }

    /** 台账里那条记录的「原文」：宽高 + 水印时间 + 项目/区域/内容/问题/单位。
     *  顺序和分隔符都不能动——照片上印的校验码、台账里的签名都按这一串算 */
    public static String rawText(int w, int h, String timeText, String project, String area,
                                 String content, String problem, String unit) {
        return w + "x" + h + "|" + safe(timeText) + "|" + safe(project) + "|" + safe(area)
                + "|" + safe(content) + "|" + safe(problem) + "|" + safe(unit);
    }

    /** 时间格式器：SimpleDateFormat 建一次要编译格式串，这里每条记录都要问一次时间文本，
     *  却又不能共用同一个实例（它不是线程安全的），所以按线程各留一个 */
    private static final ThreadLocal<java.text.SimpleDateFormat> TSF =
            new ThreadLocal<java.text.SimpleDateFormat>() {
                @Override
                protected java.text.SimpleDateFormat initialValue() {
                    return new java.text.SimpleDateFormat("yyyy.MM.dd HH:mm:ss", java.util.Locale.US);
                }
            };

    /** 台账时间戳 → 水印上的时间文本（和拍照时同一个格式、同一个 Locale） */
    public static String timeText(long ts) {
        try {
            java.text.SimpleDateFormat f = TSF.get();
            if (f == null) return "";
            return f.format(new java.util.Date(ts));
        } catch (Throwable t) {
            return "";
        }
    }

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    /** 把前 n 个字节按大写两位十六进制拼到 sb 后面。
     *  以前热路径上用 String.format("%02X")，每次都要新建 Formatter、再解析一遍格式串，
     *  比直接查表慢几十倍：台账列表一滑、日报/PDF 一整册、加水印页拖动预览，都是逐条在算 */
    public static void hexInto(StringBuilder sb, byte[] d, int n) {
        if (sb == null || d == null) return;
        int m = Math.min(n, d.length);
        for (int i = 0; i < m; i++) {
            int b = d[i] & 0xFF;
            sb.append(HEX[b >> 4]).append(HEX[b & 0x0F]);
        }
    }

    /** 缓存：文件大小+时间没变就不重新解析（台账、日报、PDF 会各读一次） */
    private static List<Rec> cache;
    private static long cacheStamp = -1;

    private static void invalidate() {
        cache = null;
        cacheStamp = -1;
    }

    /** 全部记录，按时间倒序 */
    public static synchronized List<Rec> list(Context ctx) {
        File f = file(ctx);
        if (!f.exists()) {
            cache = null;
            return new ArrayList<>();
        }
        long stamp = f.length() * 31L + f.lastModified();
        if (cache != null && stamp == cacheStamp) return new ArrayList<>(cache);

        List<Rec> out = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                try {
                    out.add(Rec.from(new JSONObject(line)));
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        out.sort((a, b) -> Long.compare(b.ts, a.ts));
        cache = out;
        cacheStamp = stamp;
        return new ArrayList<>(out);
    }

    /** 照片被删掉时把台账里对应的那条也去掉 */
    /** 批量删（相册多选删除用），只重写一次文件 */
    /** 清理前先归档一份，万一误清还能从 records_deleted.jsonl 里捞回来 */
    public static synchronized void archive(Context ctx, java.util.List<Rec> list) {
        if (list == null || list.isEmpty()) return;
        try (FileOutputStream fos = new FileOutputStream(
                new File(ctx.getFilesDir(), "records_deleted.jsonl"), true)) {
            for (Rec r : list) {
                fos.write((r.toJson().toString() + "\n").getBytes(StandardCharsets.UTF_8));
            }
            fos.flush();
        } catch (Throwable ignored) {
        }
    }

    public static synchronized void removeByNames(Context ctx, java.util.Collection<String> fileNames) {
        if (fileNames == null || fileNames.isEmpty()) return;
        java.util.HashSet<String> set = new java.util.HashSet<>();
        for (String n : fileNames) {
            // 空文件名绝对不能进集合：文字补录的记录 file 就是空串，
            // 以前传入集合里混进一个 ""（系统那页没查到 DISPLAY_NAME 时），
            // 这些「没有照片、纯文字补录」的记录会被一起清掉
            if (n != null && !n.isEmpty()) set.add(n);
        }
        if (set.isEmpty()) return;
        List<Rec> all = list(ctx);
        List<Rec> keep = new ArrayList<>();
        for (Rec r : all) {
            if (r.file == null || !set.contains(r.file)) keep.add(r);
        }
        if (keep.size() != all.size()) rewrite(ctx, keep);
    }

    /**
     * 就地改一条记录（按文件名定位），整份文件重写一次。
     * 注意：照片上的水印是烧死的，改台账不会改照片，只在台账/CSV/PDF 里生效。
     */
    public static synchronized boolean update(Context ctx, Rec changed) {
        if (changed == null) return false;
        if (changed.file == null) changed.file = "";
        List<Rec> all = list(ctx);
        int at = -1;
        // 先按唯一键找。以前是「有文件名就先按文件名找」：不同项目/区域各存一个子目录，
        // 同一秒拍的两张（或导入的老照片）可能在两个子目录里同名，
        // 改 A 项目那条会改到 B 项目那条的头上，改完两边内容都乱了
        if (!changed.key.isEmpty()) {
            for (int i = 0; i < all.size(); i++) {
                if (changed.key.equals(all.get(i).key)) {
                    at = i;
                    break;
                }
            }
        }
        // 老记录（还没 key 字段的版本留下的）才退回按文件名找
        if (at < 0 && !changed.file.isEmpty()) {
            for (int i = 0; i < all.size(); i++) {
                if (changed.file.equals(all.get(i).file)) {
                    at = i;
                    break;
                }
            }
        }
        if (at < 0) return false;
        // 文字改了，之前按老文字算好的校验码就作废了：不清掉的话列表/导出还印旧码
        changed.codeCache = null;
        all.set(at, changed);
        // 只有台账真的落到盘上才算改成功，写不进去要如实返回 false
        return rewrite(ctx, all);
    }

    public static synchronized void removeByName(Context ctx, String fileName) {
        if (fileName == null || fileName.isEmpty()) return;
        List<Rec> all = list(ctx);
        boolean changed = false;
        java.util.Iterator<Rec> it = all.iterator();
        while (it.hasNext()) {
            if (fileName.equals(it.next().file)) {
                it.remove();
                changed = true;
            }
        }
        if (!changed) return;
        rewrite(ctx, all);
    }

    public static synchronized void clear(Context ctx) {
        rewrite(ctx, new ArrayList<>());
    }

    private static boolean rewrite(Context ctx, List<Rec> list) {
        File f = file(ctx);
        // 以前直接打开原文件截断重写：改写中途进程被杀或手机断电，整本台账就只剩半截甚至全空。
        // 现在先写同目录的 .tmp，写完 fsync 再原子改名，中途失败原文件保持不动。
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        boolean ok = false;
        try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
            for (Rec r : list) {
                fos.write((r.toJson().toString() + "\n").getBytes(StandardCharsets.UTF_8));
            }
            fos.flush();
            try {
                fos.getFD().sync();
            } catch (Throwable ignored) { }
            ok = true;
        } catch (Throwable ignored) {
        }
        boolean written = false;
        if (ok) {
            if (tmp.renameTo(f)) {
                written = true;
            } else {
                // rename 失败（少见的文件系统）时退回直接覆盖
                boolean copied = false;
                try (FileOutputStream fos = new FileOutputStream(f, false)) {
                    for (Rec r : list) {
                        fos.write((r.toJson().toString() + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                    fos.flush();
                    copied = true;
                } catch (Throwable ignored) { }
                if (copied) {
                    written = true;
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
                // 覆盖也失败时 tmp 里是刚写好的完整台账，别跟着删：
                // 以前这里无条件删，等于把唯一一份新数据也扔掉，旧台账还停在原文件里
            }
        } else {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
        invalidate();
        // 写失败时要如实回给调用方：以前这里不返回结果，台账页点「保存」
        // 照样提示「已改」，退出重进才发现一个字都没落盘
        return written;
    }

    /**
     * 一条记录的校验码：有就用记录的，没有就当场按同样的算法重算一遍。
     * 以前一条记录如果没带码（老版本拍的、或者从别处补进来的），日报和台账里就是空的，
     * 甲方拿册子对不上照片。这里按「宽高 + 水印时间 + 六个字段」重算，算法和拍照时完全一致，
     * 只要这条记录没被改过文字，重算出来的就是照片上印的那一串。
     */
    public static String code(Rec r) {
        if (r == null) return "";
        if (r.verify != null && !r.verify.trim().isEmpty()) return r.verify.trim();
        // 台账列表每绑定一行、CSV 每导一条都会问一次校验码。老记录（没存 verify）以前每次
        // 现建一个 SimpleDateFormat 再算一遍 SHA-256，几百条老记录一滑屏就是几百次，
        // 列表明显发涩。同一条记录的文字不变，算出来的码就不变，算一次记住
        return computeCode(r);
    }

    /**
     * 按记录的当前字段现算校验码（拍照时就是这么算的，见 MainActivity.verifyOf）。
     * 算之前先看原文串有没有变：台账列表每绑定一行都会问一次「码还一致吗」，
     * 同一条记录文字没改就不该每次重跑一遍 SHA-256。
     */
    public static String computeCode(Rec r) {
        if (r == null || r.w <= 0 || r.h <= 0) return "";
        try {
            String raw = rawText(r.w, r.h, timeText(r.ts),
                    r.project, r.area, r.content, r.problem, r.unit);
            if (r.codeCache != null && raw.equals(r.codeRaw)) return r.codeCache;
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(
                    raw.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder("#");
            hexInto(sb, d, 4);
            String c = sb.toString();
            r.codeCache = c;
            r.codeRaw = raw;
            return c;
        } catch (Throwable t) {
            return "";
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    /**
     * 整册指纹：把这批记录按固定规则（时间升序 + 台账里每个可改字段）串起来算 SHA-256，取前 8 字节。
     * 印在册子页脚和 CSV 末尾，甲方留底后，事后往册子里塞一条/改一条，指纹就对不上。
     */
    public static String bookPrint(java.util.List<Rec> rows) {
        try {
            java.util.List<Rec> copy = new java.util.ArrayList<>(rows);
            copy.sort((a, b) -> {
                int c = Long.compare(a.ts, b.ts);
                return c != 0 ? c : String.valueOf(a.file).compareTo(String.valueOf(b.file));
            });
            StringBuilder sb = new StringBuilder();
            for (Rec r : copy) {
                sb.append(r.ts).append('|')
                        .append(r.file == null ? "" : r.file).append('|')
                        // 以前只串了 区域/内容/问题/校验码 四栏，改了「项目名称」「单位名称」
                        // 「地点」「天气」这几栏，整册指纹一点不变 —— 软件里却写着「改一条就对不上」，
                        // 等于给了个假的防改承诺。这里把台账里能改的字段都串进去
                        .append(r.project == null ? "" : r.project).append('|')
                        .append(r.unit == null ? "" : r.unit).append('|')
                        .append(r.area == null ? "" : r.area).append('|')
                        .append(r.content == null ? "" : r.content).append('|')
                        .append(r.problem == null ? "" : r.problem).append('|')
                        .append(r.loc == null ? "" : r.loc).append('|')
                        .append(r.weather == null ? "" : r.weather).append('|')
                        .append(r.verify == null ? "" : r.verify).append('|')
                        // 签名也串进去：把某条换成「别处拍的、签名对不上」的照片，
                        // 整册指纹必须跟着变，不然「改一条就对不上」这句话就只对了一半
                        .append(r.sig == null ? "" : r.sig).append('\n');
            }
            byte[] h = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder("XYW-");
            hexInto(hex, h, 8);
            return hex.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 导出台账 CSV，返回写入的条数；-1 表示失败 */
    public static int exportCsv(Context ctx) {
        return exportCsv(ctx, 0L, Long.MAX_VALUE, null, "照片台账");
    }

    /** 按时间范围和项目筛选导出，fileName 前缀由调用方给（例如「照片台账_近7天」） */
    public static int exportCsv(Context ctx, long from, long to, String project, String fileName) {
        List<Rec> all = new ArrayList<>();
        for (Rec r : list(ctx)) {
            if (r.ts < from || r.ts > to) continue;
            // 台账里的项目名可能带前后空格（早期手工录入留下的），选项目导出时
            // 菜单传进来的是 trim 过的名字，直接 equals 会全部筛掉，报「这个时间段没有记录」
            if (project != null && !project.trim().isEmpty()
                    && !project.trim().equals((r.project == null ? "" : r.project).trim())) continue;
            all.add(r);
        }
        return writeCsv(ctx, all, fileName);
    }

    /** 按调用方给好的记录集合导出（台账「当前筛选结果」用），返回写入条数；-1 表示失败 */
    public static int exportCsv(Context ctx, List<Rec> subset, String fileName) {
        List<Rec> all = subset == null ? new ArrayList<Rec>() : new ArrayList<>(subset);
        if (all.isEmpty()) return 0;
        return writeCsv(ctx, all, fileName);
    }

    private static int writeCsv(Context ctx, List<Rec> all, String fileName) {
        if (all.isEmpty()) return 0;
        StringBuilder sb = new StringBuilder();
        // 带 BOM，Excel 双击打开中文不乱码
        sb.append('\uFEFF');
        sb.append("序号,拍摄时间,项目名称,单位名称,施工区域,施工内容,检查问题,地点,天气,校验码,文件名,宽,高,来源,数字签名\r\n");
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);
        int i = 1;
        for (Rec r : all) {
            sb.append(i++).append(',')
                    // 时间戳缺失时以前填成「导出这一刻」，CSV 上看着像刚拍的；可校验码算的是
                    // timeText(0)，甲方拿这行时间去复算根本对不上，等于自己把签名毁了。
                    // 缺就老实写「时间缺失」
                    .append(r.ts > 0 ? csv(f.format(new Date(r.ts))) : "时间缺失").append(',')
                    .append(csv(r.project)).append(',')
                    .append(csv(r.unit)).append(',')
                    .append(csv(r.area)).append(',')
                    .append(csv(r.content)).append(',')
                    .append(csv(r.problem)).append(',')
                    .append(csv(r.loc)).append(',')
                    .append(csv(r.weather)).append(',')
                    .append(csv(code(r))).append(',')
                    .append(csv(r.file)).append(',')
                    .append(r.w).append(',')
                    .append(r.h).append(',')
                    // 和台账详情里的口径对齐：认不出来的来源写「未标注」，
                    // 别默认成「相册加水印」，两边说法不一致等于自己拆自己的台
                    .append("cam".equals(r.src) ? "相机拍摄"
                            : "manual".equals(r.src) ? "文字补录"
                            : "add".equals(r.src) ? "相册加水印" : "未标注")
                    .append(',')
                    // 签名（Base64 DER）：配合末尾的公钥，换个工具也能独立验一条记录有没有被改
                    .append(csv(r.w > 0 && r.h > 0 && r.sig != null && !r.sig.isEmpty()
                            ? r.sig : "未签名"))
                    .append("\r\n");
        }
        sb.append("\r\n#整册指纹,").append(bookPrint(all))
                .append(",共 ").append(all.size()).append(" 条,改一条这行就对不上\r\n");
        // 公钥一起附上：私钥出不了这台机器，但把公钥给甲方，他们就能自己验每条数字签名
        String pk = SealKey.pubKeyText();
        String fp = SealKey.fingerprint();
        if (!fp.isEmpty()) {
            sb.append("#签名公钥指纹,").append(fp).append(",同一台机器拍的记录指纹相同").append('\n');
            sb.append("#签名公钥,").append(pk).append(",ECDSA P-256 SHA-256\r\n");
        }
        String safe = fileName == null ? "照片台账" : fileName.replaceAll("[\\\\/:*?\"<>|]", "").trim();
        if (safe.isEmpty()) safe = "照片台账";
        String name = safe + "_" + new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US)
                .format(new Date()) + ".csv";
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "text/csv");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/小羽水印相机");
                ContentResolver cr = ctx.getContentResolver();
                Uri out = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (out == null) return -1;
                try (OutputStream os = cr.openOutputStream(out)) {
                    if (os == null) throw new java.io.IOException("openOutputStream failed");
                    os.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                    os.flush();
                } catch (Throwable t) {
                    // 写了一半失败（存储满、权限被收走）时把这条下载记录删掉，
                    // 以前只返回 -1，下载目录里留个 0 字节的 CSV，用户点开是空的还以为导出了
                    try { cr.delete(out, null, null); } catch (Throwable ignored) { }
                    throw t;
                }
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS), "小羽水印相机");
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                try (FileOutputStream os = new FileOutputStream(new File(dir, name))) {
                    os.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
            }
            return all.size();
        } catch (Throwable t) {
            return -1;
        }

    }

    /** CSV 字段转义：逗号、引号、换行都要包起来 */
    private static String csv(String s) {
        String v = s == null ? "" : s;
        if (v.indexOf(',') >= 0 || v.indexOf('"') >= 0
                || v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }
}
