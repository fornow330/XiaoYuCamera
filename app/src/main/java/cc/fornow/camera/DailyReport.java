package cc.fornow.camera;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 工作记录日报：把某一天的台账排成一页 A4 表格，打印或发群里都能用 */
public class DailyReport {

    private static final int W = 595, H = 842;
    private static final int LEFT = 48, RIGHT = W - 48;
    private static final int ROW_H = 26;
    private static final int PAGE_ROWS = 24;

    public static class Result {
        public File file;
        public Uri uri;
        public int pages;
        public int rows;
        public String print = "";
    }

    /** 只取当天（或指定时间范围）的记录 */
    public static Result generate(Context ctx, WmConfig cfg, long fromTs, long toTs)
            throws Exception {
        return generate(ctx, cfg, fromTs, toTs, null);
    }

    /**
     * @param project 非空时只出这个项目的记录：一台手机跑两个工地时，
     *                一整天的册子里混着别人工地的照片，交给甲方没法看
     */
    public static Result generate(Context ctx, WmConfig cfg, long fromTs, long toTs,
                                  String project) throws Exception {
        List<RecordStore.Rec> rows = new ArrayList<>();
        final String want = project == null ? "" : project.trim();
        for (RecordStore.Rec r : RecordStore.list(ctx)) {
            if (r.ts < fromTs || r.ts > toTs) continue;
            if (!want.isEmpty()
                    && !want.equals((r.project == null ? "" : r.project).trim())) continue;
            rows.add(r);
        }
        // 台账是倒序的，日报按时间正序才顺眼
        rows.sort((a, b) -> Long.compare(a.ts, b.ts));

        Result res = new Result();
        res.rows = rows.size();
        final String print = RecordStore.bookPrint(rows);
        res.print = print;
        PdfHolder pdf = new PdfHolder();
        // 排版过程中任何一步抛异常（内存不足、字段里塞进了奇怪的值），PdfDocument 里已经开着的
        // 那几页都是 native 位图，不关就一直占着，连着试几次日报可能就把内存拖死
        try {
        Paint p = new PdfHolder.P();
        SimpleDateFormat dateFmt = new SimpleDateFormat("yyyy年MM月dd日 EEEE", Locale.CHINA);
        SimpleDateFormat shortDay = new SimpleDateFormat("yyyy年MM月dd日", Locale.CHINA);
        SimpleDateFormat fileDay = new SimpleDateFormat("yyyyMMdd", Locale.US);
        // 区间可能跨天（补拍漏拍到第二天，或者直接按「近 7 天」出册）：只写 from 那一天的话，
        // 册子里明明摆着两天的记录，标题只标一天，甲方照着日期核对就对不上
        boolean crossDay = !shortDay.format(new Date(fromTs)).equals(shortDay.format(new Date(toTs)));
        // 跨天时「时间」列必须带日期：原来一律印 HH:mm:ss，七天册子里每行都是 08:30:00，
        // 甲方拿到手根本分不清哪条是哪天的，逐条对照片就对错了
        SimpleDateFormat timeFmt = new SimpleDateFormat(crossDay ? "MM-dd HH:mm" : "HH:mm:ss",
                Locale.CHINA);
        String day = crossDay
                ? shortDay.format(new Date(fromTs)) + " 至 " + shortDay.format(new Date(toTs))
                : dateFmt.format(new Date(fromTs));

        // 页眉的项目/单位要跟这一天的记录对得上：换过项目后，当前配置里的项目名
        // 可能已经是别人的工地，日报印上去就跟照片上的字不一致了。
        String headProj = dominant(rows, true);
        String headUnit = dominant(rows, false);
        if (headProj.isEmpty()) headProj = blank(cfg.project);
        if (headUnit.isEmpty()) headUnit = blank(cfg.unit);

        // 台账文字在拍完之后被改过的记录：册子上印的是「改过的文字 + 照片上原来的码」，
        // 甲方对着照片核对时看不出为什么对不上，得在这一行标出来
        // 同一趟顺手数「有几条带检查问题」：页眉要报这个数，别再遍历一遍
        boolean anyEdited = false;
        int probM = 0;
        for (RecordStore.Rec r : rows) {
            if (!RecordStore.consistent(r)) anyEdited = true;
            if (!blank(r.problem).isEmpty()) probM++;
        }

        int pageNo = 1;
        int idx = 0;
        while (idx < rows.size() || pageNo == 1) {
            List<RecordStore.Rec> chunk = new ArrayList<>();
            for (int k = 0; k < PAGE_ROWS && idx < rows.size(); k++, idx++) {
                chunk.add(rows.get(idx));
            }
            Canvas c = pdf.newPage(pageNo);
            c.drawColor(Color.WHITE);

            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF2B47A8);
            c.drawRect(0, 0, W, 7, p);

            p.setColor(0xFF17181A);
            p.setTextSize(19);
            p.setFakeBoldText(true);
            c.drawText("工作记录日报", LEFT, 54, p);
            p.setFakeBoldText(false);
            p.setTextSize(11);
            p.setColor(0xFF5A6270);
            c.drawText(day, LEFT, 74, p);

            p.setTextSize(9.5f);
            p.setColor(0xFF8A919E);
            // 页眉左边是项目/单位，右边同一行挂着「共 N 条」和整册指纹。
            // 项目名一长（「宜昌市XX区XX安置房项目（二期）配套工程」这种）就会一路画过去，
            // 压在右边那两串上，两边都看不清。先按右边实际占的宽度给左边留出位置再截断
            // 页眉顺手报「有几条带检查问题」：甲方拿到日报第一句常问「今天有几处问题」，
            // 以前得把整页逐行看一遍。有问题才带这一段，没有就不占位置
            String rightA = "共 " + rows.size() + " 条"
                    + (probM > 0 ? " · 问题 " + probM + " 条" : "");
            String rightB = "整册指纹 " + print;
            float rightEdge = RIGHT - Math.max(p.measureText(rightA), p.measureText(rightB)) - 12f;
            String pre1 = "项目：", pre2 = "单位：";
            float w1 = Math.max(40f, rightEdge - LEFT - p.measureText(pre1));
            float w2 = Math.max(40f, rightEdge - LEFT - p.measureText(pre2));
            c.drawText(pre1 + ellipsis(headProj, w1, p), LEFT, 94, p);
            c.drawText(pre2 + ellipsis(headUnit, w2, p), LEFT, 108, p);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(rightA, RIGHT, 94, p);
            // 整册指纹：交给甲方存底的那一份，事后改了册子就会对不上
            p.setColor(0xFF2B47A8);
            c.drawText("整册指纹 " + print, RIGHT, 108, p);
            p.setColor(0xFF8A919E);
            p.setTextAlign(Paint.Align.LEFT);

            p.setColor(0xFFE2E6EC);
            c.drawRect(LEFT, 118, RIGHT, 119, p);

            // 表头
            // 七列：文件名和校验码是给甲方逐条对照片用的（按文件名能在相册里直接搜到）
            // 跨天那版给时间列多留 8pt（日期和时间要挤在同一格里），区域列让出来一点，
            // 后面几列的坐标不动，校验码那列的宽度和截断口径不受影响
            float[] xs = {LEFT + 2, LEFT + 22, LEFT + (crossDay ? 78 : 70),
                    LEFT + 134, LEFT + 232, LEFT + 330, LEFT + 424};
            p.setTextSize(8.5f);
            p.setFakeBoldText(true);
            p.setColor(0xFF5A6270);
            c.drawText("序", xs[0], 138, p);
            c.drawText(crossDay ? "日期时间" : "时间", xs[1], 138, p);
            c.drawText("区域", xs[2], 138, p);
            c.drawText("施工内容", xs[3], 138, p);
            c.drawText("检查问题", xs[4], 138, p);
            c.drawText("文件名", xs[5], 138, p);
            c.drawText("校验码", xs[6], 138, p);
            p.setFakeBoldText(false);
            p.setColor(0xFFE2E6EC);
            c.drawRect(LEFT, 144, RIGHT, 145, p);

            // 表体
            float y = 164;
            int rowNo = (pageNo - 1) * PAGE_ROWS + 1;
            for (RecordStore.Rec r : chunk) {
                p.setTextSize(8.5f);
                p.setColor(0xFF8A919E);
                c.drawText(String.valueOf(rowNo), xs[0], y, p);
                p.setColor(0xFF17181A);
                c.drawText(ellipsis(timeFmt.format(new Date(r.ts)), xs[2] - xs[1] - 6, p),
                        xs[1], y, p);
                // 空着的栏目就留白，不要拿「—」占位：册子是给甲方对着照片看的，
                // 照片上那块本来就是空的，册子上补一个横杠反而像我们替人写过内容
                c.drawText(ellipsis(blank(r.area), xs[3] - xs[2] - 6, p), xs[2], y, p);
                c.drawText(ellipsis(blank(r.content), xs[4] - xs[3] - 6, p), xs[3], y, p);
                c.drawText(ellipsis(blank(r.problem), xs[5] - xs[4] - 6, p), xs[4], y, p);
                p.setColor(0xFF4A5160);
                c.drawText(ellipsis(shortFile(r.file), xs[6] - xs[5] - 6, p), xs[5], y, p);
                p.setColor(0xFF2B47A8);
                String codeTxt = RecordStore.code(r);
                boolean edited = !RecordStore.consistent(r);
                if (edited && !codeTxt.isEmpty()) {
                    // ⚠ 表示这条台账文字被改过，码还是拍照时的原码
                    codeTxt = "⚠" + codeTxt;
                }
                // 校验码这列很窄（右边只剩几毫米页边）：老台账里被手工改过的 verify 可能有十几个字符，
                // 直接画会压到页边甚至画到纸外；和 PdfReport 那一页一样按列宽截断
                c.drawText(ellipsis(codeTxt, RIGHT - xs[6] - 2, p), xs[6], y, p);

                p.setColor(0xFFEFF1F4);
                c.drawRect(LEFT, y + 6, RIGHT, y + 7, p);
                y += ROW_H;
                rowNo++;
            }

            if (chunk.isEmpty()) {
                p.setTextSize(11);
                p.setColor(0xFF8A919E);
                c.drawText("这一天还没有拍摄记录", LEFT, 180, p);
            }

            p.setTextSize(7.5f);
            p.setColor(0xFF9AA1AB);
            c.drawText("小羽水印相机 · 照片台账自动生成 · 整册指纹 " + print, LEFT, H - 26, p);
            if (anyEdited) {
                p.setTextSize(7.5f);
                p.setColor(0xFFB3261E);
                c.drawText("⚠ 表示该条台账文字拍摄后被修改过，与照片上印的不一致（码仍是原始码，核对以照片为准）",
                        LEFT, H - 38, p);
            }
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(pageNo + " / " + pages(rows.size()), RIGHT, H - 26, p);
            p.setTextAlign(Paint.Align.LEFT);

            pdf.finishPage();
            pageNo++;
        }

        res.pages = pdf.pages();
        res.print = print;
        // 文件名跟着标题走：跨天区间把两端都写上，否则「工作记录日报_20261225.pdf」里躺着
        // 24、25 两天的记录，事后按文件名找册子会漏
        String fromTag = fileDay.format(new Date(fromTs));
        String toTag = fileDay.format(new Date(toTs));
        String name = "工作记录日报_" + fromTag
                + (fromTag.equals(toTag) ? "" : "_" + toTag) + ".pdf";
        res.uri = pdf.write(ctx, name);
        res.file = pdf.file;
        return res;
        } finally {
            pdf.closeQuietly();
        }
    }

    /** 空的栏目给空串，别用占位符冒充内容 */
    private static String blank(String s) {
        return s == null ? "" : s.trim();
    }

    /** 取记录里出现次数最多的项目（project=true）或单位，空串表示这些记录都没填 */
    private static String dominant(List<RecordStore.Rec> rows, boolean project) {        java.util.HashMap<String, Integer> votes = new java.util.HashMap<>();
        String best = "";
        int bestN = 0;
        for (RecordStore.Rec r : rows) {
            String v = project ? blank(r.project) : blank(r.unit);
            if (v.isEmpty()) continue;
            int n = votes.containsKey(v) ? votes.get(v) + 1 : 1;
            votes.put(v, n);
            if (n > bestN) {
                bestN = n;
                best = v;
            }
        }
        return best;
    }

    private static int pages(int rows) {
        int p = (rows + PAGE_ROWS - 1) / PAGE_ROWS;
        return Math.max(1, p);
    }

    /** 「小羽水印_20261212_083506.jpg」→「20261212_083506」：册子上放得下，相册里能直接搜到 */
    private static String shortFile(String f) {
        // 文字补录没有照片，文件名这一列就空着（册子上留白，别印个破折号冒充文件名）
        if (f == null || f.trim().isEmpty()) return "";
        String s = f.trim();
        int slash = s.lastIndexOf('/');
        if (slash >= 0) s = s.substring(slash + 1);
        if (s.startsWith("小羽水印_")) s = s.substring("小羽水印_".length());
        int dot = s.lastIndexOf('.');
        if (dot > 0) s = s.substring(0, dot);
        return s;
    }

    private static String ellipsis(String s, float maxW, Paint p) {
        if (s == null) return "";
        if (p.measureText(s) <= maxW) return s;
        // 按码点回退：施工内容里偶尔带 emoji，按字符砍会把代理对劈成半个，印出来是个方块
        // （台账列表、影像记录报告那两处早就改成按码点截了）
        String t = s;
        while (t.codePointCount(0, t.length()) > 1 && p.measureText(t + "…") > maxW) {
            t = t.substring(0, t.offsetByCodePoints(0, t.codePointCount(0, t.length()) - 1));
        }
        return t + "…";
    }

    /** PdfDocument 的薄封装，避免方法太长 */
    private static class PdfHolder {
        /** 老系统落盘后的那个文件，给分享和「稍后」用 */
        java.io.File file;
        static class P extends Paint {
            P() {
                super(Paint.ANTI_ALIAS_FLAG);
            }
        }

        private final android.graphics.pdf.PdfDocument doc = new android.graphics.pdf.PdfDocument();
        private boolean closed;

        /** 没走到 write 就出错时也要把 doc 关掉；重复调用安全 */
        void closeQuietly() {
            if (closed) return;
            closed = true;
            try { doc.close(); } catch (Throwable ignored) { }
        }
        private android.graphics.pdf.PdfDocument.Page page;
        private int pages;

        Canvas newPage(int no) {
            page = doc.startPage(new android.graphics.pdf.PdfDocument.PageInfo.Builder(W, H, no).create());
            return page.getCanvas();
        }

        void finishPage() {
            doc.finishPage(page);
            pages++;
        }

        int pages() {
            return pages;
        }

        Uri write(Context ctx, String name) throws Exception {
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                    v.put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf");
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS + "/小羽水印相机");
                    // 写成「待定」状态：整册 PDF 写得慢，这期间文件已在下载目录可见，
                    // 点开正好是半截、看着像损坏。写完再置 0 才对外可见
                    v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                    ContentResolver cr = ctx.getContentResolver();
                    Uri out = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (out == null) throw new Exception("创建 PDF 失败");
                    try (OutputStream os = cr.openOutputStream(out)) {
                        if (os == null) throw new Exception("写入 PDF 失败");
                        doc.writeTo(os);
                        os.flush();
                    } catch (Throwable t) {
                        // 写坏了就把这条下载记录删掉，别让用户点开一个打不开的册子
                        try { cr.delete(out, null, null); } catch (Throwable ignored) { }
                        throw t;
                    }
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    try { cr.update(out, done, null, null); } catch (Throwable ignored) { }
                    return out;
                }
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS), "小羽水印相机");
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                // 同一天生成第二次日报（补拍后重出、改过错字重出）时，原来直接 new FileOutputStream
                // 覆盖：老系统上上一份就这样被悄悄吃掉，甲方手里的和本地的还不一定是同一份。
                // 这里同名就顺延 _2、_3，跟新系统 MediaStore 的行为一致
                File f = new File(dir, name);
                int dup = 2;
                while (f.exists()) {
                    String base = name.endsWith(".pdf") ? name.substring(0, name.length() - 4) : name;
                    f = new File(dir, base + "_" + dup + ".pdf");
                    dup++;
                }
                try (FileOutputStream os = new FileOutputStream(f)) {
                    doc.writeTo(os);
                    os.flush();
                } catch (Throwable t) {
                    // 老系统写坏了别把半截 PDF 留在下载目录里：点开是「文件已损坏」，
                    // 用户还会以为日报生成成功了
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                    throw t;
                }
                file = f;
                // 以前这里返回 null：老系统（Android 9 及以下）册子明明写出来了，
                // 界面却因为拿到 null 而弹不出「交给甲方」那一步，用户以为生成失败。
                return Uri.fromFile(f);
            } finally {
                // 生成过程中的任何异常都要把 PdfDocument 关掉，它整册都是 native 位图
                closeQuietly();
            }
        }
    }
}
