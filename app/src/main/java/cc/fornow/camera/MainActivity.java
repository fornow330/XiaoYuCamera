package cc.fornow.camera;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageCapture;
import androidx.camera.video.FileOutputOptions;
import androidx.camera.video.PendingRecording;
import androidx.camera.video.Quality;
import androidx.camera.video.QualitySelector;
import androidx.camera.video.Recorder;
import androidx.camera.video.Recording;
import androidx.camera.video.VideoCapture;
import androidx.camera.video.VideoRecordEvent;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LifecycleRegistry;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements LifecycleOwner {

    private static final int PAGE_CAM = 0, PAGE_ADD = 1, PAGE_EDIT = 2;
    private static final int REQ_CAMERA_PERM = 2001, REQ_PICK = 2002, REQ_LOGO = 2003,
            REQ_LOC = 2005, REQ_STYLE_IMPORT = 2006, REQ_BATCH = 2007, REQ_VIDEO = 2008,
            REQ_REC_AUDIO = 2009;

    private LifecycleRegistry lifecycleRegistry;
    private final Handler main = new Handler(Looper.getMainLooper());
    // 两条线：连拍/连续存图时第二张不用干等第一张烧印完
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "xyc-io");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    /** 批量加水印这类长任务单独一条线程，不然一次批量就把拍照保存和打开照片全堵住 */
    private final ExecutorService bulkExec = Executors.newSingleThreadExecutor();
    /** 连拍里疑似糊片的张数，松手时统一提示 */
    private int blurShots;
    /** 正在烧水印+写盘的张数：超过 3 张就先不让拍，免得连拍把内存堆爆 */
    private final java.util.concurrent.atomic.AtomicInteger savingCount =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 加图页「保存到相册」是否正在保存：连点会存出好几张、台账也记好几条 */
    /** 系统重建前用户手动改过的拍摄时间（null = 没改过），loadPhotoForAdd 用一次就清 */
    private volatile Date restoredTimeOverride;

    private final java.util.concurrent.atomic.AtomicBoolean addSaving =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 单次拍照的兜底定时器：相机回调没回来也不会把快门永久锁死 */
    private Runnable shotGuard;
    /** 更新检查单独一条线程，避免 6 秒超时卡住拍照保存 */
    private final ExecutorService updExec = Executors.newSingleThreadExecutor();

    private WmConfig cfg;
    private Bitmap logo;

    private FrameLayout pageHost;
    private final View[] pages = new View[3];
    private final TextView[] tabs = new TextView[3];
    private TextView titleView;
    private final java.util.List<View> rotTargets = new java.util.ArrayList<>();
    private int currentPage = PAGE_CAM;
    private int editReturn = PAGE_CAM;

    private PreviewView previewView;
    private WatermarkView camOverlay;
    private ImageCapture imageCapture;
    private ProcessCameraProvider cameraProvider;
    private ShutterButton shutter;
    private TextView camHint;
    private TextView timeChip;
    private FocusRing focusRing;
    private android.widget.ImageView albumThumb;
    private TextView albumLabel;


    private PhotoPreviewView photoView;
    private TextView viewHint;
    private TextView tipBar;
    private TextView taskTip;
    private Runnable tipHide;
    private Runnable taskTipAction;
    private View addEmpty;
    private LinearLayout addBottom;

    private WatermarkEditPage editPageView;

    /** SimpleDateFormat 不是线程安全的，而拍照、批量、拼图三条线程都会格式化时间，
     *  共用一个实例会偶发格式化出别的日期（水印时间看着"跳错"）；按线程各给一份 */
    /** ThreadLocal.withInitial 要 API 26：minSdk 24 的机器（Android 7.x）一按快门就 NoSuchMethodError 闪退 */
    private static final ThreadLocal<SimpleDateFormat> FMT = new ThreadLocal<SimpleDateFormat>() {
        @Override
        protected SimpleDateFormat initialValue() {
            return new SimpleDateFormat("yyyy.MM.dd HH:mm:ss", Locale.US);
        }
    };

    private final Runnable camHintReset = this::refreshCamHint;

    /** 拍照页点样式名，快速切水印样式 */
    /** 长按左上角标题：现场直接切项目，不用进编辑页 */
    private void showQuickProject() {
        final java.util.List<ProjectStore.P> list = ProjectStore.load(this);
        if (list.isEmpty()) {
            toast("还没有项目。去「水印编辑」新建一个项目，这里就能一键切");
            return;
        }
        // 只认「项目名+单位+区域」都对上的那一条：以前还拿项目名单独比，
        // 两个项目同项目名、不同区域时两条都会打 ✓，用户不知道该点到哪条
        int curIdx = -1;
        java.util.List<ProjectStore.P> all = list;
        for (int i = 0; i < all.size(); i++) {
            ProjectStore.P p = all.get(i);
            if (curIdx < 0 && nzEq(p.area, cfg.area) && nzEq(p.unit, cfg.unit)
                    && nzEq(p.project, cfg.project)) curIdx = i;
        }
        // 手工改过区域时精确匹配会落空，退回只比项目名+单位（与 ProjectStore.currentName 一致）；
        // 但同名同单位下有多条区域条时不能随便挑第一条打 ✓：那可能是另一个工程，
        // 用户以为选中的是这条、按「锁定/归档」却动到了别的工程
        if (curIdx < 0) {
            int hit = 0;
            for (int i = 0; i < all.size(); i++) {
                ProjectStore.P p = all.get(i);
                if (nzEq(p.unit, cfg.unit) && nzEq(p.project, cfg.project)) {
                    hit++;
                    if (hit == 1) curIdx = i;
                }
            }
            if (hit != 1) curIdx = -1;   // 一条都没对上或对上多条：都不打 ✓
        }
        String[] names = new String[list.size()];
        for (int i = 0; i < list.size(); i++) {
            ProjectStore.P p = list.get(i);
            String nm = p.name + (p.area == null || p.area.trim().isEmpty() ? "" : " · " + p.area);
            String tag = ProjectStore.stateLabel(p.state);
            if (!tag.isEmpty()) nm = tag + " " + nm;
            names[i] = (i == curIdx) ? "✓ " + nm : nm;
        }
        final int curState = curIdx < 0 ? ProjectStore.ST_NORMAL : list.get(curIdx).state;
        new android.app.AlertDialog.Builder(this)
                .setTitle("切换项目（长名单里 ✓ 是当前）")
                .setItems(names, (d, which) -> {
                    ProjectStore.P p = list.get(which);
                    ProjectStore.apply(this, cfg, p);
                    cfg.save(this);
                    // 换工地时把上一处的半成品清掉：拼图缓冲里那 1~2 张是旧工地拍的，
                    // 接着按第 3 张会印着新工地的项目名/区域，拼成一张「跨工地」的图；
                    // 环拍拍到一半切过来也一样，剩下几张属于新工地，合出来的全景两头是两个工地。
                    boolean hadCombo;
                    synchronized (comboBuf) { hadCombo = !comboBuf.isEmpty(); }
                    if (hadCombo) clearComboBuf();
                    boolean hadPano = !panoFiles.isEmpty();
                    if (hadPano) {
                        clearPanoFiles();
                        if (panoBtn != null) panoBtn.setText("环拍 0/" + PANO_SHOTS);
                        if (camHint != null) refreshCamHint();
                    }
                    String cleared = (hadCombo || hadPano)
                            ? "；上一处的拼图/环拍半成品已清掉，重新开始" : "";
                    if (camOverlay != null) camOverlay.invalidate();
                    if (photoView != null && photoView.bmp != null) photoView.invalidate();
                    if (editPageView != null) editPageView.rebuildList();
                    // 换项目等于换工地：天气已清空，但自动天气只在进出页面时才补，
                    // 停在这一页接着拍就会印着空天气栏。这里立刻按新工地取一次（强制，不等节流）；
                    // 之前若把天气清空过（weatherOff），换工地要重新取，别一直空着
                    WeatherFetcher.setOff(this, false);
                    refreshWeather(true);
                    refreshCamHint();
                    // 切到锁定/归档的工程也要说清楚：能进去查历史，但快门是拍不出东西的
                    String block = ProjectStore.blockReason(this, cfg);
                    toast((block.isEmpty()
                            ? "已切到「" + p.name + "」，之后拍的照片存到它的文件夹"
                            : "已切到「" + p.name + "」：" + block) + cleared);
                })
                // 已归档的工程不能从这里「锁定」：那等于把归档降成锁定（再解一次锁就能接着拍），
                // 归档本来是「整包封存、不再接收新照片」，只能走下面的「取消归档」退出来
                .setPositiveButton(curState == ProjectStore.ST_LOCKED ? "解锁"
                                : curState == ProjectStore.ST_ARCHIVED ? "已归档" : "锁定",
                        (d, w) -> {
                            if (curState == ProjectStore.ST_ARCHIVED) {
                                toast("这条工程已归档：要接着拍请点「取消归档」");
                                return;
                            }
                            setProjectState(curState == ProjectStore.ST_LOCKED
                                    ? ProjectStore.ST_NORMAL : ProjectStore.ST_LOCKED);
                        })
                .setNegativeButton(curState == ProjectStore.ST_ARCHIVED ? "取消归档" : "归档",
                        (d, w) -> setProjectState(curState == ProjectStore.ST_ARCHIVED
                                ? ProjectStore.ST_NORMAL : ProjectStore.ST_ARCHIVED))
                .setNeutralButton("关闭", null)
                .show();
    }

    /** 当前工程的锁定/归档切换：真正写进项目条，重进 App 也还在 */
    private void setProjectState(int st) {
        if (ProjectStore.current(this, cfg) == null) {
            // 项目表里有多条同名同单位、只差区域的：现在对不上是哪一条，说清楚怎么补，
            // 别让用户以为项目表丢了或者按钮坏了
            toast(ProjectStore.ambiguous(this, cfg)
                    ? "项目表里有多条同名同单位、只是施工区域不同的项目；先在「水印编辑」把当前区域存成那条项目，再来锁定/归档"
                    : "当前配置没对上任何项目，先在编辑页把它存成一个项目再锁");
            return;
        }
        if (!ProjectStore.setState(this, cfg, st)) {
            toast("没改成功，再试一次");
            return;
        }
        refreshCamHint();
        if (camOverlay != null) camOverlay.invalidate();
        toast(st == ProjectStore.ST_LOCKED ? "已锁定当前工程：之后只能查、不能拍"
                : st == ProjectStore.ST_ARCHIVED ? "已归档当前工程：不再接收新照片"
                : "已恢复为正常工程，可以继续拍");
    }

    /** 关于本机：版本、数据处理去向、天气来源、许可 */
    private static boolean nzEq(String a, String b) {
        return (a == null ? "" : a).equals(b == null ? "" : b);
    }

    private void showAbout() {
        String body = "版本 " + BuildConfig.VERSION_NAME + "（versionCode " + BuildConfig.VERSION_CODE + "）\n\n"
                + "【数据都留在本机】\n"
                + "没有账号，没有服务器，不上传照片、视频和水印内容，也不收集任何使用统计。"
                + "照片与视频写入系统相册的「Pictures/小羽水印相机」目录；"
                + "台账 CSV 与 PDF 报告写入「下载/小羽水印相机」目录。\n\n"
                + "【定位怎么用】\n"
                + "只取系统最近一次定位：一是把经纬度写进水印的「经纬度」栏（只存在你自己的照片里），"
                + "二是向 open-meteo 查当地天气。查询只发送经纬度，不带设备号、账号或任何标识。\n"
                + "首次进来会问你「精确位置」：给了精确位置，水印上的经纬度印到小数点后 5 位（米级）；"
                + "只给「大致位置」时误差常在几百米，这种情况经纬度只印到小数点后 3 位（约百米），"
                + "免得印出一串看着很准、其实偏了几百米的坐标。\n\n"
                + "【联网做什么】\n"
                + "只有两件事：查天气（open-meteo），查新版本（GitHub 上的 version.json）。\n\n"
                + "【麦克风怎么用】\n"
                + "只有「录像模式」录现场声音时才用，第一次点录像会问你一次权限；录音只写进你自己的视频文件，"
                + "不上传、不单独保存、不用于任何识别。拍照全程不用麦克风。\n\n"
                + "【自动备份已关闭】\n"
                + "台账、项目与样式不会随系统云备份外传。\n\n"
                + "【台账册子怎么用（给甲方留底）】\n"
                + "相簿页「生成日报」出的是一份 A4 台账册子：每条一行，带时间、区域、内容、问题、"
                + "文件名、校验码，页脚印着这一册的「整册指纹」。每天或每周把这份 PDF 发给甲方存底。\n"
                + "验收时按册子上的文件名在相册里搜到原图，核对时间和校验码，就能逐条对。"
                + "册子被改一条、添一条，整册指纹就对不上——所以真正管用的是甲方手里那一份。\n"
                + "导出的 CSV 末尾同样附整册指纹：用 Excel 筛选、排序再发也行，但发出去以后就不要再改。\n\n"
                + "【数字签名（比校验码更硬的那一层）】\n"
                + "照片落进台账时，用本机 Keystore 里的私钥把「尺寸 + 时间 + 六个字段」那串原文签一次，签名存进台账。"
                + "之后台账详情里看到「✓ 验签通过」，说明这条是这台机器写的、文字没被改过；"
                + "看到「✗」说明改过文字，或者签名不是这台机器签的。\n"
                + "校验码（照片上印的那串）算法是公开的，谁都能照规则重算；签名要靠私钥，私钥出不了这台机器，两层都过才算真。"
                + "私钥不能导出，所以只有本机能直接验签；CSV 末尾附了公钥和公钥指纹，把它交给会验的人，用 openssl 就能在别的电脑上独立验。\n\n"
                + "【工程锁定 / 归档】\n"
                + "一个工程干完了，在「切换项目」里把它锁定或归档：台账、照片都还能查，但快门、录像、环拍一律不出片，"
                + "免得收尾阶段又混进别的项目的照片。要接着拍就原地解锁。\n\n"
                + "天气数据来源：Weather data by Open-Meteo.com（CC BY 4.0）\n"
                + "第三方组件：AndroidX CameraX、Annotation、Lifecycle（Apache License 2.0）\n"
                + "本程序按 GNU GPL v3 发布，可自由使用、修改、再分发。";
        new android.app.AlertDialog.Builder(this)
                .setTitle("关于 · 小羽水印相机")
                .setMessage(body)
                .setPositiveButton("知道了", null)
                .setNeutralButton("看开源仓库", (d, w) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW,
                                android.net.Uri.parse("https://github.com/fornow330/XiaoYuCamera")));
                    } catch (Throwable ignored) {
                    }
                })
                .show();
    }

    private void showStylePicker() {
        final java.util.List<WmStyleStore.Style> styles = WmStyleStore.load(this);
        if (styles.isEmpty()) {
            toast("还没有样式，去水印编辑页建一个");
            return;
        }
        String[] names = new String[styles.size()];
        int checked = -1;
        for (int i = 0; i < styles.size(); i++) {
            names[i] = styles.get(i).name;
            if (names[i].equals(cfg.styleName)) checked = i;
        }
        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle("选择水印样式")
                .setSingleChoiceItems(names, checked, (d, which) -> {
                    WmStyleStore.applyTo(styles.get(which), cfg);
                    cfg.save(this);
                    // 换样式等于换掉整组文字（项目/区域/内容…）：加水印页预览上那串校验码
                    // 是按旧文字算的，只 invalidate 不重算，就会把对不上的码烧进照片。
                    // schedulePreviewRefresh 里会走 refreshPreviewVerify，顺便把提示和取景层一起刷
                    schedulePreviewRefresh();
                    toast("已切换到「" + cfg.styleName + "」");
                    d.dismiss();
                })
                .setNegativeButton("管理样式", (d, w) -> openEditor(PAGE_CAM))
                .setPositiveButton("关闭", null)
                .create();
        dlg.show();
    }

    private void refreshCamHint() {
        if (camHint == null) return;
        // 锁定/归档的工程在提示条上直接标出来：不然用户按半天快门没反应，还以为相机坏了
        String label = cfg.styleLabel();
        int st = ProjectStore.stateOf(this, cfg);
        if (st == ProjectStore.ST_LOCKED) label = "🔒 已锁定 · " + label;
        else if (st == ProjectStore.ST_ARCHIVED) label = "📦 已归档 · " + label;
        camHint.setText(label);
    }

    @Override
    public Lifecycle getLifecycle() {
        return lifecycleRegistry;
    }

    private int d(float v) {
        return UiKit.dpi(this, v);
    }

    /** 从台账点「重新加水印」进来时带的照片 uri 键 */
    public static final String EXTRA_ADD_PHOTO = "cc.fornow.camera.addPhoto";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        UiKit.syncTheme(this);
        // 外部（台账「重新加水印」）指定了照片：先记下来，等界面建好再放到「加水印」页。
        // 取完立刻把 extra 抹掉——不抹的话，屏幕转个方向、系统重建 Activity 时
        // getIntent() 还是这一个 Intent，会又跳一次加水印页
        android.content.Intent it0 = getIntent();
        pendingAddUri = it0 == null ? null : it0.getStringExtra(EXTRA_ADD_PHOTO);
        if (it0 != null) it0.removeExtra(EXTRA_ADD_PHOTO);
        installCrashLog();      // 只装一个：以前这里又装了一次，把 files/crash.log 那份顶掉了
        lifecycleRegistry = new LifecycleRegistry(this);
        lifecycleRegistry.setCurrentState(Lifecycle.State.CREATED);
        cfg = WmConfig.load(this);
        logo = LogoStore.load(this);
        buildUi();
        if (pendingAddUri != null) {
            final String u0 = pendingAddUri;
            pendingAddUri = null;
            // 60ms 后再放：先让 onCreate/onRestoreInstanceState 收完，别跟状态恢复抢这张照片
            main.postDelayed(() -> openAddWith(u0), 60);
        }
        startOrientationTracking();
        main.postDelayed(this::checkUpdateOnLaunch, 1500);
        main.postDelayed(this::cleanOldCache, 2500);
        // 台账签名密钥提前建好（建 EC 密钥要几百毫秒），别等第一张照片落盘时才建，
        // 那会儿在 RecordStore 的锁里同步建，会把第一张照片的保存卡住一下；放 IO 线程，不占主线程
        main.postDelayed(() -> io.execute(SealKey::warmUp), 800);
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 2004);
        }
    }

    /* ======================= 界面 ======================= */

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.BG);

        pageHost = new FrameLayout(this);
        root.addView(pageHost, new LinearLayout.LayoutParams(UiKit.MATCH, 0, 1f));

        buildCamPage();
        buildAddPage();
        // 编辑页有几十个控件，等第一次点「水印编辑」再建，启动少一次整页测量布局

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(0xFF0E1116);
        String[] names = {"拍照", "加水印", "水印编辑"};
        for (int i = 0; i < 3; i++) {
            TextView t = UiKit.text(this, names[i], 15, UiKit.SUB, false);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            final int idx = i;
            t.setOnClickListener(v -> navTo(idx));
            bar.addView(t, new LinearLayout.LayoutParams(0, d(52), 1f));
            tabs[i] = t;
            rotTargets.add(t);
        }
        View topLine = new View(this);
        topLine.setBackgroundColor(0xFF1C2229);
        root.addView(topLine, new LinearLayout.LayoutParams(UiKit.MATCH, Math.max(1, d(0.6f))));
        root.addView(bar, new LinearLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));

        // 提示层盖在整页最上面：取景框顶部居中、透明底、只留带阴影的白字
        FrameLayout shell = new FrameLayout(this);
        shell.setBackgroundColor(UiKit.BG);
        shell.addView(root, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.MATCH));

        tipBar = UiKit.text(this, "", 14, UiKit.hintFg(), true);
        tipBar.setGravity(Gravity.CENTER);
        tipBar.setBackground(null);
        tipBar.setPadding(d(14), d(6), d(14), d(6));
        tipBar.setShadowLayer(d(3), 0, d(1), UiKit.hintShadow());
        tipBar.setVisibility(View.GONE);
        FrameLayout.LayoutParams tpp = new FrameLayout.LayoutParams(UiKit.WRAP, UiKit.WRAP,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        tpp.topMargin = desiredTipTop(d(48));
        shell.addView(tipBar, tpp);

        taskTip = UiKit.text(this, "", 14, UiKit.hintFg(), true);
        taskTip.setGravity(Gravity.CENTER);
        taskTip.setBackground(null);
        taskTip.setPadding(d(14), d(6), d(14), d(6));
        taskTip.setShadowLayer(d(3), 0, d(1), UiKit.hintShadow());
        taskTip.setVisibility(View.GONE);
        // 点击转发只挂这一次：进度条每 1% 就刷一次，以前每次刷新都新建一个监听器
        taskTip.setOnClickListener(v -> {
            if (taskTipAction != null) taskTipAction.run();
        });
        FrameLayout.LayoutParams tkp = new FrameLayout.LayoutParams(UiKit.WRAP, UiKit.WRAP,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        tkp.topMargin = desiredTipTop(d(48));
        shell.addView(taskTip, tkp);

        setContentView(shell);
        showPage(PAGE_CAM);

        // 首屏先出来，等手空下来再把编辑页建好，第一次点「水印编辑」就不用等
        main.postDelayed(this::warmUpEditPage, 1800);
    }

    /** 空闲时预建编辑页；用户中途已经在编辑页就什么都不做 */
    private void warmUpEditPage() {
        if (isFinishing() || isDestroyed() || editPageView != null) return;
        if (currentPage == PAGE_EDIT) return;
        ensureEditPage();
        if (pages[PAGE_EDIT] != null) pages[PAGE_EDIT].setVisibility(View.GONE);
    }

    /**
     * 崩了先把现场写进 files/crash.log（只在本地，不联网）。
     * 用户反馈时把日志发过来就能定位，不用靠"我这里复现不了"。
     */
    private void installCrashLog() {
        final Thread.UncaughtExceptionHandler def = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                java.io.File f = new java.io.File(getFilesDir(), "crash.log");
                if (f.length() > 512 * 1024) f.delete();
                java.io.StringWriter sw = new java.io.StringWriter();
                e.printStackTrace(new java.io.PrintWriter(sw));
                String head = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())
                        + "  v" + BuildConfig.VERSION_NAME + "  " + e.getClass().getSimpleName() + "\n";
                // 同时在「Android/data/…/files/crash」留一份同名副本：不需要文件管理器权限就能导出
                try {
                    java.io.File dir = new java.io.File(getExternalFilesDir(null), "crash");
                    dir.mkdirs();
                    java.io.File copy = new java.io.File(dir, "crash_"
                            + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".txt");
                    java.io.FileOutputStream cf = new java.io.FileOutputStream(copy, false);
                    cf.write((head + sw.toString()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    cf.flush();
                    cf.close();
                } catch (Throwable ignored) { }
                try (java.io.FileOutputStream fos = new java.io.FileOutputStream(f, true)) {
                    fos.write((head + sw + "\n\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {
            }
            if (def != null) def.uncaughtException(t, e);
        });
    }

    private void buildCamPage() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setBackgroundColor(Color.BLACK);

        FrameLayout holder = new FrameLayout(this);
        holder.setBackgroundColor(Color.BLACK);
        previewGravityHolder = holder;

        FrameLayout wrap = new FrameLayout(this);
        previewWrap = wrap;
        previewView = new PreviewView(this);
        previewView.setScaleType(PreviewView.ScaleType.FILL_CENTER);
        previewView.setBackgroundColor(Color.BLACK);
        wrap.addView(previewView, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.MATCH));

        camOverlay = new WatermarkView(this);
        camOverlay.cfg = cfg;
        camOverlay.logo = logo;
        wrap.addView(camOverlay, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.MATCH));
        camGrid = new GridOverlay(this);
        camGrid.setVisibility(cfg.gridOn ? View.VISIBLE : View.GONE);
        wrap.addView(camGrid, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.MATCH));
        focusRing = new FocusRing(this);
        wrap.addView(focusRing, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.MATCH));

        camOverlay.setOnWmAction(new WmLayerView.OnWmAction() {
            @Override public void onZoom(float factor) { zoomBy(factor); }
            @Override public void onPositionRequested() { showPositionMenu(true); }

            @Override public void onTapEmpty(float x, float y) { focusAt(x, y); }

            @Override public void onEditRequested() { openEditor(PAGE_CAM); }
            @Override public void onLayoutChanged() {
                // 记到当前样式里，下次切回来还是这个位置和大小
                WmStyleStore.updateLayout(MainActivity.this, cfg);
                if (camHint == null) return;
                camHint.setText("位置/大小已记住");
                main.removeCallbacks(camHintReset);
                main.postDelayed(camHintReset, 1600);
            }
        });

        // 顶部提示
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(0x800B0E12);
        topBar.setPadding(d(16), d(8), d(16), d(8));
        titleView = UiKit.text(this, "小羽水印\n相机", 12, 0xFFFFFFFF, true);
        TextView t1 = titleView;
        t1.setIncludeFontPadding(false);
        t1.setLineSpacing(0f, 0.95f);
        topBar.addView(t1, new LinearLayout.LayoutParams(0, UiKit.WRAP, 1f));
        t1.setOnLongClickListener(v -> {
            showQuickProject();
            return true;
        });
        // 单击标题 = 关于/隐私说明：数据去向写得明明白白，也方便上架时核验
        t1.setOnClickListener(v -> showAbout());
        camHint = UiKit.text(this, cfg.styleLabel(), 12, 0xCCFFFFFF, false);
        camHint.setPadding(d(6), d(4), d(6), d(4));
        camHint.setOnClickListener(v -> showStylePicker());
        topBar.addView(camHint);
        rotTargets.add(t1);
        rotTargets.add(camHint);

        // 闪光灯（关 → 拍照闪一次 → 常亮）/ 网格 / 连拍
        flashBtn = new FlashIcon(this);
        flashBtn.setOnClickListener(v -> toggleFlash());
        flashBtn.setPadding(d(8), d(4), d(8), d(4));
        topBar.addView(flashBtn, new LinearLayout.LayoutParams(d(38), d(38)));
        gridBtn = camToolButton("▦", v -> toggleGrid());
        // 上次开着网格就存下来了，重开应用后按钮还是一片灰，看着像没开；
        // 这里按存下来的状态给一次高亮，和取景器里实际显示的一致
        if (cfg.gridOn) gridBtn.setTextColor(0xFF7FB4FF);
        comboBtn = camToolButton("拼3", v -> toggleCombo());
        panoBtn = camToolButton("环拍", v -> togglePanoMode());
        topBar.addView(gridBtn);
        topBar.addView(comboBtn);
        topBar.addView(panoBtn);
        rotTargets.add(gridBtn);
        rotTargets.add(comboBtn);
        rotTargets.add(panoBtn);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP);
        tp.gravity = Gravity.TOP;
        wrap.addView(topBar, tp);
        // 提示跟着灰条走，横竖屏都落在灰条下方，不再压字
        topBar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int h = b - t;
            if (h > 0) applyTipTopMargin(desiredTipTop(h));
        });


        holder.addView(wrap, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.MATCH, Gravity.CENTER));
        holder.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updatePreviewAspect());
        p.addView(holder, new LinearLayout.LayoutParams(UiKit.MATCH, 0, 1f));

        LinearLayout ctl = new LinearLayout(this);
        ctl.setOrientation(LinearLayout.HORIZONTAL);
        ctl.setGravity(Gravity.CENTER_VERTICAL);
        ctl.setBackgroundColor(0xFF0B0E12);
        ctl.setPadding(d(10), d(8), d(10), d(14));

        // 左下角：最近一张照片的缩略图，点它进相册（学竞品的肌肉记忆）
        FrameLayout albumBox = new FrameLayout(this);
        // 单击 = 选张照片加水印（和竞品一致），长按 = 看我的照片
        albumBox.setOnClickListener(v -> {
            showPage(PAGE_ADD);
            pickPhoto();
        });
        albumBox.setOnLongClickListener(v -> {
            try {
                startActivity(new Intent(MainActivity.this, GalleryActivity.class));
            } catch (Throwable e) {
                toast("打不开相册");
            }
            return true;
        });
        albumThumb = new android.widget.ImageView(this);
        albumThumb.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        albumThumb.setBackground(UiKit.round(0xFF1A1F26, d(9)));
        albumThumb.setClipToOutline(true);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(d(46), d(46), Gravity.CENTER);
        albumBox.addView(albumThumb, tlp);
        albumLabel = UiKit.text(this, "相册", 12, 0x99FFFFFF, false);
        albumLabel.setGravity(Gravity.CENTER);
        albumBox.addView(albumLabel, new FrameLayout.LayoutParams(UiKit.WRAP, UiKit.WRAP, Gravity.CENTER));
        ctl.addView(albumBox, new LinearLayout.LayoutParams(0, d(48), 1f));

        shutter = new ShutterButton(this);
        shutter.setLayoutParams(new LinearLayout.LayoutParams(d(74), d(74)));
        shutter.setOnClickListener(v -> {
            if (panoMode) shootPano();
            else if (videoMode) toggleRecord();
            else shoot();
        });
        shutter.setOnHold(new ShutterButton.OnHold() {
            @Override public void onHoldStart() {
                // 环拍时按住是连点，一张一张按顺序拼，不能进连拍
                if (panoMode) { shootPano(); return; }
                startBurst();
            }
            @Override public void onHoldEnd() { stopBurst(); }
        });
        ctl.addView(shutter);

        rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setGravity(Gravity.CENTER);
        TextView flip = UiKit.text(this, "前后摄", 15, 0xFFFFFFFF, false);
        flipBtn = flip;
        flip.setGravity(Gravity.CENTER);
        // 右列在横握/窄屏时会被压窄，默认多行的 TextView 会一字一行折下来，下半截还被裁掉
        flip.setSingleLine(true);
        flip.setIncludeFontPadding(false);
        flip.setHorizontallyScrolling(true);
        flip.setPadding(d(4), d(2), d(4), d(2));
        flip.setOnClickListener(v -> switchCamera());
        rightCol.addView(flip, new LinearLayout.LayoutParams(UiKit.MATCH, d(30)));   // 竖屏：上下排
        modeBtn = UiKit.text(this, "切换录像", 13, 0xAAFFFFFF, false);
        modeBtn.setGravity(Gravity.CENTER);
        modeBtn.setSingleLine(true);
        modeBtn.setIncludeFontPadding(false);
        modeBtn.setHorizontallyScrolling(true);
        modeBtn.setPadding(d(4), d(2), d(4), d(2));
        modeBtn.setOnClickListener(v -> toggleVideoMode());
        LinearLayout.LayoutParams mblp = new LinearLayout.LayoutParams(UiKit.MATCH, d(28));
        mblp.topMargin = d(12);
        rightCol.addView(modeBtn, mblp);
        ctl.addView(rightCol, new LinearLayout.LayoutParams(0, UiKit.WRAP, 1f));
        rotTargets.add(flip);
        rotTargets.add(modeBtn);

        p.addView(ctl, new LinearLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));
        pages[PAGE_CAM] = p;
        pageHost.addView(p, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.MATCH));
    }

    private void buildAddPage() {
        LinearLayout a = new LinearLayout(this);
        a.setOrientation(LinearLayout.VERTICAL);
        a.setBackgroundColor(UiKit.BG);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(d(18), d(14), d(14), d(14));
        // 标题文字已去掉，只留右侧操作按钮；用一条空的占位把按钮推到右边
        View headSpacer = new View(this);
        head.addView(headSpacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView videoBtn = UiKit.text(this, "视频", 13, 0xFF1677FF, false);
        videoBtn.setPadding(d(10), d(4), d(6), d(4));
        videoBtn.setOnClickListener(v -> pickVideoForWatermark());
        head.addView(videoBtn);

        TextView batch = UiKit.text(this, "批量", 13, 0xFF1677FF, false);
        batch.setPadding(d(10), d(4), d(10), d(4));
        batch.setOnClickListener(v -> {
            // 每次从「批量」按钮重新开始都要清掉上一批：以前不清，
            // 上次选到一半退出/选择器崩掉留下的 uri，这次进去按返回会把旧照片又捞出来重处理
            batchPicked.clear();
            pickPhotosForBatch();
        });
        head.addView(batch);

        TextView photos = UiKit.text(this, "我的照片", 13, UiKit.SUB, false);
        photos.setPadding(d(8), d(4), d(8), d(4));
        photos.setOnClickListener(v -> {
            try {
                startActivity(new Intent(MainActivity.this, GalleryActivity.class));
            } catch (Throwable e) {
                toast("打不开相册");
            }
        });
        head.addView(photos);

        TextView styleBtn = UiKit.text(this, "样式", 14, UiKit.BLUE, false);
        styleBtn.setPadding(d(10), d(4), d(12), d(4));
        styleBtn.setOnClickListener(v -> showStylePicker());
        head.addView(styleBtn);

        TextView again = UiKit.text(this, "换一张", 14, UiKit.ACCENT, false);
        again.setOnClickListener(v -> pickPhoto());
        head.addView(again);
        a.addView(head, new LinearLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));

        FrameLayout content = new FrameLayout(this);
        photoView = new PhotoPreviewView(this);
        photoView.cfg = cfg;
        photoView.logo = logo;
        photoView.setVisibility(View.GONE);
        photoView.setOnWmAction(new WmLayerView.OnWmAction() {
            @Override public void onZoom(float factor) { }
            @Override public void onPositionRequested() { showPositionMenu(false); }
            @Override public void onTapEmpty(float x, float y) { }

            @Override public void onEditRequested() { openEditor(PAGE_ADD); }
            @Override public void onLayoutChanged() {
                // 跟相机页一样把位置/大小记进当前样式：这里以前只弹一句提示，
                // 拖完的新位置只写进了 cfg，切一趟样式回来又被样式里的旧值顶回去
                WmStyleStore.updateLayout(MainActivity.this, cfg);
                toast("位置/大小已保存，保存照片时按此位置烧印");
            }
        });
        content.addView(photoView, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.MATCH));
        drawLayer = new DrawLayer(this);
        drawLayer.setOnTextPoint(this::askTextAt);
        drawLayer.setVisibility(View.GONE);
        content.addView(drawLayer, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.MATCH));

        zoomChip = UiKit.text(this, "1.0×", 13, Color.WHITE, true);
        zoomChip.setGravity(Gravity.CENTER);
        zoomChip.setBackground(UiKit.round(0x99000000, d(12)));
        zoomChip.setPadding(d(10), d(5), d(10), d(5));
        zoomChip.setVisibility(View.GONE);
        FrameLayout.LayoutParams zlp = new FrameLayout.LayoutParams(UiKit.WRAP, UiKit.WRAP,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        zlp.topMargin = d(12);
        content.addView(zoomChip, zlp);

        viewHint = UiKit.text(this, "拖动改位置 · 拖四角改大小 · 单击进编辑", 11, Color.WHITE, false);
        viewHint.setGravity(Gravity.CENTER);
        viewHint.setBackground(UiKit.round(0xD9101820, d(6)));
        viewHint.setPadding(d(10), d(5), d(10), d(5));
        viewHint.setVisibility(View.GONE);
        FrameLayout.LayoutParams hl = new FrameLayout.LayoutParams(UiKit.WRAP, UiKit.WRAP);
        hl.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        hl.topMargin = d(8);
        content.addView(viewHint, hl);

        // 时间胶囊：便宜地改水印上的拍摄时间（补拍、补录常用）
        timeChip = UiKit.text(this, "", 12, Color.WHITE, true);
        timeChip.setGravity(Gravity.CENTER);
        timeChip.setBackground(UiKit.round(0xCC0E1418, d(16)));
        timeChip.setPadding(d(12), d(6), d(12), d(6));
        timeChip.setVisibility(View.GONE);
        timeChip.setOnClickListener(v -> {
            if (!DevFlags.timeEditUnlocked(this)) return;   // 默认关着，连续点交流群 7 次才会出现
            editShotTime();
        });
        timeChip.setOnLongClickListener(v -> {
            if (originalShotTime == null) return false;
            photoView.time = originalShotTime;
            updateTimeChip();
            refreshPreviewVerify();
            photoView.invalidate();
            toast("已恢复原拍摄时间");
            return true;
        });
        FrameLayout.LayoutParams tclp = new FrameLayout.LayoutParams(UiKit.WRAP, UiKit.WRAP,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        tclp.bottomMargin = d(12);
        content.addView(timeChip, tclp);

        LinearLayout empty = new LinearLayout(this);
        empty.setOrientation(LinearLayout.VERTICAL);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(d(24), d(24), d(24), d(24));

        TextView big = UiKit.text(this, "🖼", 44, 0xFF8E9AA8, false);
        big.setGravity(Gravity.CENTER);
        empty.addView(big);
        TextView st = UiKit.text(this, "选择一张照片，自动加上水印", 14, UiKit.SUB, false);
        st.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(UiKit.WRAP, UiKit.WRAP);
        stlp.topMargin = d(8);
        empty.addView(st, stlp);

        TextView pick = UiKit.text(this, "从相册选照片", 16, Color.WHITE, true);
        pick.setGravity(Gravity.CENTER);
        pick.setBackground(UiKit.round(UiKit.BLUE, d(10)));
        pick.setOnClickListener(v -> pickPhoto());
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(d(190), d(48));
        plp.topMargin = d(20);
        empty.addView(pick, plp);

        content.addView(empty, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.MATCH));
        addEmpty = empty;
        a.addView(content, new LinearLayout.LayoutParams(UiKit.MATCH, 0, 1f));

        addBottom = new LinearLayout(this);
        addBottom.setOrientation(LinearLayout.HORIZONTAL);
        addBottom.setGravity(Gravity.CENTER_VERTICAL);
        addBottom.setPadding(d(16), d(10), d(16), d(16));
        addBottom.setBackgroundColor(UiKit.BG);

        // 标注工具：画笔开关 / 换色 / 撤销 / 清除
        TextView penBtn = UiKit.text(this, "✎", 20, 0xFF8A919E, true);
        penBtn.setGravity(Gravity.CENTER);
        penBtn.setLayoutParams(new LinearLayout.LayoutParams(d(44), d(48)));
        penBtn.setOnClickListener(v -> {
            if (drawLayer != null) drawLayer.textMode = false;
            setInkMode(!drawLayer.active);
        });
        inkBtn = penBtn;
        addBottom.addView(penBtn);

        TextView textBtn = UiKit.text(this, "A", 18, 0xFF8A919E, true);
        textBtn.setGravity(Gravity.CENTER);
        textBtn.setLayoutParams(new LinearLayout.LayoutParams(d(40), d(48)));
        textBtn.setOnClickListener(v -> setTextMode());
        addBottom.addView(textBtn);

        TextView colorBtn = UiKit.text(this, "●", 20, 0xFFFF3B30, true);
        colorBtn.setGravity(Gravity.CENTER);
        colorBtn.setLayoutParams(new LinearLayout.LayoutParams(d(40), d(48)));
        colorBtn.setOnClickListener(v -> {
            inkIdx = (inkIdx + 1) % INK_COLORS.length;
            colorBtn.setTextColor(INK_COLORS[inkIdx]);
            drawLayer.setInk(INK_COLORS[inkIdx], d(3));
        });
        addBottom.addView(colorBtn);

        TextView rotateBtn = UiKit.text(this, "⟲", 19, 0xFF8A919E, true);
        rotateBtn.setGravity(Gravity.CENTER);
        rotateBtn.setLayoutParams(new LinearLayout.LayoutParams(d(40), d(48)));
        rotateBtn.setOnClickListener(v -> showRotateMenu());
        addBottom.addView(rotateBtn);

        TextView undoBtn = UiKit.text(this, "↶", 20, 0xFF8A919E, true);
        undoBtn.setGravity(Gravity.CENTER);
        undoBtn.setLayoutParams(new LinearLayout.LayoutParams(d(40), d(48)));
        undoBtn.setOnClickListener(v -> drawLayer.undo());
        addBottom.addView(undoBtn);

        TextView save = UiKit.text(this, "保存到相册", 16, Color.WHITE, true);
        save.setGravity(Gravity.CENTER);
        save.setBackground(UiKit.round(UiKit.BLUE, d(10)));
        save.setOnClickListener(v -> saveWatermarkedPhoto());
        addBottom.addView(save, new LinearLayout.LayoutParams(0, d(48), 1f));
        addBottom.setVisibility(View.GONE);
        a.addView(addBottom, new LinearLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));

        pages[PAGE_ADD] = a;
        pageHost.addView(a, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.MATCH));
    }

    /** 编辑页按需构建，第一次进编辑页才付出建 UI 的开销 */
    private WatermarkEditPage ensureEditPage() {
        if (editPageView == null) buildEditPage();
        return editPageView;
    }

    private void buildEditPage() {
        editPageView = new WatermarkEditPage(this, cfg, new WatermarkEditPage.Host() {
            @Override
            public void onCfgChanged() {
                schedulePreviewRefresh();
            }

            @Override
            public void onPickLogo() {
                pickLogo();
            }

            @Override
            public void onTimeEditUnlocked() {
                updateTimeChip();
            }

            @Override
            public void onDone() {
                editPageView.flush();
                cfg.save(MainActivity.this);
                camOverlay.clearSelection();
                photoView.clearSelection();
                // 改了栏目文字，校验码就变了：回到加水印页时按新内容重算，预览上的码才是最终印上去的那个
                if (editReturn == PAGE_ADD && photoView != null && photoView.bmp != null) {
                    refreshPreviewVerify();
                    photoView.invalidate();
                }
                showPage(editReturn);
                // 用户刚改过水印（项目/区域/文字/版式/配色…）：回到相机页立刻取一次最新天气，
                // 手填或主动清空的仍由 refreshWeather 里的判断保护
                WeatherFetcher.markStale(MainActivity.this);
                if (currentPage == PAGE_CAM) refreshWeather(true);
            }

            @Override
            public void onCheckUpdate() {
                checkUpdate(true);
            }

            @Override
            public void onExportStyles() {
                exportStyles();
            }

            @Override
            public void onImportStyles() {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                try {
                    startActivityForResult(i, REQ_STYLE_IMPORT);
                } catch (Throwable t) {
                    toast("这台机器没有可选文件的界面");
                }
            }
        });
        pages[PAGE_EDIT] = editPageView;
        pageHost.addView(editPageView, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.MATCH));
    }

    private Uri lastPhotoUri = null;
    /** onCreate 阶段从 Intent 取到的待打开照片，建完界面再消费 */
    private String pendingAddUri;

    /** 把外部指定的照片放进「加水印」页（台账「重新加水印」走这里） */
    private void openAddWith(String uriStr) {
        if (isFinishing() || isDestroyed() || uriStr == null || uriStr.isEmpty()) return;
        try {
            Uri u = Uri.parse(uriStr);
            lastPhotoUri = u;
            showPage(PAGE_ADD);
            loadPhotoForAdd(u);
        } catch (Throwable t) {
            toast("这张照片打不开，可能已被删除");
        }
    }

    @Override
    protected void onNewIntent(android.content.Intent i) {
        super.onNewIntent(i);
        if (i == null) return;
        String u = i.getStringExtra(EXTRA_ADD_PHOTO);
        if (u != null) {
            i.removeExtra(EXTRA_ADD_PHOTO);
            setIntent(i);
            openAddWith(u);
        }
    }

    /** 原来的拍摄时间，用来「恢复」 */
    private Date originalShotTime;

    /** 照片方向不对时手动纠正，个别机型的 EXIF 是错的 */
    private void showRotateMenu() {
        if (photoView == null || photoView.bmp == null) {
            toast("先选一张照片");
            return;
        }
        String[] items = {"向左转 90°", "向右转 90°", "水平翻转（左右对调）", "垂直翻转（上下对调）"};
        new android.app.AlertDialog.Builder(this)
                .setTitle("照片方向不对？")
                .setItems(items, (d, which) -> {
                    // 后台正在拿这张位图烧印/压 JPEG 时不能原地重建+回收它，
                    // 那个线程会撞上 recycled bitmap 直接崩在保存上
                    // 两种「正在存」都要看：连拍走 savingCount，「相册加水印」走 addSaving。
                    // 只看 savingCount 的话，相册那张正在后台压 JPEG 时转方向会把位图回收掉
                    if (savingCount.get() > 0 || addSaving.get()) {
                        toast("上一张还在保存，稍等一下再转方向");
                        return;
                    }
                    // 标注是按当前画面坐标画的，转完方向跟不过去，只能清掉；
                    // 以前直接清、一声不响，用户画了半天标注点一下转身全没了
                    if (drawLayer != null && !drawLayer.strokes().isEmpty()) {
                        new android.app.AlertDialog.Builder(this)
                                .setTitle("转方向会清掉手写标注")
                                .setMessage("这张照片上还有 " + drawLayer.strokes().size()
                                        + " 笔标注/文字，转方向后位置对不上，只能一起清掉。")
                                .setPositiveButton("清掉并转方向", (dd, ww) -> {
                                    photoView.transform(which);
                                    if (drawLayer != null) drawLayer.clearAll();
                                    refreshPreviewVerify();
                                    photoView.invalidate();
                                    toast("已" + items[which].trim());
                                })
                                .setNegativeButton("先不转", null)
                                .show();
                        return;
                    }
                    photoView.transform(which);
                    if (drawLayer != null) drawLayer.clearAll();
                    // 转 90° 后宽高互换，校验码跟着画面尺寸算，不重算的话预览上的码和存出来的对不上
                    refreshPreviewVerify();
                    photoView.invalidate();
                    toast("已" + items[which].trim());
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 选图代次：io 池有两个线程，连点两次「从相册选」时先解完的那张可能后到主线程，把新选的顶掉 */
    private int photoLoadGen = 0;

    private void loadPhotoForAdd(final Uri uri) {
        final int gen = ++photoLoadGen;
        io.execute(() -> {
            Bitmap bmp = decodeUri(uri, photoMaxSide());
            Date shotDate = readDateFromUri(uri);
            if (bmp == null) {
                main.post(() -> toast("这张照片读不出来，换一张试试"));
                return;
            }
            // 相册里的照片方向记在 EXIF 里，直接显示经常是横的/反的
            final Bitmap fixed = orient(bmp, exifOrientation(uri));
            // 系统重建（内存紧张、切外部应用回来）前用户手动改过的拍摄时间要接住：
            // 重建后是重新读 EXIF 的，不改就等于把用户改好的时间悄悄退回原图时间
            final Date rawDate = shotDate != null ? shotDate : new Date();
            final Date keepTime = restoredTimeOverride;
            restoredTimeOverride = null;
            final Date dt = keepTime != null ? keepTime : rawDate;
            main.post(() -> {
                if (isFinishing() || isDestroyed() || gen != photoLoadGen) {
                    // 已经不是最后一次选的那张：直接丢掉，别把用户刚选的新图顶掉
                    if (fixed != null && !fixed.isRecycled()) fixed.recycle();
                    return;
                }
                Bitmap old = photoView.bmp;
                if (drawLayer != null) { drawLayer.clearAll(); setInkMode(false); }
                photoView.setBmp(fixed);
                photoView.time = dt;
                // 「已改」标记要跟原图时间比：原图 EXIF 时间是 rawDate，用户改过的时间是 dt
                originalShotTime = rawDate;
                updateTimeChip();
                // 预览上就按这张图的实际尺寸把校验码算出来：预览看到的码 = 存出来的码
                if (fixed != null) {
                    cfg.verifyCode = verifyOf(fixed.getWidth(), fixed.getHeight(),
                            FMT.get().format(dt), cfg);
                    photoView.invalidate();
                }
                // 后台还在保存上一张时不能立刻回收：那个线程手里握着的可能是同一块
                // 位图内存，回收早了会抛「Canvas: trying to use a recycled bitmap」。
                // 交给 GC 慢慢收，最多多占一张的内存。
                // 两个「正在存」都要看：相机连拍用的是 savingCount，「相册加水印」用的是 addSaving。
                // 以前只判断了 savingCount，相册那张还在后台 copy() 时被换图回收，
                // 就抛「Can't copy a recycled bitmap」，用户只看到一句莫名其妙的保存失败
                if (old != null && old != fixed
                        && savingCount.get() == 0 && !addSaving.get()) old.recycle();
                photoView.setVisibility(View.VISIBLE);
                viewHint.setVisibility(uiLandscape ? View.GONE : View.VISIBLE);
                addEmpty.setVisibility(View.GONE);
                addBottom.setVisibility(View.VISIBLE);
                timeChip.setVisibility(DevFlags.timeEditUnlocked(this) ? View.VISIBLE : View.GONE);
            });
        });
    }

    /** 坐标预热单开线程：io 池要留给 takePicture 和存盘，别抢 */
    /** 相机页用过的临时文件（快门原图、录像中间片、水印中间片）超过 6 小时就清掉，别让缓存越堆越多 */
    private void cleanOldCache() {
        new Thread(() -> {
            try {
                File[] files = getCacheDir().listFiles();
                if (files == null) return;
                long now = System.currentTimeMillis();
                for (File f : files) {
                    String n = f.getName();
                    // pano_ 是环拍的临时帧：半路退出/拼接失败的残片以前没人清，
                    // 8 张一组一两百兆，攒几次就把缓存塞满了
                    if (!n.startsWith("shot_") && !n.startsWith("motion_")
                            && !n.startsWith("wm_") && !n.startsWith("wgc_")
                            && !n.startsWith("pano_")) continue;
                    if (now - f.lastModified() > 6L * 60 * 60 * 1000) f.delete();
                }
            } catch (Throwable ignored) { }
        }, "cache-clean").start();
    }

    /** 悄悄把录像模式退回拍照模式，不弹提示、不重绑（由调用方决定后续） */
    private void resetVideoModeQuiet() {
        if (!videoMode && modeBtn != null && "切换拍照".contentEquals(modeBtn.getText())) {
            // 状态已经是拍照但按钮文案还留着，顺手纠正
            modeBtn.setText("切换录像");
            if (shutter != null) shutter.setRecMode(false, false);
            return;
        }
        if (!videoMode) return;
        videoMode = false;
        if (modeBtn != null) modeBtn.setText("切换录像");
        if (shutter != null) shutter.setRecMode(false, false);
    }

    private volatile boolean geoWarmInFlight;
    /** 坐标文本多久重新取一次：换工地后水印上的经纬度要跟得上 */
    private static final long GEO_REFRESH_MS = 3L * 60 * 1000;

    private void warmGeo() {
        // 每拍一张都开一条线程去查坐标，连拍二十张就是二十条；坐标本身有 3 秒缓存
        if (geoWarmInFlight) return;
        String cached = WeatherFetcher.geoTextCached();
        // 坐标文本以前只要取到过一次就不再刷新，换个工地拍半天，水印上还印着老工地的经纬度。
        // 超过 GEO_REFRESH_MS 就重新取一次（内部还有 3 秒缓存，连拍不会每张都去查 provider）
        if (cached != null && !cached.isEmpty()
                && System.currentTimeMillis() - WeatherFetcher.geoStamp() < GEO_REFRESH_MS) return;
        geoWarmInFlight = true;
        new Thread(() -> {
            try {
                WeatherFetcher.geoText(this);
            } catch (Throwable ignored) {
            } finally {
                geoWarmInFlight = false;
            }
        }, "geo-warm").start();
    }

    private void updateTimeChip() {
        if (timeChip == null) return;
        if (!DevFlags.timeEditUnlocked(this)) {
            timeChip.setVisibility(View.GONE);
            return;
        }
        if (photoView == null || photoView.bmp == null) {
            timeChip.setVisibility(View.GONE);
            return;
        }
        Date t = photoView.time != null ? photoView.time : new Date();
        String s = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(t);
        boolean changed = originalShotTime != null && Math.abs(t.getTime() - originalShotTime.getTime()) > 1000;
        timeChip.setText("⏱ " + s + (changed ? " · 已改" : " · 点一下改时间"));
    }

    /** 点时间胶囊：先选日期，再选时分，改完立刻刷新预览 */
    private void editShotTime() {
        if (photoView == null || photoView.bmp == null) {
            toast("先选一张照片");
            return;
        }
        Calendar cal = Calendar.getInstance();
        cal.setTime(photoView.time != null ? photoView.time : new Date());
        android.app.DatePickerDialog dp = new android.app.DatePickerDialog(this,
                (view, year, month, day) -> {
                    // 逐项 set 有经典溢出：当前是 31 日时把月份改成 2 月会滚到 3 月，
                    // 先归到 1 号再一次性设年月日，日期就是选的这个
                    cal.set(Calendar.DAY_OF_MONTH, 1);
                    cal.set(Calendar.YEAR, year);
                    cal.set(Calendar.MONTH, month);
                    cal.set(Calendar.DAY_OF_MONTH, day);
                    new android.app.TimePickerDialog(this, (tv, hour, minute) -> {
                        cal.set(Calendar.HOUR_OF_DAY, hour);
                        cal.set(Calendar.MINUTE, minute);
                        photoView.time = new Date(cal.getTimeInMillis());
                        updateTimeChip();
                        refreshPreviewVerify();
                        photoView.invalidate();
                        toast("时间已改为 " + new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                                .format(photoView.time));
                    }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show();
                },
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH));
        dp.setTitle("选择日期（水印上的时间是这张照片的）");
        dp.show();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("page", currentPage);
        // 编辑页是从哪一页进来的也要存：不存的话重建后点「完成」一律回相机页，
        // 从「加水印」页点进编辑的用户会被踢到拍照页
        out.putInt("editReturn", editReturn);
        if (lastPhotoUri != null) out.putString("photoUri", lastPhotoUri.toString());
        // 手动改过的拍摄时间也存一份：重建后 loadPhotoForAdd 会重新读 EXIF，
        // 不存这个的话用户改好的时间会退回原图时间
        if (photoView != null && photoView.time != null && originalShotTime != null
                && Math.abs(photoView.time.getTime() - originalShotTime.getTime()) > 1000) {
            out.putLong("photoTime", photoView.time.getTime());
        }
    }

    @Override
    protected void onRestoreInstanceState(Bundle in) {
        super.onRestoreInstanceState(in);
        int page = in.getInt("page", PAGE_CAM);
        String uriStr = in.getString("photoUri");
        // 只有当时真的停在「给照片加水印」这一页才恢复那张照片。
        // 以前是不管在哪一页，只要曾经选过图就跳回加水印页：手机内存紧张把 App 杀掉重进，
        // 或者系统重建界面，用户会莫名其妙看到一张很旧的照片，而不是相机取景。
        if (page == PAGE_ADD && uriStr != null) {
            try {
                long pt = in.getLong("photoTime", 0L);
                if (pt > 0L) restoredTimeOverride = new Date(pt);
                lastPhotoUri = Uri.parse(uriStr);
                showPage(PAGE_ADD);
                loadPhotoForAdd(lastPhotoUri);
                return;
            } catch (Throwable ignore) { }
        }
        if (page == PAGE_EDIT) {
            openEditor(in.getInt("editReturn", PAGE_CAM));
        } else {
            showPage(page);
        }
    }

    private void showPage(int idx) {
        currentPage = idx;
        for (int i = 0; i < 3; i++) {
            if (pages[i] != null) pages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            if (tabs[i] != null) {
                tabs[i].setTextColor(i == idx ? UiKit.TEXT : UiKit.SUB);
                tabs[i].setTypeface(android.graphics.Typeface.create(
                        android.graphics.Typeface.DEFAULT, i == idx
                                ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL));
            }
        }
        // 校验码只属于「某一张定了图/定了时间的照片」。回到相机页就清掉，
        // 不然取景器上会挂着上一次选的那张照片的码，跟拍出来的那张对不上。
        if (idx == PAGE_CAM && cfg != null) cfg.verifyCode = "";
        if (idx == PAGE_EDIT && editPageView == null) ensureEditPage();
        if (idx == PAGE_CAM) ensureCamera();
        else releaseCameraForOtherPage();
        boolean land = wantLandscape();
        if (land != uiLandscape) {
            uiLandscape = land;
            applyUiRotation(land, rotFromDeg());
        }
    }

    /**
     * 底部三个页签的跳转。以前直接 showPage：
     *  · 从编辑页点「拍照」时既不 flush（400/500ms 去抖里的改动还没写盘），
     *    也不清天气时间戳，改了水印信息直接去拍，水印上还是旧天气；
     *  · 点「水印编辑」时也没设 editReturn，点「完成」会回到上次那个页面（比如加水印页），
     *    不是从哪来回哪去。
     */
    private void navTo(int idx) {
        if (idx == currentPage) return;
        if (idx == PAGE_EDIT) {
            openEditor(currentPage);
            return;
        }
        if (currentPage == PAGE_EDIT) leaveEditPage();
        showPage(idx);
        if (idx == PAGE_CAM) refreshWeather(true);
    }

    /**
     * 没点「完成」就离开编辑页（点底部页签、按返回键）：先落盘，
     * 再清掉「刚查过天气」的时间戳，让相机页按最新的取一次。
     */
    private void leaveEditPage() {
        if (editPageView != null) editPageView.flush();
        WeatherFetcher.markStale(this);
    }

    private void openEditor(int returnPage) {
        editReturn = returnPage;
        ensureEditPage().rebuildList();
        showPage(PAGE_EDIT);
    }

    /* ======================= 生命周期 ======================= */

    @Override
    protected void onStart() {
        super.onStart();
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START);
    }

    @Override
    protected void onResume() {
        super.onResume();
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME);
        appForeground = true;
        // 后台跑完的结果，等回到前台再弹出来
        main.postDelayed(this::checkPendingDone, 60);
        if (orientListener != null) orientListener.enable();
        startAccelTracking();
        // 每次回到前台（重新打开 App、从别的应用/锁屏回来）都强制取一次天气：
        // 半小时节流会让水印一直挂着很早以前的温度
        if (currentPage == PAGE_CAM) refreshWeather(true);
        if (currentPage == PAGE_CAM) loadLatestThumb();
        // onPause 会把相机解绑（免得后台占着摄像头），但回到前台没人重新绑：
        // 从别的 App / 锁屏回到本应用，取景框一直黑着，按快门只提示「相机还没准备好」，
        // 得手动切一下页面才恢复。这里补一次重绑（已有相机时 startCamera 会直接返回）
        if (currentPage == PAGE_CAM && previewView != null
                && checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        }
    }

    @Override
    protected void onPause() {
        stopAccelTracking();
        // 长按连拍时来电话/切到别的 App，连拍定时器会继续跑，在后台一张张拍到存储满
        stopBurstQuiet();
        boolean wasRecording = stopMotionQuiet();
        // 切后台时把「延迟解绑」直接兑现：不然 Surface 还挂在相机上，
        // 有些机型后台会继续占着摄像头，别的 App 一拍照这边就被顶掉
        if (pendingUnbind != null) {
            main.removeCallbacks(pendingUnbind);
            pendingUnbind = null;
            unbindCameraQuiet();
        } else if (wasRecording) {
            // 切后台这一下正好在录像：刚 stop，文件尾还没写完，立刻 unbind 会留个残缺 mp4，
            // 回前台再加水印就会失败。和切页那条路一样给它 600ms 收尾
            pendingUnbind = () -> { pendingUnbind = null; unbindCameraQuiet(); };
            main.postDelayed(pendingUnbind, 600);
        }
        if (recLostGuard != null) {
            main.removeCallbacks(recLostGuard);
            recLostGuard = null;
        }
        appForeground = false;
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE);
        super.onPause();
    }

    @Override
    protected void onStop() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP);
        // 后台不需要方向传感器，关掉省电；回前台 onResume 再打开
        if (orientListener != null) orientListener.disable();
        super.onStop();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean night = (newConfig.uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        if (night != UiKit.isNight()) {
            // 记下当前页面与输入内容，重建后回到同一页
            UiKit.syncTheme(this);
            recreate();
        }
    }

    @Override
    protected void onDestroy() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY);
        if (tipHide != null) main.removeCallbacks(tipHide);
        // 退出时把挂在主线程队列里的延时任务一并丢掉（查更新、缩略图、快门保护…），
        // 否则 Activity 已销毁还会回调，轻则空指针，重则泄漏整棵视图树
        main.removeCallbacksAndMessages(null);
        wakeCount = 0;
        releaseTaskWake();                    // 退出时别把 20 分钟的 WakeLock 留在系统里
        if (pendingUnbind != null) {          // 上面清队列会顺手删掉延迟解绑，这里补一次立即解绑
            pendingUnbind = null;
            unbindCameraQuiet();
        }
        if (orientListener != null) {
            orientListener.disable();
            orientListener = null;
        }
        stopAccelTracking();
        sensorMgr = null;
        tipBar = null;
        if (taskTip != null) taskTip.setOnClickListener(null);  // 断掉控件对 Activity 的引用
        taskTip = null;
        taskTipAction = null;
        tipShowing = false;
        io.shutdown();
        bulkExec.shutdownNow();
        updExec.shutdownNow();
        if (photoView != null) {
            photoView.releasePreview();
            // 后台还在烧印/存盘时这张位图正被别的线程用着，回收它就会崩在 recycled bitmap
            // 除了拍照那条路（savingCount），「相册加水印」也在后台线程里复制这张位图（addSaving）。
            // 只判 savingCount 时，边保存边退出就会触发 recycled bitmap 崩溃，两个都要看。
            if (savingCount.get() == 0 && !addSaving.get()
                    && photoView.bmp != null && !photoView.bmp.isRecycled()) {
                photoView.bmp.recycle();
            }
            photoView.bmp = null;
        }
        super.onDestroy();
    }

    private boolean previewPending;
    /** 应用是否在前台：切走了就用系统通知提醒结果 */
    private boolean appForeground;
    /** 在后台跑完的结果，攒着，回到 App 立刻弹窗提醒（不用通知权限） */
    private final java.util.ArrayList<Runnable> pendingNotices = new java.util.ArrayList<>();

    /** 处理完成提醒：人在这就当场弹，人切走了就等回来弹 */
    /** 处理结果：Activity 万一被系统回收，新实例也能补弹 */
    private static volatile String[] pendingDoneGlobal;

    private void checkPendingDone() {
        if (isFinishing() || isDestroyed()) return;
        if (pendingDoneGlobal != null && pendingNotices.isEmpty()) {
            // 只有「连回调都没留下」的兜底文案才走这条；下面那条每个结果各带自己的文本和按钮
            String[] d = pendingDoneGlobal;
            pendingDoneGlobal = null;
            main.postDelayed(() -> showDoneDialog(d[0], d[1], null), 250);
        } else if (!pendingNotices.isEmpty() && !doneDialogShowing) {
            // 以前这里顺手 clear() 了一把：先进后台、后完成两件事时，第二条会把第一条的通知
            // 连同队列一起清掉，回来只看到最后一条，前一条结果就这么没了。现在兜底文案作废、
            // 队列逐条弹完
            pendingDoneGlobal = null;
            java.util.ArrayList<Runnable> list = new java.util.ArrayList<>(pendingNotices);
            pendingNotices.clear();
            for (final Runnable r : list) main.postDelayed(r, 250);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) main.postDelayed(this::checkPendingDone, 120);
    }

    private void noticeDone(String title, String text, Runnable onOpen) {
        if (appForeground && !isFinishing() && !isDestroyed()) {
            showDoneDialog(title, text, onOpen);
            return;
        }
        pendingDoneGlobal = new String[]{title, text};
        if (!isDestroyed()) pendingNotices.add(() -> showDoneDialog(title, text, onOpen));
    }

    private boolean doneDialogShowing;

    private void showDoneDialog(String title, String text, Runnable onOpen) {
        if (isFinishing() || isDestroyed()) return;
        if (doneDialogShowing) {
            // 上一条结果还没确认，先别叠窗，攒着等关掉再弹
            pendingNotices.add(() -> showDoneDialog(title, text, onOpen));
            return;
        }
        doneDialogShowing = true;
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(text)
                .setPositiveButton("知道了", (d, w) -> fireNextDone())
                .setOnDismissListener(d -> {
                    if (doneDialogShowing) fireNextDone();
                });
        if (onOpen != null) b.setNeutralButton("打开看看", (d, w) -> {
            d.dismiss();
            try {
                onOpen.run();
            } catch (Throwable ignored) {
            }
        });
        try {
            b.show();
        } catch (Throwable t) {
            // 页面正在退出/窗口被系统收走时 show 会抛 BadTokenException。
            // 以前这里抛完 doneDialogShowing 还挂在 true 上，之后所有「处理完成」
            // 都会被当成"还有弹窗没关"攒起来，用户再也看不到结果提示。
            doneDialogShowing = false;
            if (!isFinishing() && !isDestroyed()) {
                pendingNotices.add(() -> showDoneDialog(title, text, onOpen));
            }
        }
    }

    private void fireNextDone() {
        doneDialogShowing = false;
        if (isFinishing() || isDestroyed()) return;
        if (!pendingNotices.isEmpty()) {
            Runnable r = pendingNotices.remove(0);
            main.postDelayed(r, 200);
        }
    }

    private android.os.PowerManager.WakeLock taskWake;
    /** 同时可能有视频+批量两个任务，锁只留一把、按次数增减 */
    private int wakeCount;

    /** 允许后台跑：拿一把不灭屏的锁，切走或被锁屏也不至于被冻住 */
    private void holdTaskWake(String tag) {
        try {
            if (wakeCount == 0 || taskWake == null || !taskWake.isHeld()) {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                if (pm == null) return;
                if (taskWake != null) {
                    try { if (taskWake.isHeld()) taskWake.release(); } catch (Throwable ignored) { }
                }
                taskWake = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, tag);
                taskWake.setReferenceCounted(false);
                taskWake.acquire(20 * 60 * 1000L);
            }
            wakeCount++;    // 以前这里直接覆盖字段：两个任务并发时旧锁没人释放，白亮 20 分钟
        } catch (Throwable ignored) {
        }
    }

    /** 无条件撤框：页面已经销毁时才去 dismiss，Dialog 仍挂在已死的窗口上，系统会报 leaked window */
    private static void safeDismiss(android.app.Dialog d) {
        if (d == null) return;
        try {
            if (d.isShowing()) d.dismiss();
        } catch (Throwable ignored) {
        }
    }

    private void releaseTaskWake() {
        if (wakeCount > 0) wakeCount--;
        if (wakeCount > 0) return;      // 还有别的任务在用，别提前放手
        try {
            if (taskWake != null && taskWake.isHeld()) taskWake.release();
        } catch (Throwable ignored) {
        }
        taskWake = null;
    }

    private final Runnable previewRefresh = () -> {
        previewPending = false;
        // logo 已经在内存里，不用每敲一个字都去解码一次
        if (camOverlay != null) {
            camOverlay.logo = logo;
            camOverlay.cfg = cfg;
            camOverlay.invalidate();
        }
        if (photoView != null) {
            photoView.logo = logo;
            photoView.cfg = cfg;
            // 编辑页改了项目/区域/内容这些栏目文字后，预览上印的校验码必须跟着重算：
            // 码是按「尺寸+时间+这几栏文字」算的，只用旧码烧进照片，
            // 台账按新文字重算一比对就报「与照片上印的不一致」，其实台账一个字没动
            refreshPreviewVerify();
            photoView.invalidate();
        }
        refreshCamHint();
    };

    /** 合并到下一帧再刷预览 */
    private void schedulePreviewRefresh() {
        if (previewPending) return;
        previewPending = true;
        main.post(previewRefresh);
    }

    /* ======================= 相机 ======================= */

    private void ensureCamera() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.ACCESS_FINE_LOCATION}, REQ_CAMERA_PERM);
            return;
        }
        startCamera();
        maybeAskLocation();
        // 冷启动进来就强制刷一次，别沿用上次退出时存下的旧天气
        refreshWeather(true);
    }

    private Preview previewUseCase;
    private FrameLayout previewWrap;
    private FrameLayout previewGravityHolder;
    private android.view.OrientationEventListener orientListener;
    private FlashIcon flashBtn;
    private TextView gridBtn, comboBtn, modeBtn, panoBtn;
    /* ---- 环拍全景：连拍 N 张横向拼成一张 "现场全貌" 留痕照 ---- */
    private static final int PANO_SHOTS = 8;
    private boolean panoMode;
    private boolean panoBusy;
    private final java.util.List<File> panoFiles = new java.util.ArrayList<>();
    /** false=拍照模式，true=录像模式（模式切换要重新绑相机，两种组合不能共存） */
    private boolean videoMode = false;
    private boolean comboMode = false;

    /* ---- 过程记录：录一小段现场视频，录完自动走视频加水印 ---- */
    private VideoCapture<Recorder> videoCapture;
    private Recording motionRec;
    /**
     * 第几次录像。停止一段后马上再开一段是常见操作，而上一段的 Finalize 事件
     * 往往几百毫秒后才到：以前它的回调不看是不是自己这一段，直接把 motionRec 清空、
     * 把计时条撤掉、把快门按钮复位——新开的那段就此失去引用，按方块停不下来，
     * 只能等 MAX_MS 自动结束。这里每开一段就 +1，回调只认自己那一代。
     */
    private int motionGen = 0;
    /** 这台机器的相机组合不了「预览+拍照+录像」，过程记录就整体关掉 */
    private boolean motionUnsupported = false;
    /** 录像用例绑定失败的次数：偶发一次（相机被别的 App 占着）不该永久判成「不支持录像」，给两次机会 */
    private int videoFailCount = 0;
    private Runnable motionAutoStop;
    private Runnable motionWarn;
    private Runnable pendingUnbind;
    /** 相机绑定失败的重试次数（相机被别的应用占着时自动重试，给两次机会） */
    private int camRetry;
    private long lastLocSaveMs;
    private Runnable recLostGuard;
    private boolean recFinalized;
    /** 权限弹窗回来之后要不要接着开录 */
    private boolean pendingRecStart = false;
    /** 安全上限：以前写死 15 秒，录工程过程常被莫名截断；放到 5 分钟，结束前 30 秒给提示 */
    private static final int MOTION_MAX_MS = 5 * 60 * 1000;
    /** 快门右侧那一列（前后摄 / 切换录像）：横屏时两个按钮各自绕中心转 90°，竖着排必然叠在一起，改成横排 */
    private LinearLayout rightCol;
    private TextView flipBtn;
    /** 自己录出来的临时 mp4：加水印出片后要删，不然 cache 里每次录制都留几十兆 */
    private File motionSrcFile;
    /* 录制中常驻计时提示：不走 tip() 的 1.9 秒自动淡出，自己每半秒刷一次文本 */
    private Runnable recTick;
    private boolean recTipOn = false;
    /** 快到 5 分钟上限：这条提示不能走 tip()——录制计时每 100ms 刷一次条上的文字，
     *  1.9 秒就淡出的 tip 会被它盖掉，用户根本看不见「30 秒后自动结束」 */
    private boolean recWarnOn = false;
    private long recStartAt = 0L;
    private final java.util.List<Bitmap> comboBuf = new java.util.ArrayList<>();
    /** 正在拼上一组：io 池有两个线程，连拍快时会出现两个线程同时看到「凑满 3 张」而各拼一次 */
    private boolean comboComposing;
    /** 最近一次往拼图缓冲里放图的时间，超过 10 分钟就作废重来 */
    private long comboLastMs;
    private static final int COMBO_COUNT = 3;
    private DrawLayer drawLayer;
    private TextView inkBtn;
    private int inkIdx = 0;
    private static final int[] INK_COLORS = {0xFFFF3B30, 0xFFFFD400, 0xFFFFFFFF};
    private GridOverlay camGrid;
    private boolean camFront = false;

    /** 当前取景框是不是横的（横拿手机时为 true，界面本身不转） */

    private int deviceRotation = 0;
    private androidx.camera.core.Camera camera;
    private TextView zoomChip;
    private Runnable zoomHideRun;

    private void setInkMode(boolean on) {
        if (drawLayer == null) return;
        drawLayer.active = on;
        if (!on) drawLayer.textMode = false;
        drawLayer.setVisibility(on ? View.VISIBLE : View.GONE);
        if (inkBtn != null) inkBtn.setTextColor(on ? UiKit.BLUE : 0xFF8A919E);
        if (on) {
            drawLayer.setInk(INK_COLORS[inkIdx], d(3));
            toast(drawLayer.textMode ? "点画面位置，输入要写的字" : "手指直接画，写完点 ✎ 关闭再保存");
        }
    }

    /** 文字标注：点位置 → 输入文字 → 以锚点写进标注层 */
    private void setTextMode() {
        if (drawLayer == null) return;
        if (!drawLayer.active) {
            drawLayer.textMode = true;
            setInkMode(true);
            return;
        }
        drawLayer.textMode = true;
        toast("点画面位置，输入要写的字");
    }

    private void askTextAt(float x, float y) {
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this);
        EditText et = new EditText(this);
        et.setHint("如：未佩戴有效的安全防护用具");
        et.setTextSize(15);
        et.setSingleLine(false);
        et.setPadding(d(16), d(12), d(16), d(12));
        b.setTitle("标注文字").setView(et)
                .setPositiveButton("写上", (dd, w) -> {
                    String t = et.getText().toString().trim();
                    if (t.isEmpty()) return;
                    DrawLayer.Stroke st = new DrawLayer.Stroke();
                    st.color = INK_COLORS[inkIdx];
                    st.text = t.length() > 40 ? t.substring(0, 40) : t;
                    st.textSize = d(15);
                    st.pts.add(new float[]{x, y});
                    // 从锚点往上挪一点，避免字压手指位置
                    st.pts.get(0)[1] = Math.max(d(18), y);
                    drawLayer.strokes().add(st);
                    drawLayer.invalidate();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 水印位置快捷菜单：四角 + 居中 + 复位 */
    private void showPositionMenu(boolean onCam) {
        String[] items = {"左下角", "右下角", "左上角", "右上角", "居中", "恢复默认位置"};
        new android.app.AlertDialog.Builder(this)
                .setTitle("水印摆在哪")
                .setItems(items, (dd, i) -> {
                    switch (i) {
                        case 0: cfg.posX = 0.06f; cfg.posY = 0.94f; break;
                        case 1: cfg.posX = 0.94f; cfg.posY = 0.94f; break;
                        case 2: cfg.posX = 0.06f; cfg.posY = 0.06f; break;
                        case 3: cfg.posX = 0.94f; cfg.posY = 0.06f; break;
                        case 4: cfg.posX = 0.5f; cfg.posY = 0.5f; break;
                        default: cfg.posX = -1f; cfg.posY = -1f; break;
                    }
                    // 和拖动水印一样写回当前样式：快捷摆位以前只存 cfg，
                    // 切一次样式再切回来，位置就退回样式里记的旧值
                    WmStyleStore.updateLayout(this, cfg);
                    cfg.save(this);
                    if (camOverlay != null) { camOverlay.cfg = cfg; camOverlay.invalidate(); }
                    if (photoView != null) { photoView.cfg = cfg; photoView.invalidate(); }
                    toast(i == items.length - 1 ? "已恢复默认位置" : "已摆到" + items[i]);
                })
                .show();
    }

    private TextView camToolButton(String txt, View.OnClickListener c) {
        TextView t = UiKit.text(this, txt, 15, 0xDDFFFFFF, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(d(10), d(6), d(10), d(6));
        t.setOnClickListener(c);
        return t;
    }

    /** 0=关 1=拍照闪一次 2=常亮 */
    private int flashState = 0;

    private void toggleFlash() {
        if (imageCapture == null) {
            // 录像模式只绑了预览+录像，没有拍照用例：以前这里直接 return，按闪光灯一下
            // 界面毫无反应，看着像按钮坏了。录像能用的只有常亮补光，这里做成开/关两态
            flashState = flashState == 2 ? 0 : 2;
            applyFlash(true);
            boolean has = false;
            try {
                has = camera != null && camera.getCameraInfo().hasFlashUnit();
            } catch (Throwable ignored) {
            }
            if (has) toast(flashState == 2 ? "录像补光已开（常亮）" : "录像补光已关");
            return;
        }
        flashState = (flashState + 1) % 3;
        applyFlash(true);
    }

    private void applyFlash() {
        applyFlash(false);
    }

    private void applyFlash(boolean speak) {
        boolean hasFlash = false;
        try {
            // 设备能力从已绑定的 Camera 上取，ImageCapture 本身没有这个接口
            hasFlash = camera != null && camera.getCameraInfo().hasFlashUnit();
        } catch (Throwable ignored) {
        }
        // 前置/部分机型没有闪光灯：既别抛异常把相机搞崩，也别让用户点了没反应
        if (!hasFlash) {
            // 只是这颗镜头没灯，别把用户存下来的设置抹掉：切回后置要恢复原样
            if (flashBtn != null) flashBtn.setState(0);
            try {
                if (camera != null) camera.getCameraControl().enableTorch(false);
            } catch (Throwable ignored) {
            }
            if (speak) toast(camFront ? "前置摄像头没有闪光灯" : "这台设备没有闪光灯");
            return;
        }
        if (imageCapture != null) {
            try {
                imageCapture.setFlashMode(flashState == 1
                        ? ImageCapture.FLASH_MODE_ON : ImageCapture.FLASH_MODE_OFF);
            } catch (Throwable ignored) {
            }
        }
        try {
            if (camera != null) camera.getCameraControl().enableTorch(flashState == 2);
        } catch (Throwable ignored) {
        }
        if (flashBtn != null) flashBtn.setState(flashState);
        if (speak) toast(flashState == 0 ? "闪光灯关" : flashState == 1 ? "拍照时闪一次" : "闪光灯常亮");
    }

    private void switchCamera() {
        if (motionRec != null) {
            tip("正在录像，先按方块停掉再切");
            return;
        }
        stopMotionQuiet();
        camFront = !camFront;
        torchOffQuiet();
        // 这里以前是自己 unbindAll + 手动清字段，唯独忘了 videoCapture：
        // 录像模式下切前后摄，抓着的还是「已经解绑过」的那个录像用例，重绑时直接抛异常，
        // 抛两次就被判成「这台设备不支持录像」。和 toggleVideoMode 一样走 unbindCameraQuiet，
        // 它会把 videoCapture 一并清掉，下次 startCamera 重新建用例
        if (pendingUnbind != null) {
            main.removeCallbacks(pendingUnbind);
            pendingUnbind = null;
        }
        unbindCameraQuiet();
        startCamera();
        toast(camFront ? "前置摄像头" : "后置摄像头");
    }

    /** 解绑相机前先关手电：不然切页面/切前后摄的空档里手电还亮着，白耗电还刺眼 */
    private void torchOffQuiet() {
        try {
            if (camera != null) camera.getCameraControl().enableTorch(false);
        } catch (Throwable ignored) {
        }
    }

    /** 双指缩放画面（0.5x ~ 相机上限） */
    private boolean thumbPending;   // 有一次查询已经排上/正在跑
    private boolean thumbDirty;     // 跑的过程中又来了新请求，回来后补一次

    /** 左下角缩略图：本相簿里最新的一张（250ms 去抖，连拍时不重复查库） */
    private void loadLatestThumb() {
        // 每次「有新照片存进来了」都会走到这里：顺手把相簿标脏，
        // 保证马上进相册能看到刚拍/刚加完水印的那张
        GalleryActivity.markDirty();
        if (albumThumb == null) return;
        if (thumbPending) { thumbDirty = true; return; }
        thumbPending = true;
        thumbDirty = false;
        main.postDelayed(this::doLoadThumb, 250);
    }

    private void doLoadThumb() {
        if (albumThumb == null) { thumbPending = false; return; }
        io.execute(() -> {
            Bitmap b = null;
            android.database.Cursor c = null;
            try {
                Uri q = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                String[] proj = Build.VERSION.SDK_INT >= 29
                        ? new String[]{MediaStore.Images.Media._ID, MediaStore.Images.Media.RELATIVE_PATH}
                        : new String[]{MediaStore.Images.Media._ID, MediaStore.Images.Media.DATA};
                String where = Build.VERSION.SDK_INT >= 29
                        ? MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?"
                        : MediaStore.Images.Media.DATA + " LIKE ?";
                String[] args = new String[]{"%" + ImageSaver.ALBUM + "%"};
                if (Build.VERSION.SDK_INT >= 26) {
                    android.os.Bundle qb = new android.os.Bundle();
                    qb.putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, 1);
                    qb.putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, where);
                    qb.putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args);
                    qb.putStringArray(android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS,
                            new String[]{MediaStore.Images.Media.DATE_ADDED});
                    qb.putInt(android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION,
                            android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING);
                    c = getContentResolver().query(q, proj, qb, null);
                } else {
                    c = getContentResolver().query(q, proj, where, args,
                            MediaStore.Images.Media.DATE_ADDED + " DESC");
                }
                if (c != null && c.moveToFirst()) {
                    long id = c.getLong(0);
                    Uri u = android.content.ContentUris.withAppendedId(q, id);
                    if (Build.VERSION.SDK_INT >= 29) {
                        b = getContentResolver().loadThumbnail(u,
                                new android.util.Size(d(120), d(120)), null);
                    } else {
                        b = decodeFile(c.getString(1), 240);
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) c.close();
            }
            final Bitmap thumb = b;
            main.post(() -> {
                if (albumThumb == null) {
                    // 这里以前直接 return：shutter 区被重建过（albumThumb 变 null）时
                    // thumbPending 永远停在 true，之后每次 loadLatestThumb 都只标脏不再查，
                    // 左下角缩略图就永久停住不动了
                    thumbPending = false;
                    if (thumb != null) thumb.recycle();
                    return;
                }
                Bitmap old = albumThumb.getDrawable() instanceof android.graphics.drawable.BitmapDrawable
                        ? ((android.graphics.drawable.BitmapDrawable) albumThumb.getDrawable()).getBitmap() : null;
                if (thumb != null) {
                    albumThumb.setImageBitmap(thumb);
                    albumLabel.setVisibility(View.GONE);
                } else {
                    albumThumb.setImageDrawable(null);
                    albumLabel.setVisibility(View.VISIBLE);
                }
                if (old != null && old != thumb && !old.isRecycled()) old.recycle();
                thumbPending = false;
                if (thumbDirty) {                 // 刚才查的时候又拍了新的，补查一次
                    thumbDirty = false;
                    loadLatestThumb();
                }
            });
        });
    }

    /** 快门轻震一下：工地上戴手套时靠它确认按到了 */
    private android.os.Vibrator vib;

    private void vibrateTap() {
        try {
            if (vib == null) vib = (android.os.Vibrator) getSystemService(VIBRATOR_SERVICE);
            android.os.Vibrator v = vib;
            if (v == null || !v.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(android.os.VibrationEffect.createOneShot(28,
                        android.os.VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                //noinspection deprecation
                v.vibrate(28);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 点预览空白：先对焦再测光，给个方框反馈 */
    private void focusAt(float x, float y) {
        if (camera == null || previewView == null) return;
        // 连拍中别再改对焦点，否则每张都要重新对焦、容易拍虚
        if (burstHeld) return;
        try {
            androidx.camera.core.FocusMeteringAction a =
                    new androidx.camera.core.FocusMeteringAction.Builder(
                            previewView.getMeteringPointFactory().createPoint(x, y),
                            androidx.camera.core.FocusMeteringAction.FLAG_AF
                                    | androidx.camera.core.FocusMeteringAction.FLAG_AE)
                            .setAutoCancelDuration(5, java.util.concurrent.TimeUnit.SECONDS)
                            .build();
            camera.getCameraControl().startFocusAndMetering(a);
        } catch (Throwable ignored) {
        }
        if (focusRing != null) focusRing.flash(x, y);
    }

    private void zoomBy(float factor) {
        if (camera == null) return;
        try {
            androidx.camera.core.ZoomState zs =
                    camera.getCameraInfo().getZoomState().getValue();
            if (zs == null) return;
            float cur = zs.getZoomRatio();
            float target = Math.max(zs.getMinZoomRatio(),
                    Math.min(zs.getMaxZoomRatio(), cur * factor));
            camera.getCameraControl().setZoomRatio(target);
            showZoomChip(target);
        } catch (Throwable ignore) {
        }
    }

    /** 双指缩放时浮出当前倍率，1.6 秒后自动消失 */
    private void showZoomChip(float z) {
        if (zoomChip == null) return;
        zoomChip.setText(String.format(java.util.Locale.US, "%.1f×", z));
        zoomChip.setVisibility(View.VISIBLE);
        if (zoomHideRun != null) main.removeCallbacks(zoomHideRun);
        zoomHideRun = () -> {
            if (zoomChip != null) zoomChip.setVisibility(View.GONE);
        };
        main.postDelayed(zoomHideRun, 1600);
    }

    private void toggleGrid() {
        cfg.gridOn = !cfg.gridOn;
        cfg.save(this);
        camGrid.setVisibility(cfg.gridOn ? View.VISIBLE : View.GONE);
        gridBtn.setTextColor(cfg.gridOn ? 0xFF7FB4FF : 0xDDFFFFFF);
    }

    /** 切到录像模式：重新绑相机（录像和拍照的用例组合不能共存，混着绑某些机型会报 ERROR） */
    private void toggleVideoMode() {
        if (motionRec != null) {
            tip("先停掉正在录的这段");
            return;
        }
        // 切录像就把环拍收掉（已经拍的那几张直接清），免得两种模式的状态叠在一起
        if (panoMode) exitPanoQuiet();
        videoMode = !videoMode;
        if (modeBtn != null) modeBtn.setText(videoMode ? "切换拍照" : "切换录像");
        if (shutter != null) shutter.setRecMode(videoMode, false);
        if (videoMode && motionUnsupported) {
            videoMode = false;
            if (modeBtn != null) modeBtn.setText("切换录像");
            if (shutter != null) shutter.setRecMode(false, false);
            tip("这台设备不支持录像");
            return;
        }
        tip(videoMode ? "录像模式：按快门开始录，再按一次停" : "已切回拍照模式");
        // 千万不能在这里走 releaseCameraForOtherPage()：它内部会调 resetVideoModeQuiet()，
        // 把刚切好的录像模式又复位回拍照，于是点了「切换录像」只有提示文字变了、
        // 相机仍然按拍照的用例绑定——表现就是「切换不了录像模式」。
        // 切模式只是换一套用例组合，直接解绑重绑即可。
        stopBurstQuiet();
        pendingRecStart = false;
        torchOffQuiet();
        if (pendingUnbind != null) {
            main.removeCallbacks(pendingUnbind);
            pendingUnbind = null;
        }
        unbindCameraQuiet();
        startCamera();
    }

    /** 快门在录像模式下的行为：没录就开始，正在录就停 */
    private void toggleRecord() {
        if (motionRec != null) {
            stopMotionQuiet();
            tip("已停止，正在加水印…");
            return;
        }
        // 锁定/归档的工程不许开录：已经在录的那段上面照常收尾，新的这段起不来
        String block = ProjectStore.blockReason(this, cfg);
        if (!block.isEmpty()) {
            tip(block);
            return;
        }
        if (videoCapture == null || imageCapture != null) {
            // 录像模式应该是「只绑预览+录像」，还挂着拍照用例说明没切干净，重绑一次。
            // 不能走 releaseCameraForOtherPage：它会 resetVideoModeQuiet() 把录像模式退回拍照，
            // 用户按一下快门不但没开录，连模式都被悄悄改回拍照
            stopBurstQuiet();
            pendingRecStart = false;
            torchOffQuiet();
            unbindCameraQuiet();
            startCamera();
            tip("正在准备录像，稍等一下再按");
            return;
        }
        // 现场声音是过程记录的一部分，但麦克风权限只在第一次点录像时问一次
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            android.content.SharedPreferences sp = getSharedPreferences("wm", MODE_PRIVATE);
            if (!sp.getBoolean("askedRecAudio", false)) {
                sp.edit().putBoolean("askedRecAudio", true).apply();
                pendingRecStart = true;
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_REC_AUDIO);
                tip("录像要收现场的声音，请允许麦克风");
                return;
            }
            tip("没有麦克风权限，这段录像不带声音");
        }
        startRecording();
    }

    /** 真正开始录：有麦克风权限就带声音，没有就静音录 */
    private void startRecording() {
        recFinalized = false;
        final int gen = ++motionGen;
        final File out = new File(getCacheDir(), "motion_" + System.currentTimeMillis() + ".mp4");
        motionSrcFile = out;
        try {
            FileOutputOptions fo = new FileOutputOptions.Builder(out).build();
            PendingRecording pr = videoCapture.getOutput().prepareRecording(this, fo);
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED) {
                try {
                    pr.withAudioEnabled();          // 录现场声音
                } catch (Throwable ignored) { }
            }
            if (shutter != null) shutter.setRecMode(true, true);
            tip("录制中，再按一次方块结束");
            final Recording rec = pr.start(io, event -> {
                if (event instanceof VideoRecordEvent.Finalize) {
                    final VideoRecordEvent.Finalize fin = (VideoRecordEvent.Finalize) event;
                    main.post(() -> {
                        // 只处理「自己这一段」收尾：已经又开了新的一段时，别去动它的状态
                        boolean current = (gen == motionGen);
                        if (current) {
                            recFinalized = true;
                            if (recLostGuard != null) {
                                main.removeCallbacks(recLostGuard);
                                recLostGuard = null;
                            }
                            stopRecTip();
                            if (shutter != null) shutter.setRecMode(videoMode, false);
                            motionRec = null;
                            if (motionAutoStop != null) {
                                main.removeCallbacks(motionAutoStop);
                                motionAutoStop = null;
                            }
                            if (motionWarn != null) {
                                main.removeCallbacks(motionWarn);
                                motionWarn = null;
                            }
                        }
                        if (fin.hasError()) {
                            // 上一段的收尾回调可能晚到（已经又开了新的一段）：那时屏幕上
                            // 正显示新的录制计时，一句「录制失败，这次没出片」会让人以为
                            // 正在录的这段也废了。只有这一段仍是当前段才报给界面看
                            if (out.exists()) out.delete();
                            if (current) tip("录制失败（错误码 " + fin.getError() + "），这次没出片");
                            return;
                        }
                        Uri u = fin.getOutputResults().getOutputUri();
                        if (u == null) {
                            if (current) tip("录制没有生成文件");
                            return;
                        }
                        tip("录像完成，正在加水印");
                        // 传这一段自己的文件：晚到的收尾回调不能再去动 motionSrcFile，
                        // 那可能已经是新开的一段录像了
                        runVideoWatermark(u, out);
                        if (current && motionSrcFile == out) motionSrcFile = null;
                    });
                }
            });
            motionRec = rec;
            startRecTip();
            motionAutoStop = () -> {
                if (motionRec != null) {
                    try { motionRec.stop(); } catch (Throwable ignored) { }
                }
            };
            main.postDelayed(motionAutoStop, MOTION_MAX_MS);
            // 快到上限时提醒一次，别让录像在用户不知情的时候自己停掉
            motionWarn = () -> {
                if (motionRec != null) recWarnOn = true;   // 由录制计时那行负责显示，别被 100ms 刷新盖掉
            };
            main.postDelayed(motionWarn, MOTION_MAX_MS - 30_000L);
        } catch (Throwable t) {
            stopRecTip();
            if (shutter != null) shutter.setRecMode(true, false);
            motionRec = null;
            tip("录像启动失败：" + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage()));
        }
    }

    /** 录制计时提示：常驻在灰条下面那行，录到第几秒一眼能看到 */
    private void startRecTip() {
        stopRecTip();
        recTipOn = true;
        recWarnOn = false;   // 上一段录到一半停了，别把「30 秒后自动结束」带进这一段
        recStartAt = System.currentTimeMillis();
        recTick = new Runnable() {
            @Override public void run() {
                if (!recTipOn || tipBar == null || isFinishing() || isDestroyed()) return;
                long ms = System.currentTimeMillis() - recStartAt;
                long sec = ms / 1000;
                long tenth = (ms % 1000) / 100;
                long mm = sec / 60;
                long ss = sec % 60;
                // 每 100ms 刷一屏计时：这里再用 String.format 就等于每秒造 10 个
                // Formatter，录一段十分钟的小视频能堆出上千个临时对象，手写补零即可
                String txt = "● 录制中 " + mm + ":" + (ss < 10 ? "0" : "") + ss
                        + "." + tenth
                        + (recWarnOn ? "  ·  30 秒后自动结束" : "  ·  再按方块结束");
                if (tipHide != null) main.removeCallbacks(tipHide);
                tipGen++;
                tipShowing = true;
                tipBar.animate().cancel();
                tipBar.setAlpha(1f);
                tipBar.setText(txt);
                if (tipBar.getVisibility() != View.VISIBLE) {
                    tipBar.setVisibility(View.VISIBLE);
                    placeTipBar();
                }
                main.postDelayed(this, 100);
            }
        };
        main.post(recTick);
    }

    private void stopRecTip() {
        recTipOn = false;
        recWarnOn = false;
        if (recTick != null) {
            main.removeCallbacks(recTick);
            recTick = null;
        }
        // 计时停了但条上还写着「● 录制中 0:12」，看着像还在录；
        // 后面紧跟的 tip（正在加水印/已完成）会覆盖，这里先把它撤掉
        if (tipBar != null && tipBar.getVisibility() == View.VISIBLE && tipGen > 0) {
            CharSequence cs = tipBar.getText();
            if (cs != null && cs.toString().startsWith("● 录制中")) {
                tipBar.setVisibility(View.GONE);
                tipShowing = false;
            }
        }
    }

    /** 切相机、离开相机页、退到后台时把正在录的收掉，别让一段录像丢在半路 */
    private boolean stopMotionQuiet() {
        boolean wasRecording = motionRec != null;
        stopRecTip();
        final Recording stopping = motionRec;
        if (stopping != null) {
            try { stopping.stop(); } catch (Throwable ignored) { }
        }
        if (wasRecording) {
            // 不管 stop 抛没抛，都马上把这层状态放掉。以前只有 Finalize 回调里才置 null，
            // 一旦停止事件丢了（摄像头被抢占、录制进程异常），motionRec 就一直非空，
            // 之后切前后摄、切模式全被当成"正在录像"挡住，只能重启 App。
            motionRec = null;
            watchRecFinalize();
        }
        if (motionAutoStop != null) {
            main.removeCallbacks(motionAutoStop);
            motionAutoStop = null;
        }
        if (motionWarn != null) {
            main.removeCallbacks(motionWarn);
            motionWarn = null;
        }
        resetMotionBtn();
        return wasRecording;
    }

    private void watchRecFinalize() {
        recFinalized = false;
        if (recLostGuard != null) main.removeCallbacks(recLostGuard);
        recLostGuard = () -> {
            recLostGuard = null;
            if (!recFinalized) tip("这段录像没收好，可能没有出片");
        };
        main.postDelayed(recLostGuard, 5000);
    }

    private void resetMotionBtn() {
        if (shutter != null) shutter.setRecMode(videoMode, false);
    }

    private void toggleCombo() {
        // 录像模式下开拼图只是把标志位置 true：按快门走的是录像（shoot() 里 videoMode 先命中），
        // 屏幕上却写着「拼图模式：按 3 次快门自动拼成一张」，用户会一直等一张拼好的图。
        // 环拍那边遇到录像模式是重新绑相机、老老实实切回拍照；拼图这里不动相机，直接说清楚
        if (!comboMode && videoMode) {
            tip("录像模式下不能拼图，先点右边「切换拍照」再按");
            return;
        }
        comboMode = !comboMode;
        clearComboBuf();
        comboBtn.setTextColor(comboMode ? 0xFF7FB4FF : 0xDDFFFFFF);
        toast(comboMode ? "拼图模式：按 3 次快门自动拼成一张" : "拼图模式关");
    }

    private void clearComboBuf() {
        synchronized (comboBuf) {
            for (Bitmap b : comboBuf) if (b != null && !b.isRecycled()) b.recycle();
            comboBuf.clear();
        }
    }

    private void handleComboShot(File srcFile) {
        io.execute(() -> {
            Bitmap bmp = decodeFile(srcFile.getAbsolutePath(), 1440);
            if (bmp == null) {
                //noinspection ResultOfMethodCallIgnored
                srcFile.delete();
                clearComboBuf();
                main.post(() -> {
                    shutter.setBtnEnabled(true);
                    tip("这一张读不出来，拼图已重新开始，再从第 1 张拍");
                });
                return;
            }
            Bitmap rotated = orient(bmp, exifOrientation(srcFile.getAbsolutePath()));
            //noinspection ResultOfMethodCallIgnored
            srcFile.delete();
            int n;
            boolean startCompose = false;
            synchronized (comboBuf) {
                // 隔了很久再拍，上一组半截的图不能接着拼，否则一张图里横跨两天
                if (!comboBuf.isEmpty() && System.currentTimeMillis() - comboLastMs > 10L * 60 * 1000) {
                    for (Bitmap b : comboBuf) if (b != null && !b.isRecycled()) b.recycle();
                    comboBuf.clear();
                    main.post(() -> tip("上一组拼图放了太久已清掉，重新从第 1 张拍"));
                }
                comboLastMs = System.currentTimeMillis();
                comboBuf.add(rotated);
                // 凑满和「该由谁来拼」都必须在锁里判断：锁外读 size 时另一个线程可能已经又塞了一张
                n = comboBuf.size();
                if (n >= COMBO_COUNT && !comboComposing) {
                    comboComposing = true;
                    startCompose = true;
                }
            }
            if (!startCompose) {
                main.post(() -> {
                    shutter.setBtnEnabled(true);
                    tip(comboComposing
                            ? "已拍 " + Math.min(n, COMBO_COUNT) + "/" + COMBO_COUNT + " 张，正在拼上一组…"
                            : "已拍 " + n + "/" + COMBO_COUNT + " 张，继续");
                });
            } else {
                main.post(() -> {
                    toast("正在拼图…");
                    // 拼图出错时以前会直接吞掉，comboBuf 留着半组图，快门也不恢复
                    try {
                        io.execute(() -> {
                            try {
                                composeCombo();
                            } catch (Throwable t) {
                                clearComboBuf();
                                final String msg = t.getMessage();
                                main.post(() -> {
                                    if (shutter != null) shutter.setBtnEnabled(true);
                                    tip("拼图失败：" + (msg == null ? t.getClass().getSimpleName() : msg));
                                });
                            }
                        });
                    } catch (Throwable t) {
                        // 页面已经退出、线程池关了，再提交会抛 RejectedExecutionException
                        clearComboBuf();
                        // 这次拼图永远排不上了：comboComposing 只在 composeCombo 的 finally 里
                        // 复位，这里不手工放开的话，标记一直是 true —— 之后每拍 3 张都被当成
                        // 「正在拼上一组」，提示永远是「正在拼上一组…」，拼图功能再也出不了图
                        comboComposing = false;
                        if (shutter != null) shutter.setBtnEnabled(true);
                        tip("拼图线程已经停了，重开应用再拍");
                    }
                });
            }
        });
    }

    /** 三张竖排拼成一张，再统一烧水印 */
    private void composeCombo() {
        Bitmap[] src = new Bitmap[COMBO_COUNT];
        try {
        synchronized (comboBuf) {
            if (comboBuf.size() < COMBO_COUNT) {
                main.post(() -> {
                    shutter.setBtnEnabled(true);
                    toast("拼图素材不齐，重新按 3 次快门");
                });
                return;
            }
            for (int i = 0; i < COMBO_COUNT; i++) src[i] = comboBuf.get(i);
            // 只把拼掉的这三张拿走，别 clear：手上按得比拼图快时第 4 张已经进来了，
            // 以前 clear 会把它一起丢掉——用户按了 4 次，只出一张拼图，第 4 张不声不响就没了
            comboBuf.subList(0, COMBO_COUNT).clear();
        }
        int w = Integer.MAX_VALUE;
        for (Bitmap b : src) w = Math.min(w, b.getWidth());
        int gap = Math.max(4, w / 200);
        int h1 = Math.round(src[0].getHeight() * (w * 1f / src[0].getWidth()));
        int h2 = Math.round(src[1].getHeight() * (w * 1f / src[1].getWidth()));
        int h3 = Math.round(src[2].getHeight() * (w * 1f / src[2].getWidth()));
        int H = h1 + h2 + h3 + gap * 2;
        Bitmap out = Bitmap.createBitmap(w, H, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        cv.drawColor(android.graphics.Color.WHITE);
        int y = 0;
        android.graphics.Rect dr = new android.graphics.Rect();
        android.graphics.Rect sr = new android.graphics.Rect();
        for (int i = 0; i < COMBO_COUNT; i++) {
            int hi = i == 0 ? h1 : (i == 1 ? h2 : h3);
            dr.set(0, y, w, y + hi);
            sr.set(0, 0, src[i].getWidth(), src[i].getHeight());
            cv.drawBitmap(src[i], sr, dr, null);
            y += hi + gap;
        }
        final WmConfig snap = cfg.copy();
        final Date now = new Date();
        final String tText = FMT.get().format(now);
        final String outName = "小羽水印_"
                + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now) + ".jpg";
        snap.verifyCode = verifyOf(w, H, tText, snap);
        Watermark.draw(cv, w, H, snap, LogoStore.load(this), tText);
        boolean ok = false;
        boolean ledgerOk = true;
        String recName = outName;
        try {
            Uri saved = ImageSaver.saveJpegUri(this, out, outName, 94, albumSubDir());
            ok = saved != null;
            if (ok) {
                // 相册里的真实名字可能带 _1 后缀，台账必须记这个名字，否则点开对不上照片
                String real = ImageSaver.actualName(this, saved);
                if (real != null && !real.isEmpty()) recName = real;
            }
        } catch (Throwable ignored) { }
        out.recycle();
        for (Bitmap b : src) if (b != null && !b.isRecycled()) b.recycle();
        if (ok) {
            // 拼图以前不进台账，日报和 CSV 里就缺这一张
            RecordStore.Rec rec = new RecordStore.Rec();
            rec.ts = now.getTime();
            fillRec(rec, snap, recName);
            rec.verify = snap.verifyCode;
            rec.src = "cam";
            rec.w = w;
            rec.h = H;
            ledgerOk = RecordStore.add(this, rec);
        }
        final boolean done = ok;
        final boolean led = ledgerOk;
        main.post(() -> {
            shutter.setBtnEnabled(true);
            tip(!done ? "拼图保存失败"
                    : (led ? "拼图已保存，已记进台账"
                    : "拼图已保存，但没记进台账（存储空间或权限异常）"));
            if (done) loadLatestThumb();
        });
        } finally {
            // 素材已经从这个方法里拿走了（从 comboBuf 摘出来了），中途抛异常就没人回收它们，
            // 这里兜一下，免得每失败一次漏三张 1440 长的位图
            for (Bitmap b : src) if (b != null && !b.isRecycled()) b.recycle();
            // 不管这次拼成没拼成（含素材不齐提前 return、存图抛异常），都得放开，否则下三张永远拼不起来
            synchronized (comboBuf) {
                comboComposing = false;
            }
        }
    }

    /** 九宫格参考线，只是辅助构图，不参与触摸 */
    public static class GridOverlay extends View {
        private final android.graphics.Paint gp = new android.graphics.Paint();
        private final android.graphics.Paint hp = new android.graphics.Paint();

        public GridOverlay(android.content.Context c) {
            super(c);
            setWillNotDraw(false);
            // 网格线压得更淡：0x55 压在亮场景上会抢构图，取景时看着像画面有污点
            gp.setColor(0x3AFFFFFF);
            gp.setStrokeWidth(1f);
            hp.setColor(0x80FFB020);
            hp.setStrokeWidth(2f);
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            int w = getWidth(), h = getHeight();
            for (int i = 1; i <= 2; i++) {
                c.drawLine(w * i / 3f, 0, w * i / 3f, h, gp);
                c.drawLine(0, h * i / 3f, w, h * i / 3f, gp);
            }
            // 中心准星：中间一段实线 + 两侧短刻线，比一根横贯的长线更像专业取景器
            c.drawLine(w * 0.32f, h / 2f, w * 0.68f, h / 2f, hp);
            float tick = Math.min(w, h) * 0.035f;
            c.drawLine(w / 2f, h / 2f - tick, w / 2f, h / 2f + tick, hp);
        }
    }

    /** 重力在屏幕法线上的占比：≈1 表示手机平放（屏幕朝上/朝下），这时方向传感器给的角度是乱的 */
    private volatile float flatZ = 0f;
    /**
     * 加速度计给出的「横握 / 竖握」：1 横、0 竖、-1 还不确定。
     * 方向传感器（OrientationEventListener）里掺了磁力计，室内钢筋/靠墙时常常把竖握报成 90°，
     * 界面就整片横躺、所有字竖着显示。重力方向不受磁场影响，拿它做硬判据。
     */
    private volatile int accelLand = -1;
    private android.hardware.SensorManager sensorMgr;
    private android.hardware.SensorEventListener accelListener;

    private void startAccelTracking() {
        if (accelListener != null || sensorMgr == null) return;
        android.hardware.Sensor acc = sensorMgr.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER);
        if (acc == null) return;
        accelListener = new android.hardware.SensorEventListener() {
            @Override public void onSensorChanged(android.hardware.SensorEvent e) {
                if (e == null || e.values == null || e.values.length < 3) return;
                float x = e.values[0], y = e.values[1], z = e.values[2];
                float m = (float) Math.sqrt(x * x + y * y + z * z);
                flatZ = m > 0.5f ? Math.abs(z) / m : 0f;
                float h = (float) Math.sqrt(x * x + y * y);
                if (h > 2f) {
                    // 横向比重：横握时 x 占大头，竖握时 y 占大头；留一段滞回，斜着拿不会来回抖
                    float r = Math.abs(x) / h;
                    if (r > 0.72f) accelLand = 1;
                    else if (r < 0.52f) accelLand = 0;
                }
            }

            @Override public void onAccuracyChanged(android.hardware.Sensor s, int a) { }
        };
        try {
            sensorMgr.registerListener(accelListener, acc, android.hardware.SensorManager.SENSOR_DELAY_NORMAL);
        } catch (Throwable ignored) {
            accelListener = null;
        }
    }

    private void stopAccelTracking() {
        if (accelListener == null || sensorMgr == null) return;
        try {
            sensorMgr.unregisterListener(accelListener);
        } catch (Throwable ignored) {
        }
        accelListener = null;
    }

    /** 只让取景框跟着手机转，界面布局保持竖屏不动 */
    private void startOrientationTracking() {
        if (orientListener != null) { orientListener.enable(); return; }
        if (sensorMgr == null) {
            sensorMgr = (android.hardware.SensorManager) getSystemService(SENSOR_SERVICE);
        }
        startAccelTracking();
        orientListener = new android.view.OrientationEventListener(this) {
            @Override public void onOrientationChanged(int deg) {
                if (deg == ORIENTATION_UNKNOWN) return;
                // 手机平放在桌面/靠水平面上拍时，方向传感器报的角度是随机的，
                // 照着转就会「明明竖着拿，界面自己转了 90°」，这里直接锁住当前朝向
                if (flatZ > 0.86f) return;
                lastDeg = deg;
                int rot = rotFromDeg();
                // 竖握就绝不转横（哪怕方向传感器说 90°）；横握才跟着转
                boolean land = accelLand != 0 && wantLandscape();
                boolean neg = land && rot == android.view.Surface.ROTATION_270;
                if (land != uiLandscape || (land && neg != uiLandNeg)) {
                    uiLandscape = land;
                    uiLandNeg = neg;
                    applyUiRotation(land, rot);
                } else if (rot != deviceRotation) {
                    applyRotation(rot);
                }
            }
        };
        orientListener.enable();
    }

    /** 横握时界面文字转 90 度，取景框内容按横屏输出；竖握还原 */
    private void applyUiRotation(boolean land, int rot) {
        boolean neg = land && rot == android.view.Surface.ROTATION_270;
        float uiAngle = land ? (neg ? -90f : 90f) : 0f;
        for (View v : rotTargets) {
            if (v == null) continue;
            v.animate().rotation(uiAngle).setDuration(160).start();
        }
        if (camOverlay != null) camOverlay.setLandscape(land, neg);
        if (photoView != null) photoView.setLandscape(land, neg);
        if (camGrid != null) camGrid.setRotation(uiAngle);
        adjustTextForLandscape(land);
        // rot 已经按实际方向算好，直接给预览用，不再二次猜测方向
        applyRotation(rot);
    }

    private boolean uiLandscape = false;
    private boolean uiLandNeg = false;
    private int lastDeg = -1;

    /** 只有拍摄页才跟着横竖转，加水印/水印编辑页固定竖屏 */
    private boolean wantLandscape() {
        if (currentPage != PAGE_CAM || lastDeg < 0) return false;
        return (lastDeg > 55 && lastDeg < 125) || (lastDeg > 235 && lastDeg < 305);
    }

    private int rotFromDeg() {
        if (lastDeg < 45 || lastDeg > 315) return android.view.Surface.ROTATION_0;
        // 系统回调里的度数是设备顺时针偏转，显示方向要反过来取
        if (lastDeg < 135) return android.view.Surface.ROTATION_270;
        if (lastDeg < 225) return android.view.Surface.ROTATION_180;
        return android.view.Surface.ROTATION_90;
    }
    private final java.util.Map<TextView, String> rotOrigText = new java.util.HashMap<>();

    /** 横握时字缩一号、按钮区加高，旋转后文字才不会被裁 */
    /** 横握时界面尺寸完全不动，只把长标签拆成两行，旋转 90° 后就不会被裁 */
    private void adjustTextForLandscape(boolean land) {
        // 左上角标题横屏拆三行（小羽/水印/相机），转 90° 后 3 列才塞得进顶栏
        // 左上角标题：横屏拆三行并把字号收小，三列才塞得进顶栏
        if (titleView != null) {
            String t = land ? "小羽\n水印\n相机" : "小羽水印\n相机";
            if (!t.equals(titleView.getText().toString())) titleView.setText(t);
            titleView.setSingleLine(false);
            titleView.setMaxLines(land ? 3 : 2);
            titleView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, land ? 8.5f : 12f);
            titleView.setLineSpacing(0f, land ? 0.80f : 0.95f);
            titleView.setGravity(Gravity.CENTER);
        }
        // 底栏三个标签横屏保持单行，字数不一样就把长的往上顶，起点才对得齐
        for (TextView tb : tabs) {
            if (tb == null) continue;
            String orig = rotOrigText.get(tb);
            if (orig == null) {
                orig = tb.getText().toString();
                rotOrigText.put(tb, orig);
            }
            if (!orig.equals(tb.getText().toString())) tb.setText(orig);
            tb.setMinLines(1);
            tb.setSingleLine(true);
            tb.setMaxLines(1);
            tb.setGravity(Gravity.CENTER);
            // 中心对齐时长出来的部分一半在上、一半在下，往上顶半个字宽就齐了
            int n = orig.replace("\n", "").length();
            int shift = land ? -((n - 2) * d(15) / 2) : 0;
            if (tb.getTag() instanceof android.animation.ObjectAnimator) {
                ((android.animation.ObjectAnimator) tb.getTag()).cancel();
            }
            android.animation.ObjectAnimator oa = android.animation.ObjectAnimator
                    .ofFloat(tb, "translationX", tb.getTranslationX(), (float) shift)
                    .setDuration(160);
            tb.setTag(oa);
            oa.start();
        }
        // 右列两个按钮：横屏时它们各自绕中心转 90°，文字变成竖排、竖向长度比按钮中心距还长，
        // 于是两列字重叠糊成一团。横屏改成左右排，两列字的横向位置分开，就不再叠着。
        if (rightCol != null && flipBtn != null && modeBtn != null) {
            if (land) {
                rightCol.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams f = new LinearLayout.LayoutParams(0, UiKit.MATCH, 1f);
                f.leftMargin = d(2);
                flipBtn.setLayoutParams(f);
                LinearLayout.LayoutParams m = new LinearLayout.LayoutParams(0, UiKit.MATCH, 1f);
                m.leftMargin = d(10);
                modeBtn.setLayoutParams(m);
                flipBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f);
                modeBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11.5f);
            } else {
                rightCol.setOrientation(LinearLayout.VERTICAL);
                flipBtn.setLayoutParams(new LinearLayout.LayoutParams(UiKit.MATCH, d(30)));
                LinearLayout.LayoutParams m = new LinearLayout.LayoutParams(UiKit.MATCH, d(28));
                m.topMargin = d(12);
                modeBtn.setLayoutParams(m);
                flipBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f);
                modeBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f);
            }
            rightCol.requestLayout();
        }
        // 横握时顶栏那句提示太长，先让位（控件还在，布局宽度不变）
        if (camHint != null) camHint.setVisibility(land ? View.INVISIBLE : View.VISIBLE);
    }

    private void applyRotation(int rot) {
        deviceRotation = rot;
        if (imageCapture != null) imageCapture.setTargetRotation(rot);
        if (previewUseCase != null) previewUseCase.setTargetRotation(rot);
        // 录像用例也要跟着转：漏了这一句，横握录完的视频还是竖的（或反过来），
        // 录的时候预览是正的，成片方向却是歪的
        if (videoCapture != null) {
            try {
                videoCapture.setTargetRotation(rot);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 取景框铺满整个可用区域：手机横拿时预览转正，界面本身不转 */
    private void updatePreviewAspect() {
        if (previewWrap == null) return;
        FrameLayout.LayoutParams cur =
                (FrameLayout.LayoutParams) previewWrap.getLayoutParams();
        if (cur.width == FrameLayout.LayoutParams.MATCH_PARENT
                && cur.height == FrameLayout.LayoutParams.MATCH_PARENT) return;
        previewWrap.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }

    /**
     * 离开拍照页就把相机放掉：预览在看不见的页面上还在持续出帧，白白耗电发热，
     * 回来后 ensureCamera 会重新绑上。
     */
    private void releaseCameraForOtherPage() {
        pendingRecStart = false;     // 权限还没回来就切走了，这个待开录请求作废
        // 长按连拍时点「加水印」切页，onHoldEnd 不会再来，连拍定时器会一直跑：
        // 每 850ms 调一次 shoot 刷屏「相机还没准备好」，顶部还挂着「连拍中…」
        stopBurstQuiet();
        boolean wasRecording = stopMotionQuiet();
        // 离开拍摄页就回到拍照模式：下次进来（不管点哪、还是重开 App）都是普通拍照
        resetVideoModeQuiet();
        if (cameraProvider == null && camera == null) return;
        torchOffQuiet();
        if (wasRecording) {
            // 刚停录像时文件尾还没写完，立刻 unbind 可能留下残缺 mp4（接着加水印就会失败）。
            // 给它 600ms 收尾，再真正解绑。
            if (pendingUnbind != null) main.removeCallbacks(pendingUnbind);
            pendingUnbind = () -> { pendingUnbind = null; unbindCameraQuiet(); };
            main.postDelayed(pendingUnbind, 600);
            return;
        }
        unbindCameraQuiet();
    }

    private void unbindCameraQuiet() {
        try {
            if (cameraProvider != null) cameraProvider.unbindAll();
        } catch (Throwable ignored) {
        }
        camera = null;
        imageCapture = null;
        previewUseCase = null;
        // 解绑过的用例不能再拿去 bind：录像用例以前留着复用，重绑时偶尔直接抛异常，
        // 连抛两次就被判成「这台设备不支持录像」。清掉，下次 startCamera 重新建一个
        videoCapture = null;
    }

    private ImageCapture imageCaptureOf(int rotation) {
        return new ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setTargetRotation(rotation)
                .build();
    }

    private void startCamera() {
        if (pendingUnbind != null) {          // 上一步的延迟解绑还没执行，先撤销
            main.removeCallbacks(pendingUnbind);
            pendingUnbind = null;
        }
        if (cameraProvider != null && camera != null) return;
        try {
            final com.google.common.util.concurrent.ListenableFuture<ProcessCameraProvider> future =
                    ProcessCameraProvider.getInstance(this);
            future.addListener(() -> {
                try {
                    cameraProvider = future.get();
                    Preview preview = new Preview.Builder()
                            .setTargetRotation(getWindowManager().getDefaultDisplay().getRotation())
                            .build();
                    previewUseCase = preview;
                    preview.setSurfaceProvider(previewView.getSurfaceProvider());
                    int rotation = getWindowManager().getDefaultDisplay().getRotation();
                    if (!videoMode) imageCapture = imageCaptureOf(rotation);
                    cameraProvider.unbindAll();
                    final androidx.camera.core.CameraSelector sel = camFront
                            ? CameraSelector.DEFAULT_FRONT_CAMERA : CameraSelector.DEFAULT_BACK_CAMERA;
                    androidx.camera.core.Camera cam;
                    if (videoMode) {
                        // 录像模式：只绑「预览 + 录像」。三路混绑时不少机型会拍照报 ERROR，
                        // 而且录像本来就不需要拍照用例，干脆按模式分开绑
                        imageCapture = null;
                        if (!motionUnsupported && videoCapture == null) {
                            videoCapture = VideoCapture.withOutput(new Recorder.Builder()
                                    .setQualitySelector(QualitySelector.from(Quality.HD,
                                            androidx.camera.video.FallbackStrategy
                                                    .lowerQualityOrHigherThan(Quality.SD)))
                                    .build());
                        }
                        if (videoCapture == null) {
                            videoMode = false;
                            if (modeBtn != null) modeBtn.setText("切换录像");
                            if (shutter != null) shutter.setRecMode(false, false);
                            // 只建一个拍照用例：以前 bind 里传的是临时 new 出来的一个，
                            // 之后又把另一个赋给 imageCapture，字段指向的用例从没绑上相机，
                            // 按快门会报「未绑定」拍不出照片
                            imageCapture = imageCaptureOf(rotation);
                            cam = cameraProvider.bindToLifecycle(MainActivity.this, sel,
                                    preview, imageCapture);
                        } else {
                            try {
                                cam = cameraProvider.bindToLifecycle(MainActivity.this, sel,
                                        preview, videoCapture);
                                videoFailCount = 0;
                            } catch (Throwable t4) {
                                cameraProvider.unbindAll();
                                videoCapture = null;
                                // 以前这里一次失败就把 motionUnsupported 永久置 true：
                                // 相机只是被别的 App 占了一下，之后每次点「切换录像」都直接退回，
                                // 用户看到的就是「录像模式怎么都切不过去」。给两次机会再判设备不支持
                                boolean giveUp = ++videoFailCount >= 2;
                                if (giveUp) motionUnsupported = true;
                                videoMode = false;
                                if (modeBtn != null) modeBtn.setText("切换录像");
                                if (shutter != null) shutter.setRecMode(false, false);
                                imageCapture = imageCaptureOf(rotation);
                                cam = cameraProvider.bindToLifecycle(MainActivity.this, sel,
                                        preview, imageCapture);
                                tip(giveUp ? "这台设备不支持录像，已退回拍照"
                                        : "录像没启动起来，再点一次「切换录像」试试");
                            }
                        }
                    } else {
                        cam = cameraProvider.bindToLifecycle(MainActivity.this, sel,
                                preview, imageCapture);
                    }
                    camera = cam;
                    camRetry = 0;
                    applyFlash();
                    // 后台把经纬度算好，快门按下时直接取，不用等定位查询
                    warmGeo();
                } catch (Throwable t) {
                    // 绑定失败要把占位的 use case 清掉，否则下次 startCamera 会以为"已经启动"直接返回
                    camera = null;
                    imageCapture = null;
                    previewUseCase = null;
                    // 录像用例也得清：它这次没绑上相机，留着下次 toggleRecord 会直接拿这个
                    // 空壳去 prepareRecording，回一句「录像启动失败」，看着就是录像功能坏了
                    videoCapture = null;
                    // 华为/小米上偶发「相机被别的程序占着」，等几百毫秒通常就好了，
                    // 自动重试两次，别让用户自己去切前后摄硬触发
                    if (camRetry++ < 2 && currentPage == PAGE_CAM) {
                        main.postDelayed(this::startCamera, 700);
                        tip("相机正忙，正在重试…");
                    } else {
                        camRetry = 0;
                        toast("相机启动失败：" + UiKit.err(t));
                    }
                }
            }, command -> runOnUiThread(command));
        } catch (Throwable t) {
            toast("相机初始化失败：" + UiKit.err(t));
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                          @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA_PERM) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startCamera();
            } else {
                toast("没有相机权限，无法拍照。可以在系统设置里打开");
            }
            refreshWeatherIfNeeded();
        } else if (requestCode == REQ_LOC) {
            refreshWeatherIfNeeded();
        } else if (requestCode == 2004) {
            // Android 7~9 存照片要写外部存储。以前这个申请压根没有回调分支：
            // 用户点了「拒绝」之后照样能拍，存盘时一路失败，界面只丢一句「保存失败」，
            // 谁也不知道是权限没给。这里如实说清原因和怎么开
            boolean ok = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (!ok) toast("没给存储权限，拍的照片存不进相册；到系统设置里打开本应用的「存储」权限再拍");
        } else if (requestCode == REQ_REC_AUDIO) {
            boolean ok = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (!ok) tip("没给麦克风权限，这段录像不带声音");
            if (pendingRecStart) {
                pendingRecStart = false;
                // 弹权限这几秒里用户可能已经切走了：那时候相机已解绑、videoCapture 是 null，
                // 直接 startRecording 只会报一句「录像启动失败」，看着像点坏了
                main.postDelayed(() -> {
                    if (currentPage != PAGE_CAM || !videoMode || videoCapture == null) {
                        tip("已经离开拍照页，录像没有开始");
                        return;
                    }
                    startRecording();
                }, 350);   // 等权限弹窗收完再开录
            }
        }
    }

    /* ======================= 自动天气 ======================= */

    private void maybeAskLocation() {
        android.content.SharedPreferences sp = getSharedPreferences("wm", MODE_PRIVATE);
        boolean fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (WeatherFetcher.hasPermission(this)) {
            // 老版本只申请过粗略定位：升级上来的人粗略已授权，但仍拿不到米级坐标，
            // 水印上的经纬度会差几百米。这里单独补问一次「精确位置」，只问一次，拒了就不再来烦
            if (fine || sp.getBoolean("askedFineLoc", false)) return;
            sp.edit().putBoolean("askedFineLoc", true).apply();
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_LOC);
            return;
        }
        if (sp.getBoolean("askedLoc", false)) return;
        sp.edit().putBoolean("askedLoc", true).apply();
        // 以前只申请粗略定位，水印上的经纬度却印到小数点后 5 位（约 1 米）：粗略定位误差几百米，
        // 拿水印去核对位置的甲方会被这个「假精度」误导。这里把精确一并申请，Android 12 起
        // 由用户在弹窗里选「精确 / 大致」，只给大致时 WeatherFetcher 会按粗精度少印几位
        requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION}, REQ_LOC);
    }

    private boolean weatherBusy = false;
    /** 同一次打开 App 里「没取到天气」的原因只说一次，别每次回到相机页都念一遍 */
    private boolean weatherErrTipped = false;

    /** 上次真的发起天气请求的时刻：强制刷新也至少隔 5 秒，免得切页/回前台连打好几次 */
    private long weatherAskMs = 0;
    /** 天气请求的兜底解锁（见 refreshWeather） */
    private Runnable weatherGuard;

    private void refreshWeatherIfNeeded() {
        refreshWeather(false);
    }

    /**
     * force=true：不看「30 分钟内查过」的节流，直接用最新的。
     * 重新打开 App、从别的应用回到前台、以及用户改完水印点「完成」走的都是强制刷新——
     * 现场温度一上午能差好几度，按半小时的节流挂着一个旧天气，印到照片上就是错的。
     * 用户自己手填的天气仍然不覆盖（和上次自动值不一样就不动）。
     */
    private void refreshWeather(boolean force) {
        if (weatherBusy) return;
        if (!WeatherFetcher.hasPermission(this)) return;
        if (!force && WeatherFetcher.fresh(this)) return;
        long nowMs = System.currentTimeMillis();
        if (nowMs - weatherAskMs < 5000) return;
        String cur = cfg.weather == null ? "" : cfg.weather;
        // 用户自己敲的天气不覆盖；用户主动清空的（编辑页把天气删成空、或「恢复默认」）
        // 也不自动填回来——不然改个别的水印信息，天气栏又被塞满，等于删不掉
        if (!cur.isEmpty() && !cur.equals(WeatherFetcher.lastAuto(this))) return;
        if (cur.isEmpty() && WeatherFetcher.isOff(this)) return;
        weatherAskMs = nowMs;
        weatherBusy = true;
        // 兜底：请求线程被系统掐掉、回调迟迟不到时，weatherBusy 会一直锁在 true，
        // 之后无论是回前台还是手动点刷新都不再取天气，水印上就一直挂着旧温度。
        // 20 秒还没回调就把锁放开（正常请求最长 8+8 秒超时）
        if (weatherGuard != null) main.removeCallbacks(weatherGuard);
        weatherGuard = () -> { weatherGuard = null; weatherBusy = false; };
        main.postDelayed(weatherGuard, 20000);
        WeatherFetcher.fetch(this, (text, ok) -> {
            if (weatherGuard != null) {
                main.removeCallbacks(weatherGuard);
                weatherGuard = null;
            }
            weatherBusy = false;
            if (ok && text != null && !text.isEmpty()) {
                // 用户在这几秒里手填过，就别覆盖他刚改的内容
                String now = cfg.weather == null ? "" : cfg.weather;
                if (!now.isEmpty() && !now.equals(cur)) { weatherBusy = false; return; }
                cfg.weather = text;
                cfg.save(this);
                WeatherFetcher.markFetched(this);
                WeatherFetcher.markAuto(this, text);
                weatherErrTipped = false;
                camOverlay.invalidate();
                photoView.invalidate();
            } else if (cur.isEmpty() && !weatherErrTipped) {
                // 天气栏空着、这次又没取到：把原因说出来（权限没开 / 网络不通 / 取不到位置），
                // 不然水印上一直没天气，用户还以为是软件坏了
                weatherErrTipped = true;
                String why = WeatherFetcher.lastError();
                tip(why.isEmpty() ? "这次没取到天气，可以在编辑页手动填" : "没取到天气：" + why);
            }
        });
    }

    private void exportStyles() {
        final String name = "水印样式包_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .format(new Date()) + ".zip";
        // 先在主线程拍一份配置快照：打包在后台跑的时候用户可能正在编辑页拖栏目，
        // 后台线程直接读 cfg.rows 会一边遍历一边被改
        final WmConfig snap = cfg.copy();
        io.execute(() -> {
            // 打包（全部样式 + 当前设置 + logo + 说明）搬进后台，别在主线程点一下卡半拍
            byte[] data = null;
            try {
                data = StylePack.build(this, snap);
            } catch (Throwable ignored) {
            }
            String path = null;
            try {
                if (data == null) throw new Exception("打包失败");
                if (Build.VERSION.SDK_INT >= 29) {
                    android.content.ContentValues v = new android.content.ContentValues();
                    v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
                    v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/zip");
                    v.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                            android.os.Environment.DIRECTORY_DOWNLOADS + "/" + ImageSaver.ALBUM);
                    // 先挂 IS_PENDING 再写：不挂的话这条记录一 insert 就对别的应用可见，
                    // 「文件管理/下载」里会闪一个 0 字节的 zip；写到一半进程被杀还会留下空记录
                    v.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1);
                    Uri u = getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (u == null) throw new Exception("写入失败");
                    try (java.io.OutputStream os = getContentResolver().openOutputStream(u)) {
                        if (os == null) throw new Exception("写入失败");
                        os.write(data);
                        os.flush();
                    } catch (Throwable t) {
                        // 写失败把这条下载记录删掉，别在「下载/小羽水印相机」里留个 0 字节的 zip，
                        // 用户点开是空的还以为是导出好的设置文件
                        try { getContentResolver().delete(u, null, null); } catch (Throwable ignored) { }
                        throw t;
                    }
                    // 写完才把 IS_PENDING 清掉，别的应用这时才看得到这个 zip
                    try {
                        android.content.ContentValues done = new android.content.ContentValues();
                        done.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0);
                        getContentResolver().update(u, done, null, null);
                    } catch (Throwable ignored) {
                    }
                    path = "下载/" + ImageSaver.ALBUM + "/" + name;
                } else {
                    File dir = new File(android.os.Environment.getExternalStoragePublicDirectory(
                            android.os.Environment.DIRECTORY_DOWNLOADS), ImageSaver.ALBUM);
                    dir.mkdirs();
                    File f = new File(dir, name);
                    try (java.io.FileOutputStream fos = new java.io.FileOutputStream(f)) {
                        fos.write(data);
                        fos.flush();
                    } catch (Throwable t) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                        throw t;
                    }
                    path = f.getAbsolutePath();
                }
            } catch (Throwable e) {
                path = null;
            }
            final String p2 = path;
            main.post(() -> toast(p2 == null
                    ? "打包失败：检查一下存储权限和空间"
                    : "已导出样式包（含样式与 logo）：" + p2 + "，发给同事让他导入就行"));
        });
    }

    private void importStyles(final Uri uri) {
        io.execute(() -> {
            byte[] data = null;
            String readErr = null;
            try {
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new java.io.IOException("导入文件打不开");
                    byte[] buf = new byte[4096];
                    int n;
                    // 上限 8MB：选择器是「任意文件」，误选一部视频或整包工程资料会把
                    // 整个文件读进内存，低端机直接 OOM 闪退。样式包正常只有几十 KB
                    while ((n = in.read(buf)) > 0) {
                        bo.write(buf, 0, n);
                        if (bo.size() > 8 * 1024 * 1024) throw new java.io.IOException("文件太大，不是水印样式包");
                    }
                }
                data = bo.toByteArray();
            } catch (Throwable t) {
                // 读失败的原因（文件太大、打不开）要带回主线程说给用户，
                // 一律吞掉只会弹一句「不是水印设置备份」，用户不知道该换文件还是该给权限
                readErr = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            }
            // 两种都收：新的 zip 样式包，和以前导出的单个 .json（魔数判断，不看后缀）
            String text = null;
            byte[] logoBytes = null;
            String packErr = data == null ? readErr : null;
            if (data != null && StylePack.isZip(data)) {
                StylePack.R r = StylePack.unpack(data);
                text = r.json;
                logoBytes = r.logo;
                packErr = r.err;
            } else if (data != null) {
                try {
                    text = new String(data, "UTF-8");
                } catch (Throwable ignored) {
                }
            }
            final String t = text;
            final byte[] lg = logoBytes;
            final String pe = packErr;
            // 读文件放后台，但「套到 cfg 上」必须回主线程：cfg 是取景框、加水印页共用的同一个对象，
            // 后台线程在改 rows/项目名时主线程正在按它画面，轻则一帧画出半旧半新，重则遍历 rows 时被改崩
            main.post(() -> {
                if (t == null) {
                    toast(pe != null && !pe.isEmpty() ? "样式包打不开：" + pe : "这个文件不是水印设置备份");
                    return;
                }
                applyImportedStyles(t);
                applyPackedLogo(lg);
            });
        });
    }

    /** 样式包里的 logo：导入方没设过自定义 logo 才套；已经有自己的就不动（别把人家的图顶掉） */
    private void applyPackedLogo(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return;
        boolean hasOwn = new File(getFilesDir(), "logo_custom.png").exists();
        if (hasOwn) return;
        io.execute(() -> {
            boolean ok = LogoStore.saveCustomBytes(this, bytes);
            main.post(() -> {
                if (!ok || isFinishing() || isDestroyed()) return;
                logo = LogoStore.load(this);
                if (camOverlay != null) {
                    camOverlay.logo = logo;
                    camOverlay.invalidate();
                }
                if (photoView != null) {
                    photoView.logo = logo;
                    photoView.invalidate();
                }
                if (editPageView != null) editPageView.rebuildList();
                toast("样式包里带的 logo 也一起装上了");
            });
        });
    }

    private void applyImportedStyles(String t) {
        if (isFinishing() || isDestroyed()) return;
        final int[] r = t == null ? new int[]{-1, 0} : WmStyleStore.importText(this, t, cfg);
        if (r[0] > 0) {
            cfg.save(this);
            camOverlay.cfg = cfg;
            camOverlay.invalidate();
            if (photoView != null) {
                photoView.logo = logo;
                photoView.cfg = cfg;
                photoView.invalidate();
            }
            refreshCamHint();
            if (editPageView != null) editPageView.rebuildList();
            StringBuilder sb = new StringBuilder("已导入");
            sb.append(r[0]).append(" 套水印设置");
            if (r[1] > 0) sb.append("，").append(r[1]).append(" 套内容一致已跳过");
            if (r[1] > 0 && r[0] > 0) sb.append("；改过的同名样式已另存为「原名（导入）」");
            toast(sb.toString());
        } else if (r[0] == 0 && r[1] > 0) {
            // 拿自己的备份再导一次时每套都「内容一致」被跳过：以前这里落到最后那个分支，
            // 提示「这个文件不是水印设置备份」——文件明明是对的，用户以为备份坏了
            toast("比对完 " + r[1] + " 套水印设置，都和现有的完全一致，没有新增");
        } else if (r[0] == 0 && r[1] == 0) {
            toast("文件里没有可用的水印设置");
        } else {
            toast("这个文件不是水印设置备份");
        }
    }

    /** 崩了也留个记录，下次能捞出来看 */

    /** 加水印页预览用的校验码：和存图时同一套算法、同一张位图尺寸 */
    private void refreshPreviewVerify() {
        Bitmap b = photoView == null ? null : photoView.bmp;
        if (b == null || cfg == null) return;
        Date t = photoView.time != null ? photoView.time : new Date();
        cfg.verifyCode = verifyOf(b.getWidth(), b.getHeight(), FMT.get().format(t), cfg);
    }

    /** 相册子目录：只用项目简称，例如「3号楼2层」 */
    /** 画面尺寸 + 水印文字内容做 SHA-256，取前 8 位当校验码 */
    /** 上一次算过的原文串和它的码：加水印页拖动/改文字时每次刷新预览都要问一次，
     *  尺寸和文字没变就不该重跑一遍 SHA-256 */
    private static String vfRaw, vfCode;

    private static String verifyOf(int w, int h, String timeText, WmConfig c) {
        try {
            // 必须和 RecordStore.computeCode 逐字一致：那边空字段当空串，这边直接拼会把 null 写成 "null"，
            // 同一条记录两边算出来不同，台账就会把正常照片标成「已改动」
            // 原文一律走 RecordStore.rawText：照片上印的码、台账里的签名、台账里重算的码
            // 必须是同一串，三处各写一份迟早会漏掉某个字段（以前这里就重复拼过一遍）
            String raw = RecordStore.rawText(w, h, timeText, c.project, c.area,
                    c.content, c.problem, c.unit);
            if (vfCode != null && raw.equals(vfRaw)) return vfCode;
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(raw.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder("#");
            RecordStore.hexInto(sb, d, 4);
            vfRaw = raw;
            vfCode = sb.toString();
            return vfCode;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 台账记录共用的字段填充 */
    private static void fillRec(RecordStore.Rec r, WmConfig c, String fileName) {
        if (r == null || c == null) return;
        r.project = c.project == null ? "" : c.project;
        r.unit = c.unit == null ? "" : c.unit;
        r.area = c.area == null ? "" : c.area;
        r.content = c.content == null ? "" : c.content;
        r.problem = c.problem == null ? "" : c.problem;
        r.loc = c.loc == null ? "" : c.loc;
        r.weather = c.weather == null ? "" : c.weather;
        r.file = fileName == null ? "" : fileName;
    }

    private String subDirCache;
    private String subDirCacheKey;

    /** 提示里写的相册位置：有项目就带上项目子目录，和实际落盘位置一致 */
    private String albumPath() {
        String sub = albumSubDir();
        return sub.isEmpty() ? "小羽水印相机" : "小羽水印相机/" + sub;
    }

    private String albumSubDir() {
        String p = cfg.project == null ? "" : cfg.project;
        if (subDirCache != null && p.equals(subDirCacheKey)) return subDirCache;
        subDirCacheKey = p;
        // 生成规则统一放在 UiKit：照片和视频必须落进同一个子目录，别再各写一份
        subDirCache = UiKit.albumDirName(p, 14);
        return subDirCache;
    }


    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        int kc = e.getKeyCode();
        if ((kc == android.view.KeyEvent.KEYCODE_VOLUME_UP
                || kc == android.view.KeyEvent.KEYCODE_VOLUME_DOWN)
                && currentPage == PAGE_CAM) {
            // 只在拍照页拦截音量键：按下拍一张，抬手吃掉事件免得系统调音量
            if (e.getAction() == android.view.KeyEvent.ACTION_DOWN
                    && e.getRepeatCount() == 0 && !e.isLongPress()
                    && shutter != null && shutter.btnEnabled()) {
                shoot();
            }
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    /** 连拍：按住快门连续拍，松手停 */
    private boolean burstHeld;
    private int burstCount;
    private final Runnable burstTick = new Runnable() {
        @Override public void run() {
            if (!burstHeld) return;
            // 每次到点先复检一遍：切页签、转录像、页面在收尾这三种情况各有各的收口，
            // 但只要有一条路径漏了 stopBurstQuiet，这里就会在别的页面上继续一张张拍照、
            // 后台往相册里存。跟 startBurst 用同一套判断，条件一变就地收工不报张数
            if (currentPage != PAGE_CAM || videoMode || isFinishing() || isDestroyed()) {
                stopBurstQuiet();
                return;
            }
            if (shutter != null && shutter.btnEnabled()) shoot();
            main.postDelayed(this, 850);
        }
    };

    /** 连拍前对焦一次并锁住（30 秒不自动取消），连拍中途不再拉风箱 */
    private void lockFocusForBurst() {
        if (camera == null || previewView == null) return;
        try {
            float cx = previewView.getWidth() / 2f;
            float cy = previewView.getHeight() / 2f;
            androidx.camera.core.FocusMeteringAction a =
                    new androidx.camera.core.FocusMeteringAction.Builder(
                            previewView.getMeteringPointFactory().createPoint(cx, cy),
                            androidx.camera.core.FocusMeteringAction.FLAG_AF)
                            .setAutoCancelDuration(30, java.util.concurrent.TimeUnit.SECONDS)
                            .build();
            camera.getCameraControl().startFocusAndMetering(a);
        } catch (Throwable ignored) {
        }
    }

    private void startBurst() {
        // 按住快门的同时点了「相册/加水印」页签：页面只是隐藏不销毁，长按计时器照样到点，
        // 以前会在别的页面上开始连拍，后台一张张往相册里存
        if (currentPage != PAGE_CAM || isFinishing()) return;
        // 录像模式下长按快门根本没有「连拍」这回事：以前这里不拦，顶着「连拍中…」
        // 每 850ms 调一次 shoot()，而 shoot() 在录像模式下会转去 toggleRecord()，
        // 结果是一段段开录、停录来回切，用户想连拍却录了一堆 0.8 秒的碎视频
        if (videoMode) return;
        if (comboMode) {
            toast("拼图模式下不能连拍，先关掉「拼3」");
            return;
        }
        blurShots = 0;
        burstHeld = true;
        burstCount = 0;
        lockFocusForBurst();
        if (camHint != null) camHint.setText("连拍中…");
        main.removeCallbacks(burstTick);
        if (shutter != null && shutter.btnEnabled()) shoot();
        main.postDelayed(burstTick, 850);
    }

    /** 切页/被抢占时收掉连拍，不弹「已连拍 N 张」 */
    private void stopBurstQuiet() {
        if (!burstHeld) return;
        burstHeld = false;
        main.removeCallbacks(burstTick);
        if (camHint != null) camHint.setText(cfg.styleLabel());
        burstCount = 0;
        blurShots = 0;
        burstReportPending = false;
        main.removeCallbacks(burstReportTick);
    }

    private void stopBurst() {
        if (!burstHeld) return;
        burstHeld = false;
        main.removeCallbacks(burstTick);
        if (camHint != null) camHint.setText(cfg.styleLabel());
        // 还有照片在后台烧印/存盘：张数先不报，等最后一张落盘再报，别把 4 张报成 3 张
        if (savingCount.get() > 0) {
            burstReportPending = true;
            scheduleBurstReport();
            return;
        }
        reportBurst();
    }

    /** 等后台存盘收尾后再报连拍张数（最多等 8 秒，卡住就按当前数报） */
    private boolean burstReportPending;
    private int burstReportWaited;
    private final Runnable burstReportTick = new Runnable() {
        @Override public void run() {
            if (!burstReportPending) return;
            burstReportWaited += 300;
            if (savingCount.get() > 0 && burstReportWaited < 8000) {
                main.postDelayed(this, 300);
                return;
            }
            burstReportPending = false;
            reportBurst();
        }
    };

    private void scheduleBurstReport() {
        main.removeCallbacks(burstReportTick);
        burstReportWaited = 0;
        main.postDelayed(burstReportTick, 300);
    }

    private void reportBurst() {
        if (burstCount > 1) {
            tip("已连拍 " + burstCount + " 张"
                    + (blurShots > 0 ? "，其中 " + blurShots + " 张可能糊了" : ""));
        } else if (burstCount == 1) {
            tip("已拍 1 张" + (blurShots > 0 ? "，这张可能糊了" : ""));
        }
        blurShots = 0;
        burstCount = 0;
    }

    private void shoot() {
        // 锁定/归档的工程不许出片：挡在最前面，拍照、录像、环拍、连拍、拼图都从这一个门进来
        String block = ProjectStore.blockReason(this, cfg);
        if (!block.isEmpty()) {
            tip(block);
            // 连拍途中工程被锁定/归档（或者进页面时就锁着还长按了快门）：长按循环
            // 会每 850ms 再进来一次，提示一条条往队列里堆。一路收掉，只弹这一条
            if (burstHeld) stopBurstQuiet();
            return;
        }
        if (panoMode) {            // 音量键 / 快门点击统一走环拍的下一张
            shootPano();
            return;
        }
        if (videoMode) {           // 音量键、连拍等旁路调用也统一走录像的开关
            toggleRecord();
            return;
        }
        if (imageCapture == null) {
            tip("相机还没准备好，稍等一下");
            return;
        }
        if (savingCount.get() >= 2) {
            // 存盘要写水印 + 压缩 + 入相册，慢的时候不止半秒，别写死时间。
            // 连拍时这一条每 850ms 就弹一次，屏幕全是提示，连拍本来就按节奏丢张，不再重复报
            if (!burstHeld) tip("前两张还在存，等这一张落盘再按");
            return;
        }
        vibrateTap();
        shutter.setBtnEnabled(false);
        if (shotGuard != null) main.removeCallbacks(shotGuard);
        shotGuard = () -> {
            if (shutter != null && !shutter.btnEnabled()) {
                shutter.setBtnEnabled(true);
                tip("这次拍照没应答，快门已恢复，可以再按");
            }
        };
        main.postDelayed(shotGuard, 6000);
        // 拍前取坐标：用后台预热好的文本，快门不再等 LocationManager 挨个查 provider
        String g = WeatherFetcher.geoTextCached();
        if (g.isEmpty()) {
            // 预热还没好时不要在主线程去查定位：地理编码和 provider 逐个查询能把
            // 快门按下去的响应拖到几百毫秒甚至更久。同一工地坐标差别很小，
            // 这里沿用上一张的坐标，后台预热好之后下一张自然就是新的。
            if (cfg.hasRow(WmConfig.ID_LOC) && !cfg.loc.isEmpty()) g = cfg.loc;
        }
        if (!g.isEmpty() && cfg.hasRow(WmConfig.ID_LOC) && !g.equals(cfg.loc)) {
            // 每拍一张都把整份配置（含十来个字段和 rows 数组）序列化写一遍盘，
            // 坐标没变就没必要写；变了也最多 10 秒落盘一次，连拍时省下这些主线程活
            cfg.loc = g;
            long nowMs = System.currentTimeMillis();
            if (nowMs - lastLocSaveMs > 10000L) {
                lastLocSaveMs = nowMs;
                cfg.save(this);
            }
            if (camOverlay != null) camOverlay.invalidate();
        }
        final File f = new File(getCacheDir(), "shot_" + System.currentTimeMillis() + ".jpg");
        // 这一张按下去时到底在不在连拍里：出片是异步的，等存盘回调回来可能已经松手了，
        // 以前回调里现读 burstHeld，松手后最后一张会走「单拍」分支——既不计张数，
        // 又在「已连拍 N 张」之后补一句「已保存 · 相册」。
        final boolean shotInBurst = burstHeld;
        ImageCapture.OutputFileOptions opts =
                new ImageCapture.OutputFileOptions.Builder(f).build();
        warmGeo();   // 拍完就预热下张要用的坐标
        // 快门放开后相机可能正好被解绑/被别的页面抢走，takePicture 会直接抛出来
        //（Camera is not bound / RejectedExecutionException），主线程上抛就是闪退；
        // 这里兜住，把快门恢复、临时文件删掉，只提示这一下没拍成
        try {
        imageCapture.takePicture(opts, io, new ImageCapture.OnImageSavedCallback() {
            @Override
            public void onImageSaved(@NonNull ImageCapture.OutputFileResults outputFileResults) {
                if (shotGuard != null) main.removeCallbacks(shotGuard);
                // 相机已经把这张写进临时文件，快门立刻放开：后面的烧印和存盘在后台排队，
                // 不再因为"保存慢"把连拍节流掉
                main.post(() -> {
                    if (shutter != null) shutter.setBtnEnabled(true);
                });
                if (comboMode) {
                    // 拼图模式单独走，不动 savingCount，否则计数只增不减
                    handleComboShot(f);
                    return;
                }
                savingCount.incrementAndGet();
                // 名字由 burnAndSave 按这张图的 EXIF 拍摄时刻生成，这里不再提前造一个
                burnAndSave(f, null, true, shotInBurst);
            }

            @Override
            public void onError(@NonNull ImageCaptureException exception) {
                if (shotGuard != null) main.removeCallbacks(shotGuard);
                main.post(() -> {
                    if (shutter != null) shutter.setBtnEnabled(true);
                    // 连拍时别一句话刷十遍
                    if (!burstHeld) tip("拍照失败：" + UiKit.err(exception));
                });
            }
        });
        } catch (Throwable t) {
            if (shotGuard != null) {
                main.removeCallbacks(shotGuard);
                shotGuard = null;
            }
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            main.post(() -> {
                if (shutter != null) shutter.setBtnEnabled(true);
                tip("这次没拍成：" + UiKit.err(t));
            });
        }
    }

    /* ======================= 环拍全景 ======================= */

    /**
     * 环拍全景留痕：不进 3D 建模那条重量级路线，只做最便宜的「现场全貌」——
     * 连续按快门拍 8 张、每张之间转约 45°，按重叠 30% 横向拼接成一张长图，
     * 水印照旧烧在整张图右下角，台账里记一张（尺寸写拼接后的真实像素，校验码照旧）。
     */
    private void togglePanoMode() {
        if (panoBusy) {
            tip("上一组还在拼接，稍等一下");
            return;
        }
        if (!panoMode) {
            // 锁定/归档的工程本来就不该出片，先在这儿拦住，别让用户进环拍后一张张按快门
            // 才发现每张都只弹「已锁定」；已经在环拍中的话仍然允许关掉（下面只拦「进入」）
            String noShoot = ProjectStore.blockReason(this, cfg);
            if (!noShoot.isEmpty()) {
                tip(noShoot);
                return;
            }
            if (motionRec != null) {                // 正在录：先让用户停掉，别把录像打断
                tip("先停掉正在录的这段再环拍");
                return;
            }
            if (videoMode) {
                // 只改标志位是不够的：录像模式只绑了「预览 + 视频」，拍照用例根本没绑，
                // 进环拍后按快门只会一直提示「相机还没准备好」。这里老老实实解绑重绑一次
                resetVideoModeQuiet();
                stopBurstQuiet();
                pendingRecStart = false;
                torchOffQuiet();
                if (pendingUnbind != null) {
                    main.removeCallbacks(pendingUnbind);
                    pendingUnbind = null;
                }
                unbindCameraQuiet();
                startCamera();
            }
            // 拼图和环拍是两套缓冲：同时开着的话，拼图缓存里那几张会跟着环拍一起被忘掉，
            // 用户再按「拼3」会拿到空缓冲，干脆进来时把拼图关掉
            if (comboMode) toggleCombo();
            panoMode = true;
            clearPanoFiles();
            if (panoBtn != null) {
                panoBtn.setText("环拍 0/" + PANO_SHOTS);
                panoBtn.setTextColor(0xFF7FB4FF);
            }
            if (shutter != null) shutter.setRecMode(false, false);
            tip("环拍：连续拍 " + PANO_SHOTS + " 张，每张之间向右平移约 45°，最后自动拼成一张全景");
            return;
        }
        if (panoFiles.isEmpty()) {
            exitPanoQuiet();
            tip("已退出环拍");
            return;
        }
        final int got = panoFiles.size();
        if (got < 2) {
            // 只有 1 张拼不起来，别给一个按下去必然报错的按钮
            new android.app.AlertDialog.Builder(this)
                    .setTitle("结束这组环拍？")
                    .setMessage("只拍了 " + got + " 张，拼不成全景。退出会丢掉这 1 张。")
                    .setPositiveButton("丢掉退出", (d, w) -> {
                        exitPanoQuiet();
                        tip("已退出环拍");
                    })
                    .setNegativeButton("接着拍", null)
                    .show();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("结束这组环拍？")
                .setMessage("已经拍了 " + got + " 张：可以直接拿这几张拼成全景，"
                        + "也可以全部丢掉重来。")
                // 原来这里只有「放弃 / 继续拍」：现场只转到半圈、能拼的 5 张也得整组扔掉，
                // 想留只能硬拍满 8 张（超范围的部分画面会重复）。给了「拼这几张」的路
                .setPositiveButton("拼成 " + got + " 张全景", (d, w) -> {
                    tip("正在拼 " + got + " 张…");
                    composePanorama();
                })
                .setNeutralButton("全部丢掉", (d, w) -> {
                    exitPanoQuiet();
                    tip("已退出环拍");
                })
                .setNegativeButton("继续拍", null)
                .show();
    }

    private void exitPanoQuiet() {
        panoMode = false;
        clearPanoFiles();
        if (panoBtn != null) {
            panoBtn.setText("环拍");
            panoBtn.setTextColor(0xDDFFFFFF);
        }
    }

    private void clearPanoFiles() {
        for (File f : panoFiles) {
            try { f.delete(); } catch (Throwable ignored) { }
        }
        panoFiles.clear();
    }

    /** 环拍模式下按一次快门 = 拍这一格；到张数就自动拼接 */
    private void shootPano() {
        // 快门点击和长按分派时是「环拍模式下直接进 shootPano」，没经过 shoot()：
        // 锁定的工程以前只有 shoot() 那道门，环拍模式开着照样能拍满 8 张、拼成全景、
        // 存相册还进台账，等于锁定只锁住了一半。守卫放在 shootPano 里，两条入口都盖住。
        String block = ProjectStore.blockReason(this, cfg);
        if (!block.isEmpty()) {
            tip(block);
            return;
        }
        if (imageCapture == null) {
            tip("相机还没准备好，稍等一下");
            return;
        }
        if (panoBusy) {
            tip("上一组还在拼接，稍等一下");
            return;
        }
        if (panoFiles.size() >= PANO_SHOTS) return;
        vibrateTap();
        shutter.setBtnEnabled(false);
        if (shotGuard != null) main.removeCallbacks(shotGuard);
        shotGuard = () -> {
            if (shutter != null && !shutter.btnEnabled()) {
                shutter.setBtnEnabled(true);
                tip("这一张没应答，快门已恢复，可以再按");
            }
        };
        main.postDelayed(shotGuard, 6000);
        final File f = new File(getCacheDir(),
                "pano_" + System.currentTimeMillis() + "_" + panoFiles.size() + ".jpg");
        ImageCapture.OutputFileOptions opts =
                new ImageCapture.OutputFileOptions.Builder(f).build();
        try {
            imageCapture.takePicture(opts, io, new ImageCapture.OnImageSavedCallback() {
                @Override
                public void onImageSaved(@NonNull ImageCapture.OutputFileResults r) {
                    if (shotGuard != null) main.removeCallbacks(shotGuard);
                    main.post(() -> {
                        if (shutter != null) shutter.setBtnEnabled(true);
                        if (!panoMode) {           // 拍的过程中退出了环拍：这张当废片删掉
                            try { f.delete(); } catch (Throwable ignored) { }
                            return;
                        }
                        panoFiles.add(f);
                        int n = panoFiles.size();
                        if (panoBtn != null) panoBtn.setText("环拍 " + n + "/" + PANO_SHOTS);
                        if (n < PANO_SHOTS) {
                            tip("第 " + n + " 张已拍，" + PANO_SHOTS + " 张拍完自动拼全景；向右平移约 45° 再按");
                        } else {
                            composePanorama();
                        }
                    });
                }

                @Override
                public void onError(@NonNull ImageCaptureException e) {
                    if (shotGuard != null) main.removeCallbacks(shotGuard);
                    main.post(() -> {
                        if (shutter != null) shutter.setBtnEnabled(true);
                        try { f.delete(); } catch (Throwable ignored) { }
                        tip("这一张没拍成：" + UiKit.err(e));
                    });
                }
            });
        } catch (Throwable t) {
            if (shotGuard != null) {
                main.removeCallbacks(shotGuard);
                shotGuard = null;
            }
            try { f.delete(); } catch (Throwable ignored) { }
            main.post(() -> {
                if (shutter != null) shutter.setBtnEnabled(true);
                tip("这次没拍成：" + UiKit.err(t));
            });
        }
    }

    /**
     * 拼接：每张按同一高度摆放、水平步进 70% 幅宽（即重叠 30%），接缝处直接覆盖。
     * 单帧解码上限 1100px：8 张拼出来约 6500×800，ARGB 约 16MB，低端机也扛得住；
     * 再大就会在烧水印的 copy 那一步 OOM。
     */
    private void composePanorama() {
        final java.util.List<File> fs = new java.util.ArrayList<>(panoFiles);
        panoFiles.clear();
        panoBusy = true;
        final WmConfig snap = cfg.copy();
        final Date now = new Date();
        if (panoBtn != null) panoBtn.setText("拼接中…");
        io.execute(() -> {
            boolean ok = false;
            boolean ledgerOk = true;
            String name = null;
            String fail = null;
            Bitmap pano = null;
            Bitmap burn = null;
            final java.util.List<Bitmap> frames = new java.util.ArrayList<>();
            try {
                for (File f : fs) {
                    Bitmap b = decodeFile(f.getAbsolutePath(), 1100);
                    if (b != null) frames.add(b);
                }
                if (frames.size() < 2) {
                    fail = "环拍至少要 2 张才拼得起来，这次没拼";
                } else {
                    int h = Integer.MAX_VALUE;
                    for (Bitmap b : frames) h = Math.min(h, b.getHeight());
                    // 步进以前全按第一张的宽度算：万一个别机型的帧宽不一样（先出的一张被裁过、
                    // 或者中途切了分辨率），后面几张就会越铺越偏，最后一张直接被画布右边裁掉。
                    // 现在逐张累加自己的 70% 幅宽，画布宽度也按实际落点算，最后一张一定完整
                    float[] xs = new float[frames.size()];
                    float x = 0;
                    for (int i = 0; i < frames.size(); i++) {
                        xs[i] = x;
                        x += frames.get(i).getWidth() * 0.7f;
                    }
                    int total = (int) (xs[frames.size() - 1] + frames.get(frames.size() - 1).getWidth());
                    pano = Bitmap.createBitmap(Math.max(1, total), Math.max(1, h), Bitmap.Config.ARGB_8888);
                    Canvas cv = new Canvas(pano);
                    cv.drawColor(Color.BLACK);
                    for (int i = 0; i < frames.size(); i++) {
                        Bitmap b = frames.get(i);
                        android.graphics.Rect src = new android.graphics.Rect(0, 0, b.getWidth(),
                                Math.min(b.getHeight(), h));
                        android.graphics.RectF dst = new android.graphics.RectF(xs[i], 0,
                                xs[i] + b.getWidth(), h);
                        cv.drawBitmap(b, src, dst, null);
                    }
                    for (Bitmap b : frames) b.recycle();
                    frames.clear();

                    final String tText = FMT.get().format(now);
                    snap.verifyCode = verifyOf(pano.getWidth(), pano.getHeight(), tText, snap);
                    burn = pano.isMutable() ? pano : pano.copy(Bitmap.Config.ARGB_8888, true);
                    if (burn == null) {
                        fail = "内存不够，这组环拍没拼上";
                    } else {
                        Canvas bc = new Canvas(burn);
                        Watermark.draw(bc, burn.getWidth(), burn.getHeight(), snap,
                                LogoStore.load(this), tText);
                        name = "小羽水印_"
                                + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now) + "_全景.jpg";
                        Uri u;
                        try {
                            u = ImageSaver.saveJpegUri(this, burn, name, 94, albumSubDir());
                        } catch (Throwable th) {
                            u = null;
                            fail = "保存失败：" + (th.getMessage() == null ? "写入相册出错" : th.getMessage());
                        }
                        if (u != null) {
                            String real = ImageSaver.actualName(this, u);
                            if (real != null && !real.isEmpty()) name = real;
                            RecordStore.Rec rec = new RecordStore.Rec();
                            rec.ts = now.getTime();
                            fillRec(rec, snap, name);
                            rec.verify = snap.verifyCode;
                            rec.src = "cam";
                            rec.w = burn.getWidth();
                            rec.h = burn.getHeight();
                            ledgerOk = RecordStore.add(this, rec);
                            ok = true;
                            // 全景是缩过的拼图，拿清晰度阈值去判必然报「有点糊」，别误伤
                        }
                    }
                }
            } catch (Throwable th) {
                fail = "拼接出错：" + (th.getMessage() == null ? th.getClass().getSimpleName() : th.getMessage());
            } finally {
                for (File f : fs) {
                    try { f.delete(); } catch (Throwable ignored) { }
                }
                // 中途抛异常（比如 createBitmap 内存不够）时，已经解码出来的帧也要回收，
                // 否则这一组 8 张全挂在内存里，下一组再拼更容易直接 OOM
                for (Bitmap b : frames) {
                    if (b != null && !b.isRecycled()) b.recycle();
                }
                frames.clear();
                if (burn != null && burn != pano && !burn.isRecycled()) burn.recycle();
                if (pano != null && !pano.isRecycled()) pano.recycle();
            }
            final boolean good = ok;
            final boolean led = ledgerOk;
            final String msg = fail;
            main.post(() -> {
                panoBusy = false;
                exitPanoQuiet();
                if (shutter != null) shutter.setBtnEnabled(true);
                if (!good) {
                    tip(msg == null ? "这组环拍没拼上，再拍一次试试" : msg);
                    return;
                }
                if (!led) tip("全景已存相册，但这张没记进台账（存储空间或权限异常）");
                else tip("已拼成全景 · 相册 · " + albumPath());
                loadLatestThumb();
            });
        });
    }

    /* ======================= 给照片加水印 ======================= */

    private void pickPhoto() {
        Intent i;
        if (Build.VERSION.SDK_INT >= 33) {
            i = new Intent(MediaStore.ACTION_PICK_IMAGES);
        } else {
            i = new Intent(Intent.ACTION_GET_CONTENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
        }
        i.setType("image/*");
        try {
            startActivityForResult(i, REQ_PICK);
        } catch (Throwable t) {
            toast("打不开相册选择器：" + UiKit.err(t));
        }
    }

    /** 相册多选，一次套同一个水印批量出图 */
    private void pickPhotosForBatch() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, REQ_BATCH);
        } catch (Throwable t) {
            toast("打不开相册选择器：" + UiKit.err(t));
        }
    }

    /** 选一个视频，套当前水印重新压一版 */
    private void pickVideoForWatermark() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("video/*");
        try {
            startActivityForResult(i, REQ_VIDEO);
        } catch (Throwable t) {
            toast("打不开视频选择器：" + UiKit.err(t));
        }
    }

    /** 选相册里的视频：没有自己的临时文件，处理完什么都不删 */
    private void runVideoWatermark(final Uri uri) {
        runVideoWatermark(uri, null);
    }

    /**
     * ownSrc：这段录像自己的临时缓存文件（不是就从相册选的）。处理完就删它。
     * 原来这里读的是共享字段 motionSrcFile：停止 A 段后马上开录 B 段，A 的收尾回调晚到，
     * 读到的已经是 B 的文件，A 处理完把 B 正在写的那段删了——录到一半的片子直接废掉。
     */
    private void runVideoWatermark(final Uri uri, final File ownSrc) {
        // 锁定/归档的工程不接收新素材：视频这条也一起挡，别只挡快门
        String block = ProjectStore.blockReason(this, cfg);
        if (!block.isEmpty()) {
            toast(block);
            // 这段录像已经录完了、文件躺在缓存里：这里提前返回也得把它删掉，
            // 否则对着锁定/归档的工程每录一次就攒几十兆，一天下来缓存被塞满，
            // 而 cleanOldCache 只管 6 小时前的，当天的残片要挂很久
            if (ownSrc != null) {
                try {
                    ownSrc.delete();
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        final java.util.concurrent.atomic.AtomicBoolean cancel =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle("视频加水印")
                .setMessage("正在处理 0%")
                .setNegativeButton("取消", (d, w) -> {
                    cancel.set(true);
                    // 这一小段要等当前帧收尾才停，框又不能关：不给个反馈用户会以为按钮没反应，
                    // 反复点几下
                    toast("正在取消…，等这一段收尾就停");
                })
                .setNeutralButton("后台处理", (d, w) -> {
                    d.dismiss();
                    toast("已转入后台处理，可以切走了，回来会弹结果");
                })
                .setCancelable(false)
                .create();
        holdTaskWake("小羽水印:视频");
        showTaskTip("正在视频加水印 0%", () -> {
            if (!isFinishing() && !isDestroyed() && !dlg.isShowing()) dlg.show();
        });
        final WmConfig snap = cfg.copy();
        final File srcOfTask = ownSrc;
        final VideoWatermark.Callback cb = new VideoWatermark.Callback() {
            @Override public void onProgress(int percent, String msg) {
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    showTaskTip("正在视频加水印 " + percent + "%", () -> {
                        if (!isFinishing() && !isDestroyed() && !dlg.isShowing()) dlg.show();
                    });
                    if (dlg.isShowing()) dlg.setMessage(msg);
                });
            }

            @Override public void onDone(boolean ok, String msg, Uri out) {
                // 自己录的临时文件用完了就删，成功失败都删
                if (srcOfTask != null) {
                    try { srcOfTask.delete(); } catch (Throwable ignored) { }
                }
                main.post(() -> {
                    releaseTaskWake();
                    // 先撤框再判页面状态，否则界面已销毁时这个不可取消的进度框会留下来
                    safeDismiss(dlg);
                    if (isFinishing() || isDestroyed()) {
                        // 界面已经没了，留个记录，重建后补弹
                        pendingDoneGlobal = new String[]{ok ? "视频加水印完成" : "视频加水印失败", msg};
                        return;
                    }
                    hideTaskTip();
                    toast(msg);
                    final Uri open = ok ? out : null;
                    noticeDone(ok ? "视频加水印完成" : "视频加水印失败", msg, open == null ? null : () -> {
                        try {
                            // 老系统出的视频是 file://，直接给播放器会被系统当成越权读取，
                            // 表现就是点了「看成品」没反应。换成 FileProvider 的 content://。
                            Uri view = open;
                            if ("file".equals(open.getScheme())) {
                                view = androidx.core.content.FileProvider.getUriForFile(
                                        MainActivity.this, getPackageName() + ".fileprovider",
                                        new java.io.File(open.getPath()));
                            }
                            Intent v = new Intent(Intent.ACTION_VIEW);
                            v.setDataAndType(view, "video/mp4");
                            v.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            startActivity(v);
                        } catch (Throwable ignored) {
                        }
                    });
                });
            }
        };
        // 视频处理线程也要兜底：VideoWatermark 里万一漏了异常，
        // 回调不回来就等于 WakeLock 不释放、弹窗一直挂着
        new Thread(() -> {
            try {
                VideoWatermark.run(this, uri, snap, cancel, cb);
            } catch (Throwable t) {
                final String msg = t.getMessage();
                cb.onDone(false, "视频处理出错：" + (msg == null ? t.getClass().getSimpleName() : msg), null);
            }
        }, "video-wm").start();
    }

    /** 批量候选：选择器可以再点一次继续往里加 */
    private final java.util.ArrayList<Uri> batchPicked = new java.util.ArrayList<>();

    /** 收集这次选中的照片（多选走 clipData，单选走 data） */
    private void batchCollect(Intent data) {
        android.content.ClipData cd = data.getClipData();
        if (cd != null) {
            for (int i = 0; i < cd.getItemCount(); i++) {
                Uri u = cd.getItemAt(i).getUri();
                if (u != null && !batchPicked.contains(u)) batchPicked.add(u);
            }
        } else if (data.getData() != null && !batchPicked.contains(data.getData())) {
            batchPicked.add(data.getData());
        }
    }

    /** 选完不直接开跑：先确认张数，能继续加照片 */
    private void askBatchConfirm() {
        if (batchPicked.isEmpty()) {
            toast("没选到照片");
            return;
        }
        String block = ProjectStore.blockReason(this, cfg);
        if (!block.isEmpty()) {
            // 选好的照片别偷偷丢掉，用户解锁后再点一次还能用
            toast(block);
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("批量加水印")
                .setMessage("已选 " + batchPicked.size() + " 张，套用当前水印一起出图。\n处理时请别切到后台或锁屏。")
                .setPositiveButton("开始", (d, w) -> batchWatermark(batchPicked))
                .setNeutralButton("继续添加", (d, w) -> pickPhotosForBatch())
                .setNegativeButton("取消", (d, w) -> batchPicked.clear())
                .show();
    }

    private void batchWatermark(java.util.List<Uri> picked) {
        final java.util.ArrayList<Uri> uris = new java.util.ArrayList<>(picked);
        batchPicked.clear();
        if (uris.isEmpty()) {
            toast("没选到照片");
            return;
        }
        // 用 AtomicBoolean：boolean[] 跨线程读写没有可见性保证，取消按钮点了可能一直不停
        final java.util.concurrent.atomic.AtomicBoolean stop =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle("批量加水印")
                .setMessage("准备中…（共 " + uris.size() + " 张）")
                .setNegativeButton("取消", (d, w) -> stop.set(true))
                .setNeutralButton("后台处理", (d, w) -> {
                    d.dismiss();
                    toast("已转入后台处理，可以切走了，回来会弹结果");
                })
                .setCancelable(false)
                .create();
        holdTaskWake("小羽水印:批量");
        showTaskTip("正在批量加水印 0/" + uris.size(), () -> {
            if (!isFinishing() && !isDestroyed() && !dlg.isShowing()) dlg.show();
        });
        final java.util.List<Uri> made = new java.util.ArrayList<>();
        bulkExec.execute(() -> {
          // 批量这一步以前没有兜底：中间抛一次异常，WakeLock 就再也不释放，
          // 屏幕常亮、耗电一路走到底，提示也永远停在「正在批量加水印」。
          try {
            int ok = 0, fail = 0, ledgerFail = 0;
            for (int i = 0; i < uris.size(); i++) {
                if (stop.get()) break;
                Uri u = uris.get(i);
                Bitmap raw = decodeUri(u, photoMaxSide());
                Bitmap b = raw == null ? null : orient(raw, exifOrientation(u));
                if (b == null) {
                    // 解不出来 / 转正方向失败时，raw 可能还在：以前这里直接 continue，
                    // 前面成功解出来的那张大图就一直挂着，批量几十张下来内存顶不住
                    if (raw != null && !raw.isRecycled()) raw.recycle();
                    fail++;
                    continue;
                }
                Date d = readDateFromUri(u);
                if (d == null) d = new Date();
                String tText = FMT.get().format(d);
                WmConfig snap = cfg.copy();
                snap.verifyCode = verifyOf(b.getWidth(), b.getHeight(), tText, snap);
                Bitmap m = b.isMutable() ? b : b.copy(Bitmap.Config.ARGB_8888, true);
                if (m == null) {
                    b.recycle();
                    fail++;
                    continue;
                }
                Canvas cv = new Canvas(m);
                Watermark.draw(cv, m.getWidth(), m.getHeight(), snap, LogoStore.load(this), tText);
                String name = "小羽水印_"
                        + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(d)
                        + "_b" + (i + 1) + ".jpg";
                try {
                    Uri got = ImageSaver.saveJpegUri(this, m, name, 94, albumSubDir());
                    if (got != null) {
                        ok++;
                        made.add(got);
                        // 批量出的图以前不进台账，日报和 CSV 里就缺这几张；这里补上
                        String real = ImageSaver.actualName(this, got);
                        RecordStore.Rec rec = new RecordStore.Rec();
                        rec.ts = d.getTime();
                        fillRec(rec, snap, (real != null && !real.isEmpty()) ? real : name);
                        rec.verify = snap.verifyCode;
                        rec.src = "add";
                        rec.w = m.getWidth();
                        rec.h = m.getHeight();
                        // 图片存进相册但台账没记上：数量要报出来，不然导出 CSV/日报时凭空少几张
                        if (!RecordStore.add(this, rec)) ledgerFail++;
                    } else fail++;
                } catch (Throwable t) {
                    fail++;
                }
                if (m != b) m.recycle();
                b.recycle();
                if (raw != b && !raw.isRecycled()) raw.recycle();
                final int done = i + 1;
                final int total = uris.size();
                final int okNow = ok;
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    showTaskTip("正在批量加水印 " + done + "/" + total, () -> {
                        if (!isFinishing() && !isDestroyed() && !dlg.isShowing()) dlg.show();
                    });
                    if (dlg.isShowing()) dlg.setMessage(done + "/" + total + "  成功 " + okNow + " 张");
                });
            }
            final int o = ok, f = fail, lf = ledgerFail;
            final boolean stopped = stop.get();
            main.post(() -> {
                releaseTaskWake();
                String msg = (stopped ? ("已取消，已完成 " + o + " 张")
                        : ("批量完成：成功 " + o + " 张，失败 " + f + " 张"))
                        + (lf > 0 ? "（其中 " + lf + " 张没记进台账）" : "");
                // 先撤框再判页面状态：页面已经收掉时直接 return 会把「批量加水印」这个
                // 不可取消的框留在界面上，系统随后报 leaked window，重建后也还能看到它盖着
                safeDismiss(dlg);
                if (isFinishing() || isDestroyed()) {
                    pendingDoneGlobal = new String[]{"批量加水印", msg};
                    return;
                }
                toast(msg);
                noticeDone("批量加水印", msg, null);
                if (made.size() >= 2) askReport(new java.util.ArrayList<>(made));
            });
          } catch (Throwable t) {
            final String msg = t.getMessage();
            main.post(() -> {
                releaseTaskWake();
                safeDismiss(dlg);
                final String m = "批量处理中断：" + (msg == null ? t.getClass().getSimpleName() : msg);
                if (isFinishing() || isDestroyed()) {
                    // 页面已经没了：以前这里一声不响就 return，用户回来只看到框没了，
                    // 也不知道那批图到底出了几张
                    pendingDoneGlobal = new String[]{"批量加水印", m};
                    return;
                }
                toast(m);
            });
          }
        });
    }

    /** 批量出图完顺手问一句要不要排 PDF：不给就什么都不做 */
    private void askReport(final java.util.List<Uri> made) {
        if (isFinishing() || isDestroyed()) return;
        new android.app.AlertDialog.Builder(this)
                .setTitle("这批照片已打好水印")
                .setMessage("顺手排一份 PDF 报告？" + made.size() + " 张，带封面和每张一页。")
                .setPositiveButton("生成报告", (d, w) -> genReport(made))
                .setNegativeButton("不用", null)
                .show();
    }

    private void genReport(final java.util.List<Uri> made) {
        holdTaskWake("小羽水印:报告");
        showTaskTip("正在排 PDF 报告…", () -> { });
        final WmConfig snap = cfg.copy();
        bulkExec.execute(() -> {
            String msg;
            Uri out = null;
            try {
                PdfReport.Result r = PdfReport.generate(MainActivity.this, snap, made,
                        ReportMeta.load(MainActivity.this));
                out = r.uri;
                msg = "报告已生成：" + r.pages + " 页，在 下载/小羽水印相机";
            } catch (Throwable t) {
                msg = "生成失败：" + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
            }
            final String m = msg;
            final Uri u = out;
            main.post(() -> {
                releaseTaskWake();
                if (isFinishing() || isDestroyed()) {
                    pendingDoneGlobal = new String[]{"PDF 报告", m};
                    return;
                }
                toast(m);
                noticeDone("PDF 报告", m, null);
                if (u != null) openReport(u);
            });
        });
    }

    private void openReport(Uri u) {
        try {
            // 老系统生成出来的是 file://，直接交给别的应用看会被当成越权（FileUriExposedException），
            // 表现就是「没有能打开 PDF 的应用」。这里换成 FileProvider 的 content://。
            Uri view = u;
            if (u != null && "file".equals(u.getScheme())) {
                view = androidx.core.content.FileProvider.getUriForFile(
                        this, getPackageName() + ".fileprovider", new java.io.File(u.getPath()));
            }
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(view, "application/pdf");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            toast("没有能打开 PDF 的应用，去 下载/小羽水印相机 里找");
        }
    }

    private void pickLogo() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        // 全 App 里其它几个选择器（选照片/批量/视频/导入样式）都兜了这一手，
        // 只有换 logo 这处没兜：个别 ROM 精简掉了文件选择器，点下去直接崩
        try {
            startActivityForResult(i, REQ_LOGO);
        } catch (Throwable t) {
            toast("打不开文件选择器：" + UiKit.err(t));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            // 「继续添加」时又按了返回：手上的照片还在，把确认框叫回来
            if (requestCode == REQ_BATCH && !batchPicked.isEmpty()) askBatchConfirm();
            return;
        }
        if (requestCode == REQ_BATCH) {
            batchCollect(data);
            askBatchConfirm();
            return;
        }
        if (requestCode == REQ_VIDEO) {
            if (data.getData() != null) runVideoWatermark(data.getData());
            return;
        }
        if (data.getData() == null) return;
        final Uri uri = data.getData();
        if (requestCode == REQ_PICK) {
            lastPhotoUri = uri;
            loadPhotoForAdd(uri);
        } else if (requestCode == REQ_STYLE_IMPORT) {
            if (uri != null) importStyles(uri);
        } else if (requestCode == REQ_LOGO) {
            io.execute(() -> {
                Bitmap bmp = decodeUri(uri, 512);
                if (bmp == null) {
                    main.post(() -> toast("这张图读不出来，换一张试试"));
                    return;
                }
                // saveCustom 失败（写盘满 / 改名失败）以前也照样提示「已更新」，
                // 用户看着提示却还是旧 logo。返回值要判，临时位图也要回收
                boolean ok = LogoStore.saveCustom(this, bmp);
                bmp.recycle();
                main.post(() -> {
                    if (!ok) {
                        toast("logo 保存失败，再试一次或换张小一点的图");
                        return;
                    }
                    logo = LogoStore.load(this);
                    camOverlay.logo = logo;
                    camOverlay.invalidate();
                    photoView.logo = logo;
                    photoView.invalidate();
                    if (editPageView != null) editPageView.rebuildList();
                    toast("logo 已更新");
                });
            });
        }
    }

    private void saveWatermarkedPhoto() {
        final Bitmap src = photoView.bmp;
        if (src == null || src.isRecycled()) {
            toast("先选一张照片");
            return;
        }
        String block = ProjectStore.blockReason(this, cfg);
        if (!block.isEmpty()) {
            // 放在 CAS 之前：被挡下来的这次不能把 addSaving 置上，否则之后每点都提示「上一张还在保存」
            toast(block);
            return;
        }
        if (!addSaving.compareAndSet(false, true)) {
            toast("上一张还在保存，等它落盘再点");
            return;
        }
        final Date t = photoView.time != null ? photoView.time : new Date();
        // 文件名跟着水印上的时间走，改了时间相册里排序才对得上
        String name = "小羽水印_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(t) + ".jpg";
        toast("正在保存…");
        final WmConfig snap = cfg.copy();
        final Bitmap LogoS = LogoStore.load(this);
        // 标注和视图尺寸都在主线程这里先拍一份快照：
        // 后台线程去读 photoView.getWidth()/visibleImageRect() 是跨线程读 View 状态，
        // 用户这时还在画（pts 还在往 live 列表里 append），后台把 live 列表拿去遍历，
        // 轻则这一笔没烧上，重则并发修改把保存线程抛死、这张照片永远存不下来
        final java.util.List<DrawLayer.Stroke> inkSnap = drawLayer.snapshot();
        final android.graphics.RectF irSnap = photoView.visibleImageRect();
        final int vwSnap = photoView.getWidth(), vhSnap = photoView.getHeight();
        io.execute(() -> {
          // 这一段以前没有兜底：选图后位图被回收、EXIF 写失败、相册插不进去，
          // 异常都会被线程池吞掉，界面上只剩一句「正在保存…」，永远不结束
          Uri savedUri = null;
          try {
            Bitmap mutable = src.copy(Bitmap.Config.ARGB_8888, true);
            if (mutable == null) {
                // 这里提前 return 会跳过下面的 finally，addSaving 一直停在 true：
                // 之后每次点「保存到相册」都提示「上一张还在保存」，只能重启应用
                addSaving.set(false);
                main.post(() -> toast("这张图太大，内存不够，保存失败"));
                return;
            }
            final int ow = mutable.getWidth(), oh = mutable.getHeight();
            snap.verifyCode = verifyOf(ow, oh, FMT.get().format(t), snap);
            Canvas cv = new Canvas(mutable);
            // 先把标注烧上去，再压水印，水印始终清楚
            if (!inkSnap.isEmpty()) {
                DrawLayer.burn(cv, inkSnap, irSnap, mutable.getWidth(), mutable.getHeight(),
                        vwSnap, vhSnap);
            }
            Watermark.draw(cv, mutable.getWidth(), mutable.getHeight(), snap, LogoS, FMT.get().format(t));
            boolean ok = false;
            boolean ledgerOk = true;
            // saveJpegUri 返回 null 但不抛异常时（系统不让写、相册插不进去），
            // 以前这里既没有成功提示也没有失败提示，界面停在「正在保存…」，用户以为存上了。
            // 记一下是否已经弹过失败原因，最后没成功又没弹过就补一句。
            boolean errToast = false;
            try {
                savedUri = ImageSaver.saveJpegUri(this, mutable, name, 94, albumSubDir());
                ok = savedUri != null;
            } catch (Throwable e) {
                errToast = true;
                final String msg = e.getMessage();
                main.post(() -> toast("保存失败：" + (msg == null ? "写入相册出错" : msg)));
            } finally {
                mutable.recycle();
            }
            if (ok) {
                String tmpName = name;
                String real = ImageSaver.actualName(this, savedUri);
                if (real != null && !real.isEmpty()) tmpName = real;
                RecordStore.Rec rec = new RecordStore.Rec();
                rec.ts = t.getTime();
                fillRec(rec, snap, tmpName);
                rec.verify = snap.verifyCode;
                rec.src = "add";
                rec.w = ow;
                rec.h = oh;
                // 台账写失败不能不出声：照片已经进了相册，用户以为台账也记上了，
                // 到导出 CSV / 生成日报时才发现这张没人认领
                ledgerOk = RecordStore.add(this, rec);
            }
            final boolean success = ok;
            final boolean shown = errToast;
            final boolean ledOk = ledgerOk;
            main.post(() -> {
                if (success) {
                    // 这里是「相册照片加水印」，不是连拍的一张，别记进连拍张数
                    if (!ledOk) toast("照片已存相册，但没记进台账（存储空间或权限异常）");
                    else toast("已保存到相册 · " + albumPath());
                    loadLatestThumb();
                } else if (!shown) {
                    toast("这张没存上，再点一次保存试试");
                }
            });
          } catch (Throwable err) {
            final String msg = err.getMessage();
            main.post(() -> toast("保存失败：" + (msg == null ? err.getClass().getSimpleName() : msg)));
          } finally {
            // 无论成功失败都要放开，否则一次失败之后「保存到相册」永远提示上一张还在存
            addSaving.set(false);
          }
        });
    }

    /* ======================= 拍照后合成 ======================= */

    private void burnAndSave(File srcFile, String outName, boolean fromCamera, boolean burstShot) {
        io.execute(() -> {
            // 整段兜底：这里任何一步抛了（解码、画水印、写相册、写台账），
            // 以前线程池会把异常悄悄吞掉，而 savingCount 不归零 ——
            // 名额一直被占着，此后每次按快门都提示「前两张还在存」，只能重启
            try {
            Bitmap bmp = decodeFile(srcFile.getAbsolutePath(), photoMaxSide());
            if (bmp == null) {
                //noinspection ResultOfMethodCallIgnored
                srcFile.delete();
                main.post(() -> {
                    shutter.setBtnEnabled(true);
                    tip("照片读取失败");
                });
                return;
            }
            Bitmap rotated = orient(bmp, exifOrientation(srcFile.getAbsolutePath()));
            Date shotDate = readDate(srcFile.getAbsolutePath());
            if (shotDate == null) shotDate = new Date();
            // 文件名跟着这张照片自己的拍摄时刻（EXIF），而不是回调那一刻。
            // 连拍时回调会晚 100~300ms 甚至更多，原来文件名会逐张往后漂，
            // 相册排序、台账时间、水印时间三者就对不上。
            final String stamp = "小羽水印_"
                    + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(shotDate) + ".jpg";
            String saveName = fromCamera || outName == null ? stamp : outName;
            Uri camSavedUri = null;

            final WmConfig snap = cfg.copy();
            String tText = FMT.get().format(shotDate);
            final int pw = rotated.getWidth(), ph = rotated.getHeight();
            snap.verifyCode = verifyOf(pw, ph, tText, snap);
            Bitmap mutable = rotated.isMutable() ? rotated
                    : rotated.copy(Bitmap.Config.ARGB_8888, true);
            boolean ok = false;
            boolean errTip = false;
            String warn = null;
            if (mutable == null) {
                // copy 失败基本就是内存不够，以前这条静默 return，用户以为拍上了
                if (rotated != null && !rotated.isRecycled()) rotated.recycle();
                main.post(() -> {
                    if (shutter != null) shutter.setBtnEnabled(true);
                    tip("内存不够，这张没存上，再拍一次试试");
                });
                return;
            }
            if (mutable != null) {
                warn = ShotCheck.check(mutable);
                Canvas cv = new Canvas(mutable);
                Watermark.draw(cv, mutable.getWidth(), mutable.getHeight(), snap,
                        LogoStore.load(this), tText);
                try {
                    camSavedUri = ImageSaver.saveJpegUri(this, mutable, saveName, 94, albumSubDir());
                    ok = camSavedUri != null;
                } catch (Throwable t) {
                    errTip = true;
                    final String msg = t.getMessage();
                    main.post(() -> toast("保存失败：" + (msg == null ? "写入相册出错" : msg)));
                }
                mutable.recycle();
            }
            if (rotated != null && !rotated.isRecycled()) rotated.recycle();
            //noinspection ResultOfMethodCallIgnored
            srcFile.delete();

            boolean ledgerOk = true;
            if (ok) {
                String real = ImageSaver.actualName(this, camSavedUri);
                if (real != null && !real.isEmpty()) saveName = real;
                RecordStore.Rec rec = new RecordStore.Rec();
                rec.ts = shotDate.getTime();
                fillRec(rec, snap, saveName);
                rec.verify = snap.verifyCode;
                rec.src = "cam";
                rec.w = pw;
                rec.h = ph;
                // 台账写失败时照片已经在相册里了：以前一声不响，用户以为台账也记上了，
                // 到导出 CSV / 生成日报时才发现这张照片没人认领
                ledgerOk = RecordStore.add(this, rec);
            }

            final boolean success = ok;
            final boolean showedErr = errTip;
            final boolean led = ledgerOk;
            final String warnMsg = warn;
            main.post(() -> {
                if (shutter != null) shutter.setBtnEnabled(true);
                // saveJpegUri 返回空但没抛异常时，以前界面一声不响，用户以为拍上了
                if (!success && !showedErr) tip("这张没存上，再拍一次试试");
                if (success) {
                    // 连拍时每张都弹一句就看不见画面了，等松手统一报张数。
                    // 张数就在这里数：以前只有「相册加水印」那条路在数，按住快门连拍完
                    // 松手时 burstCount 一直是 0，连「已连拍 N 张」都不弹。
                    if (!burstShot) {
                        if (warnMsg != null) tip(warnMsg);
                        else if (!led) tip("照片已存相册，但这张没记进台账（存储空间或权限异常）");
                        else tip("已保存 · 相册 · " + albumPath());
                    } else {
                        burstCount++;
                        if (warnMsg != null) blurShots++;
                        // 松手时最后那张还没落盘：这时已经报过张数了，补一张就得再报一次，
                        // 不然用户数着拍了 4 张，提示只说 3 张
                        if (burstReportPending) scheduleBurstReport();
                    }
                    loadLatestThumb();
                }
            });
            } catch (Throwable t) {
                try { srcFile.delete(); } catch (Throwable ignored) { }
                final String msg = t.getMessage();
                main.post(() -> {
                    if (shutter != null) shutter.setBtnEnabled(true);
                    tip("这张没存上：" + (msg == null ? t.getClass().getSimpleName() : msg));
                });
            } finally {
                savingCount.decrementAndGet();
            }
        });
    }

    /* ======================= 图片工具 ======================= */

    /** EXIF 原始方向值 1~8，没读到按 1（正常） */
    private static int exifOrientation(String path) {
        try {
            androidx.exifinterface.media.ExifInterface ex = new androidx.exifinterface.media.ExifInterface(new java.io.File(path));
            int o = ex.getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                    androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL);
            return o < 1 || o > 8 ? 1 : o;
        } catch (Throwable ignored) {
        }
        return 1;
    }

    /** 相册 uri 的方向值 */
    private int exifOrientation(Uri uri) {
        java.io.InputStream in = null;
        try {
            in = getContentResolver().openInputStream(uri);
            if (in == null) return 1;
            androidx.exifinterface.media.ExifInterface ex = new androidx.exifinterface.media.ExifInterface(in);
            int o = ex.getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                    androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL);
            return o < 1 || o > 8 ? 1 : o;
        } catch (Throwable ignored) {
            return 1;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
        }
    }

    /**
     * 按 EXIF 方向把位图摆正，旋转和镜像一起处理。
     * 旧版只认 90/180/270，遇到手机前置竖拍写的镜像标记会左右翻。
     */
    private static Bitmap orient(Bitmap bmp, int o) {
        if (bmp == null || o == 1) return bmp;
        Matrix m = new Matrix();
        switch (o) {
            case 2: m.setScale(-1, 1); break;            // 水平镜像
            case 3: m.setRotate(180); break;
            case 4: m.setScale(1, -1); break;            // 垂直镜像
            case 5: m.setRotate(90); m.postScale(-1, 1); break;   // 转置
            case 6: m.setRotate(90); break;
            case 7: m.setRotate(-90); m.postScale(-1, 1); break;  // 反转置
            case 8: m.setRotate(-90); break;
            default: return bmp;
        }
        try {
            Bitmap out = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (out == bmp) return out;
            bmp.recycle();
            return out;
        } catch (Throwable t) {
            return bmp;
        }
    }

    /** 文件名里的时间戳「小羽水印_20261212_083506.jpg」——自家出图时它就是水印挂的那个时间 */
    private static final java.util.regex.Pattern NAME_TIME =
            java.util.regex.Pattern.compile("(\\d{8})_(\\d{6})");

    /** EXIF 里的时间只有「yyyy:MM:dd HH:mm:ss」这一种写对了才认，其它写法一律当没读到，
     *  免得宽松解析把脏字符串的前半截当成日期（以前这里 lenient，脏值能被解析成完全错的一天） */
    private static Date parseExifTime(String s) {
        if (s == null) return null;
        s = s.trim();
        if (s.length() < 10) return null;
        String[] pats = {
                "yyyy:MM:dd HH:mm:ss",
                "yyyy:MM:dd HH:mm",
                "yyyy-MM-dd'T'HH:mm:ss",
                "yyyy-MM-dd HH:mm:ss",
        };
        for (String pat : pats) {
            try {
                SimpleDateFormat f = new SimpleDateFormat(pat, Locale.US);
                f.setLenient(false);
                Date d = f.parse(s);
                if (d != null) {
                    // 四个 pattern 都是「年在前」，直接切前四位，别再 new 一个
                    // SimpleDateFormat 只为取年：日报/影像册一次排几十上百张照片，
                    // 旧写法一张最多造 8 个 SDF，低端机上排版能卡半秒
                    int y = Integer.parseInt(s.substring(0, 4));
                    if (y < 1990 || y > 2100) continue;
                    return d;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 从文件/相册名字里取时间。自家照片的文件名就是拍摄时刻，比可能被别的应用改坏的 EXIF 更可信 */
    private static Date timeFromName(String name) {
        if (name == null || name.isEmpty()) return null;
        java.util.regex.Matcher m = NAME_TIME.matcher(name);
        if (!m.find()) return null;
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);
            f.setLenient(false);
            Date d = f.parse(m.group(1) + "_" + m.group(2));
            if (d != null) {
                // 文件名里的 8 位就是 yyyyMMdd，年取前四位就够，不用再排一次 SDF
                int y = Integer.parseInt(m.group(1).substring(0, 4));
                if (y >= 1990 && y <= 2100) return d;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** EXIF 三个时间字段依次看，ORIGINAL 缺失时不少机型只写 DATETIME */
    private static Date exifTime(androidx.exifinterface.media.ExifInterface ex) {
        String[] tags = {
                androidx.exifinterface.media.ExifInterface.TAG_DATETIME_ORIGINAL,
                androidx.exifinterface.media.ExifInterface.TAG_DATETIME,
                androidx.exifinterface.media.ExifInterface.TAG_DATETIME_DIGITIZED,
        };
        for (String tag : tags) {
            try {
                Date d = parseExifTime(ex.getAttribute(tag));
                if (d != null) return d;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Date readDate(String path) {
        try {
            androidx.exifinterface.media.ExifInterface ex =
                    new androidx.exifinterface.media.ExifInterface(new java.io.File(path));
            Date d = exifTime(ex);
            if (d != null) return d;
        } catch (Throwable ignored) {
        }
        // 临时文件名里没有时间戳，这里只能让调用方退回「当下」
        return timeFromName(new java.io.File(path).getName());
    }

    /**
     * 取这张照片该印在水印上的时间。顺序是：
     * ① 文件名里的时间戳（自家出的图，最准）→ ② EXIF 的 ORIGINAL/DATETIME/DIGITIZED
     * → ③ 相册记录的拍摄时间 DATE_TAKEN → ④ 相册入库时间 DATE_ADDED → ⑤ 当下。
     * 以前只认 EXIF 的 ORIGINAL 一项：被别的应用改过 EXIF、或者干脆没写 ORIGINAL 的照片，
     * 就会掉到最后那一步，看着像"时间自己跳了"。
     */
    private Date readDateFromUri(Uri uri) {
        String name = null;
        Date taken = null, added = null;
        try (android.database.Cursor c = getContentResolver().query(uri, new String[]{
                android.provider.MediaStore.Images.Media.DISPLAY_NAME,
                android.provider.MediaStore.Images.Media.DATE_TAKEN,
                android.provider.MediaStore.Images.Media.DATE_ADDED}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
                long t = c.getLong(1);
                if (t > 0) taken = new Date(t);
                long a = c.getLong(2);
                if (a > 0) added = new Date(a * 1000L);
            }
        } catch (Throwable ignored) {
        }
        Date byName = timeFromName(name);
        if (byName == null) {
            try {
                Uri u = uri;
                if (u != null) byName = timeFromName(u.getLastPathSegment());
            } catch (Throwable ignored) {
            }
        }
        // 文件名里的时间只对「自家出的图」可信：那串本来就是水印挂的时间。
        // 相册里别的 App 存的图（相机、截图、微信中转）也可能叫 xxx_yyyyMMdd_HHmmss，
        // 名字和真实拍摄时间并不一致，先按文件名认会把水印日期写错
        boolean ownName = name != null && name.startsWith("小羽水印_");
        if (ownName && byName != null) return byName;
        // try-with-resources：ExifInterface 解析中途抛异常时旧写法不会关流，
        // 反复选图能攒出几十个没关的 fd，最后 openInputStream 直接返回 null
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            if (is != null) {
                androidx.exifinterface.media.ExifInterface ex =
                        new androidx.exifinterface.media.ExifInterface(is);
                Date d = exifTime(ex);
                if (d != null) return d;
            }
        } catch (Throwable ignored) {
        }
        // EXIF 和 MediaStore 的拍摄时间都没有，才退回去看文件名（外部文件也可能是数字时间命名）
        if (taken != null) return taken;
        if (byName != null) return byName;
        if (added != null) return added;
        return null;
    }

    /**
     * 处理大图的长边上限。这版解码到 2560 时，一张图约 20MB，画水印前后同时存在两三份，
     * 小内存机型容易被打爆；按堆大小降档，视觉上几乎看不出差别。
     */
    private int maxSideCache;

    private int photoMaxSide() {
        if (maxSideCache > 0) return maxSideCache;
        long heapMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L);
        maxSideCache = heapMb >= 256 ? 2560 : (heapMb >= 160 ? 2048 : 1600);
        return maxSideCache;
    }

    private static Bitmap decodeFile(String path, int maxSide) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        int sample = 1;
        int bigger = Math.max(o.outWidth, o.outHeight);
        while (bigger / sample > maxSide) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
        try {
            return BitmapFactory.decodeFile(path, o2);
        } catch (Throwable t) {
            return null;
        }
    }

    private Bitmap decodeUri(Uri uri, int maxSide) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream is = getContentResolver().openInputStream(uri)) {
                if (is == null) return null;
                BitmapFactory.decodeStream(is, null, bounds);
            }

            int sample = 1;
            int bigger = Math.max(bounds.outWidth, bounds.outHeight);
            while (bigger / sample > maxSide) sample *= 2;

            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp;
            // 解码抛异常时也要关流，否则每失败一次就漏一个 fd
            try (InputStream is2 = getContentResolver().openInputStream(uri)) {
                if (is2 == null) return null;
                bmp = BitmapFactory.decodeStream(is2, null, o2);
            }

            // 方向统一交给调用方的 orient(exifOrientation(uri)) 处理：
            // 这里再转一遍会和它叠加，竖拍照片被转两次（90° 变 180°），镜像方向也漏处理
            return bmp;
        } catch (Throwable t) {
            return null;
        }
    }

    /* ======================= 自动更新 ======================= */

    /** 启动时在后台查一次版本；12 小时内查过的就跳过，别让每次冷启动都去挨个撞 6 个源 */
    private void checkUpdateOnLaunch() {
        android.content.SharedPreferences up = getSharedPreferences("update", MODE_PRIVATE);
        long last = up.getLong("lastCheck", 0);
        if (System.currentTimeMillis() - last < 12L * 60 * 60 * 1000) return;
        updExec.execute(() -> {
            final UpdateChecker.Info info = UpdateChecker.fetchLatest();
            // 只有真拿到结果才记 12 小时节流：以前断网/超时也写，
            // 结果那台机器在没网的环境里一整天都不再检查更新
            if (info != null) {
                getSharedPreferences("update", MODE_PRIVATE).edit()
                        .putLong("lastCheck", System.currentTimeMillis()).apply();
            }
            main.post(() -> onUpdateResult(info, false));
        });
    }

    private void checkUpdate(final boolean manual) {
        final android.content.SharedPreferences up = getSharedPreferences("update", MODE_PRIVATE);
        if (!manual) {
            long last = up.getLong("lastCheck", 0);
            if (System.currentTimeMillis() - last < 60L * 60 * 1000) return;
        }
        if (manual) toast("正在检查更新…");
        updExec.execute(() -> {
            final UpdateChecker.Info info = UpdateChecker.fetchLatest();
            // 和开机自检一样：只有真拿到版本清单才记节流时间。
            // 以前手动查失败（断网/全镜像超时）也把 lastCheck 写成现在，
            // 之后 12 小时开机自检都被这一笔顶掉，用户以为「检查更新」把自动检查弄坏了
            if (info != null) {
                getSharedPreferences("update", MODE_PRIVATE).edit()
                        .putLong("lastCheck", System.currentTimeMillis()).apply();
            }
            main.post(() -> onUpdateResult(info, manual));
        });
    }

    private void onUpdateResult(final UpdateChecker.Info info, final boolean manual) {
        // 检查更新跑在后台线程，结果回主线程时页面可能已经销毁（不是 finish，
        // 是系统回收/流程重建）：只判 isFinishing 会漏，接着 Builder(this).show()
        // 就是 BadTokenException 闪退
        if (isFinishing() || isDestroyed()) return;
        android.content.SharedPreferences up = getSharedPreferences("update", MODE_PRIVATE);
        // 清单里 versionName 可能缺（镜像上的老清单只有 versionCode），
        // 以前弹窗标题就成了「发现新版本 」后面空着，看着像出错
        final String verName = (info == null
                || info.versionName == null || info.versionName.trim().isEmpty())
                ? ("v" + (info == null ? BuildConfig.VERSION_CODE : info.versionCode))
                : info.versionName.trim();

        if (info == null) {
            if (!manual) return;
            new android.app.AlertDialog.Builder(this)
                    .setTitle("暂时查不到版本信息")
                    .setMessage("当前网络连不上版本服务器（GitHub / CDN / 镜像全部超时）。\n"
                            + "当前版本：" + BuildConfig.VERSION_NAME + "\n\n"
                            + "可以到云盘「小羽水印相机」文件夹手动下载最新 APK。")
                    .setPositiveButton("去云盘", (d, w) -> openFolder())
                    .setNegativeButton("好", null)
                    .show();
            return;
        }
        if (info.versionCode <= BuildConfig.VERSION_CODE) {
            if (manual) {
                // 版本服务器（GitHub raw / CDN / 镜像）有缓存，刚更新完手动查一次，
                // 拿到的可能还是上一版的号。直接写「最新版本 1.0.395」会让人以为装错了包
                String body = info.versionCode == BuildConfig.VERSION_CODE
                        ? "当前版本 " + BuildConfig.VERSION_NAME + "，已经是最新。"
                        : "当前版本 " + BuildConfig.VERSION_NAME + "，比服务器上的 "
                                + verName + " 还新。\n"
                                + "服务器上的版本信息还没刷新（缓存），过一会儿再查就是最新的。";
                new android.app.AlertDialog.Builder(this)
                        .setTitle("已是最新版本")
                        .setMessage(body)
                        .setPositiveButton("好", null).show();
            }
            return;
        }
        int skip = up.getInt("skipCode", 0);
        if (info.versionCode == skip) {
            if (!manual) return;
            new android.app.AlertDialog.Builder(this)
                    .setTitle("已忽略 " + verName)
                    .setMessage("你选择过忽略这个版本。想装的可以去云盘「小羽水印相机」文件夹拿最新包。")
                    .setPositiveButton("去云盘", (d, w) -> openFolder())
                    .setNegativeButton("好", null).show();
            return;
        }
        String msg = "最新版本：" + verName + "\n"
                + "当前版本：" + BuildConfig.VERSION_NAME + "\n"
                + (info.notes.trim().isEmpty() ? "" : "\n更新内容：\n" + foldNotes(info.notes));
        // 清单里的 downloadUrl 一直解析出来没人用：弹窗只会把人往云盘推，
        // 而「检查更新」明明已经拿到了 APK 直链。这里给全四个出口：
        // 直链下载 / 云盘兜底 / 忽略此版本 / 稍后
        // 以前这里把 setMessage 和 setItems 一起挂在同一个 Builder 上：消息和列表共用同一个
        // content 区，列表那几行（直接下载 / 去云盘 / 忽略 / 稍后）被挤没了，弹窗上只剩说明文字，
        // 用户找不到能点的东西，只能干看着（1.0.522 的实机截图就是这样）。
        // 改成标准按钮：出口一个不少，也不会再被 message 长度挤掉
        // 直链（GitHub raw）在国内经常 404（CDN 回源被墙、raw 被限流），用户点「下载安装」
        // 落地到浏览器 404 页，还以为包没了。仓里 APK 一直有传云盘，云盘链接稳定可下，
        // 所以「下载安装」统一改成打开云盘文件夹，直链只在后台留作参考、不再往用户脸上推
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this)
                .setTitle("发现新版本 " + verName)
                .setMessage(msg + "\n\n点「下载安装」会打开云盘「小羽水印相机」文件夹，"
                        + "到里面点最新那个 APK 下载安装（GitHub 直链在国内常 404，已不放这个入口）。");
        b.setPositiveButton("下载安装", (d, w) -> openFolder());
        b.setNeutralButton("忽略此版本", (d, w) -> {
            up.edit().putInt("skipCode", info.versionCode).apply();
            toast("以后不再提示 " + verName);
        });
        b.setNegativeButton("稍后", null);
        b.show();
    }

    /**
     * 更新说明太长时，弹窗在小屏上会被撑得比屏幕还高（1.0.523 那张截图上说明占了半屏，
     * 底部的按钮区直接被挤出可视范围，看着就像「没有按钮」）。这里最多留 8 行、240 字，
     * 多出来的收成一句「还有 N 条，装完可在云盘 changelog 里看」。
     */
    private static String foldNotes(String notes) {
        if (notes == null || notes.isEmpty()) return "";
        String[] lines = notes.split("\n");
        StringBuilder sb = new StringBuilder();
        int kept = 0;
        for (String line : lines) {
            String one = line.trim();
            if (one.isEmpty()) continue;
            if (kept >= 8 || sb.length() + one.length() > 240) break;
            if (sb.length() > 0) sb.append('\n');
            sb.append(one.length() > 80 ? one.substring(0, 80) + "…" : one);
            kept++;
        }
        int rest = 0;
        for (String line : lines) if (!line.trim().isEmpty()) rest++;
        if (rest > kept) sb.append("\n（还有 ").append(rest - kept).append(" 条说明，装完可在更新记录里看）");
        return sb.toString();
    }

    private void openFolder() {
        openUrl(UpdateChecker.FOLDER_URL);
    }

    private void openUrl(String url) {
        if (url == null || url.trim().isEmpty()) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
        } catch (Throwable t) {
            toast("没有可用的浏览器");
        }
    }

    /**
     * 全 App 统一提示：取景框顶部居中、透明底、两秒淡出。
     * 原来底部 Toast 会盖住快门，现在一律走这一条。
     */
    /** 提示是一句顶一句：新提示立刻盖掉上一条，不做排队（队列只进不出，早就是死代码） */
    private boolean tipShowing;
    private int tipBaseTop = -1;
    /** 提示代次：每来一条新提示就 +1，旧的淡出回调看到代次不对就自己作废 */
    private int tipGen;

    private void tip(String msg) {
        if (msg == null || msg.isEmpty()) return;
        // 有些结果是从后台线程回来的，先挪到主线程，别让提示悄悄丢掉甚至闪退
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            main.post(() -> tip(msg));
            return;
        }
        if (tipBar == null) {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
            return;
        }
        if (isFinishing() || isDestroyed()) return;
        // 点开关、切摄像头这类操作反馈要立刻看到，不能等上一条慢慢淡出
        if (tipHide != null) main.removeCallbacks(tipHide);
        tipShowing = false;
        tipGen++;
        showTipNow(msg);
    }

    private void showTipNow(String msg) {
        if (tipBar == null || isFinishing() || isDestroyed()) return;
        final int gen = ++tipGen;
        tipShowing = true;
        tipBar.setText(msg);
        tipBar.setVisibility(View.VISIBLE);
        placeTipBar();
        tipBar.animate().cancel();
        tipBar.setAlpha(0f);
        tipBar.animate().alpha(1f).setDuration(120).start();
        if (tipHide != null) main.removeCallbacks(tipHide);
        tipHide = () -> {
            if (gen != tipGen || tipBar == null) return;
            tipBar.animate().alpha(0f).setDuration(220)
                    .withEndAction(() -> {
                        if (gen != tipGen) return;      // 中途被新提示顶掉了，别再隐藏
                        tipShowing = false;
                        if (tipBar != null) tipBar.setVisibility(View.GONE);
                    }).start();
        };
        main.postDelayed(tipHide, 1900);
    }

    /** 任务提示占第一行时，普通提示往下让一行 */
    private void placeTipBar() {
        if (tipBar == null) return;
        int base = tipBaseTop >= 0 ? tipBaseTop : d(58);
        int off = 0;
        if (taskTip != null && taskTip.getVisibility() == View.VISIBLE) {
            taskTip.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
            off = taskTip.getMeasuredHeight() + d(4);
        }
        setTopMargin(tipBar, base + off);
    }

    private void toast(String msg) {
        tip(msg);
    }

    /** 给编辑页用的入口：提示统一走顶部透明条 */
    public void showHint(String msg) {
        if (isFinishing() || isDestroyed()) return;
        tip(msg);
    }

    /** 长任务提示：常驻在顶部，点一下弹出明细框 */
    private void showTaskTip(String text, Runnable onClick) {
        if (isFinishing() || isDestroyed()) return;
        if (taskTip == null) return;
        taskTipAction = onClick;
        // 同一句进度重复刷（0% 连报几次）不重新排版：setText 相同文本也会走一遍 measure
        if (!android.text.TextUtils.equals(taskTip.getText(), text)) taskTip.setText(text);
        if (taskTip.getVisibility() != View.VISIBLE) taskTip.setVisibility(View.VISIBLE);
        if (tipShowing) placeTipBar();
    }

    /** 竖屏落在灰条下方，横屏贴顶只留一点空隙 */
    private int desiredTipTop(int topBarHeight) {
        boolean land = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        return land ? d(12) : topBarHeight + d(8);
    }

    /** 提示条的上边距：灰条高度 + 一点空隙 */
    private void applyTipTopMargin(int px) {
        tipBaseTop = px;
        setTopMargin(taskTip, px);
        if (tipShowing) placeTipBar();
        else setTopMargin(tipBar, px);
    }

    private void setTopMargin(TextView t, int px) {
        if (t == null) return;
        android.view.ViewGroup.LayoutParams p = t.getLayoutParams();
        if (p instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) p;
            if (lp.topMargin != px) {
                lp.topMargin = px;
                t.setLayoutParams(lp);
            }
        }
    }

    private void hideTaskTip() {
        taskTipAction = null;
        if (taskTip != null) {
            // 监听器留在控件上（动画/点击由它自己判空），否则下次显示进度条点击就点不动了
            taskTip.setVisibility(View.GONE);
        }
        if (tipShowing) placeTipBar();
    }

    @Override
    public void onBackPressed() {
        if (currentPage != PAGE_CAM) {
            // 返回键以前直接 showPage：编辑页里改的东西停在 400/500ms 去抖里没写盘，
            // 天气时间戳也没清，回到相机页还是旧天气。跟点底部页签一样先收尾
            if (currentPage == PAGE_EDIT) leaveEditPage();
            showPage(PAGE_CAM);
            refreshWeather(true);
        } else {
            super.onBackPressed();
        }
    }
}