package cc.fornow.camera;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.EGLExt;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.view.Surface;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 视频加水印的第三条实现：CPU 解码 → 上传 GPU 纹理 → 画到编码器的输入 Surface。
 * 完全避开「把像素塞进编码器缓冲」这件事（你手机上那个高通编码器在这条路上不干活），
 * 改用编码器最拿手的 Surface 输入。
 */
public class VideoWatermarkGlCpu {

    private static final String VS =
            "attribute vec2 aPos;\n" +
                    "attribute vec2 aTex;\n" +
                    "varying vec2 vTex;\n" +
                    "void main(){ gl_Position = vec4(aPos,0,1); vTex = aTex; }\n";

    private static final String FS =
            "precision mediump float;\n" +
                    "varying vec2 vTex;\n" +
                    "uniform sampler2D sTex;\n" +
                    "void main(){ gl_FragColor = texture2D(sTex, vTex); }\n";

    private static final int TIMEOUT = 10000;

    public static void run(Context ctx, Uri src, WmConfig cfg,
                           AtomicBoolean cancel, VideoWatermark.Callback cb) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        MediaCodec enc = null;
        MediaMuxer mux = null;
        MediaExtractor aEx = null;
        Egl egl = null;
        Bitmap layer = null, rawBmp = null;
        File cacheFile = null;
        try {
            ex.setDataSource(ctx, src, null);
            int vt = -1;
            MediaFormat vf = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("video/")) {
                    vt = i;
                    vf = f;
                    break;
                }
            }
            if (vt < 0) throw new Exception("这个文件里没有视频轨");
            ex.selectTrack(vt);

            String mime = vf.getString(MediaFormat.KEY_MIME);
            int sw = vf.getInteger(MediaFormat.KEY_WIDTH);
            int sh = vf.getInteger(MediaFormat.KEY_HEIGHT);
            int rot = vf.containsKey(MediaFormat.KEY_ROTATION) ? vf.getInteger(MediaFormat.KEY_ROTATION) : 0;
            long durUs = vf.containsKey(MediaFormat.KEY_DURATION) ? vf.getLong(MediaFormat.KEY_DURATION) : 0;

            float scale = Math.min(1f, 1280f / (float) Math.max(sw, sh));
            int outW = align((int) (sw * scale));
            int outH = align((int) (sh * scale));

            enc = MediaCodec.createEncoderByType("video/avc");
            MediaFormat ef = MediaFormat.createVideoFormat("video/avc", outW, outH);
            ef.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            ef.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(2_000_000, outW * outH / 6));
            ef.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
            ef.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            enc.configure(ef, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            Surface in = enc.createInputSurface();
            enc.start();

            cacheFile = new File(ctx.getCacheDir(), "wgc_" + System.currentTimeMillis() + ".mp4");
            mux = new MediaMuxer(cacheFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

            // 音轨必须在这里就加上：MediaMuxer 要求所有轨道都在 start() 之前 addTrack。
            // 以前这条备用路径只管视频轨，CPU 路径失败降级过来出的成品是没声音的
            int aOut = -1;
            MediaFormat aFmt = null;
            try {
                aEx = new MediaExtractor();
                aEx.setDataSource(ctx, src, null);
                for (int i = 0; i < aEx.getTrackCount(); i++) {
                    MediaFormat f = aEx.getTrackFormat(i);
                    String am = f.getString(MediaFormat.KEY_MIME);
                    if (am != null && am.startsWith("audio/")) {
                        aEx.selectTrack(i);
                        aFmt = VideoWatermark.cleanAudioFormat(f);
                        break;
                    }
                }
                // 有些文件的音轨是空的（录制被打断、封装损坏）：轨道能读出格式，
                // 但一个样本都没有。这种音轨照样 addTrack 进去，最后「搬运音频」发现
                // 一条样本都没读到就抛异常，明明画面是好的整条视频却报处理失败。
                // 先探一下第一个样本在不在（getSampleTime 不消耗样本），空音轨直接不认
                if (aFmt != null) {
                    long firstT = -1;
                    try {
                        firstT = aEx.getSampleTime();
                    } catch (Throwable ignored) {
                    }
                    if (firstT < 0) aFmt = null;
                }
                if (aFmt != null) aOut = mux.addTrack(aFmt);
            } catch (Throwable ae) {
                aFmt = null;
                aOut = -1;
            }
            if (aFmt == null) {
                // 没音轨（或格式不能用）就只出视频轨，成品和以前一样，不影响画面
                if (aEx != null) {
                    try {
                        aEx.release();
                    } catch (Throwable ignored) {
                    }
                    aEx = null;
                }
            }
            if (rot == 90 || rot == 180 || rot == 270) {
                try {
                    mux.setOrientationHint(rot);
                } catch (Throwable ignored) {
                }
            }

            egl = new Egl(in);
            int[] vt2 = new int[1];
            GLES20.glGenTextures(1, vt2, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, vt2[0]);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

            int[] wt = new int[1];
            GLES20.glGenTextures(1, wt, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, wt[0]);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

            int prog = program();
            int aPos = GLES20.glGetAttribLocation(prog, "aPos");
            int aTex = GLES20.glGetAttribLocation(prog, "aTex");
            int uTex = GLES20.glGetUniformLocation(prog, "sTex");

            FloatBuffer pos = java.nio.ByteBuffer.allocateDirect(8 * 4)
                    .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
            pos.put(-1f).put(-1f).put(1f).put(-1f).put(-1f).put(1f).put(1f).put(1f);
            pos.position(0);
            // Bitmap 上传后是上下颠倒的，纹理坐标把 v 翻过来
            FloatBuffer texc = java.nio.ByteBuffer.allocateDirect(8 * 4)
                    .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
            texc.put(0f).put(1f).put(1f).put(1f).put(0f).put(0f).put(1f).put(0f);
            texc.position(0);

            dec = MediaCodec.createDecoderByType(mime);
            dec.configure(vf, null, null, 0);
            dec.start();

            Bitmap logo = LogoStore.load(ctx);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long lastStamp = Long.MIN_VALUE;
            long baseWall = VideoWatermark.videoStartMs(ctx, src, durUs);
            String tText = VideoWatermark.videoStamp(System.currentTimeMillis());
            long lastWmStamp = Long.MIN_VALUE;
            long basePts = -1, lastPts = -1;
            int lastPct = -1;
            int frames = 0;
            boolean decEos = false, eos = false;
            Mux m = new Mux();
            m.mux = mux;
            long lastAct = System.currentTimeMillis();

            layer = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
            // Canvas 每帧 new 一次没必要：位图不变，画布对象可以复用
            Canvas layerCanvas = new Canvas(layer);
            // 逐帧 texImage2D 会每次重新分配纹理存储（一帧 1280x720 就是 3.5MB 的分配+回收），
            // 尺寸没变就用 texSubImage2D 只覆盖像素，几百帧下来省一大截
            int vidUpW = -1, vidUpH = -1;
            boolean wmUploaded = false;

            while (!eos) {
                if (cancel != null && cancel.get()) throw new Exception("已取消");
                if (System.currentTimeMillis() - lastAct > 20000) {
                    throw new Exception("处理停住了（已出 " + frames + " 帧）");
                }
                if (!decEos) {
                    int inIdx = dec.dequeueInputBuffer(TIMEOUT);
                    if (inIdx >= 0) {
                        ByteBuffer ib = dec.getInputBuffer(inIdx);
                        int size = ex.readSampleData(ib, 0);
                        long pts = ex.getSampleTime();
                        if (size < 0) {
                            dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            decEos = true;
                        } else {
                            dec.queueInputBuffer(inIdx, 0, size, pts, 0);
                            ex.advance();
                        }
                    }
                }

                int dIdx = dec.dequeueOutputBuffer(info, TIMEOUT);
                if (dIdx >= 0) {
                    Bitmap bmp = null;
                    if (info.size > 0) {
                        Image img = dec.getOutputImage(dIdx);
                        if (img != null) {
                            int iw = img.getWidth(), ih = img.getHeight();
                            if (rawBmp == null || rawBmp.getWidth() != iw || rawBmp.getHeight() != ih) {
                                if (rawBmp != null) rawBmp.recycle();
                                rawBmp = Bitmap.createBitmap(iw, ih, Bitmap.Config.ARGB_8888);
                            }
                            VideoWatermark.yuvToBitmapInto(img, rawBmp);
                            bmp = rawBmp;
                        }
                    }
                    dec.releaseOutputBuffer(dIdx, false);

                    if (bmp != null) {
                        long stamp = info.presentationTimeUs / 1_000_000L;
                        if (stamp != lastStamp) {
                            lastStamp = stamp;
                            tText = VideoWatermark.videoStamp(baseWall + info.presentationTimeUs / 1000L);
                        }
                        if (lastWmStamp != stamp) {
                            lastWmStamp = stamp;
                            Canvas c = layerCanvas;
                            c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
                            c.save();
                            if (rot == 90) {
                                c.translate(0, outH);
                                c.rotate(-90);
                                Watermark.draw(c, outH, outW, cfg, logo, tText);
                            } else if (rot == 270) {
                                c.translate(outW, 0);
                                c.rotate(90);
                                Watermark.draw(c, outH, outW, cfg, logo, tText);
                            } else if (rot == 180) {
                                c.translate(outW, outH);
                                c.rotate(180);
                                Watermark.draw(c, outW, outH, cfg, logo, tText);
                            } else {
                                Watermark.draw(c, outW, outH, cfg, logo, tText);
                            }
                            c.restore();
                            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, wt[0]);
                            if (wmUploaded) {
                                GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, layer);
                            } else {
                                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, layer, 0);
                                wmUploaded = true;
                            }
                        }

                        GLES20.glViewport(0, 0, outW, outH);
                        GLES20.glClearColor(0f, 0f, 0f, 1f);
                        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                        GLES20.glUseProgram(prog);
                        GLES20.glEnableVertexAttribArray(aPos);
                        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, pos);
                        GLES20.glEnableVertexAttribArray(aTex);
                        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texc);

                        // 画面
                        GLES20.glDisable(GLES20.GL_BLEND);
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, vt2[0]);
                        if (bmp.getWidth() == vidUpW && bmp.getHeight() == vidUpH) {
                            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bmp);
                        } else {
                            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
                            vidUpW = bmp.getWidth();
                            vidUpH = bmp.getHeight();
                        }
                        GLES20.glUniform1i(uTex, 0);
                        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

                        // 水印
                        GLES20.glEnable(GLES20.GL_BLEND);
                        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, wt[0]);
                        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                        GLES20.glDisable(GLES20.GL_BLEND);

                        long pts = info.presentationTimeUs;
                        if (basePts < 0) basePts = pts;
                        pts -= basePts;
                        if (pts <= lastPts) pts = lastPts + 1_000;
                        lastPts = pts;

                        EGLExt.eglPresentationTimeANDROID(egl.dpy, egl.surf, pts * 1000L);
                        egl.swap();
                        drain(enc, m);

                        frames++;
                        lastAct = System.currentTimeMillis();
                        if (durUs > 0) {
                            int pct = (int) Math.min(99, (info.presentationTimeUs * 100) / durUs);
                            if (pct != lastPct) {
                                lastPct = pct;
                                cb.onProgress(pct, "已处理 " + pct + "%");
                            }
                        }
                    }
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) eos = true;
                }
            }

            enc.signalEndOfInputStream();
            if (layer != null) {
                layer.recycle();
                layer = null;
            }
            m.encDone = true;
            m.doneAt = System.currentTimeMillis();
            long deadline = System.currentTimeMillis() + 60000;
            while (!drain(enc, m)) {
                if (System.currentTimeMillis() > deadline) throw new Exception("编码器收尾超时");
            }
            if (frames == 0) throw new Exception("这段视频没解出画面，换一段试试");
            if (!m.started) throw new Exception("编码器没有输出画面");

            // ---------- 搬运音频 ----------
            // 视频轨按 pts 写完后，再把音轨整段搬进来；音频自己的起点也要归零，否则音画不同步
            if (aEx != null && aOut >= 0) {
                ByteBuffer aBuf = ByteBuffer.allocate(256 * 1024);
                long aFirst = -1;
                // 跟主路径一样：音轨按视频首帧时间戳平移，不能自己归零，
                // 否则音轨比视频早录的那段差值丢掉，成片音画差半拍
                long aAlign = basePts;
                // 时间戳必须严格递增（MediaMuxer 遇重复/倒退样本直接抛 IllegalArgumentException，
                // 整段白转）：机型自带重复 pts、加上「早于视频的一截裁成 0」后连着好几个 0，
                // 都在这里顺序往后顶 1ms。主路径同一处也是这么处理的
                long aLast = -1;
                // BufferInfo 在循环外复用：一小时视频十几个音频样本/秒，
                // 每个样本 new 一个对象全压在 GC 上（主路径同一处已这么改过）
                MediaCodec.BufferInfo ai = new MediaCodec.BufferInfo();
                while (true) {
                    int size = aEx.readSampleData(aBuf, 0);
                    if (size < 0) break;
                    ai.offset = 0;
                    ai.size = size;
                    long ap = aEx.getSampleTime();
                    if (aFirst < 0) aFirst = ap;
                    if (aAlign < 0) aAlign = aFirst;
                    ap -= aAlign;
                    if (ap < 0) ap = 0;
                    if (ap <= aLast) ap = aLast + 1_000;
                    aLast = ap;
                    ai.presentationTimeUs = ap;
                    // extractor 的 SAMPLE_FLAG_* 不能直接当编码器 flags 用，只保留「关键帧」这一位
                    ai.flags = (aEx.getSampleFlags() & 1) != 0
                            ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    mux.writeSampleData(aOut, aBuf, ai);
                    aEx.advance();
                }
                // 一条样本都没读到：以前这里直接抛异常，画面明明是好的，
                // 整条视频却被判「处理失败」（主路径 539 起就改成「空音轨不认、
                // 不拖累画面」，备用路径漏了这一步）。这里不再抛，交给下面的
                // 「封完打不开就先摘音轨再试」兜底
            }

            mux.stop();
            MediaMuxer done = mux;
            mux = null;
            done.release();
            // 备用路径以前不做自检：封装器出问题收出来的坏文件照样报「成功」塞进相册。
            // 打不开就先摘掉音轨再试一次（空音轨/音频描述不合法会让播放器整体拒绝），
            // 还打不开才抛出去，让 run() 走到「另存原视频」那条保底路上，如实告诉用户
            if (!VideoWatermark.playable(cacheFile)) {
                File noAudio = VideoWatermark.remuxVideoOnly(cacheFile);
                if (noAudio != null && VideoWatermark.playable(noAudio)) {
                    File old = cacheFile;
                    cacheFile = noAudio;
                    // 带坏音轨的那份原封装件立刻删掉：引用换到 noAudio 之后
                    // finally 就只能删到新文件，几百兆残片会一直躺在缓存里
                    //noinspection ResultOfMethodCallIgnored
                    old.delete();
                } else {
                    if (noAudio != null) noAudio.delete();
                    throw new Exception("这段视频封出来打不开");
                }
            }

            // 用这段视频的拍摄时刻命名，并按项目分子目录，跟照片存在同一个文件夹
            String name = "小羽水印_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                    .format(new Date(baseWall)) + ".mp4";
            Uri outUri = VideoWatermark.publishPublic(ctx, cacheFile, name,
                    VideoWatermark.albumSubDir(cfg));
            File f = cacheFile;
            cacheFile = null;
            f.delete();
            cb.onDone(true, "视频已保存：" + frames + " 帧，在 相册 · " + VideoWatermark.albumLabel(cfg), outUri);
        } finally {
            if (layer != null && !layer.isRecycled()) layer.recycle();
            if (rawBmp != null && !rawBmp.isRecycled()) rawBmp.recycle();
            if (egl != null) egl.release();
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
                ex.release();
            } catch (Throwable ignored) {
            }
            if (aEx != null) {
                try {
                    aEx.release();
                } catch (Throwable ignored) {
                }
            }
            if (cacheFile != null) {
                //noinspection ResultOfMethodCallIgnored
                cacheFile.delete();
            }
        }
    }

    private static final class Mux {
        MediaMuxer mux;
        int vt = -1;
        boolean started;
        boolean encDone;
        /** 开始收尾的时刻：编码器卡住不回 EOS 时，drain 自己也要有耐心上限 */
        long doneAt;
        int samples;
    }

    private static boolean drain(MediaCodec enc, Mux m) {
        MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
        while (true) {
            int oi = enc.dequeueOutputBuffer(bi, m.encDone ? TIMEOUT : 0);
            if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!m.encDone) return false;
                // 已经送了结束信号却一直拿不到 EOS 的编码器（少数机型在 Surface 输入下会这样）：
                // 以前这里 continue 无限重试，外层那个 60 秒 deadline 永远轮不到判断，
                // 整个视频加水印就卡在 99% 不动、机器一直发热。耐心到点就返回，让外报「收尾超时」
                if (System.currentTimeMillis() - m.doneAt > 45_000) return false;
                continue;
            }
            if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!m.started) {
                    m.vt = m.mux.addTrack(enc.getOutputFormat());
                    m.mux.start();
                    m.started = true;
                }
                continue;
            }
            if (oi < 0) continue;
            boolean cfg = (bi.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
            if (bi.size > 0 && !cfg) {
                if (!m.started) {
                    m.vt = m.mux.addTrack(enc.getOutputFormat());
                    m.mux.start();
                    m.started = true;
                }
                ByteBuffer bb = enc.getOutputBuffer(oi);
                if (bb != null && m.vt >= 0) {
                    bb.position(bi.offset);
                    bb.limit(bi.offset + bi.size);
                    MediaCodec.BufferInfo c = new MediaCodec.BufferInfo();
                    int fl = (bi.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                            ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    if (m.samples == 0) fl = MediaCodec.BUFFER_FLAG_KEY_FRAME;
                    c.set(bi.offset, bi.size, bi.presentationTimeUs, fl);
                    m.mux.writeSampleData(m.vt, bb, c);
                    m.samples++;
                }
            }
            boolean eos = (bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            enc.releaseOutputBuffer(oi, false);
            if (eos) return true;
        }
    }

    private static int align(int v) {
        int r = v & ~15;
        return r < 32 ? 32 : r;
    }

    private static int program() throws Exception {
        int vs = shader(GLES20.GL_VERTEX_SHADER, VS);
        int fs = shader(GLES20.GL_FRAGMENT_SHADER, FS);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, vs);
        GLES20.glAttachShader(p, fs);
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] != GLES20.GL_TRUE) throw new Exception("着色器链接失败");
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        return p;
    }

    private static int shader(int type, String src) throws Exception {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] != GLES20.GL_TRUE) throw new Exception("着色器编译失败：" + GLES20.glGetShaderInfoLog(s));
        return s;
    }

    private static final class Egl {
        EGLDisplay dpy = EGL14.EGL_NO_DISPLAY;
        EGLContext ctx = EGL14.EGL_NO_CONTEXT;
        EGLSurface surf = EGL14.EGL_NO_SURFACE;

        Egl(Surface window) throws Exception {
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] ver = new int[2];
            if (!EGL14.eglInitialize(dpy, ver, 0, ver, 1)) throw new Exception("EGL 初始化失败");
            int[] attr = {
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    0x3142, 1,
                    EGL14.EGL_NONE
            };
            EGLConfig[] cfgs = new EGLConfig[1];
            int[] num = new int[1];
            if (!EGL14.eglChooseConfig(dpy, attr, 0, cfgs, 0, 1, num, 0) || num[0] <= 0) {
                throw new Exception("找不到可用的 EGL 配置");
            }
            int[] cattr = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
            ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, cattr, 0);
            int[] sattr = {EGL14.EGL_NONE};
            surf = EGL14.eglCreateWindowSurface(dpy, cfgs[0], window, sattr, 0);
            if (ctx == EGL14.EGL_NO_CONTEXT) throw new Exception("EGL 上下文创建失败");
            if (surf == EGL14.EGL_NO_SURFACE) throw new Exception("EGL 画面创建失败");
            if (!EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) throw new Exception("EGL 绑定失败");
        }

        void swap() {
            EGL14.eglSwapBuffers(dpy, surf);
        }

        void release() {
            try {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf);
                if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx);
                EGL14.eglTerminate(dpy);
            } catch (Throwable ignored) {
            }
            dpy = EGL14.EGL_NO_DISPLAY;
            ctx = EGL14.EGL_NO_CONTEXT;
            surf = EGL14.EGL_NO_SURFACE;
        }
    }
}
