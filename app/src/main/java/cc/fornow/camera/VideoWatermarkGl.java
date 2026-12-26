package cc.fornow.camera;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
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
 * 视频加水印的第二条实现：解码到 GPU 纹理，用 OpenGL 画到编码器的输入 Surface。
 * 不走 CPU 的 YUV 手工填缓冲，避开各家编码器对 buffer 输入的颜色格式差异，
 * 这是系统相机类应用的标准做法。
 */
public class VideoWatermarkGl {

    private static final String VS =
            "attribute vec2 aPos;\n" +
                    "attribute vec2 aTex;\n" +
                    "varying vec2 vTex;\n" +
                    "void main(){ gl_Position = vec4(aPos,0,1); vTex = aTex; }\n";

    private static final String FS =
            "precision mediump float;\n" +
                    "varying vec2 vTex;\n" +
                    "uniform sampler2D sTex;\n" +
                    "uniform float uAlpha;\n" +
                    "void main(){ vec4 c = texture2D(sTex, vTex); gl_FragColor = vec4(c.rgb, c.a*uAlpha); }\n";



    private static final int TIMEOUT = 10000;
    /** 当前走到哪一步，卡住时拼进提示里，一眼能看出卡位置 */
    private static volatile String lastStep = "开始";
    private static volatile long beat = System.currentTimeMillis();

    private static void step(String s) {
        lastStep = s;
        beat = System.currentTimeMillis();
    }
    private static final int EGL_RECORDABLE_ANDROID = 0x3142;

    public static void run(Context ctx, Uri src, WmConfig cfg,
                           AtomicBoolean cancel, VideoWatermark.Callback cb) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null, enc = null;
        MediaMuxer mux = null;
        boolean[] aliveOut = null;
        Surface decSurface = null;
        SurfaceTexture st = null;
        Egl egl = null;
        Bitmap wmLayer = null;
        File cacheFile = null;
        try {
            step("读视频信息");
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
            // 水印上的时间要跟画面走；以前这里直接取当前钟点，同一条视频两条路径出来的时间能差几分钟
            long baseWall = VideoWatermark.videoStartMs(ctx, src, durUs);

            float scale = Math.min(1f, 1280f / (float) Math.max(sw, sh));
            int outW = Math.max(2, even((int) (sw * scale)));
            int outH = Math.max(2, even((int) (sh * scale)));

            // ---- 编码器：Surface 输入 ----
            step("打开编码器");
            String encName = VideoWatermark.pickSoftwareEncoder();
            enc = encName != null
                    ? MediaCodec.createByCodecName(encName)
                    : MediaCodec.createEncoderByType("video/avc");
            MediaFormat ef = MediaFormat.createVideoFormat("video/avc", outW, outH);
            ef.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            ef.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(2_000_000, outW * outH / 6));
            ef.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
            ef.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            enc.configure(ef, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            Surface encSurface = enc.createInputSurface();
            enc.start();

            cacheFile = new File(ctx.getCacheDir(), "wmg_" + System.currentTimeMillis() + ".mp4");
            mux = new MediaMuxer(cacheFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if (rot == 90 || rot == 180 || rot == 270) {
                try {
                    mux.setOrientationHint(rot);
                } catch (Throwable ignored) {
                }
            }

            // ---- EGL + 纹理 ----
            step("建立显卡连接");
            egl = new Egl(encSurface);
            step("准备画面纹理");
            int[] tex = new int[1];
            GLES20.glGenTextures(1, tex, 0);
            final int texId = tex[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

            st = new SurfaceTexture(texId);
            st.setDefaultBufferSize(sw, sh);
            final Object lock = new Object();
            final boolean[] frameReady = {false};
            st.setOnFrameAvailableListener(s -> {
                synchronized (lock) {
                    frameReady[0] = true;
                    lock.notifyAll();
                }
            });
            decSurface = new Surface(st);

            // ---- 解码器 ----
            step("打开解码器");
            dec = MediaCodec.createDecoderByType(mime);
            dec.configure(vf, decSurface, null, 0);
            dec.start();

            // ---- 水印层纹理（按秒重建） ----
            int[] wmTex = new int[1];
            GLES20.glGenTextures(1, wmTex, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, wmTex[0]);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

            int prog = buildProgram();
            int aPos = GLES20.glGetAttribLocation(prog, "aPos");
            int aTex = GLES20.glGetAttribLocation(prog, "aTex");
            int uTex = GLES20.glGetUniformLocation(prog, "sTex");
            int uAlpha = GLES20.glGetUniformLocation(prog, "uAlpha");

            FloatBuffer posBuf = java.nio.ByteBuffer.allocateDirect(8 * 4)
                    .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
            FloatBuffer texBuf = java.nio.ByteBuffer.allocateDirect(8 * 4)
                    .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            Mux mux_holder = new Mux();
            mux_holder.mux = mux;
            long lastMove = System.currentTimeMillis();
            Bitmap logo = LogoStore.load(ctx);
            String lastText = null;
            long lastStamp = Long.MIN_VALUE;
            long basePts = -1, lastPts = -1;
            int frames = 0;
            boolean eos = false;
            long lastWmSec = Long.MIN_VALUE / 2;
            final MediaCodec decRef = dec;
            final MediaCodec encRef = enc;
            final boolean[] alive = {true};
            aliveOut = alive;
            final Thread watchdog = new Thread(() -> {
                while (alive[0]) {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (System.currentTimeMillis() - beat > 15000) {
                        // 卡在不可中断的调用里：直接停掉编解码器，让主线程抛出来好回退
                        try {
                            if (decRef != null) decRef.stop();
                        } catch (Throwable ignored) {
                        }
                        try {
                            if (encRef != null) encRef.stop();
                        } catch (Throwable ignored) {
                        }
                        return;
                    }
                }
            }, "wm-watchdog");
            watchdog.setDaemon(true);
            watchdog.start();

            // 每帧都 new float[16] 取变换矩阵：一小时视频上百兆垃圾，GC 一抖就掉帧，挪到循环外复用。
            // 下面那几样（Matrix、setValues 的 9 个值、纹理坐标 8 个值）也是一帧一份，
            // 以前一秒 30 帧就是 90 个对象，一段几分钟的录像攒出几十万个，GC 一停渲染就顿一下
            final float[] tr = new float[16];
            final Matrix trMtx = new Matrix();
            final float[] trVals = new float[9];
            final float[] tcs = new float[8];
            while (!eos) {
                if (cancel != null && cancel.get()) throw new Exception("已取消");
                if (System.currentTimeMillis() - lastMove > 25000) {
                    throw new Exception("处理停住了（卡在「" + lastStep + "」，已出 " + frames + " 帧）");
                }
                int idx = dec.dequeueOutputBuffer(info, TIMEOUT);
                if (idx >= 0) {
                    boolean isEnd = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    // 输出到 Surface 的解码器里，不少机型把 BufferInfo.size 报成 0（像素其实已经进
                    // surface 了）。以前按 size 判「这一帧有没有画面」，这些机器就成了帧帧都判无图：
                    // 出来是一条纯黑视频，还不报错。dequeueOutputBuffer 返回 >=0 本身就代表有一帧可用，
                    // 只有「EOS 且没数据」才真的不用渲染
                    boolean hasPic = !isEnd || info.size != 0;
                    dec.releaseOutputBuffer(idx, hasPic);
                    if (hasPic) {
                        boolean got;
                        synchronized (lock) {
                            long until = System.currentTimeMillis() + 3000;
                            while (!frameReady[0] && System.currentTimeMillis() < until) {
                                try {
                                    lock.wait(Math.max(1, until - System.currentTimeMillis()));
                                } catch (InterruptedException ignored) {
                                }
                            }
                            got = frameReady[0];
                            frameReady[0] = false;
                        }
                        if (!got) {
                            // 没等到新画面就不去碰纹理，否则会卡在等帧上
                            step("等解码器出画面");
                            continue;
                        }
                        st.updateTexImage();
                        st.getTransformMatrix(tr);

                        long stamp = info.presentationTimeUs / 1_000_000L;
                        if (stamp != lastStamp) {
                            lastStamp = stamp;
                            lastText = VideoWatermark.videoStamp(
                                    baseWall + info.presentationTimeUs / 1000L);
                        }
                        if (wmLayer == null) {
                            wmLayer = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
                            lastWmSec = Long.MIN_VALUE / 2;
                        }
                        if (lastWmSec != stamp && wmLayer != null) {
                            lastWmSec = stamp;
                            drawWatermarkLayer(wmLayer, outW, outH, rot, cfg, logo, lastText);
                            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, wmTex[0]);
                            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, wmLayer, 0);
                        }

                        // 视频帧：按 SurfaceTexture 的变换矩阵校正方向与裁剪
                        // 复用循环外那份 Matrix 和数组：结果写进同一组值，帧与帧之间没有残留
                        trVals[0] = tr[0];
                        trVals[1] = tr[4];
                        trVals[2] = tr[12];
                        trVals[3] = tr[1];
                        trVals[4] = tr[5];
                        trVals[5] = tr[13];
                        trVals[6] = tr[3];
                        trVals[7] = tr[7];
                        trVals[8] = tr[15];
                        trMtx.setValues(trVals);
                        tcs[0] = 0f; tcs[1] = 0f;
                        tcs[2] = 1f; tcs[3] = 0f;
                        tcs[4] = 0f; tcs[5] = 1f;
                        tcs[6] = 1f; tcs[7] = 1f;
                        trMtx.mapPoints(tcs);

                        long pts = info.presentationTimeUs;
                        if (basePts < 0) basePts = pts;
                        pts -= basePts;
                        if (pts <= lastPts) pts = lastPts + 1_000;
                        lastPts = pts;

                        GLES20.glViewport(0, 0, outW, outH);
                        GLES20.glClearColor(0f, 0f, 0f, 1f);
                        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                        GLES20.glUseProgram(prog);

                        // 第一层：视频
                        GLES20.glDisable(GLES20.GL_BLEND);
                        fillQuad(posBuf, texBuf, tcs);
                        bindAttr(aPos, aTex, posBuf, texBuf);
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
                        GLES20.glUniform1i(uTex, 0);
                        GLES20.glUniform1f(uAlpha, 1f);
                        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

                        // 第二层：水印（透明叠加）
                        GLES20.glEnable(GLES20.GL_BLEND);
                        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, wmTex[0]);
                        GLES20.glUniform1f(uAlpha, 1f);
                        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                        GLES20.glDisable(GLES20.GL_BLEND);

                        egl.setPresentationTime(pts * 1000L);
                        egl.swap();
                        // 每帧都要把编码器吐出的数据取走：不取，输出队列塞满后 swap 会一直等下去
                        drain(enc, mux_holder);

                        frames++;
                        lastMove = System.currentTimeMillis();
                        beat = System.currentTimeMillis();
                        step("已渲染 " + frames + " 帧");
                        if (durUs > 0) {
                            int pct = (int) Math.min(99, (info.presentationTimeUs * 100) / durUs);
                            cb.onProgress(pct, "已处理 " + pct + "%");
                        }
                    }
                    if (isEnd) eos = true;
                } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // 忽略，尺寸已按源算好
                }
            }

            alive[0] = false;
            // ---- 结束编码 ----
            enc.signalEndOfInputStream();
            if (wmLayer != null) {
                wmLayer.recycle();
                wmLayer = null;
            }
            mux_holder.encDone = true;
            boolean encEos = false;
            long lastOut = System.currentTimeMillis();
            while (!encEos) {
                encEos = drain(enc, mux_holder);
                if (!encEos) {
                    if (System.currentTimeMillis() - lastOut > 60000) throw new Exception("编码器长时间没有输出");
                }
            }

            if (frames == 0) throw new Exception("这段视频没解出画面，换一段试试");
            if (!mux_holder.started) throw new Exception("编码器没有输出画面");

            mux.stop();
            MediaMuxer done = mux;
            mux = null;
            done.release();

            String name = "小羽水印_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                    .format(new Date(baseWall)) + ".mp4";
            Uri outUri = VideoWatermark.publishPublic(ctx, cacheFile, name,
                    VideoWatermark.albumSubDir(cfg));
            File f = cacheFile;
            cacheFile = null;
            f.delete();
            cb.onDone(true, "视频已保存：" + frames + " 帧，在 相册 · " + VideoWatermark.albumLabel(cfg), outUri);
        } finally {
            // 中途抛异常时看门狗还在睡，不喊停就要多挂 15 秒才自己退出
            if (aliveOut != null) aliveOut[0] = false;
            if (wmLayer != null && !wmLayer.isRecycled()) wmLayer.recycle();
            if (st != null) st.release();
            if (decSurface != null) decSurface.release();
            if (egl != null) egl.release();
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
                ex.release();
            } catch (Throwable ignored) {
            }
            if (cacheFile != null) {
                //noinspection ResultOfMethodCallIgnored
                cacheFile.delete();
            }
        }
    }

    /** 把水印画到透明层上；画面带旋转元数据，这里先反向转，播放器转回来才正立 */
    private static void drawWatermarkLayer(Bitmap layer, int outW, int outH, int rot,
                                           WmConfig cfg, Bitmap logo, String time) {
        Canvas c = new Canvas(layer);
        c.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR);
        c.save();
        if (rot == 90) {
            c.translate(0, outH);
            c.rotate(-90);
            Watermark.draw(c, outH, outW, cfg, logo, time);
        } else if (rot == 270) {
            c.translate(outW, 0);
            c.rotate(90);
            Watermark.draw(c, outH, outW, cfg, logo, time);
        } else if (rot == 180) {
            c.translate(outW, outH);
            c.rotate(180);
            Watermark.draw(c, outW, outH, cfg, logo, time);
        } else {
            Watermark.draw(c, outW, outH, cfg, logo, time);
        }
        c.restore();
    }

    private static void fillQuad(FloatBuffer pos, FloatBuffer tex, float[] tcs) {
        pos.clear();
        pos.put(-1f).put(-1f);
        pos.put(1f).put(-1f);
        pos.put(-1f).put(1f);
        pos.put(1f).put(1f);
        pos.position(0);
        tex.clear();
        tex.put(tcs[0]).put(tcs[1]);
        tex.put(tcs[2]).put(tcs[3]);
        tex.put(tcs[4]).put(tcs[5]);
        tex.put(tcs[6]).put(tcs[7]);
        tex.position(0);
    }

    private static void bindAttr(int aPos, int aTex, FloatBuffer pos, FloatBuffer tex) {
        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, pos);
        GLES20.glEnableVertexAttribArray(aTex);
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, tex);
    }

    private static int buildProgram() throws Exception {
        int vs = compile(GLES20.GL_VERTEX_SHADER, VS);
        int fs = compile(GLES20.GL_FRAGMENT_SHADER, FS);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, vs);
        GLES20.glAttachShader(p, fs);
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] != GLES20.GL_TRUE) throw new Exception("着色器链接失败：" + GLES20.glGetProgramInfoLog(p));
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        return p;
    }

    private static int compile(int type, String src) throws Exception {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] != GLES20.GL_TRUE) throw new Exception("着色器编译失败：" + GLES20.glGetShaderInfoLog(s));
        return s;
    }

    /** 编码尺寸按 16 对齐，硬件编码器对不齐的宽高会直接拒绝或吐坏流 */
    private static int even(int v) {
        int r = v & ~15;
        return r < 32 ? 32 : r;
    }

    /** 封装状态：编码器只要输出被取走，就能继续吃输入 */
    private static final class Mux {
        MediaMuxer mux;
        int vt = -1;
        boolean started;
        boolean encDone;
        int samples;
    }

    /**
     * 抽走编码器已经吐出的数据。endOfStream 为 true 时一直等到 EOS，
     * 否则只做非阻塞的一次，返回是否已经收到 EOS。
     */
    private static boolean drain(MediaCodec enc, Mux m) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long deadline = 0;
        while (true) {
            int oi = enc.dequeueOutputBuffer(info, m.encDone ? TIMEOUT : 0);
            if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!m.encDone) return false;
                if (deadline == 0) deadline = System.currentTimeMillis() + 60000;
                if (System.currentTimeMillis() > deadline) return true;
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
            if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                // 参数集已由 getOutputFormat() 交给封装器，这里只释放
                enc.releaseOutputBuffer(oi, false);
                continue;
            }
            if (info.size > 0) {
                if (!m.started) {
                    m.vt = m.mux.addTrack(enc.getOutputFormat());
                    m.mux.start();
                    m.started = true;
                }
                ByteBuffer bb = enc.getOutputBuffer(oi);
                if (bb != null && m.vt >= 0) {
                    bb.position(info.offset);
                    bb.limit(info.offset + info.size);
                    MediaCodec.BufferInfo clean = new MediaCodec.BufferInfo();
                    int fl = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                            ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    if (m.samples == 0) fl = MediaCodec.BUFFER_FLAG_KEY_FRAME;
                    clean.set(info.offset, info.size, info.presentationTimeUs, fl);
                    m.mux.writeSampleData(m.vt, bb, clean);
                    m.samples++;
                }
            }
            boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            enc.releaseOutputBuffer(oi, false);
            if (eos) return true;
        }
    }

    /** 一小段 EGL 封装：目标就是编码器的输入 Surface */
    private static final class Egl {
        private EGLDisplay dpy = EGL14.EGL_NO_DISPLAY;
        private EGLContext ctx = EGL14.EGL_NO_CONTEXT;
        private EGLSurface surf = EGL14.EGL_NO_SURFACE;

        Egl(Surface window) throws Exception {
            try {
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] ver = new int[2];
            if (!EGL14.eglInitialize(dpy, ver, 0, ver, 1)) throw new Exception("EGL 初始化失败");
            int[] attr = {
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL_RECORDABLE_ANDROID, 1,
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
            if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) throw new Exception("EGL 上下文创建失败");
            if (surf == null || surf == EGL14.EGL_NO_SURFACE) throw new Exception("EGL 画面创建失败");
            if (!EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) throw new Exception("EGL 绑定失败");
            } catch (Exception e) {
                // 构造到一半失败时，display/context/surface 可能已经建出来了。
                // 调用方 catch 里拿到的 egl 还是 null，这些 EGL 资源没人回收，
                // 连续失败几次（内存紧张时播放器建 surface 失败）就会耗掉 EGL 上下文，
                // 后面正常转换也起不来。这里就地释放再往外抛。
                release();
                throw e;
            }
        }

        void setPresentationTime(long ns) {
            EGLExtPresentationTime.set(dpy, surf, ns);
        }

        void swap() {
            EGL14.eglSwapBuffers(dpy, surf);
        }

        void release() {
            try {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_CONTEXT);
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

    /** 单独抽出来方便平台判断 */
    private static final class EGLExtPresentationTime {
        static void set(EGLDisplay dpy, EGLSurface surf, long ns) {
            android.opengl.EGLExt.eglPresentationTimeANDROID(dpy, surf, ns);
        }
    }
}
