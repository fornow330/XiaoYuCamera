package cc.fornow.camera;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 把选中的留痕照片排成一份可打印的 A4 影像记录报告 */
public class PdfReport {

    private static final int W = 595, H = 842;

    public static class Result {
        public File file;
        public Uri uri;
        public int pages;
    }

    public static Result generate(Context ctx, WmConfig cfg, List<Uri> uris) throws Exception {
        return generate(ctx, cfg, uris, ReportMeta.load(ctx));
    }

    public static Result generate(Context ctx, WmConfig cfg, List<Uri> uris,
                                  ReportMeta meta) throws Exception {
        SimpleDateFormat now = new SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.CHINA);
        SimpleDateFormat stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);

        // 台账一次性读进来，按文件名索引，避免每页都扫一遍
        final java.util.Map<String, RecordStore.Rec> recMap = new java.util.HashMap<>();
        for (RecordStore.Rec r : RecordStore.list(ctx)) {
            if (r.file != null && !r.file.isEmpty()) recMap.put(r.file, r);
        }

        PdfDocument doc = new PdfDocument();
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // 下面任何一步抛异常（照片解不出来、存储满了、相册插不进去）都必须关掉 PdfDocument：
        // 它每页都是 native 位图，不关就一直占着内存，重试几次生成报告可能直接把内存拖死
        try {

        // 名字和拍摄时间先批量查一次（一条 IN 查询拿全量），封面选项目和每页取台账都要按文件名对。
        // 以前封面循环里对每张各查一次 DISPLAY_NAME、后面 fillMeta 又批量查一次，
        // 40 张照片就是 41 次跨进程查询，选完图要等好几秒才出第一页
        java.util.List<String> names = new java.util.ArrayList<>();
        java.util.List<String> takenAt = new java.util.ArrayList<>();
        fillMeta(ctx, uris, names, takenAt);

        // ---- 封面 ----
        PdfDocument.PageInfo pi = new PdfDocument.PageInfo.Builder(W, H, 1).create();
        PdfDocument.Page cover = doc.startPage(pi);
        Canvas cv = cover.getCanvas();
        cv.drawColor(Color.WHITE);

        p.setColor(0xFF3C79D6);
        cv.drawRect(0, 0, W, 8, p);

        p.setColor(0xFF17181A);
        p.setTextSize(22);
        p.setFakeBoldText(true);
        cv.drawText("影像记录报告", 56, 120, p);

        p.setFakeBoldText(false);
        p.setColor(0xFF3C79D6);
        p.setTextSize(11);
        cv.drawText("XIAOYU WATERMARK CAMERA · IMAGE RECORD REPORT", 56, 142, p);

        // 封面项目名：以选中的照片记录里出现最多的项目为准，避免和当前配置对不上
        String coverProj = cfg.project;
        String coverUnit = cfg.unit;
        int best = 0;
        java.util.HashMap<String, Integer> projVotes = new java.util.HashMap<>();
        // 单位也按「出现最多的」取：原来每遇到一条就覆盖，最后一页的单位会顶掉整本的封面
        java.util.HashMap<String, Integer> unitVotes = new java.util.HashMap<>();
        int bestUnit = 0;
        long minTs = Long.MAX_VALUE, maxTs = 0L;
        // 封面顺手报一下「有几条带检查问题」：甲方拿到册子最先问的就是「有几处问题」，
        // 以前得自己从第一页翻到最后一页数。口径与照片页一致——没有台账的照片按当前配置算，
        // 照片页印的是什么字，这里就算不算一条
        int probCount = 0;
        for (int ci = 0; ci < uris.size(); ci++) {
            String cn = names.get(ci);
            RecordStore.Rec r = recMap.get(cn == null ? "" : cn);
            if (!(r == null ? nz(cfg.problem) : nz(r.problem)).trim().isEmpty()) probCount++;
            if (r == null) continue;
            if (r.project != null && !r.project.trim().isEmpty()) {
                int n = projVotes.containsKey(r.project) ? projVotes.get(r.project) + 1 : 1;
                projVotes.put(r.project, n);
                if (n > best) {
                    best = n;
                    coverProj = r.project.trim();
                }
            }
            if (r.unit != null && !r.unit.trim().isEmpty()) {
                int un = unitVotes.containsKey(r.unit.trim()) ? unitVotes.get(r.unit.trim()) + 1 : 1;
                unitVotes.put(r.unit.trim(), un);
                if (un > bestUnit) {
                    bestUnit = un;
                    coverUnit = r.unit.trim();
                }
            }
            if (r.ts > 0) {
                minTs = Math.min(minTs, r.ts);
                maxTs = Math.max(maxTs, r.ts);
            }
        }
        SimpleDateFormat day = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA);
        String range;
        if (minTs == Long.MAX_VALUE) {
            range = day.format(new Date());
        } else if (day.format(new Date(minTs)).equals(day.format(new Date(maxTs)))) {
            // 只拍了一天（现场最常见就是当天这一册）：以前两头都写，成「2026-12-21 至 2026-12-21」，
            // 甲方看封面还得自己想是不是跨天，这里一天就只写一天
            range = day.format(new Date(minTs));
        } else {
            range = day.format(new Date(minTs)) + " 至 " + day.format(new Date(maxTs));
        }

        int y = 196;
        p.setColor(0xFF17181A);
        label(cv, p, "项目名称", coverProj, y);
        y += 32;
        label(cv, p, "单位名称", meta == null || meta.unit.trim().isEmpty()
                ? coverUnit : meta.unit, y);
        y += 32;
        label(cv, p, "编制人", meta == null ? "" : meta.author, y);
        y += 32;
        label(cv, p, "记录区间", range, y);
        y += 32;
        // 日期和时分以前各取一次 new Date()：正好卡在零点那一秒生成，会出现
        // 「日期是昨天、时分是 00:xx」的编号，和下面那行「生成时间」自相矛盾。
        // 一次取时刻、编到秒，同一分钟内拿同样张数出两本册子也不会撞号
        long bornMs = System.currentTimeMillis();
        label(cv, p, "报告编号", ReportMeta.serial(
                new SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(new Date(bornMs)),
                new SimpleDateFormat("HHmmss", Locale.CHINA).format(new Date(bornMs)),
                uris.size()), y);
        y += 46;

        p.setColor(0xFF8A919E);
        p.setTextSize(10);
        cv.drawText("照片数量：" + uris.size() + " 张", 56, y, p);
        int ny = y + 18;
        if (probCount > 0) {
            // 有问题就用提醒色，别和「照片数量」一样灰：甲方一眼能看到这本册子里有几处
            p.setColor(0xFFB3261E);
            cv.drawText("检查问题：" + probCount + " 条（每页「检查问题」栏已填的条目）", 56, ny, p);
            p.setColor(0xFF8A919E);
            ny += 18;
        }
        cv.drawText("生成时间：" + now.format(new Date()), 56, ny, p);
        // 封面只说「本册一定有」的东西：每张照片页上的校验码来自台账记录，补录记录本来没有码。
        // 以前这里按「当前版式」断言照片上含校验码，册子里若是换版式之前拍的就没有，
        // 甲方照着封面去照片上找找不到，反而怀疑册子造假
        wrapDraw(cv, p, "生成工具：小羽水印相机 · 照片页附台账校验码，可与照片逐条对应",
                56, ny + 18, W - 112, 13);

        p.setColor(0xFFE9EBEE);
        cv.drawRect(56, H - 90, W - 56, H - 89, p);
        p.setColor(0xFF8A919E);
        // drawText 不会自己换行：455 把这句话改长之后一行直接画出页面右边，
        // 甲方看到的是被裁掉后半截的说明。这里改成按页面宽度折行
        wrapDraw(cv, p,
                "说明：本册照片所用的版式不一定在照片上印校验码（横版条、极简、徽章、双色块、"
                        + "时间地点、秒表等版式照片上本来就没有；拼图照片按当时所用版式照常带码）；"
                        + "逐条核对以台账/日报的校验码为准。如照片上印有 #XXXXXXXX，其格式为"
                        + "「画面尺寸 + 水印文字内容」的 SHA-256 前 4 字节",
                56, H - 76, W - 112, 12);
        doc.finishPage(cover);

        // ---- 每张一页 ----
        // 名字和拍摄时间在上面已经批量查过了（names/takenAt），这里直接接着用
        // 相册列表（以及「今天/近7天/全部」的整段选择）都是最新在前，
        // 直接按传进来的顺序排页，整本册子会是倒着走的：第 2 页 16:30、第 3 页 15:10…
        // 封面又写着「记录区间 A 至 B」，甲方翻起来对不上时间轴。这里统一按拍摄时间正序重排，
        // 拍摄时间取台账 ts（最准），没有台账记录再用相册里的拍摄时间，两样都没有的排最后
        java.util.List<Integer> order = new java.util.ArrayList<>();
        // 排序键统一成毫秒数。以前是拼字符串比：有台账的按「yyyy-MM-dd HH:mm:ss」，
        // 没台账的（相册导入的、老照片）按「yyyy.MM.dd HH:mm:ss」，两个分隔符不一样
        // （'-' 的 ASCII 比 '.' 小），一串里混着就变成「所有带台账的一律排在所有不带的前面」，
        // 跟实际拍摄时间无关——甲方翻册子看到第 2 页是下午、第 5 页是上午
        java.util.List<Long> sortKey = new java.util.ArrayList<>();
        SimpleDateFormat takenFmt = new SimpleDateFormat("yyyy.MM.dd HH:mm:ss", Locale.CHINA);
        for (int i = 0; i < uris.size(); i++) {
            RecordStore.Rec rr = recMap.get(names.get(i) == null ? "" : names.get(i));
            long k;
            if (rr != null && rr.ts > 0) {
                k = rr.ts;
            } else {
                String t = takenAt.get(i);
                k = Long.MAX_VALUE;
                if (t != null && !t.isEmpty()) {
                    try {
                        k = takenFmt.parse(t).getTime();
                    } catch (Throwable ignored) {
                        k = Long.MAX_VALUE;
                    }
                }
            }
            order.add(i);
            sortKey.add(k);
        }
        order.sort((a, b) -> {
            int c = Long.compare(sortKey.get(a), sortKey.get(b));
            return c != 0 ? c : (a < b ? -1 : (a == b ? 0 : 1));
        });
        // 以前只在「第一张不是原来第一张」时才重排：万一第一张恰好排在原位
        // （比如顺序是 0、2、1），后面两张明明是倒的也不动，册页照样错序
        boolean reorder = false;
        for (int i = 0; i < order.size(); i++) {
            if (order.get(i) != i) {
                reorder = true;
                break;
            }
        }
        if (order.size() > 1 && reorder) {
            java.util.List<Uri> u2 = new java.util.ArrayList<>();
            java.util.List<String> n2 = new java.util.ArrayList<>();
            java.util.List<String> t2 = new java.util.ArrayList<>();
            for (int idx : order) {
                u2.add(uris.get(idx));
                n2.add(names.get(idx));
                t2.add(takenAt.get(idx));
            }
            uris = u2;
            names = n2;
            takenAt = t2;
        }
        for (int i = 0; i < uris.size(); i++) {
            Bitmap bmp = decode(ctx, uris.get(i), 1400);
            PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(W, H, i + 2).create();
            PdfDocument.Page page = doc.startPage(info);
            Canvas c2 = page.getCanvas();
            c2.drawColor(Color.WHITE);

            String nm = names.get(i);
            // 每张照片用自己的台账记录，没记录才退回当前配置
            RecordStore.Rec rec = recMap.get(nm == null ? "" : nm);
            // 台账记录里的字段理论上都是 ""，但手工改过的台账/老版本留下的 json 可能给 null，
            // 这里统一判空回退，免得整本册子死在一次 isEmpty 的 NPE 上
            String rProj = nv(rec == null ? null : rec.project, cfg.project);
            String rUnit = nv(rec == null ? null : rec.unit, cfg.unit);
            String rArea = nv(rec == null ? null : rec.area, cfg.area);
            String rContent = nv(rec == null ? null : rec.content, cfg.content);
            // 检查问题「没有」是真实信息，就不再退回当前配置
            String rProblem = rec == null ? nz(cfg.problem) : nz(rec.problem);

            p.setFakeBoldText(true);
            p.setColor(0xFF17181A);
            p.setTextSize(15);
            c2.drawText(ellipsis(rProj, 22, p, W - 112), 56, 54, p);
            p.setFakeBoldText(false);
            p.setColor(0xFF8A919E);
            p.setTextSize(9.5f);
            c2.drawText(ellipsis(rUnit, 30, p, W - 112), 56, 70, p);

            p.setColor(0xFFE9EBEE);
            c2.drawRect(56, 80, W - 56, 81, p);

            // 照片等比放在 56..W-56, 92..640 的框里
            RectF box = new RectF(56, 92, W - 56, 640);
            if (bmp != null) {
                float s = Math.min(box.width() / bmp.getWidth(), box.height() / bmp.getHeight());
                float dw = bmp.getWidth() * s, dh = bmp.getHeight() * s;
                float dx = box.centerX() - dw / 2, dy = box.centerY() - dh / 2;
                c2.drawBitmap(bmp, null, new RectF(dx, dy, dx + dw, dy + dh), p);
                p.setColor(0xFFD5D8DE);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(0.6f);
                c2.drawRect(dx, dy, dx + dw, dy + dh, p);
                p.setStyle(Paint.Style.FILL);
            } else {
                p.setColor(0xFF8A919E);
                p.setTextSize(11);
                c2.drawText("照片读取失败", box.centerX() - 30, box.centerY(), p);
            }

            // 台账文字被改过的那一页还要在下面加两行红字说明，纵向空间得留出来：
            // 这种页字段只画一行，把位置让给「这条被改过」的提示
            boolean tightPage = rec != null && !RecordStore.consistent(rec);
            int maxLines = tightPage ? 1 : 2;
            int ty = 656;
            p.setTextSize(10.5f);
            // 施工内容、检查问题这类现场描述常有五六十字（「3层东侧局部空鼓，裂缝宽 2mm，
            // 已通知班组整改」），以前一行画满就截成「…」，后半句甲方在册子上根本看不到。
            // 现在放不下就折到第二行（行距 12.5），两行还装不完才收省略号
            ty = valueRow(c2, p, "拍摄时间", rec != null && rec.ts > 0
                    ? stamp.format(new Date(rec.ts))
                    : (takenAt.get(i) == null ? stamp(ctx, uris.get(i)) : takenAt.get(i)),
                    ty, 595 - 112, 1);
            ty = valueRow(c2, p, "施工区域", rArea, ty, 595 - 112, maxLines);
            ty = valueRow(c2, p, "施工内容", rContent, ty, 595 - 112, maxLines);
            ty = valueRow(c2, p, "检查问题", rProblem, ty, 595 - 112, maxLines);
            // 老记录（旧版本拍的、别处补进来的）没存下码，但宽高+时间+五个字段还能当场重算。
            // 只认 rec.verify 的话这些页干脆不印码，甲方拿册子去照片上对就对不上
            String codeTxt = rec == null ? "" : RecordStore.code(rec).trim();
            if (!codeTxt.isEmpty()) {
                ty = valueRow(c2, p, "校验码", codeTxt, ty, 595 - 112, 1);
            }
            // 台账文字在拍完之后被改过的：这一页印的是「改过的文字 + 照片上原来的码」，
            // 甲方拿着册子去对照片，会发现文字和照片上印的不一样、却看不出为什么。
            // 这属于信息说错（等于让甲方以为照片上就是这些字），必须在这页如实标出来。
            if (tightPage) {
                p.setColor(0xFFB3261E);
                p.setTextSize(9f);
                wrapDraw(c2, p,
                        "注：这条台账文字拍摄后被修改过，与照片上印的文字不一致；"
                                + "校验码仍是拍照时的原始码，逐条核对以照片为准",
                        56, ty + 4, 595 - 112, 12);
            }

            p.setColor(0xFF8A919E);
            p.setTextSize(8.5f);
            c2.drawText("小羽水印相机 · fornow", 56, H - 34, p);
            String pg = (i + 2) + " / " + (uris.size() + 1);
            p.setTextAlign(Paint.Align.RIGHT);
            c2.drawText(pg, W - 56, H - 34, p);
            p.setTextAlign(Paint.Align.LEFT);

            doc.finishPage(page);
            if (bmp != null) bmp.recycle();
        }

        Result r = new Result();
        r.pages = uris.size() + 1;
        String name = "影像记录_" + new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(new Date()) + ".pdf";

        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/小羽水印相机");
            // 写成「待定」状态：整册 PDF 写得慢，这期间文件已在下载目录可见，
            // 用文件管理器点开正好是半截、看着像文件损坏。写完再置 0 才对外可见
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            ContentResolver cr = ctx.getContentResolver();
            Uri out = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (out == null) throw new Exception("创建 PDF 失败");
            try (OutputStream os = cr.openOutputStream(out)) {
                if (os == null) throw new Exception("写入 PDF 失败");
                doc.writeTo(os);
                os.flush();
            } catch (Throwable t) {
                // 写坏了就把这条下载记录删掉，别让用户点开一个打不开的 PDF
                try { cr.delete(out, null, null); } catch (Throwable ignored) { }
                throw t;
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            try { cr.update(out, done, null, null); } catch (Throwable ignored) { }
            r.uri = out;
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), "小羽水印相机");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            // 同一分钟连点两次「生成报告」：老系统上同名会被直接覆盖，
            // 第一份（可能已经发给甲方了）就这样没了。同名就顺延 _2、_3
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
                // 老系统写坏了删掉半截 PDF，别让用户点开提示「文件已损坏」
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                throw t;
            }
            r.file = f;
            // 老系统（Android 9 及以下）以前这里没给 uri，调用方判断 uri 为空就
            // 不会去打开 PDF，用户只看到一句「报告已生成」却什么都没有
            r.uri = Uri.fromFile(f);
        }
            return r;
        } finally {
            doc.close();
        }
    }

    private static void label(Canvas cv, Paint p, String k, String v, int y) {
        p.setColor(0xFF8A919E);
        p.setTextSize(9.5f);
        cv.drawText(k, 56, y, p);
        p.setColor(0xFF17181A);
        p.setTextSize(13);
        // 封面上的项目名常是一长串，以前整行直接画，超出页面右边就被裁掉半截
        String t = v == null || v.isEmpty() ? "—" : v;
        cv.drawText(ellipsis(t, 60, p, W - 128 - 56), 128, y, p);
    }

    /**
     * 画一行「标签 + 值」，值放不下就折行，最多 lines 行，超了用省略号收尾。
     * 返回下一个字段的 baseline（按实际占了几行算），调用方不用自己数行数。
     */
    private static int valueRow(Canvas c, Paint p, String k, String v, int y, float maxW, int lines) {
        p.setColor(0xFF8A919E);
        p.setTextSize(9.5f);
        c.drawText(k, 56, y, p);
        p.setColor(0xFF17181A);
        p.setTextSize(10.5f);
        String t = v == null ? "" : v;
        if (t.trim().isEmpty()) {
            c.drawText("—", 112, y, p);
            return y + 18;
        }
        float maxWv = maxW - 56;
        float yy = y;
        int start = 0, len = t.length(), l = 0;
        while (start < len && l < lines) {
            int end = start;
            while (end < len && p.measureText(t, start, end + 1) <= maxWv) end++;
            if (end <= start) end = start + 1;      // 一个字符都放不下也要往前挪，别死循环
            if (end < len) {
                int cut = end;
                for (int i = end; i > start + 1; i--) {
                    char ch = t.charAt(i - 1);
                    if (ch == '，' || ch == '。' || ch == '；' || ch == '、'
                            || ch == '：' || ch == '？' || ch == '）' || ch == ')'
                            || ch == ',' || ch == '.' || ch == ' ' || ch == '·') {
                        cut = i;
                        break;
                    }
                }
                end = cut;
            }
            // 断点不能落在代理对中间（带 emoji 的现场描述会被劈成方块），同 wrapDraw
            if (end > start && end < len && Character.isLowSurrogate(t.charAt(end))) {
                end--;
                if (end <= start) end = Math.min(len, start + 2);
            }
            boolean more = end < len;
            String line = t.substring(start, end);
            if (more && l == lines - 1) {
                // 到行数上限还没画完：这一行收省略号，别让甲方以为内容就到这里
                line = ellipsis(t.substring(start), len - start, p, maxWv);
                more = false;
            }
            c.drawText(line, 112, yy, p);
            start = end;
            l++;
            if (more) yy += 12.5f;
        }
        return (int) (yy + 18);
    }

    /**
     * 按页面宽度折行画文字：Canvas.drawText 不会自动换行，长句会整段画到页面外面被裁掉。
     * 优先在标点/空格后断开，读起来不别扭。
     */
    private static void wrapDraw(Canvas c, Paint p, String text, float x, float top,
                                 float maxW, float lineH) {
        if (text == null || text.isEmpty()) return;
        int start = 0;
        float y = top;
        int len = text.length();
        while (start < len) {
            int end = start;
            while (end < len && p.measureText(text, start, end + 1) <= maxW) end++;
            if (end <= start) end = start + 1;      // 单个字符都放不下也要往前挪，别死循环
            if (end < len) {
                int cut = end;
                for (int i = end; i > start + 1; i--) {
                    char ch = text.charAt(i - 1);
                    if (ch == '，' || ch == '。' || ch == '；' || ch == '、'
                            || ch == '：' || ch == '？' || ch == '）' || ch == ')'
                            || ch == ',' || ch == '.' || ch == ' ' || ch == '·') {
                        cut = i;
                        break;
                    }
                }
                end = cut;
            }
            // 断点不能落在代理对中间：项目名/内容里带 emoji 时，substring 会把一个字符劈成
            // 半个（低代理单独画出来就是方块）。宁可这一行宽一点点，也要整对一起画
            if (end > start && end < len && Character.isLowSurrogate(text.charAt(end))) {
                end--;
                if (end <= start) end = Math.min(len, start + 2);
            }
            c.drawText(text.substring(start, end), x, y, p);
            y += lineH;
            start = end;
        }
    }

    private static String ellipsis(String s, int maxChars, Paint p, float maxW) {
        if (s == null) return "—";
        String t = s;
        // 一律按码点截：项目名末尾常常是个 emoji，按字符截会把代理对劈成半个，
        // 印到 PDF 上就是一个方块（台账列表里那处截断早就改成按码点了）
        if (t.codePointCount(0, t.length()) > maxChars) {
            t = t.substring(0, t.offsetByCodePoints(0, maxChars)) + "…";
        }
        if (p.measureText(t) > maxW && t.length() > 1) {
            while (t.length() > 1 && p.measureText(t) > maxW) {
                int cp = t.codePointCount(0, t.length());
                if (cp <= 1) break;
                t = t.substring(0, t.offsetByCodePoints(0, cp - 1));
            }
            t = t + "…";
        }
        return t;
    }

    /** 一次查出这批照片的显示名与拍摄时间（逐页查太慢） */
    /** 台账值优先，空（含 null）才退回当前配置 */
    private static String nv(String fromRec, String fallback) {
        return fromRec == null || fromRec.isEmpty() ? nz(fallback) : fromRec;
    }

    private static String nz(String v) {
        return v == null ? "" : v;
    }

    private static void fillMeta(Context ctx, List<Uri> uris,
                                 List<String> names, List<String> takenAt) {
        android.database.Cursor c = null;
        try {
            StringBuilder in = new StringBuilder();
            for (Uri u : uris) {
                long id = android.content.ContentUris.parseId(u);
                if (id <= 0) continue;
                if (in.length() > 0) in.append(',');
                in.append(id);
            }
            if (in.length() == 0) throw new Exception("no id");
            String where = MediaStore.Images.Media._ID + " IN (" + in + ")";
            String[] proj = {MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED};
            c = ctx.getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    proj, where, null, null);
            java.util.Map<Long, String[]> m = new java.util.HashMap<>();
            if (c != null) {
                while (c.moveToNext()) {
                    long ms = c.getLong(2);
                    if (ms <= 0) ms = c.getLong(3) * 1000L;
                    String t = ms <= 0 ? null
                            : new SimpleDateFormat("yyyy.MM.dd HH:mm:ss", Locale.CHINA)
                            .format(new Date(ms));
                    m.put(c.getLong(0), new String[]{c.getString(1), t});
                }
            }
            for (Uri u : uris) {
                String[] v;
                try {
                    v = m.get(android.content.ContentUris.parseId(u));
                } catch (Throwable t) {
                    v = null;
                }
                names.add(v == null ? null : v[0]);
                takenAt.add(v == null ? null : v[1]);
            }
            return;
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        for (int i = 0; i < uris.size(); i++) {
            names.add(null);
            takenAt.add(null);
        }
    }

    /** 照片真实拍摄时间：优先 DATE_TAKEN，退 DATE_ADDED */
    private static String stamp(Context ctx, Uri u) {
        long ms = 0;
        android.database.Cursor c = null;
        try {
            c = ctx.getContentResolver().query(u, new String[]{
                    MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED}, null, null, null);
            if (c != null && c.moveToFirst()) {
                ms = c.getLong(0);
                if (ms <= 0) ms = c.getLong(1) * 1000L;
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        if (ms <= 0) ms = System.currentTimeMillis();
        return new SimpleDateFormat("yyyy.MM.dd HH:mm:ss", Locale.CHINA).format(new Date(ms));
    }

    /** 读 EXIF 原始方向值 1–8；读不到按 1（正常） */
    private static int exifRaw(ContentResolver cr, Uri uri) {
        InputStream is = null;
        try {
            is = cr.openInputStream(uri);
            if (is == null) return 1;
            androidx.exifinterface.media.ExifInterface ex = new androidx.exifinterface.media.ExifInterface(is);
            return ex.getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                    androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL);
        } catch (Throwable t) {
            return 1;
        } finally {
            if (is != null) try { is.close(); } catch (Throwable ignored) { }
        }
    }

    /** 按 EXIF 的 8 种方向摆正：含镜像与转置，前摄自拍也不会左右反 */
    private static Bitmap orient(Bitmap src, int o) {
        if (o <= 1 || o > 8) return src;
        Matrix m = new Matrix();
        switch (o) {
            case 2: m.postScale(-1, 1); break;
            case 3: m.postRotate(180); break;
            case 4: m.postScale(1, -1); break;
            case 5: m.postRotate(90); m.postScale(-1, 1); break;
            case 6: m.postRotate(90); break;
            case 7: m.postRotate(-90); m.postScale(-1, 1); break;
            case 8: m.postRotate(-90); break;
            default: return src;
        }
        try {
            Bitmap out = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
            if (out != src) src.recycle();
            return out;
        } catch (Throwable t) {
            return src;
        }
    }

    private static Bitmap decode(Context ctx, Uri uri, int maxSide) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            BitmapFactory.Options b = new BitmapFactory.Options();
            b.inJustDecodeBounds = true;
            // 两次 openInputStream 都用 try-with-resources：以前解码抛异常时流不会关，
            // 几十页跑下来文件描述符就攒满了，中途开始报「打开失败」
            try (InputStream is = cr.openInputStream(uri)) {
                if (is == null) return null;
                BitmapFactory.decodeStream(is, null, b);
            }
            int sample = 1;
            int big = Math.max(b.outWidth, b.outHeight);
            if (big <= 0) return null;
            while (big / sample > maxSide) sample *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bm;
            try (InputStream is = cr.openInputStream(uri)) {
                if (is == null) return null;
                bm = BitmapFactory.decodeStream(is, null, o);
            }
            if (bm == null) return null;
            // 相机存的 JPEG 方向记在 EXIF 里，报告里不转就全是横躺的
            return orient(bm, exifRaw(cr, uri));
        } catch (Throwable t) {
            return null;
        }
    }
}
