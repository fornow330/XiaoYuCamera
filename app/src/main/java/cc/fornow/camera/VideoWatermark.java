package cc.fornow.camera;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ImageFormat;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 视频加水印：解码 YUV → 叠水印 → 重编码。
 * 不依赖 GL；输出最长边限制 1280，避免手机端软转太慢。
 */
public class VideoWatermark {

    /** 表里只有这一种格式；每次新建而不是共享一个字段：SimpleDateFormat 不是线程安全的 */
    static String videoStamp(long ms) {
        return new SimpleDateFormat("yyyy.MM.dd HH:mm:ss", Locale.CHINA).format(new Date(ms));
    }

    public interface Callback {
        void onProgress(int percent, String msg);

        void onDone(boolean ok, String msg, Uri out);
    }

    private static final int MAX_SIDE = 1280;
    /** 音轨封装在这台机器上有风险，先只保证视频能打开 */
    private static final boolean KEEP_AUDIO = true;
    private static final int TIMEOUT = 12000;

    public static void run(Context ctx, Uri src, WmConfig cfg, Callback cb) {
        run(ctx, src, cfg, null, cb);
    }

    public static void run(Context ctx, Uri src, WmConfig cfg,
                          java.util.concurrent.atomic.AtomicBoolean cancel, Callback cb) {
        Throwable first = null;
        try {
            // 首选：昨晚能成功的那条 CPU 路径
            doRun(ctx, src, cfg, cancel, cb, false, 1);
            return;
        } catch (Throwable t) {
            if (cancel != null && cancel.get()) {
                cb.onDone(false, "视频加水印失败：" + UiKit.err(t), null);
                return;
            }
            first = t;
            lastFail = "CPU 路径 → " + UiKit.err(t);
            // 「没有视频轨」「一帧都解不出」换条路径也一样救不回来：别再等一遍回退
            if (t instanceof Unrecoverable) {
                String keep0 = salvage(ctx, src, cfg);
                cb.onDone(false, "视频加水印失败：" + UiKit.err(t) + keep0, null);
                return;
            }
        }
        try {
            VideoWatermarkGlCpu.run(ctx, src, cfg, cancel, cb);
            return;
        } catch (Throwable t2) {
            if (cancel != null && cancel.get()) {
                cb.onDone(false, "视频加水印失败：" + UiKit.err(t2), null);
                return;
            }
            lastFail = lastFail + " ；Surface 路径 → " + UiKit.err(t2);
        }
        String keep = salvage(ctx, src, cfg);
        cb.onDone(false, "视频加水印失败：" + lastFail + keep, null);
    }

    /**
     * 换条路径也救不回来的失败（文件里根本没视频轨、解码器一帧都不给）。
     * 这两种情况下再跑一遍 Surface 路径只是白等几分钟，直接给结论更快。
     */
    static final class Unrecoverable extends Exception {
        Unrecoverable(String m) {
            super(m);
        }
    }

    /** 记录最后一次失败原因，方便提示里带上 */
    private static volatile String lastFail;

    static int probe(boolean software, int sizeMode) {
        MediaCodec enc = null;
        Bitmap bmp = null;
        try {
            String name = software ? pickSoftwareEncoder() : null;
            enc = name != null ? MediaCodec.createByCodecName(name)
                    : MediaCodec.createEncoderByType("video/avc");
            int w = 160, h = 96;
            MediaFormat f = MediaFormat.createVideoFormat("video/avc", w, h);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            f.setInteger(MediaFormat.KEY_BIT_RATE, 1_000_000);
            f.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            new Canvas(bmp).drawColor(0xFF336699);
            for (int i = 0; i < 3; i++) feedEncoder(enc, bmp, i * 30_000L, sizeMode);
            for (int k = 0; k < 20; k++) {
                int in = enc.dequeueInputBuffer(500);
                if (in >= 0) {
                    enc.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    break;
                }
            }
            int samples = 0;
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            long deadline = System.currentTimeMillis() + 3000;
            while (System.currentTimeMillis() < deadline) {
                int oi = enc.dequeueOutputBuffer(bi, 300);
                if (oi >= 0) {
                    if (bi.size > 0 && (bi.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) samples++;
                    boolean eos = (bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    enc.releaseOutputBuffer(oi, false);
                    if (eos) break;
                }
            }
            return samples;
        } catch (Throwable t) {
            return -1;
        } finally {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            if (enc != null) {
                try {
                    enc.stop();
                } catch (Throwable ignored) {
                }
                try {
                    enc.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }


    /** 视频第一帧对应的真实时刻：水印上的时间要跟着画面走，不能是「处理这一刻」的钟点 */
    static long videoStartMs(Context ctx, Uri src, long durationUs) {
        try {
            android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
            String d;
            try {
                r.setDataSource(ctx, src);
                d = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DATE);
            } finally {
                // 以前 release 写在正常路径上，取元数据抛异常（坏文件很常见）就漏一个解码器
                try { r.release(); } catch (Throwable ignored) { }
            }
            long ms = parseDateMs(d);
            if (ms > 0) return ms;
        } catch (Throwable ignored) {
        }
        // 很多手机视频不写日期元数据，退一步读媒体库里的拍摄时间
        try (android.database.Cursor c = ctx.getContentResolver()
                .query(src, new String[]{"datetaken", "date_modified"}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                long ms = c.getLong(0);                 // datetaken 单位毫秒
                if (ms > 0) return ms;
                if (c.getColumnCount() > 1) {
                    long sec = c.getLong(1);            // date_modified 单位秒
                    if (sec > 0) return sec * 1000L;
                }
            }
        } catch (Throwable ignored) {
        }
        if (durationUs > 0) return System.currentTimeMillis() - durationUs / 1000;
        return System.currentTimeMillis();
    }

    /** 解析媒体里记录的日期，兼容「20231209T235959.000Z」和「20231209_235959」两种写法 */
    static long parseDateMs(String d) {
        if (d == null || d.trim().isEmpty()) return -1;
        try {
            if (d.indexOf('T') > 0) {
                java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyyMMdd'T'HHmmss.SSS'Z'", Locale.US);
                f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                return f.parse(d).getTime();
            }
            return new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(d).getTime();
        } catch (Throwable t) {
            return -1;
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    /** 按 Annex-B 起始码把码流参数拆成 SPS / PPS 两段，喂给封装头 */
    private static byte[][] splitNal(byte[] buf) {
        java.util.ArrayList<byte[]> out = new java.util.ArrayList<>();
        int i = 0, n = buf.length;
        int start = -1;
        while (i + 2 < n) {
            if (buf[i] == 0 && buf[i + 1] == 0 && (buf[i + 2] == 1
                    || (i + 3 < n && buf[i + 2] == 0 && buf[i + 3] == 1))) {
                int scLen = buf[i + 2] == 1 ? 3 : 4;
                if (start >= 0) out.add(copyOf(buf, start, i));
                start = i;
                i += scLen;
            } else {
                i++;
            }
        }
        if (start >= 0) out.add(copyOf(buf, start, n));
        byte[][] r = new byte[out.size()][];
        return out.toArray(r);
    }

    private static byte[] copyOf(byte[] b, int from, int to) {
        byte[] r = new byte[to - from];
        System.arraycopy(b, from, r, 0, r.length);
        return r;
    }

    /** 只保留视频轨重新封装一遍：某些播放器是被坏掉的音轨描述卡住的 */
    /** 只留视频轨重新封装一份（成品打不开时先摘音轨再试，包内共用） */
    static File remuxVideoOnly(File src) {
        MediaExtractor ex = new MediaExtractor();
        MediaMuxer mx = null;
        File dst = new File(src.getParentFile(), "wm_novo_" + src.getName());
        try {
            ex.setDataSource(src.getAbsolutePath());
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("video/")) {
                    track = i;
                    fmt = f;
                    break;
                }
            }
            if (track < 0) return null;
            ex.selectTrack(track);
            mx = new MediaMuxer(dst.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int outTrack = mx.addTrack(fmt);
            mx.start();
            ByteBuffer buf = ByteBuffer.allocate(1024 * 1024);
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            while (true) {
                int size = ex.readSampleData(buf, 0);
                if (size < 0) break;
                // 关键帧标记必须带上：全写 0 等于告诉播放器「没有可跳转的帧」，拖进度条就黑屏
                bi.set(0, size, ex.getSampleTime(),
                        (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                                ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                mx.writeSampleData(outTrack, buf, bi);
                ex.advance();
            }
            mx.stop();
            mx.release();
            mx = null;
            return dst;
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                ex.release();
            } catch (Throwable ignored) {
            }
            if (mx != null) {
                try {
                    mx.stop();
                } catch (Throwable ignored) {
                }
                try {
                    mx.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 能读出时长和宽高才算成品正常，坏的视频就别塞进相册 */
    static boolean playable(File f) {
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(f.getAbsolutePath());
            String dur = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
            String w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            String h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            // 宽高也得取：封装头写坏的文件时长照样能读出来，宽或高是 0/null
            // 时播放器打开就是黑屏（以前只查了宽存在与否，宽为 "0" 会被放过）
            if (dur == null || w == null || h == null) return false;
            if (Long.parseLong(dur.trim()) <= 0) return false;
            return Long.parseLong(w.trim()) > 0 && Long.parseLong(h.trim()) > 0;
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 只保留封装真正需要的字段，源格式里多余的键会让 muxer 生成的 esds 不合法 */
    static MediaFormat cleanAudioFormat(MediaFormat src) {
        try {
            String mime = src.getString(MediaFormat.KEY_MIME);
            int sr = src.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int ch = src.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            MediaFormat out = MediaFormat.createAudioFormat(mime, sr, ch);
            if (src.containsKey("csd-0")) {
                ByteBuffer csd = src.getByteBuffer("csd-0");
                if (csd != null) out.setByteBuffer("csd-0", csd);
            }
            if (src.containsKey(MediaFormat.KEY_AAC_PROFILE)) {
                out.setInteger(MediaFormat.KEY_AAC_PROFILE, src.getInteger(MediaFormat.KEY_AAC_PROFILE));
            }
            if (src.containsKey(MediaFormat.KEY_BIT_RATE)) {
                out.setInteger(MediaFormat.KEY_BIT_RATE, src.getInteger(MediaFormat.KEY_BIT_RATE));
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 清掉上次失败留下的临时视频（超过 6 小时的） */
    public static void cleanCache(Context c) {
        try {
            File dir = c.getCacheDir();
            File[] fs = dir.listFiles();
            if (fs == null) return;
            long now = System.currentTimeMillis();
            for (File f : fs) {
                String fn = f.getName();
                // wgc_ 是 Surface 备用路径的中间片：进程被系统杀掉时它留在缓存里没人删
                if ((fn.startsWith("wm_") || fn.startsWith("wgc_"))
                        && now - f.lastModified() > 6L * 3600 * 1000) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void doRun(Context ctx, Uri src, WmConfig cfg,
                              java.util.concurrent.atomic.AtomicBoolean cancel, Callback cb,
                              boolean software, int sizeMode) throws Exception {
        cleanCache(ctx);
        ContentResolver cr = ctx.getContentResolver();

        // 取轨是在下面那个大 try 之前做的：这里任何一步抛异常都会绕过 finally，
        // 解封装器（native 资源）就漏了，反复失败几次之后新视频直接解不出来。
        MediaExtractor vEx = new MediaExtractor();
        int vTrack = -1;
        MediaFormat vFmt = null;
        try {
            vEx.setDataSource(ctx, src, null);
            for (int i = 0; i < vEx.getTrackCount(); i++) {
                MediaFormat f = vEx.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    vTrack = i;
                    vFmt = f;
                    break;
                }
            }
            if (vTrack < 0) throw new Unrecoverable("这个文件里没有视频轨");
            vEx.selectTrack(vTrack);
        } catch (Throwable t) {
            try { vEx.release(); } catch (Throwable ignored) { }
            throw t instanceof Exception ? (Exception) t : new Exception(t);
        }

        String mime = vFmt.getString(MediaFormat.KEY_MIME);
        int srcW = vFmt.getInteger(MediaFormat.KEY_WIDTH);
        int srcH = vFmt.getInteger(MediaFormat.KEY_HEIGHT);
        int rot = vFmt.containsKey(MediaFormat.KEY_ROTATION)
                ? vFmt.getInteger(MediaFormat.KEY_ROTATION) : 0;

        boolean swapped = rot == 90 || rot == 270;
        int dw = swapped ? srcH : srcW;
        int dh = swapped ? srcW : srcH;
        float scale = Math.min(1f, MAX_SIDE / (float) Math.max(dw, dh));
        int outW = Math.max(2, even((int) (dw * scale)));
        int outH = Math.max(2, even((int) (dh * scale)));
        int fps = 30;
        try {
            if (vFmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                fps = Math.max(15, Math.min(30, vFmt.getInteger(MediaFormat.KEY_FRAME_RATE)));
            }
        } catch (Throwable ignored) {
        }

        // 音频（可选，直接搬运）
        MediaExtractor aEx = new MediaExtractor();
        int aTrack = -1;
        MediaFormat aFmt = null;
        try {
            aEx.setDataSource(ctx, src, null);
            for (int i = 0; i < aEx.getTrackCount(); i++) {
                MediaFormat f = aEx.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) {
                    aTrack = i;
                    aFmt = f;
                    break;
                }
            }
            if (aTrack >= 0) {
                aEx.selectTrack(aTrack);
                MediaFormat clean = cleanAudioFormat(aFmt);
                if (clean == null) {
                    aTrack = -1;
                    aFmt = null;
                } else {
                    aFmt = clean;
                }
            }
        } catch (Throwable t) {
            try { aEx.release(); } catch (Throwable ignored) { }
            throw t instanceof Exception ? (Exception) t : new Exception(t);
        }

        MediaCodec dec = null, enc = null;
        MediaMuxer mux = null;
        Bitmap out = null, rawBmp = null, rotBmp = null, wmLayerRes = null;
        // 中途失败时封装器已经建出来的半成品（wm_*.mp4，几百兆）以前没人删：
        // 成功路径会在 publish 之后自己删，失败路径只靠 cleanOldCache 拦 6 小时前的，
        // 一天里连着重试几次缓存就被塞满。这里留个外部引用给 finally 收尾
        File failCache = null;
        try {
        dec = MediaCodec.createDecoderByType(mime);
        dec.configure(vFmt, null, null, 0);
        dec.start();

        String encName = software ? pickSoftwareEncoder() : null;
        enc = encName != null
                ? MediaCodec.createByCodecName(encName)
                : MediaCodec.createEncoderByType("video/avc");
        MediaFormat outFmt = MediaFormat.createVideoFormat("video/avc", outW, outH);
        outFmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        outFmt.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(2_000_000, outW * outH * fps / 8));
        outFmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        outFmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        enc.configure(outFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        enc.start();

        // 文件名用这段视频的拍摄时刻，不是处理完成时刻：用 now 的话，
        // 相册排序和台账都对不上画面里第一帧印的时间
        String name = "小羽水印_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .format(new Date(videoStartMs(ctx, src, 0))) + ".mp4";
        File cacheFile = failCache = new File(ctx.getCacheDir(),
                "wm_" + System.currentTimeMillis() + ".mp4");
        mux = new MediaMuxer(cacheFile.getAbsolutePath(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

        int aTrackOut = -1;
        if (KEEP_AUDIO && aFmt != null) {
            try {
                aTrackOut = mux.addTrack(aFmt);
            } catch (Throwable t) {
                aTrackOut = -1;
                aFmt = null;
            }
        }
        int vTrackOut = -1;
        boolean muxStarted = false;

        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        Bitmap logo = LogoStore.load(ctx);
        long durationUs = vFmt.containsKey(MediaFormat.KEY_DURATION)
                ? vFmt.getLong(MediaFormat.KEY_DURATION) : 0;

        boolean decEos = false, encEos = false, encEosSent = false;
        int decEosMiss = 0;   // 解码器已 EOS 却一直没回结束 buffer 的次数（防死循环）
        long baseWall = videoStartMs(ctx, src, durationUs);
        int frames = 0;
        int outSamples = 0;
        long outBytes = 0;
        int cfgSamples = 0;
        long lastPts = -1;
        long basePts = -1;
        byte[] cfgBytes = null;

        // 同一尺寸的输出位图和画布整段复用；时间文本按秒缓存，格式化器只建一次
        out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        // 水印层单独一层：只有秒数变了才重画，每帧只做一次贴图，省掉每帧全套文字排版
        Bitmap wmLayer = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        wmLayerRes = wmLayer;
        Canvas wmCv = new Canvas(wmLayer);
        boolean wmDirty = true;
        Paint rotPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        long lastStamp = Long.MIN_VALUE;
        String tText = "";
        int lastPct = -1;

        long lastAct = System.currentTimeMillis();
        // 尺寸不匹配时每帧要缩放一次，以前每帧都 new 两个 Rect：一小时视频几十万个小对象，
        // 全压在 GC 上，表现就是进度条走着走着掉帧。两个矩形挪到循环外复用一个
        Rect fitSrc = new Rect();
        Rect fitDst = new Rect(0, 0, outW, outH);
        while (!encEos) {
            if (cancel != null && cancel.get()) throw new Exception("已取消");
            // 长时间既没解出画面也没推到编码器输出，说明已经卡死（编码器收了 EOS 却一直不回结束、
            // 或某台机器上编解码器互相等），以前这个循环会永远转下去，界面停在 99% 机身发烫。
            // 20 秒没有任何进展就当成失败退出，让上层去走 Surface 备用路径或如实报错
            if (System.currentTimeMillis() - lastAct > 20000) {
                throw new Exception("处理停住了（已出 " + frames + " 帧）");
            }
            // ---------- 喂解码器 ----------
            if (!decEos) {
                int inIdx = dec.dequeueInputBuffer(4_000);   // 4ms：队列满就先干别的，别整轮卡住
                if (inIdx >= 0) {
                    ByteBuffer in = dec.getInputBuffer(inIdx);
                    int size = vEx.readSampleData(in, 0);
                    long pts = vEx.getSampleTime();
                    if (size < 0) {
                        dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        decEos = true;
                    } else {
                        dec.queueInputBuffer(inIdx, 0, size, pts, 0);
                        vEx.advance();
                    }
                }
            }

            // ---------- 取解码帧 ----------
            int dIdx = dec.dequeueOutputBuffer(info, 5_000);   // 5ms：让喂帧/取帧/编码出队轮流转
            if (dIdx >= 0) {
                Bitmap frame = null;
                if (info.size > 0) {
                    Image img = dec.getOutputImage(dIdx);
                    if (img == null) throw new Exception("解码器没给出图像，这台机器不支持此方案");
                    int iw = img.getWidth(), ih = img.getHeight();
                    if (rawBmp == null || rawBmp.getWidth() != iw || rawBmp.getHeight() != ih) {
                        if (rawBmp != null) rawBmp.recycle();
                        rawBmp = Bitmap.createBitmap(iw, ih, Bitmap.Config.ARGB_8888);
                    }
                    yuvToBitmapInto(img, rawBmp);
                    frame = rawBmp;
                }
                dec.releaseOutputBuffer(dIdx, false);

                if (frame != null) {
                    if (rot != 0) {
                        int rw = frame.getWidth(), rh = frame.getHeight();
                        if (rot == 90 || rot == 270) {
                            int t = rw;
                            rw = rh;
                            rh = t;
                        }
                        if (rotBmp == null || rotBmp.getWidth() != rw || rotBmp.getHeight() != rh) {
                            if (rotBmp != null) rotBmp.recycle();
                            rotBmp = Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888);
                        }
                        rotateInto(frame, rot, rotBmp, rotPaint);
                        frame = rotBmp;
                    }
                    if (frame.getWidth() == outW && frame.getHeight() == outH) {
                        cv.drawBitmap(frame, 0f, 0f, null);   // 正好铺满，省掉一次整屏清黑
                    } else {
                        cv.drawColor(0xFF000000);
                        fitSrc.set(0, 0, frame.getWidth(), frame.getHeight());
                        cv.drawBitmap(frame, fitSrc, fitDst, null);
                    }
                    long stamp = info.presentationTimeUs / 1_000_000L;
                    if (stamp != lastStamp) {
                        lastStamp = stamp;
                        tText = videoStamp(baseWall + info.presentationTimeUs / 1000L);
                        wmDirty = true;
                    }
                    if (wmDirty) {
                        wmCv.drawColor(0, PorterDuff.Mode.CLEAR);
                        Watermark.draw(wmCv, outW, outH, cfg, logo, tText);
                        wmDirty = false;
                    }
                    cv.drawBitmap(wmLayer, 0f, 0f, null);

                    feedEncoder(enc, out, info.presentationTimeUs, sizeMode);
                    frames++;
                    lastAct = System.currentTimeMillis();

                    if (durationUs > 0) {
                        int pct = (int) Math.min(99, info.presentationTimeUs * 100 / durationUs);
                        if (pct != lastPct) {   // 只在百分比变化时回报，别每帧都碰界面
                            lastPct = pct;
                            cb.onProgress(pct, "已处理 " + pct + "%");
                        }
                    }
                }
                // 结束信号要保证送达：编码器一时没空就再等，不然会一直空转、出不来结尾。
                // 这一判必须放在画面处理之后、且不再挂在 else 上：有些解码器把「最后一帧」和
                // 结束标记塞在同一个 buffer 里（size>0 且带 EOS），以前走 if(frame!=null) 那条路
                // 只画了画面、EOS 永远送不出去，主循环 while(!encEos) 就无限空转（视频卡在 99% 不动）
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 && !encEosSent) {
                    for (int k = 0; k < 40 && !encEosSent; k++) {
                        int inIdx = enc.dequeueInputBuffer(TIMEOUT);
                        if (inIdx >= 0) {
                            enc.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            encEosSent = true;
                        }
                    }
                }
            } else if (dIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                // 忽略
            } else if (decEos && !encEosSent) {
                // 少数解码器出了 EOS 之后只回「没数据」，再也不回带结束标记的 buffer。
                // 等到一定次数还没拿到就自己补一个 EOS，别让主循环无限空转
                if (++decEosMiss >= 300) {
                    for (int k = 0; k < 40 && !encEosSent; k++) {
                        int inIdx = enc.dequeueInputBuffer(TIMEOUT);
                        if (inIdx >= 0) {
                            enc.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            encEosSent = true;
                        }
                    }
                    if (!encEosSent) throw new Exception("编码器长时间不收尾，这段视频没处理完");
                }
            }

            // ---------- 取编码输出 ----------
            int eIdx = enc.dequeueOutputBuffer(info, 0);
            while (eIdx >= 0) {
                boolean isCfg = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                // 配置样本（SPS/PPS）不能当帧写，但里面的参数必须留下：封装头没有它播放器解不了码
                if (isCfg && info.size > 0) {
                    ByteBuffer cbuf = enc.getOutputBuffer(eIdx);
                    if (cbuf != null) {
                        cbuf.position(info.offset);
                        cbuf.limit(info.offset + info.size);
                        byte[] part = new byte[info.size];
                        cbuf.get(part);
                        cfgSamples++;
                        cfgBytes = cfgBytes == null ? part : concat(cfgBytes, part);
                    }
                } else if (info.size > 0) {
                    if (vTrackOut < 0) {
                        // 直接用编码器公布的格式（它自带 csd-0/csd-1）。
                        // 之前手工把参数集塞进去，会把带起始码的数据写成 avcC，反而破坏封装头
                        MediaFormat ef = enc.getOutputFormat();
                        vTrackOut = mux.addTrack(ef);
                        mux.start();
                        muxStarted = true;
                    }
                    // 有些视频起点时间戳不是 0，直接写进去会让封装时长错乱，先归零
                    if (basePts < 0) basePts = info.presentationTimeUs;
                    long pts = info.presentationTimeUs - basePts;
                    if (pts <= lastPts) pts = lastPts + 1_000;
                    lastPts = pts;
                    ByteBuffer bb = enc.getOutputBuffer(eIdx);
                    if (bb != null) {
                        bb.position(info.offset);
                        bb.limit(info.offset + info.size);
                        // 关键帧标记（flags）和 offset/size 一律照编码器给的来，别清零重排，
                        // 之前那么干封装器建不出索引，最后只剩一个 3KB 空壳。
                        // 但时间戳只做整体平移：上面辛苦算出的 pts（相对首帧的 0 点）以前从没写回去，
                        // 起点不是 0 的视频照样带着原始时间戳封进 mp4，播放器里时长/起点就错乱
                        info.presentationTimeUs = pts;
                        mux.writeSampleData(vTrackOut, bb, info);
                        outSamples++;
                        outBytes += info.size;
                    }
                }
                enc.releaseOutputBuffer(eIdx, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) encEos = true;
                eIdx = enc.dequeueOutputBuffer(info, 0);
            }

        }

        if (frames == 0) throw new Unrecoverable("这段视频没解出画面，换一段试试");

        // ---------- 搬运音频 ----------
        if (aFmt != null && muxStarted && aTrackOut >= 0) {
            ByteBuffer aBuf = ByteBuffer.allocate(256 * 1024);
            // BufferInfo 在循环外复用：以前每个音频样本 new 一个，一小时的视频
            // 就是十几万个小对象全压在 GC 上，搬运音轨那一段会明显拖慢
            MediaCodec.BufferInfo ai = new MediaCodec.BufferInfo();
            long aFirstPts = -1;   // 音轨自己的起点，视频那边没有基准时兜底用
            // 音轨要按「视频第一帧的时间戳」平移，不能各自归零：很多机型录出来的
            // 音频比视频早几十到几百毫秒（录音先起、首帧还没来），两边各减自己的首时间戳，
            // 这段差值就丢了，成片里人声比口型快半拍。视频没有基准时（basePts<0）才退回音轨起点
            long aAlign = basePts;
            while (true) {
                int size = aEx.readSampleData(aBuf, 0);
                if (size < 0) break;
                ai.offset = 0;
                ai.size = size;
                long ap = aEx.getSampleTime();
                if (aFirstPts < 0) aFirstPts = ap;
                if (aAlign < 0) aAlign = aFirstPts;
                ap -= aAlign;
                if (ap < 0) ap = 0;   // 音频比视频早的那一截裁掉，别写成负数时间戳
                ai.presentationTimeUs = ap;
                // MediaExtractor 的 flags（SAMPLE_FLAG_*）不能直接塞给封装器：
                // 它的 2 是"加密样本"，撞上 MediaCodec 的 CODEC_CONFIG，会被当成参数集丢掉
                ai.flags = (aEx.getSampleFlags() & 1) != 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                mux.writeSampleData(aTrackOut, aBuf, ai);
                aEx.advance();
            }
        }

        // 必须先把封装器收尾（写 moov、落盘），否则文件只剩一个头，自检必然说打不开
        if (muxStarted) {
            try {
                mux.stop();
            } finally {
                mux.release();
                mux = null;
            }
        }

        // ---------- 自检 ----------
        File useFile = cacheFile;
        if (!playable(cacheFile)) {
            // 音频描述不合法会让播放器整体拒绝，先把音轨摘掉再试一次
            File noAudio = remuxVideoOnly(cacheFile);
            if (noAudio != null && playable(noAudio)) {
                useFile = noAudio;
            } else {
                if (noAudio != null) noAudio.delete();
                long kb = cacheFile.length() / 1024;
                throw new Exception("成品校验不通过（" + frames + " 帧解码 / 写入 " + outSamples + " 段 "
                        + (outBytes / 1024) + "KB / 参数段 " + cfgSamples + " 个 / 文件 " + kb
                        + "KB / 编码器 " + enc.getName() + "）");
            }
        }

        // ---------- 落盘到相册/视频 ----------
        Uri outUri = publish(ctx, useFile, name, albumSubDir(cfg));
        if (!useFile.equals(cacheFile)) useFile.delete();
        cacheFile.delete();
        cb.onDone(true, "视频已保存：" + frames + " 帧，在 相册 · " + albumLabel(cfg), outUri);
        } finally {
            // 中途出错也要把编解码器和封装器放掉，不然再来几次就抢不到编码器了
            if (enc != null) {
                try {
                    enc.stop();
                } catch (Throwable ignored) {
                }
                try {
                    enc.release();
                } catch (Throwable ignored) {
                }
            }
            if (dec != null) {
                try {
                    dec.stop();
                } catch (Throwable ignored) {
                }
                try {
                    dec.release();
                } catch (Throwable ignored) {
                }
            }
            if (mux != null) {
                try {
                    mux.stop();
                } catch (Throwable ignored) {
                }
                try {
                    mux.release();
                } catch (Throwable ignored) {
                }
            }
            try {
                vEx.release();
            } catch (Throwable ignored) {
            }
            try {
                aEx.release();
            } catch (Throwable ignored) {
            }
            if (out != null && !out.isRecycled()) out.recycle();
            if (wmLayerRes != null && !wmLayerRes.isRecycled()) wmLayerRes.recycle();
            if (rawBmp != null && !rawBmp.isRecycled()) rawBmp.recycle();
            if (rotBmp != null && !rotBmp.isRecycled()) rotBmp.recycle();
            // 成功时 cacheFile 前面已经删过，这里重复删一次没有副作用
            if (failCache != null) {
                try {
                    failCache.delete();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * 喂一帧给编码器。sizeMode：0=按 Image 三个平面的实际字节数（最贴合规范），
     * 1=整块缓冲容量，2=传 0（部分厂商编码器只认这种）。
     */
    private static void feedEncoder(MediaCodec enc, Bitmap bmp, long pts, int sizeMode) throws Exception {
        int idx = -1;
        for (int k = 0; k < 60 && idx < 0; k++) {
            idx = enc.dequeueInputBuffer(20_000);   // 20ms × 60 次，给编码器一点腾挪时间
        }
        if (idx < 0) throw new Exception("编码器没给输入槽");
        ByteBuffer buf = enc.getInputBuffer(idx);
        if (buf == null) throw new Exception("编码器没给输入缓冲");
        buf.clear();
        Image img = enc.getInputImage(idx);
        if (img != null && img.getPlanes() != null && img.getPlanes().length >= 3) {
            bitmapToYuv(bmp, img);
            int size;
            if (sizeMode == 2) {
                size = 0;
            } else if (sizeMode == 1) {
                size = buf.capacity();
            } else {
                int n = 0;
                for (Image.Plane pl : img.getPlanes()) n += pl.getBuffer().remaining();
                size = n > 0 ? Math.min(n, buf.capacity()) : buf.capacity();
            }
            enc.queueInputBuffer(idx, 0, size, pts, 0);
            return;
        }
        I420 i420 = rgbToI420(bmp);
        // 只写当前帧用得上的那几段：缓冲是复用的，整块 put 进去会把上一帧的尾巴也塞给编码器
        buf.put(i420.y, 0, i420.yLen());
        buf.put(i420.u, 0, i420.cLen());
        buf.put(i420.v, 0, i420.cLen());
        int size = i420.size();
        if (size <= 0 || size > buf.capacity()) size = buf.capacity();
        enc.queueInputBuffer(idx, 0, size, pts, 0);
    }

    private static final class I420 {
        byte[] y, u, v;
        /** 这一帧实际用的尺寸：缓冲是复用的，可能比当前帧大，算大小一律按 w/h 来 */
        int w, h;

        int yLen() { return w * h; }
        int cLen() { return w * h / 4; }
        int size() { return yLen() + cLen() * 2; }
    }

    /** ARGB → I420（w/h 都是偶数，调用方已保证） */
    /** 走不到编码器 Image 平面时的 YUV 缓冲：整段复用，别每帧再丢三块几百 KB 的垃圾给 GC */
    private static final ThreadLocal<I420> I420_BUF = new ThreadLocal<>();

    private static I420 rgbToI420(Bitmap bmp) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int[] argb = argbBuf(w * h);
        bmp.getPixels(argb, 0, w, 0, 0, w, h);
        I420 out = I420_BUF.get();
        if (out == null || out.y.length < w * h) {
            out = new I420();
            out.y = new byte[w * h];
            out.u = new byte[w * h / 4];
            out.v = new byte[w * h / 4];
            I420_BUF.set(out);
        }
        out.w = w;
        out.h = h;
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                int c = argb[j * w + i];
                int R = (c >> 16) & 0xFF, G = (c >> 8) & 0xFF, B = c & 0xFF;
                int Y = ((66 * R + 129 * G + 25 * B + 128) >> 8) + 16;
                out.y[j * w + i] = (byte) (Y > 255 ? 255 : (Y < 0 ? 0 : Y));
            }
        }
        int half = w / 2;
        for (int j = 0; j < h / 2; j++) {
            for (int i = 0; i < half; i++) {
                int c00 = argb[(j * 2) * w + i * 2];
                int c01 = argb[(j * 2) * w + i * 2 + 1];
                int c10 = argb[(j * 2 + 1) * w + i * 2];
                int c11 = argb[(j * 2 + 1) * w + i * 2 + 1];
                int R = (((c00 >> 16) & 0xFF) + ((c01 >> 16) & 0xFF)
                        + ((c10 >> 16) & 0xFF) + ((c11 >> 16) & 0xFF)) / 4;
                int G = (((c00 >> 8) & 0xFF) + ((c01 >> 8) & 0xFF)
                        + ((c10 >> 8) & 0xFF) + ((c11 >> 8) & 0xFF)) / 4;
                int B = ((c00 & 0xFF) + (c01 & 0xFF) + (c10 & 0xFF) + (c11 & 0xFF)) / 4;
                int U = ((-38 * R - 74 * G + 112 * B + 128) >> 8) + 128;
                int V = ((112 * R - 94 * G - 18 * B + 128) >> 8) + 128;
                out.u[j * half + i] = (byte) clamp(U);
                out.v[j * half + i] = (byte) clamp(V);
            }
        }
        return out;
    }

    /** 重编码这条路走不通时，至少把带水印的封面图和原视频留下，别让这一趟白做 */
    static String salvage(Context ctx, Uri src, WmConfig cfg) {
        boolean photo = false, video = false;
        // 封面图和原视频都按视频的拍摄时刻命名，别用「现在」：否则封面文件名比
        // 画面里印的时间晚好几天，拿去对留痕时间一头雾水
        long startMs = videoStartMs(ctx, src, 0);
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(startMs));
        try {
            android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
            Bitmap f;
            try {
                r.setDataSource(ctx, src);
                f = r.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            } finally {
                // 兜底流程本来就是「已经出错了」才会走到，再漏解码器只会越错越死
                try { r.release(); } catch (Throwable ignored) { }
            }
            if (f != null) {
                Bitmap m = f.copy(Bitmap.Config.ARGB_8888, true);
                if (m != null) {
                    // 封面图上的时间要按这条视频的拍摄时刻：印「当下」就比原视频晚出好几天，
                    // 拿这张封面去对留痕时间会对不上
                    Watermark.draw(new Canvas(m), m.getWidth(), m.getHeight(), cfg,
                            LogoStore.load(ctx), videoStamp(startMs));
                    // 封面也按项目分子目录：跟照片、跟视频产物都放在同一个文件夹
                    photo = ImageSaver.saveJpeg(ctx, m, "视频封面_" + stamp + ".jpg", 94,
                            albumSubDir(cfg));
                    m.recycle();
                }
                f.recycle();
            }
        } catch (Throwable ignored) {
        }
        try {
            ContentValues v = new ContentValues();
            String oriName = "原视频_" + stamp + ".mp4";
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, oriName);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
            String sub = albumSubDir(cfg);
            if (Build.VERSION.SDK_INT >= 29) {
                // 跟封面图、跟视频产物放同一个文件夹（以前这里写死「小羽水印相机」，
                // 按项目建了子目录的用户会在根目录里翻原视频，封面却在项目子目录）
                v.put(MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/小羽水印相机"
                                + (sub.isEmpty() ? "" : "/" + sub));
                v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            } else {
                // Android 9 及以下往 MediaStore 插视频必须给 _data：少了这一列，
                // 不少 ROM 直接插不进去（返回 null 或报列不存在），这条兜底就只剩
                // 一张封面图，原视频悄悄没了；顺带把同名文件让开，别覆盖上一次的
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_PICTURES),
                        "小羽水印相机" + (sub.isEmpty() ? "" : "/" + sub));
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                File dst = new File(dir, oriName);
                int dup = 2;
                while (dst.exists()) {
                    dst = new File(dir, "原视频_" + stamp + "_" + dup + ".mp4");
                    dup++;
                }
                v.put(MediaStore.MediaColumns.DATA, dst.getAbsolutePath());
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, dst.getName());
            }
            ContentResolver cr = ctx.getContentResolver();
            Uri out = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
            if (out != null) {
                boolean copied = false;
                try (java.io.InputStream is = cr.openInputStream(src);
                     java.io.OutputStream os = cr.openOutputStream(out)) {
                    if (is != null && os != null) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                        os.flush();
                        copied = true;
                    }
                } catch (Throwable t) {
                    copied = false;
                }
                if (!copied) {
                    // 读不到源视频或拷贝失败时，别在相册里留一条 0 字节的记录
                    try { cr.delete(out, null, null); } catch (Throwable ignored) { }
                } else {
                    video = true;
                    if (Build.VERSION.SDK_INT >= 29) {
                        ContentValues done = new ContentValues();
                        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                        cr.update(out, done, null, null);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        String r = "";
        if (photo) r += "；已存一张带水印的封面图";
        if (video) r += "；原视频也已另存到相册";
        return r;
    }

    /** 优先用 Google 的软件 AVC 编码器，硬件编码器在这类机型上常常不吐数据 */
    static String pickSoftwareEncoder() {
        try {
            for (android.media.MediaCodecInfo ci : new android.media.MediaCodecList(
                    android.media.MediaCodecList.ALL_CODECS).getCodecInfos()) {
                if (!ci.isEncoder()) continue;
                // isAlias 是 API 29 才有的方法，Android 7~9 上直接调会抛 NoSuchMethodError
                if (Build.VERSION.SDK_INT >= 29 && ci.isAlias()) continue;
                boolean avc = false;
                for (String t : ci.getSupportedTypes()) {
                    if ("video/avc".equalsIgnoreCase(t)) {
                        avc = true;
                        break;
                    }
                }
                if (!avc) continue;
                String n = ci.getName().toLowerCase(Locale.US);
                if (n.startsWith("c2.android") || n.startsWith("omx.google") || n.contains("software")) {
                    return ci.getName();
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 提示里要说的目录名：跟着项目子目录走，别一律写「小羽水印相机」 */
    static String albumLabel(WmConfig cfg) {
        String sub = albumSubDir(cfg);
        return sub.isEmpty() ? "小羽水印相机" : "小羽水印相机/" + sub;
    }

    /** 视频也按项目分子目录存：照片在「小羽水印相机/项目名」里，视频得在同一个地方才找得到 */
    static String albumSubDir(WmConfig cfg) {
        // 与相机的相簿子目录共用同一份规则（UiKit.albumDirName）：
        // 照片进「项目A」而视频进「项目」，相簿里就分成两处，找素材时容易漏
        return UiKit.albumDirName(cfg == null ? null : cfg.project, 14);
    }

    static Uri publishPublic(Context ctx, File f, String name) throws Exception {
        return publish(ctx, f, name, "");
    }

    static Uri publishPublic(Context ctx, File f, String name, String subDir) throws Exception {
        return publish(ctx, f, name, subDir);
    }

    private static Uri publish(Context ctx, File f, String name, String subDir) throws Exception {
        String folder = (subDir == null || subDir.trim().isEmpty())
                ? "小羽水印相机" : "小羽水印相机/" + subDir.trim();
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + folder);
            if (Build.VERSION.SDK_INT >= 29) {
                v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            }
            ContentResolver cr = ctx.getContentResolver();
            Uri out = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
            if (out == null) throw new Exception("创建视频文件失败");
            try (java.io.OutputStream os = cr.openOutputStream(out);
                 java.io.FileInputStream is = new java.io.FileInputStream(f)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                os.flush();
            } catch (Throwable t) {
                // 拷贝中途失败（存储满、被中断）时这条记录会一直停在 pending，
                // 相册里看不到、空间也占着，直接删掉更干净
                try { cr.delete(out, null, null); } catch (Throwable ignored) { }
                throw t;
            }
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                cr.update(out, done, null, null);
            }
            return out;
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_PICTURES), folder);
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            // 连录两段同名（同一秒起录）时以前会直接把上一段覆盖掉，录像白录；
            // 老系统没有系统自动改名，这里自己加序号
            File dst = new File(dir, name);
            if (dst.exists()) {
                int dot = name.lastIndexOf('.');
                String base = dot > 0 ? name.substring(0, dot) : name;
                String ext = dot > 0 ? name.substring(dot) : "";
                boolean found = false;
                for (int i = 1; i < 1000; i++) {
                    File cand = new File(dir, base + "_" + i + ext);
                    if (!cand.exists()) { dst = cand; found = true; break; }
                }
                // 序号排到 999 还没空位（同目录同名极多）时，按毫秒时间戳另起一个名字。
                // 以前循环结束时 dst 仍指着那个已存在的文件，FileOutputStream 会把用户
                // 早先录的成品直接覆盖——录像白录，且没有任何提示
                if (!found) dst = new File(dir, base + "_" + System.currentTimeMillis() + ext);
            }
            // 用 try-with-resources：以前读写抛异常时两个流都不会关，反复失败就漏 fd
            try (java.io.FileInputStream is = new java.io.FileInputStream(f);
                 java.io.FileOutputStream os = new java.io.FileOutputStream(dst)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                os.flush();
            }
            // 以前发 ACTION_MEDIA_SCANNER_SCAN_FILE 广播：Android 8 起不少 ROM 直接忽略这个广播，
            // 表现就是老系统（7~9）录完视频加了水印，相册里要过半天甚至重启才看得到。
            // 跟照片那边一致，改用 MediaScannerConnection 点名扫这一个文件
            try {
                android.media.MediaScannerConnection.scanFile(ctx,
                        new String[]{dst.getAbsolutePath()}, new String[]{"video/mp4"}, null);
            } catch (Throwable ignored) {
            }
            return Uri.fromFile(dst);
        }
    }

    /* ---------------- YUV 与 Bitmap ---------------- */

    /** 逐像素转换的 int 缓冲整段复用，别每帧丢一块几 MB 的垃圾给 GC */
    private static final ThreadLocal<int[]> ARGB_BUF = new ThreadLocal<>();

    private static int[] argbBuf(int n) {
        int[] a = ARGB_BUF.get();
        if (a == null || a.length < n) {
            a = new int[n];
            ARGB_BUF.set(a);
        }
        return a;
    }

    static Bitmap yuvToBitmap(Image img, int w, int h) {
        int[] argb = argbBuf(w * h);
        Image.Plane[] planes = img.getPlanes();
        ByteBuffer yb = planes[0].getBuffer();
        ByteBuffer ub = planes[1].getBuffer();
        ByteBuffer vb = planes[2].getBuffer();
        int yRow = planes[0].getRowStride();
        int yPix = planes[0].getPixelStride();
        int uRow = planes[1].getRowStride();
        int uPix = planes[1].getPixelStride();
        int vRow = planes[2].getRowStride();
        int vPix = planes[2].getPixelStride();

        int idx = 0;
        for (int y = 0; y < h; y++) {
            int yOff = y * yRow;
            int uOff = (y / 2) * uRow;
            int vOff = (y / 2) * vRow;
            for (int x = 0; x < w; x++) {
                int Y = (yb.get(yOff + x * yPix) & 0xFF) - 16;
                int U = (ub.get(uOff + (x / 2) * uPix) & 0xFF) - 128;
                int V = (vb.get(vOff + (x / 2) * vPix) & 0xFF) - 128;
                if (Y < 0) Y = 0;
                int r = (int) ((298 * Y + 409 * V + 128) >> 8);
                int g = (int) ((298 * Y - 100 * U - 208 * V + 128) >> 8);
                int b = (int) ((298 * Y + 516 * U + 128) >> 8);
                argb[idx++] = 0xFF000000 | (clamp(r) << 16) | (clamp(g) << 8) | clamp(b);
            }
        }
        return Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888);
    }

    /** 同上，但把结果写进已有的位图：整段视频只分配一块，省掉每帧 3MB 的新建/回收 */
    static void yuvToBitmapInto(Image img, Bitmap target) {
        int w = Math.min(img.getWidth(), target.getWidth());
        int h = Math.min(img.getHeight(), target.getHeight());
        int[] argb = argbBuf(w * h);
        Image.Plane[] planes = img.getPlanes();
        ByteBuffer yb = planes[0].getBuffer();
        ByteBuffer ub = planes[1].getBuffer();
        ByteBuffer vb = planes[2].getBuffer();
        int yRow = planes[0].getRowStride();
        int yPix = planes[0].getPixelStride();
        int uRow = planes[1].getRowStride();
        int uPix = planes[1].getPixelStride();
        int vRow = planes[2].getRowStride();
        int vPix = planes[2].getPixelStride();

        int idx = 0;
        for (int y = 0; y < h; y++) {
            int yOff = y * yRow;
            int uOff = (y / 2) * uRow;
            int vOff = (y / 2) * vRow;
            for (int x = 0; x < w; x++) {
                int Y = (yb.get(yOff + x * yPix) & 0xFF) - 16;
                int U = (ub.get(uOff + (x / 2) * uPix) & 0xFF) - 128;
                int V = (vb.get(vOff + (x / 2) * vPix) & 0xFF) - 128;
                if (Y < 0) Y = 0;
                int r = (int) ((298 * Y + 409 * V + 128) >> 8);
                int g = (int) ((298 * Y - 100 * U - 208 * V + 128) >> 8);
                int b = (int) ((298 * Y + 516 * U + 128) >> 8);
                argb[idx++] = 0xFF000000 | (clamp(r) << 16) | (clamp(g) << 8) | clamp(b);
            }
        }
        target.setPixels(argb, 0, w, 0, 0, w, h);
    }

    /** 旋转到已有的目标位图（90/270 宽高互换），不再每帧新建 */
    static void rotateInto(Bitmap src, int deg, Bitmap dst, Paint paint) {
        Canvas c = new Canvas(dst);
        c.drawColor(0, PorterDuff.Mode.CLEAR);
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.postRotate(deg, src.getWidth() / 2f, src.getHeight() / 2f);
        m.postTranslate((dst.getWidth() - src.getWidth()) / 2f,
                (dst.getHeight() - src.getHeight()) / 2f);
        c.drawBitmap(src, m, paint);
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    static void bitmapToYuv(Bitmap bmp, Image img) {
        int w = Math.min(bmp.getWidth(), img.getWidth());
        int h = Math.min(bmp.getHeight(), img.getHeight());
        int[] argb = argbBuf(bmp.getWidth() * bmp.getHeight());
        bmp.getPixels(argb, 0, bmp.getWidth(), 0, 0, bmp.getWidth(), bmp.getHeight());

        Image.Plane[] planes = img.getPlanes();
        ByteBuffer yb = planes[0].getBuffer();
        ByteBuffer ub = planes[1].getBuffer();
        ByteBuffer vb = planes[2].getBuffer();
        int yRow = planes[0].getRowStride();
        int yPix = planes[0].getPixelStride();
        int uRow = planes[1].getRowStride();
        int uPix = planes[1].getPixelStride();
        int vRow = planes[2].getRowStride();
        int vPix = planes[2].getPixelStride();
        int bw = bmp.getWidth();

        for (int y = 0; y < h; y++) {
            int yOff = y * yRow;
            for (int x = 0; x < w; x++) {
                int c = argb[y * bw + x];
                int R = (c >> 16) & 0xFF;
                int G = (c >> 8) & 0xFF;
                int B = c & 0xFF;
                int Y = ((66 * R + 129 * G + 25 * B + 128) >> 8) + 16;
                yb.put(yOff + x * yPix, (byte) (Y > 255 ? 255 : Y));
            }
        }
        for (int y = 0; y < h / 2; y++) {
            int uOff = y * uRow;
            int vOff = y * vRow;
            int row0 = (y * 2) * bw;
            int row1 = row0 + bw;
            for (int x = 0; x < w / 2; x++) {
                // 2×2 四像素一起平均：以前只取了上下两个，漏掉右边一列，色度会整片偏色
                int c0 = argb[row0 + x * 2];
                int c1 = argb[row0 + x * 2 + 1];
                int c2 = argb[row1 + x * 2];
                int c3 = argb[row1 + x * 2 + 1];
                int R = (((c0 >> 16) & 0xFF) + ((c1 >> 16) & 0xFF)
                        + ((c2 >> 16) & 0xFF) + ((c3 >> 16) & 0xFF)) / 4;
                int G = (((c0 >> 8) & 0xFF) + ((c1 >> 8) & 0xFF)
                        + ((c2 >> 8) & 0xFF) + ((c3 >> 8) & 0xFF)) / 4;
                int B = ((c0 & 0xFF) + (c1 & 0xFF) + (c2 & 0xFF) + (c3 & 0xFF)) / 4;
                int U = ((-38 * R - 74 * G + 112 * B + 128) >> 8) + 128;
                int V = ((112 * R - 94 * G - 18 * B + 128) >> 8) + 128;
                ub.put(uOff + x * uPix, (byte) clamp(U));
                vb.put(vOff + x * vPix, (byte) clamp(V));
            }
        }
    }

    private static Bitmap rotate(Bitmap src, int deg) {
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.postRotate(deg);
        Bitmap out = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
        return out;
    }

    private static int even(int v) {
        return v % 2 == 0 ? v : v - 1;
    }
}
