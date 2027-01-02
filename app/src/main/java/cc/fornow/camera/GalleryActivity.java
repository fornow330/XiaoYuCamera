package cc.fornow.camera;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentUris;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 应用内相册：只看本 App 拍的照片，点开看大图，长按可删 */
public class GalleryActivity extends Activity {

    private final List<Uri> items = new ArrayList<>();
    /** 与 items 对应的文件名，一次查询带出来，后面不再逐张查库 */
    private final List<String> names = new ArrayList<>();
    /** 与 items 对应的入库时间，用「按日期整段选」时不重新查库 */
    private final List<Long> times = new ArrayList<>();
    private TextView titleView;
    // 缩略图缓存按可用堆的 1/8 自适配（24~64MB）：照片上千张时固定 32MB 会频繁淘汰，
    // 往回滚一遍就要全部重新解码
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(
            // sizeOf 按 KB 计数，这里也得按 KB 给容量：以前只写了 24~64，单位对不上，
            // 实际容量就成了 24~64KB（一张缩略图十几 KB，缓存只装得下两三张），
            // 滑出屏幕再滑回来全部要重新解码，看着就是一直白格闪
            Math.max(24, Math.min(64,
                    (int) (Runtime.getRuntime().maxMemory() / (8L * 1024L * 1024L)))) * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap b) {
            return Math.max(1, b.getByteCount() / 1024);
        }
    };
    /**
     * 缩略图缓存不是线程安全的：LruCache 底下是 accessOrder=true 的 LinkedHashMap，
     * getView 在主线程 get（会挪动访问序）、pool 的三条线程在后台 put（插入并淘汰）、
     * 系统内存吃紧时 onTrimMemory 又要 evictAll。几处同时改同一条链表，轻则淘汰算错、
     * 重则链表结构坏掉。所有访问统一走 cacheGet/cachePut/cacheClear 这三个方法，加同一把锁。
     */
    private final Object cacheLock = new Object();

    private Bitmap cacheGet(String key) {
        synchronized (cacheLock) {
            return cache.get(key);
        }
    }

    private void cachePut(String key, Bitmap b) {
        synchronized (cacheLock) {
            cache.put(key, b);
        }
    }

    private void cacheClear() {
        synchronized (cacheLock) {
            cache.evictAll();
        }
    }

    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    /** 列表查询单独一条线程，免得缩略图排一长队时把刷新压到最后 */
    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    /** 生成日报 / CSV / PDF 这类长任务单独走一条，生成时照样能滑动看缩略图 */
    private final ExecutorService genExec = Executors.newSingleThreadExecutor();
    /** 正在解码的 key，滚动时同一个格子被反复 getView 也只排一次队 */
    private final java.util.Set<String> pending = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 读不出来的（文件被删、格式坏了），别再反复解码 */
    private final java.util.Set<String> failed = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private GridView grid;
    private TextView empty;
    private Adapter adapter;
    /** 多选删除：长按进入，点选勾选，头部按钮批量删 */
    /** 日期筛选：0 全部、1 只看今天、7 只看近 7 天（含今天） */
    private int dayFilter;
    private boolean selectMode;
    // 存 uri 而不是下标：多选期间如果新拍的照片插到最前，下标会整体后移，
    // 以前就会「删掉显示勾选的那张、其实删了另一张」
    private final java.util.LinkedHashSet<String> sel = new java.util.LinkedHashSet<>();
    private TextView selBtn, delBtn, shareBtn, cancelBtn, allBtn;
    private final List<TextView> normalBtns = new ArrayList<>();
    /** 系统确认框（Android 11 起删相册照片必须走它）回来时要一起清掉的台账文件名 */
    private static final int REQ_DEL_PICKED = 0x51;
    private final List<String> pendingDelNames = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        UiKit.syncTheme(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.pageBg());

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(d(18), d(14), d(14), d(14));
        TextView back = UiKit.text(this, "‹", 24, UiKit.fg(), true);
        back.setPadding(d(2), 0, d(14), 0);
        back.setOnClickListener(v -> finish());
        head.addView(back);
        titleView = UiKit.text(this, "我的照片", 17, UiKit.fg(), true);
        head.addView(titleView, new LinearLayout.LayoutParams(0, UiKit.WRAP, 1f));

        TextView daily = UiKit.text(this, "日报", 13, UiKit.link(), false);
        daily.setPadding(d(10), d(4), d(6), d(4));
        daily.setOnClickListener(v -> pickDayForReport());
        head.addView(daily);

        TextView ledger = UiKit.text(this, "台账", 13, UiKit.link(), false);
        ledger.setPadding(d(10), d(4), d(6), d(4));
        ledger.setOnClickListener(v -> startActivity(
                new android.content.Intent(this, RecordListActivity.class)));
        head.addView(ledger);

        TextView report = UiKit.text(this, "报告", 13, UiKit.link(), false);
        report.setPadding(d(10), d(4), d(4), d(4));
        report.setOnClickListener(v -> pickForReport());
        head.addView(report);

        // 标题：点一下按项目筛（相簿里各项目的照片是混着排的）
        titleView.setOnClickListener(v -> {
            if (selectMode) return;   // 多选时标题是「已选 N 张」，别拿它去切项目
            pickSubFilter();
        });

        // 上次筛的项目接上；项目已经不在了的话，reload 回来会自动退回全部
        String lastSub = getSharedPreferences(SP_STATE, MODE_PRIVATE).getString(SP_SUB, "");
        subFilter = (lastSub == null || lastSub.trim().isEmpty()) ? null : lastSub;
        // 老版本存的是布尔（只看今天），读不到就按全部；读到 true 等同「今天」这一档
        dayFilter = getSharedPreferences(SP_STATE, MODE_PRIVATE)
                .getInt(SP_TODAY, getSharedPreferences(SP_STATE, MODE_PRIVATE)
                        .getBoolean(SP_TODAY, false) ? 1 : 0);

        selBtn = UiKit.text(this, "选择", 13, UiKit.link(), false);
        selBtn.setPadding(d(10), d(4), d(2), d(4));
        selBtn.setOnClickListener(v -> setSelectMode(!selectMode));
        head.addView(selBtn);
        normalBtns.add(daily);
        normalBtns.add(ledger);
        normalBtns.add(report);
        normalBtns.add(selBtn);

        delBtn = UiKit.text(this, "删除", 13, UiKit.danger(), true);
        delBtn.setPadding(d(10), d(4), d(8), d(4));
        delBtn.setVisibility(TextView.GONE);
        delBtn.setOnClickListener(v -> deleteSelected());
        head.addView(delBtn);

        // 多选状态下把这几张直接发出去（工程留痕最常见的动作：现场照片发群里/发给甲方）。
        // 单张分享在台账条目菜单里已有，这里补的是「一次选十几张一起发」。
        shareBtn = UiKit.text(this, "分享", 13, UiKit.link(), false);
        shareBtn.setPadding(d(10), d(4), d(8), d(4));
        shareBtn.setVisibility(TextView.GONE);
        shareBtn.setOnClickListener(v -> shareSelected());
        head.addView(shareBtn);

        // 现场一次挑十几张，逐张点最费事：选择模式下给一个「全选」，点完直接变「全不选」
        allBtn = UiKit.text(this, "全选", 13, UiKit.link(), false);
        allBtn.setPadding(d(8), d(4), d(4), d(4));
        allBtn.setVisibility(TextView.GONE);
        allBtn.setOnClickListener(v -> toggleSelectAll());
        head.addView(allBtn);

        cancelBtn = UiKit.text(this, "取消", 13, UiKit.fgSub(), false);
        cancelBtn.setPadding(d(2), d(4), d(2), d(4));
        cancelBtn.setVisibility(TextView.GONE);
        cancelBtn.setOnClickListener(v -> setSelectMode(false));
        head.addView(cancelBtn);

        root.addView(head, new LinearLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));

        empty = UiKit.text(this, "正在读取照片…", 15, UiKit.fgSub(), false);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, d(40), 0, 0);

        FrameLayout box = new FrameLayout(this);
        grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setPadding(d(4), d(4), d(4), d(4));
        grid.setHorizontalSpacing(d(4));
        grid.setVerticalSpacing(d(4));
        grid.setSelector(new ColorDrawable(0x00000000));
        adapter = new Adapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, pos, id) -> {
            // pos 来自上一次布局：这期间重扫相册可能已经把列表改短了，直接 items.get(pos) 会越界崩掉
            if (pos < 0 || pos >= items.size()) return;
            if (selectMode) {
                toggleSel(pos);
            } else {
                openBig(items.get(pos));
            }
        });
        grid.setOnItemLongClickListener((p, v, pos, id) -> {
            if (pos < 0 || pos >= items.size()) return true;
            if (!selectMode) {
                setSelectMode(true);
                toggleSel(pos);
            }
            return true;
        });
        box.addView(grid, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.MATCH));
        box.addView(empty, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        root.addView(box, new LinearLayout.LayoutParams(UiKit.MATCH, 0, 1f));

        // 页面最上层加一条透明提示，跟主界面保持一致
        android.widget.FrameLayout shell = new android.widget.FrameLayout(this);
        shell.addView(root, new android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT));
        hint = UiKit.topHint(this, shell);
        setContentView(shell);
        reload();
    }

    @Override
    protected void onDestroy() {
        // 相册退出时把缩略图线程池和缓存清掉，不然每进一次就漏 3 条线程
        pool.shutdownNow();
        loader.shutdownNow();
        genExec.shutdownNow();
        cacheClear();
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        // 系统吃紧时先把缩略图让出去，回到前台再按需重解码，比整个进程被回收强
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            cacheClear();
            if (pending != null) pending.clear();
            if (failed != null) failed.clear();
        }
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        cacheClear();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 刚看过大图再回来，30 秒内列表不可能变，重扫一遍 MediaStore 只是白卡一下
        if (!sDirty && lastScanMs != 0 && System.currentTimeMillis() - lastScanMs < 30_000L
                && !items.isEmpty()) {
            return;
        }
        reload();
    }

    /** 查询放后台：照片上千张时 MediaStore 查询要几十到上百毫秒，之前卡在首帧上 */
    private long lastReloadMs;
    private long lastScanMs;
    /**
     * 相簿内容可能变了（拍了一张、加完水印、删了一张）。
     * 以前 onResume 只按「30 秒内刚扫过」就跳过重扫：拍完一张马上进相册，
     * 30 秒内列表还是旧的，新照片根本不出现。现在由外面置脏标记，脏了就必须重扫。
     */
    private static volatile boolean sDirty = true;

    public static void markDirty() { sDirty = true; }

    private void reload() {
        // 从加水印页、系统相册来回快速切时，别每次都重扫一遍 MediaStore
        long now = System.currentTimeMillis();
        if (!sDirty && !items.isEmpty() && now - lastReloadMs < 1200L) return;
        sDirty = false;
        lastReloadMs = now;
        final String wantSub = subFilter;   // 后台线程别再读 UI 线程的字段
        final int wantDay = dayFilter;
        // 「今天」是今天 0 点，「近 7 天」是同口径往前推 6 天（含今天共 7 天）
        final long dayFromMs = wantDay == 1 ? UiKit.dayStart(0)
                : wantDay == 7 ? UiKit.dayStart(6) : 0L;
        loader.execute(() -> {
            final List<Uri> li = new ArrayList<>();
            final List<String> nm = new ArrayList<>();
            final List<Long> tm = new ArrayList<>();
            final java.util.LinkedHashSet<String> dirs = new java.util.LinkedHashSet<>();
            final java.util.Map<String, Integer> counts = new java.util.HashMap<>();
            Cursor c = null;
            boolean scanned = false;
            try {
                Uri q = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                // DATE_TAKEN = 拍摄时间（毫秒），DATE_ADDED = 入库时间（秒）。
                // 「今天拍了哪些」要按拍摄时间算：昨天拍的原图今天拿来加水印另存，
                // 入库时间是今天、照片其实是昨天的。台账和日报都按拍摄时间，两边不同口径
                // 就会出现「相册今日 8 张、台账今日 7 条」，对账时先怀疑数据丢了
                String[] proj = Build.VERSION.SDK_INT >= 29
                        ? new String[]{MediaStore.Images.Media._ID, MediaStore.Images.Media.RELATIVE_PATH,
                        MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.DATE_ADDED,
                        MediaStore.Images.Media.DATE_TAKEN}
                        : new String[]{MediaStore.Images.Media._ID, MediaStore.Images.Media.DATA,
                        MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.DATE_ADDED,
                        MediaStore.Images.Media.DATE_TAKEN};
                String where = Build.VERSION.SDK_INT >= 29
                        ? MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?"
                        : MediaStore.Images.Media.DATA + " LIKE ?";
                String[] arg = new String[]{"%" + ImageSaver.ALBUM + "%"};
                c = getContentResolver().query(q, proj, where, arg,
                        MediaStore.Images.Media.DATE_ADDED + " DESC");
                if (c != null) {
                    while (c.moveToNext()) {
                        // SQL 只按「LIKE %小羽水印相机%」粗筛，会把「小羽水印相机备份」这类
                        // 前缀相近的目录也兜进来；这里按整段目录名再判一次（第 1 列就是
                        // RELATIVE_PATH，老系统是 DATA）
                        // 路径列取不到（个别 ROM 不给这一列）时按「在本相簿」处理：
                        // 少判一次只会多列一张，错判成「不在」照片就直接消失了
                        String path = c.getString(1);
                        if (path != null && !path.isEmpty() && !ImageSaver.inOurAlbum(path)) continue;
                        // 先把这一行属于哪个项目记下来（哪怕下面会被筛掉）：
                        // 项目名单要一直是「相簿里有哪些项目」的完整清单，否则切到项目A以后
                        // 就再也切不回来了
                        String sub = ImageSaver.subOf(path);
                        if (!sub.isEmpty()) {
                            dirs.add(sub);
                            // 每个项目有几张：切到某个项目以后也要按全量算，
                            // 所以计数放在「被 wantSub 筛掉」之前
                            Integer prev = counts.get(sub);
                            counts.put(sub, prev == null ? 1 : prev + 1);
                        }
                        if (wantSub != null && !wantSub.equals(sub)) continue;
                        // DATE_ADDED 是秒，转成毫秒，后面按今天切段
                        final long added = c.getLong(3) * 1000L;
                        // 拍摄时间优先：截图、转码过的图没有 EXIF 拍摄时间（列值为 0 或干脆
                        // 某些 ROM 不返回这一列），退回入库时间，至少不会把这类照片从「今天」里漏掉
                        int ti = c.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN);
                        long taken = 0L;
                        if (ti >= 0) {
                            try {
                                taken = c.getLong(ti);
                            } catch (Throwable ignored) {
                            }
                        }
                        final long stamp = taken > 0 ? taken : added;
                        // 「只看今天」：收工前只想过一遍今天拍的，以前得在整本相册里
                        // 一天一天往上翻；这里直接按拍摄时间切掉更早的那些
                        if (dayFromMs > 0 && stamp < dayFromMs) continue;
                        long id = c.getLong(0);
                        li.add(ContentUris.withAppendedId(q, id));
                        String n = c.getString(2);
                        nm.add(n == null ? "" : n);
                        tm.add(stamp);   // 与台账、日报同一口径：这条属于哪一天看拍摄时间
                    }
                }
                scanned = true;
            } catch (Throwable ignored) {
            } finally {
                if (c != null) c.close();
            }
            final boolean okScan = scanned;
            runOnUiThread(() -> {
                // 查库失败时别记「刚扫过」：记了之后 onResume 的 30 秒免扫会把它挡掉，
                // 用户看到「读取相簿失败」后重进一次也刷不出来，只能干等半分钟
                if (okScan) lastScanMs = System.currentTimeMillis();
                // 扫库过程中又有新照片落下（拍完立刻进相册很常见）：这一趟查的是拍照前的库，
                // 脏标记却已经在开头清掉了，30 秒内再进来就会被「刚扫过」挡住，
                // 新照片一直不出现。扫完发现又脏了就再补扫一趟。
                if (sDirty) {
                    lastReloadMs = 0L;
                    reload();
                }
                if (!okScan) {
                    // 查库这一步本身失败（相册服务异常、权限刚被收回）时，li 是空的，
                    // 以前照样交给 applyData：已经拍过几十张的人打开相册看到「还没有拍过照片」，
                    // 以为照片全没了。失败就保留原列表，只给一句真话
                    if (items.isEmpty()) {
                        empty.setText("读取相册失败，下拉重试或稍后再进一次");
                        empty.setVisibility(View.VISIBLE);
                    } else {
                        toast("读取相册失败，显示的还是上一次的照片");
                    }
                    return;
                }
                subDirs.clear();
                subDirs.addAll(dirs);
                subCounts.clear();
                subCounts.putAll(counts);
                // 上次筛的（或刚选的）项目在相簿里一张都没有了（照片被删/换了项目名）：
                // 退回全部并立刻重扫一遍，否则会一直停在一个空项目上，看着像照片全没了。
                // 退回后 subFilter 已是 null，下一趟不会再触发这里
                if (subFilter != null && !subDirs.contains(subFilter)) {
                    subFilter = null;
                    saveSub(null);
                    lastReloadMs = 0L;
                    sDirty = true;
                    reload();
                    return;
                }
                applyData(li, nm, tm);
            });
        });
    }

    private void applyData(List<Uri> li, List<String> nm, List<Long> tm) {
        if (isFinishing() || isDestroyed()) return;
        // 内容和上次完全一样就别动了：从加水印页返回时这张表通常一张没变，
        // 全量重建会让网格整体重绑、所有缩略图再请求一遍，看着就是闪一下。
        // 注意必须逐项比：以前只比首尾两张，删掉中间那张时首尾没变，列表就永远不刷新
        if (li.size() == items.size() && li.equals(items)) {
            // 内容没变也得把状态文案刷一遍：相册本来就是空的时候，
            // 两张空表也「相等」，以前直接 return，占位文字「正在读取照片…」会一直挂着，
            // 看着像卡死；带计数标题也一并更新
            if (!failed.isEmpty()) {
                // 上一趟解码失败（云同步中、刚拍还没落盘）的照片不能一直占着空格子：
                // 相簿内容没变也清一次失败记录，让它们重新解码一次
                failed.clear();
                adapter.notifyDataSetChanged();
            }
            empty.setText(emptyMsg());
            empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
            updateSelTitle();
            return;
        }
        // 上一轮解码失败的照片要重试一次：以前失败记录只增不删，一张照片要是当时
        // 打不开（云同步中、刚拍还没落盘），之后列表刷新多少次它都是空白格子
        failed.clear();
        items.clear();
        items.addAll(li);
        names.clear();
        names.addAll(nm);
        times.clear();
        times.addAll(tm);
        // 当前这一批里今天拍的有几张：和台账标题「今日 N」同一口径（都按拍摄时间，
        // 拿不到拍摄时间的图退回入库时间），现场收工前想知道「今天拍了多少」，不用再翻台账
        long dayStart0 = UiKit.dayStart(0);
        int tc = 0;
        for (long ts : times) if (ts >= dayStart0) tc++;
        todayCount = tc;
        adapter.notifyDataSetChanged();
        empty.setText(emptyMsg());
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        // 列表变了（可能是删了照片），退出多选并清空越界的下标
        if (selectMode) {
            // 照片可能被别处删掉了，按 uri 是否还在列表里剔除，而不是比大小
            sel.retainAll(uriKeys(items));
            if (sel.isEmpty()) selectMode = false;
            syncSelButtons();
        }
        updateSelTitle();
    }

    private static java.util.Set<String> uriKeys(List<Uri> list) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (Uri u : list) out.add(u.toString());
        return out;
    }

    /** 勾选要进报告的照片，按序号出 A4 影像记录 PDF */
    private void pickForReport() {
        if (isFinishing() || isDestroyed()) return;
        if (items.isEmpty()) {
            toast("还没有照片");
            return;
        }
        // 先按整段选，省得几十张一张张勾；想个别挑就进手动模式。
        // 列表本来就是「当前筛选这一批」，筛着项目的时候「全部照片」是「本项目全部」，
        // 文案必须跟着说清楚：以前一律写「全部照片」，用户会以为把别的项目也印进去了
        final String inScope = subFilter == null ? "全部照片" : "本项目全部（" + subFilter + "）";
        // 相册开着「只看今天/近 7 天」时，列表里本来就只有那一档：
        // 再摆「全部照片」「近 7 天」「今天」三项就是在骗人（选哪个都只有这几十张，
        // 文案却写着「全部照片」，用户会以为整本相册都印进去了）。这时只给一项，说清是当前筛选
        if (dayFilter > 0) {
            final String dName = dayFilter == 1 ? "今天" : "近 7 天";
            final String[] only = {
                    (subFilter == null ? "全部照片" : subFilter) + " · " + dName
                            + "（" + items.size() + " 张）",
                    "手动挑选（逐张勾）",
                    "填写单位与编制人"};
            new AlertDialog.Builder(this)
                    .setTitle("生成影像记录报告")
                    .setMessage("相册现在只看「" + dName + "」，报告也只放这一批；要看别的日期先切回全部")
                    .setItems(only, (d, which) -> {
                        if (which == 1) {
                            pickManually();
                            return;
                        }
                        if (which == 2) {
                            askMeta();
                            return;
                        }
                        List<Uri> cur = new ArrayList<>();
                        for (int i = 0; i < items.size() && cur.size() < 40; i++) cur.add(items.get(i));
                        reportPicked(cur);
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        final String[] scopes = {inScope,
                subFilter == null ? "近 7 天" : "本项目近 7 天",
                subFilter == null ? "今天" : "本项目今天",
                "手动挑选（逐张勾）",
                "填写单位与编制人"};
        new AlertDialog.Builder(this)
                .setTitle("生成影像记录报告")
                .setItems(scopes, (d, which) -> {
                    if (which == 3) {
                        pickManually();
                        return;
                    }
                    if (which == 4) {
                        askMeta();
                        return;
                    }
                    long from = which == 0 ? 0L
                            : which == 1 ? UiKit.dayStart(6)
                            : UiKit.dayStart(0);
                    List<Uri> picked = new ArrayList<>();
                    for (int i = 0; i < items.size(); i++) {
                        if (times.size() > i && times.get(i) >= from) picked.add(items.get(i));
                        if (picked.size() >= 40) break;
                    }
                    if (picked.isEmpty()) {
                        toast("这个范围内没有照片");
                        return;
                    }
                    reportPicked(picked);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 页数确认 + 生成：按范围选和「只看某一天」两条入口共用这一段 */
    private void reportPicked(List<Uri> picked) {
        if (picked == null || picked.isEmpty()) {
            toast("这个范围内没有照片");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("将生成 " + (picked.size() + 1) + " 页（含封面）")
                .setMessage("每页一张照片，A4 竖版，另加 1 页封面（共 "
                        + (picked.size() + 1) + " 页）；一次最多 40 张照片"
                        // 只有真被 40 张上限截断才说「取的是最近 40 张」：
                        // 以前按「相册里还有更早的照片」就提示，可那些本来就在选的范围外，
                        // 用户会以为把范围外的照片漏了
                        + (picked.size() >= 40
                        ? "；这次取的是最近的 40 张，更多请分批生成" : "")
                        + "。范围外想加的照片可以用「手动挑选」。")
                .setPositiveButton("开始生成", (dd, ww) -> makeReport(picked))
                .setNegativeButton("取消", null)
                .show();
    }

    private void pickManually() {
        final int max = Math.min(items.size(), 40);
        final boolean[] sel = new boolean[max];
        String[] names = new String[max];
        for (int i = 0; i < max; i++) {
            names[i] = (i + 1) + ". " + nameFor(items.get(i));
            sel[i] = i < 20;
        }
        new AlertDialog.Builder(this)
                // 下面只列最新的 40 张：纸条上得说清楚，不然用户会以为更早的照片也能在这里勾到
                .setTitle("选择照片（最多 40 张，只列最近的 40 张，默认勾前 20 张）")
                .setMultiChoiceItems(names, sel, (d, which, checked) -> sel[which] = checked)
                .setPositiveButton("生成 PDF", (d, w) -> {
                    List<Uri> picked = new ArrayList<>();
                    for (int i = 0; i < max; i++) if (sel[i]) picked.add(items.get(i));
                    if (picked.isEmpty()) {
                        toast("至少选一张");
                        return;
                    }
                    makeReport(picked);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 工作记录日报：今天/昨天/近 7 天，纯表格一页 A4（多页自动续） */
    private void pickDayForReport() {
        // 「近 7 天」是给补拍/跨天留的口子：现场漏了一天、第二天才补上，
        // 只出「今天」的话，前一天那批照片永远进不了同一本册子
        String[] items = {"今天", "昨天", "近 7 天（含今天）"};
        new AlertDialog.Builder(this)
                .setTitle("生成工作记录日报")
                .setItems(items, (d, which) -> {
                    // 昨天按日历回退整天取，不再「今天 0 点 - 24 小时」：
                    // 时区带夏令时那天只有 23 或 25 小时，减固定 24 小时会把区间错开一小时
                    long dayStart = which == 2 ? UiKit.dayStart(6) : UiKit.dayStart(which);
                    // 区间的右端取「当天的下一天 0 点减 1 毫秒」（dayStart(-1) 就是明天 0 点）：
                    // 用日历推下一天，夏令时那天 23/25 小时也不会串天。
                    // 选「昨天」时右端必须是今天 0 点——以前一律用明天 0 点，昨天那份日报
                    // 会把今天的照片也印进去，标题写着昨天、册子里混着今天的记录
                    long dayEnd = which == 1 ? UiKit.dayStart(0) - 1L : UiKit.dayStart(-1) - 1L;
                    askProjectScope(dayStart, dayEnd);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void sharePdf(Uri u) {
        try {
            // 老系统给的是 file://，直接塞进 Intent 会被系统当成越权读取（FileUriExposedException），
            // 微信/邮件都收不到。这里先换成 FileProvider 的 content:// 再发。
            Uri send = u;
            if (u != null && "file".equals(u.getScheme())) {
                java.io.File f = new java.io.File(u.getPath());
                send = androidx.core.content.FileProvider.getUriForFile(
                        this, getPackageName() + ".fileprovider", f);
            }
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_SEND);
            i.setType("application/pdf");
            i.putExtra(android.content.Intent.EXTRA_STREAM, send);
            i.putExtra(android.content.Intent.EXTRA_SUBJECT, "工作记录日报 · 台账留底");
            i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            // 部分接收方只认 ClipData 里的授权，补一份
            i.setClipData(android.content.ClipData.newRawUri("日报", send));
            startActivity(android.content.Intent.createChooser(i, "发给甲方存底"));
        } catch (Throwable t) {
            toast("这台机器没有能发文件的应用，去 下载/小羽水印相机 里找这份 PDF");
        }
    }

    /**
     * 出日报前问一句「要不要只出当前项目」：多项目混在一台机器上时，
     * 整本册子交给甲方，里面一半是别的工地。只有一个项目（或项目名为空）时不多问
     */
    private void askProjectScope(final long from, final long to) {
        String pj = WmConfig.load(this).project;
        pj = pj == null ? "" : pj.trim();
        if (pj.isEmpty()) {
            genDaily(from, to, null);
            return;
        }
        final String p = pj;
        new AlertDialog.Builder(this)
                .setTitle("日报里放哪些记录")
                .setItems(new String[]{"这段时间的全部记录", "只含「" + p + "」"}, (d, w) ->
                        genDaily(from, to, w == 1 ? p : null))
                .setNegativeButton("取消", null)
                .show();
    }

    private void genDaily(final long from, final long to, final String project) {
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("生成日报")
                .setMessage("正在排版…")
                .setCancelable(false)
                .create();
        dlg.show();
        final WmConfig cfg = WmConfig.load(this);
        genExec.execute(() -> {
            String msg;
            boolean ok = false;
            boolean blank = true;
            Uri out = null;
            String print = "";
            try {
                DailyReport.Result r = DailyReport.generate(this, cfg, from, to, project);
                out = r.uri;
                print = r.print;
                blank = r.rows == 0;
                msg = blank
                        ? (project != null && !project.isEmpty()
                            ? "这个范围里没有「" + project + "」的记录，生成了空白日报（没往甲方发）"
                            : "这条时间范围还没有记录，生成了空白日报（没往甲方发）")
                        : "日报已生成：" + r.rows + " 条，整册指纹 " + print;
                ok = true;
            } catch (Throwable t) {
                // getMessage 为 null 时以前弹「生成失败：null」，看着像程序坏了
                msg = "生成失败：" + (t.getMessage() == null
                        ? t.getClass().getSimpleName() : t.getMessage());
            }
            final String m = msg;
            final boolean done = ok;
            final boolean noRows = blank;   // 别叫 empty：类里已有同名字段（空列表提示）
            final Uri u = out;
            runOnUiThread(() -> {
                // 先关掉「正在排版…」这个不可取消的框再判页面状态：页面已经走了就直接 return，
                // 框却挂在这个已销毁的 Activity 上，系统会报窗口泄漏，框也永远留在屏幕上
                try { if (dlg.isShowing()) dlg.dismiss(); } catch (Throwable ignored) { }
                if (isFinishing() || isDestroyed()) return;
                toast(m);
                // 一份没有任何记录的空白日报，没必要弹「交给甲方留底」：
                // 真发了甲方只会问「这天怎么是空的」，册子留在下载目录里自己找就行
                if (!done || u == null || noRows) return;
                // 一页册子交给甲方留底，这是验收时能逐条对照片的那份
                new AlertDialog.Builder(this)
                        .setTitle("交给甲方留底")
                        .setMessage("把这份 PDF 发给甲方（微信/邮件）存底。\n"
                                + "以后有人对照片有疑问，拿这份册子按文件名、校验码逐条对；"
                                + "册子被改过一条，页脚的整册指纹就对不上。")
                        .setPositiveButton("发出去", (d2, w2) -> sharePdf(u))
                        .setNegativeButton("稍后", null)
                        .show();
            });
        });
    }

    
    /** 封面上的监理单位 / 编制人，填一次就记住，以后自动带上 */
    private void askMeta() {
        final ReportMeta meta = ReportMeta.load(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(20), d(8), d(20), 0);
        final android.widget.EditText eSup = metaField(box, "单位名称", meta.unit);
        final android.widget.EditText eWho = metaField(box, "编制人", meta.author);
        TextView note = UiKit.text(this, "只印在报告封面，任何行业都适用；单位名称留空则用照片里记录的单位。",
                11, UiKit.fgSub(), false);
        note.setPadding(0, d(8), 0, 0);
        box.addView(note);
        new AlertDialog.Builder(this)
                .setTitle("单位与编制人")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    meta.unit = eSup.getText().toString().trim();
                    meta.author = eWho.getText().toString().trim();
                    meta.save(this);
                    toast("已保存，接着选报告范围");
                    // 保存完直接把上一步的范围选择再弹出来，不用再点一次「报告」
                    grid.postDelayed(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        pickForReport();
                    }, 260);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private android.widget.EditText metaField(LinearLayout box, String label, String value) {
        TextView l = UiKit.text(this, label, 12, UiKit.fgSub(), false);
        l.setPadding(0, d(10), 0, d(4));
        box.addView(l);
        android.widget.EditText e = new android.widget.EditText(this);
        e.setText(value == null ? "" : value);
        e.setTextSize(14);
        e.setTextColor(UiKit.fg());
        e.setBackground(UiKit.round(UiKit.chipBg(), d(9)));
        e.setPadding(d(12), d(9), d(12), d(9));
        box.addView(e, new LinearLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));
        return e;
    }

    private void makeReport(final List<Uri> picked) {
        final WmConfig cfg = WmConfig.load(this);
        final ReportMeta meta = ReportMeta.load(this);
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("生成报告")
                .setMessage("正在排版 " + picked.size() + " 张照片的 PDF…")
                .setCancelable(false)
                .create();
        dlg.show();
        genExec.execute(() -> {
            String msg;
            Uri out = null;
            try {
                PdfReport.Result r = PdfReport.generate(this, cfg, picked, meta);
                out = r.uri;
                msg = "报告已生成：" + r.pages + " 页，在 下载/小羽水印相机";
            } catch (Throwable t) {
                msg = "生成失败：" + (t.getMessage() == null
                        ? t.getClass().getSimpleName() : t.getMessage());
            }
            final String m = msg;
            final Uri u = out;
            runOnUiThread(() -> {
                try { if (dlg.isShowing()) dlg.dismiss(); } catch (Throwable ignored) { }
                if (isFinishing() || isDestroyed()) return;
                toast(m);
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
            toast("没有可打开 PDF 的应用，去 下载/小羽水印相机 里找");
        }
    }

    /**
     * 按 uri 取文件名：优先用列表里已经查好的那一份（items 与 names 是平行表）。
     * 以前「手动挑选」「多选删除」「删单张」都在主线程逐张调 nameOf（每张一次跨进程查询），
     * 挑 40 张、删 30 张都要卡一下。列表里没有（理论不会）才回查一次。
     */
    private String nameFor(Uri u) {
        if (u == null) return "";
        int at = items.indexOf(u);
        if (at >= 0 && at < names.size()) {
            String n = names.get(at);
            if (n != null && !n.isEmpty()) return n;
        }
        return nameOf(u);
    }

    private String nameOf(Uri u) {
        int idx = items.indexOf(u);
        if (idx >= 0 && idx < names.size()) {
            String n = names.get(idx);
            if (!n.isEmpty()) return n;
        }
        android.database.Cursor c = null;
        try {
            c = getContentResolver().query(u,
                    new String[]{MediaStore.Images.Media.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.isEmpty()) return n;
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        try {
            String n = u.getLastPathSegment();
            if (n == null) return "";
            int slash = n.lastIndexOf('/');
            return slash >= 0 ? n.substring(slash + 1) : n;
        } catch (Throwable t) {
            return "";
        }
    }

    private void openBig(Uri uri) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "image/*");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Throwable t) {
            toast("这台手机没有看图的应用");
        }
    }

    @Override
    public void onBackPressed() {
        // 选择模式下按返回，以前会直接把整个相册关掉，勾了十几张的人以为要退出页面；
        // 先退出选择模式更符合相册习惯
        if (selectMode) {
            setSelectMode(false);
            return;
        }
        super.onBackPressed();
    }

    /** 当前这一批里今天入库的照片张数（reload 时算，标题用） */
    private int todayCount;

    private void setSelectMode(boolean on) {
        selectMode = on;
        if (!on) sel.clear();
        syncSelButtons();
        updateSelTitle();
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    /** 全选／全不选：sel 里存的是 uri 字符串，和 toggleSel 用的是同一个键 */
    private void toggleSelectAll() {
        if (items.isEmpty()) return;
        boolean all = sel.size() >= items.size();
        sel.clear();
        if (!all) {
            for (Uri u : items) sel.add(u.toString());
        }
        updateSelTitle();
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    private void toggleSel(int pos) {
        if (pos < 0 || pos >= items.size()) return;
        final String key = items.get(pos).toString();
        if (sel.contains(key)) sel.remove(key);
        else sel.add(key);
        updateSelTitle();
        if (adapter != null) adapter.notifyDataSetChanged();
        // 全取消后仍留在选择模式、标题显示「选择照片」：这符合大多数相册的操作习惯
    }

    /**
     * 多选/普通两种状态的按钮显隐只写这一处。
     * 以前「刚进页面」「切模式」「重扫回来」各抄一遍，加一个按钮就得改三处，漏一处那个按钮
     * 就会在普通状态下一直挂着头顶（或者进了多选还看得见）
     */
    private void syncSelButtons() {
        for (TextView b : normalBtns) {
            if (b != null) b.setVisibility(selectMode ? TextView.GONE : TextView.VISIBLE);
        }
        if (allBtn != null) allBtn.setVisibility(selectMode ? TextView.VISIBLE : TextView.GONE);
        if (delBtn != null) delBtn.setVisibility(selectMode ? TextView.VISIBLE : TextView.GONE);
        if (shareBtn != null) shareBtn.setVisibility(selectMode ? TextView.VISIBLE : TextView.GONE);
        if (cancelBtn != null) cancelBtn.setVisibility(selectMode ? TextView.VISIBLE : TextView.GONE);
    }

    /** 把选中的几张一起发出去（走系统分享面板，微信/QQ/邮件都能接） */
    private void shareSelected() {
        if (sel.isEmpty()) {
            toast("先点选要分享的照片");
            return;
        }
        final java.util.List<Uri> uris = new ArrayList<>();
        int skipped = 0;
        for (String key : sel) {
            Uri u = Uri.parse(key);
            if (!items.contains(u)) { skipped++; continue; }   // 多选期间被别处删掉的就不再发
            uris.add(u);
        }
        // 少发的张数以前一声不响：选了 12 张、中途有 3 张被别处删掉，实际只发出去 9 张，
        // 发的人以为 12 张都发了，收的人也不会数。跟「分享单条记录缺图会提示」同一口径
        if (skipped > 0) {
            toast("有 " + skipped + " 张选完后又不在相册里了，这次只发 " + uris.size() + " 张");
        }
        if (uris.isEmpty()) {
            toast("选中的照片已经不在了，重新选一下");
            return;
        }
        // 微信一次塞太多张会直接失败、也容易把对方手机内存拖垮，先挡一道
        if (uris.size() > 20) {
            toast("一次最多分享 20 张，先少选几张");
            return;
        }
        if (uris.size() == 1) {
            // 一张时走单图分享：有些应用（备忘录、部分 IM）不认 SEND_MULTIPLE
            Intent one = new Intent(Intent.ACTION_SEND);
            one.setType("image/*");
            one.putExtra(Intent.EXTRA_STREAM, uris.get(0));
            one.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivity(Intent.createChooser(one, "分享照片"));
            } catch (Throwable t) {
                toast("没有能接收照片的应用");
            }
            return;
        }
        Intent i = new Intent(Intent.ACTION_SEND_MULTIPLE);
        i.setType("image/*");
        i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, new ArrayList<>(uris));
        // 多图分享必须把每个 uri 也放进 ClipData：只给 EXTRA_STREAM 时，接收方拿不到
        // 逐张的读权限，很多机型上对方打开就是空图（单图分享靠 EXTRA_STREAM 一般够用）
        android.content.ClipData cd = null;
        for (Uri u : uris) {
            android.content.ClipData.Item item = new android.content.ClipData.Item(u);
            if (cd == null) {
                cd = new android.content.ClipData("照片", new String[]{"image/*"}, item);
            } else {
                cd.addItem(item);
            }
        }
        if (cd != null) i.setClipData(cd);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(i, "分享 " + uris.size() + " 张照片"));
        } catch (Throwable t) {
            toast("没有能接收照片的应用");
        }
    }

    /** 标题点击：按项目（子目录）筛。只有一个项目目录时不必弹 */
    private void pickSubFilter() {
        final java.util.List<String> names = new ArrayList<>();
        names.add("全部照片");
        names.addAll(subDirs);
        if (names.size() <= 1) {
            toast("照片都在相簿根目录，没有分项目的");
            return;
        }
        int checked = 0;
        if (subFilter != null) {
            int at = names.indexOf(subFilter);
            if (at > 0) checked = at;
        }
        // 菜单上带张数，选的时候仍按纯项目名索引（否则「3号楼（12 张）」这种标签对不上记录）
        String[] labels = new String[names.size()];
        labels[0] = names.get(0);
        for (int i = 1; i < names.size(); i++) {
            String n = names.get(i);
            Integer total = subCounts.get(n);
            labels[i] = total == null || total <= 0 ? n : n + "（" + total + " 张）";
        }
        new AlertDialog.Builder(this)
                .setTitle("按项目筛选")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    // 选中的项目在这期间可能已经被删光了：那就退回全部，
                    // 否则会停在一个不存在的项目上、列表永远是空的
                    if (which > 0 && !subDirs.contains(names.get(which))) which = 0;
                    subFilter = which == 0 ? null : names.get(which);
                    saveSub(subFilter);
                    d.dismiss();
                    sDirty = true;
                    lastReloadMs = 0;
                    reload();
                })
                // 日期这档和项目筛是两件事：同一个弹窗里给个开关，不额外占标题栏的位置
                // 日期这档和项目筛是两件事：同一个弹窗里给个开关，不额外占标题栏的位置。
                // 按「全部 → 今天 → 近 7 天 → 全部」循环，一个按钮就够
                .setNeutralButton(dayLabelNext(), (d, w) -> {
                    dayFilter = dayFilter == 0 ? 1 : dayFilter == 1 ? 7 : 0;
                    getSharedPreferences(SP_STATE, MODE_PRIVATE).edit()
                            .putInt(SP_TODAY, dayFilter).apply();
                    sDirty = true;
                    lastReloadMs = 0;
                    reload();
                    toast(dayFilter == 0 ? "已恢复全部日期"
                            : dayFilter == 1 ? "只看今天入库的照片" : "只看近 7 天的照片");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 日期档位按钮的下一个动作：全部 → 今天 → 近 7 天 → 全部 */
    private String dayLabelNext() {
        return dayFilter == 0 ? "只看今天" : dayFilter == 1 ? "看近 7 天" : "看全部日期";
    }

    /** 列表空着时说什么：按「只看今天 / 某个项目 / 全部」三种口径各给一句 */
    private String emptyMsg() {
        if (!items.isEmpty()) return "";
        if (dayFilter == 1) {
            return subFilter == null
                    ? "今天还没有照片；点标题里的「看全部日期」可以看以前的"
                    : "「" + subFilter + "」今天还没有照片；点标题可切项目或看全部日期";
        }
        if (dayFilter == 7) {
            return subFilter == null
                    ? "近 7 天没有照片；点标题里的下一档可以看全部日期"
                    : "「" + subFilter + "」近 7 天没有照片；点标题可切项目或看全部日期";
        }
        return subFilter == null ? "还没有拍过照片，在相机页拍一张就行"
                : "「" + subFilter + "」还没有照片；再点标题可以切回全部";
    }

    private void updateSelTitle() {
        if (selectMode) {
            titleView.setText(sel.isEmpty() ? "选择照片" : "已选 " + sel.size() + " 张");
            delBtn.setText(sel.isEmpty() ? "删除" : "删除(" + sel.size() + ")");
            if (shareBtn != null) shareBtn.setText(sel.isEmpty() ? "分享" : "分享(" + sel.size() + ")");
            if (allBtn != null) {
                // 张数按当前列表算：重扫后 items 变了，按钮文案要跟着回「全选」
                allBtn.setText(!items.isEmpty() && sel.size() >= items.size() ? "全不选" : "全选");
            }
        } else {
            String t = (subFilter == null ? "我的照片" : subFilter)
                    + (dayFilter == 1 ? " · 今天" : dayFilter == 7 ? " · 近 7 天" : "");
            // 只有真有今天的照片才带上，零张时标题保持干净；已经只看今天了就不用再报一遍
            String today = (dayFilter == 0 && todayCount > 0) ? "（今日 " + todayCount + "）" : "";
            titleView.setText(items.size() == 0 ? t : t + " " + items.size() + today);
        }
    }

    private void deleteSelected() {
        if (sel.isEmpty()) {
            toast("先点选要删的照片");
            return;
        }
        final List<Uri> picked = new ArrayList<>();
        final List<String> pnames = new ArrayList<>();
        for (String key : sel) {
            Uri u = Uri.parse(key);
            if (items.contains(u)) {
                picked.add(u);
                pnames.add(nameFor(u));
            }
        }
        if (picked.isEmpty()) {
            toast("选中的照片已经不在了，重新选一下");
            setSelectMode(false);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("删除 " + picked.size() + " 张照片？")
                // 回收站只在 Android 11 以上、且相册开着回收站时才有；老系统删了就是真删
                .setMessage("台账里这几条记录会一起删掉；Android 11 以上、相册开着回收站时还能找回。")
                .setPositiveButton("删除", (d, w) -> {
                    // Android 11 起删相册照片要么是本应用自己创建的，要么得让系统弹它的确认框；
                    // 以前直接 delete 抛 RecoverableSecurityException 被 catch 吞掉，
                    // 照片还在、台账却按「系统里已经没有了」提示，等于变相骗人
                    if (Build.VERSION.SDK_INT >= 30) {
                        pendingDelNames.clear();
                        pendingDelNames.addAll(pnames);
                        try {
                            android.app.PendingIntent pi = MediaStore.createDeleteRequest(
                                    getContentResolver(), picked);
                            startIntentSenderForResult(pi.getIntentSender(), REQ_DEL_PICKED,
                                    null, 0, 0, 0);
                            return;
                        } catch (Throwable ignored) {
                            // 拿不到系统请求就退回去走直删
                        }
                    }
                    final android.app.Activity act = this;
                    pool.execute(() -> {
                        if (isFinishing()) return;
                        // 台账只清真正删掉的那几条：被系统拦下的那些照片还在相簿里，
                        // 记录先删了就变成「有照片、没台账」，册子再也对不上
                        java.util.List<Uri> goneUris = new java.util.ArrayList<>();
                        java.util.List<String> goneNames = new java.util.ArrayList<>();
                        for (int i = 0; i < picked.size(); i++) {
                            Uri u = picked.get(i);
                            try {
                                if (act.getContentResolver().delete(u, null, null) > 0) {
                                    goneUris.add(u);
                                    if (i < pnames.size()) goneNames.add(pnames.get(i));
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        if (!goneNames.isEmpty()) RecordStore.removeByNames(act, goneNames);
                        final int goneFinal = goneUris.size();
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            lastReloadMs = 0;      // 这次必须真刷新，别被去抖挡掉
                            setSelectMode(false);
                            reload();
                            if (goneFinal == picked.size()) toast("已删除 " + goneFinal + " 张");
                            else toast("删掉 " + goneFinal + " 张，有 "
                                    + (picked.size() - goneFinal) + " 张系统不让删（相册权限受限），照片还在");
                        });
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_DEL_PICKED) {
            // 系统删照片的确认框回来了。RESULT_OK 只代表「确认了」，不代表这几张都删掉了：
            // 系统那页可以逐张取消勾选，用户只留一张没删、其它删掉，回来照样是 RESULT_OK。
            // 以前这里不看实际结果，把 pendingDelNames 全清出账台——照片还在相簿里，
            // 台账却没这条了，日报/CSV 再也对不上，正是别处一直在防的「有照片、没台账」。
            // 现在逐张回查相簿：确实不在的才清台账。
            if (resultCode == RESULT_OK && !pendingDelNames.isEmpty()) {
                final java.util.List<String> pend = new java.util.ArrayList<>(pendingDelNames);
                pendingDelNames.clear();
                // 回查要查库：以前在主线程里逐张调一次 MediaStore（每张一次跨进程 query），
                // 多选删三十张时删完界面要白一下才回来。这里整段搬到后台，而且只查一次库拿全部文件名
                pool.execute(() -> {
                    final java.util.Set<String> alive = ImageSaver.albumNames(this);
                    int gone = 0;
                    int unknown = 0;
                    java.util.List<String> really = new java.util.ArrayList<>();
                    for (String n : pend) {
                        if (n == null || n.isEmpty()) {
                            // 名字取不到就没法回查相簿：既不能清台账（照片可能还在），也不算「没删」
                            unknown++;
                            continue;
                        }
                        // 一次查库失败（相册服务异常、权限刚被收回）：没法断定谁被删了，
                        // 整批都按「未知」处理，台账原样留着，别趁一次异常把记录清空
                        if (alive == null) {
                            unknown++;
                            continue;
                        }
                        if (!alive.contains(n)) {
                            really.add(n);      // 只放真正不在相簿里的名字，绝不能放 ""
                            gone++;
                        }
                    }
                    if (!really.isEmpty()) {
                        try {
                            RecordStore.removeByNames(this, really);
                        } catch (Throwable ignored) {
                        }
                    }
                    final int gf = gone, uf = unknown, left = pend.size() - gone - unknown;
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (gf == 0) toast(uf > 0 ? "没法确认哪几张真删掉了，台账先留着" : "照片还在，没有删除");
                        else if (left == 0) toast("已删除 " + gf + " 张");
                        else toast("删掉 " + gf + " 张，有 " + left + " 张没删（台账保留）");
                        lastReloadMs = 0;
                        setSelectMode(false);
                        reload();
                    });
                });
            } else {
                toast("没有删除");
                pendingDelNames.clear();
                lastReloadMs = 0;
                setSelectMode(false);
                reload();
            }
        }
    }

    private TextView hint;
    private Runnable hintHide;

    private void toast(String s) {
        if (s == null || s.isEmpty()) return;
        // 生成 PDF、批量删除这些都跑在线程池里，谁漏一处 runOnUiThread 去碰 hint 视图就是一次
        // CalledFromWrongThreadException 崩溃。这里统一挡一道，后台调用自动回主线程再提示
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            runOnUiThread(() -> toast(s));
            return;
        }
        if (hint == null) {
            android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        hint.setText(s);
        hint.setVisibility(android.view.View.VISIBLE);
        hint.setAlpha(0f);
        hint.animate().alpha(1f).setDuration(120).start();
        if (hintHide != null) hint.removeCallbacks(hintHide);
        hintHide = () -> hint.animate().alpha(0f).setDuration(220)
                .withEndAction(() -> hint.setVisibility(android.view.View.GONE)).start();
        hint.postDelayed(hintHide, 1900);
    }

    private float density = 0f;

    private int d(float dp) {
        if (density == 0f) density = getResources().getDisplayMetrics().density;
        return Math.round(dp * density);
    }

    private class Adapter extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int pos, View cv, ViewGroup parent) {
            ImageView iv;
            if (cv instanceof ImageView) {
                iv = (ImageView) cv;
            } else {
                iv = new ImageView(GalleryActivity.this);
                iv.setLayoutParams(new GridView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, d(118)));
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setBackgroundColor(UiKit.chipBg());
            }
            final Uri uri = items.get(pos);
            final String key = uri.toString();
            if (selectMode && sel.contains(key)) {
                iv.setForeground(new ColorDrawable(0x661677FF));
            } else if (selectMode) {
                iv.setForeground(null);
            } else if (iv.getForeground() != null) {
                iv.setForeground(null);
            }
            iv.setTag(key);
            Bitmap b = cacheGet(key);
            if (b != null) {
                iv.setImageBitmap(b);
            } else if (failed.contains(key)) {
                iv.setImageBitmap(null);
            } else {
                iv.setImageBitmap(null);
                final ImageView target = iv;
                // 已经在排队解码的格子不重复提交，快速滑动时不会堆一串任务
                if (pending.add(key)) {
                    pool.execute(() -> {
                        try {
                            Bitmap t = thumb(uri);
                            if (t == null) {
                                if (failed.size() > 500) failed.clear();  // 长期使用别让这个集合无限涨
                                failed.add(key);
                                return;
                            }
                            cachePut(key, t);
                            runOnUiThread(() -> {
                                if (isFinishing() || isDestroyed()) return;
                                if (key.equals(String.valueOf(target.getTag()))) {
                                    target.setImageBitmap(t);
                                }
                            });
                        } finally {
                            pending.remove(key);
                        }
                    });
                }
            }
            return iv;
        }
    }

    /** 当前按哪个项目（子目录）筛；null = 全部。相簿里照片按项目分子目录，混着显示要滑很久 */
    private String subFilter;

    /** 上次筛的项目记下来：每进一次相簿都要重新点一遍会很烦 */
    private static final String SP_STATE = "gallery_state";
    private static final String SP_SUB = "sub";
    private static final String SP_TODAY = "today";

    private void saveSub(String v) {
        getSharedPreferences(SP_STATE, MODE_PRIVATE).edit()
                .putString(SP_SUB, v == null ? "" : v).apply();
    }
    /** 相簿里现有的项目目录名（标题点击时可选），每次重扫顺手重建 */
    private final java.util.LinkedHashSet<String> subDirs = new java.util.LinkedHashSet<>();
    /** 每个项目子目录里有几张照片（按项目筛选的菜单里显示） */
    private final java.util.Map<String, Integer> subCounts = new java.util.HashMap<>();

    private android.util.Size thumbSize;

    private Bitmap thumb(Uri uri) {
        try {
            if (thumbSize == null) {
                // 格子高度 118dp，按屏宽三分之一取够用的尺寸就行，太大会白占缓存
                int px = Math.max(d(120), Math.min(d(200),
                        getResources().getDisplayMetrics().widthPixels / 3));
                thumbSize = new android.util.Size(px, px);
            }
            if (Build.VERSION.SDK_INT >= 29) {
                return getContentResolver().loadThumbnail(uri, thumbSize, null);
            }
            // Android 7~9 走这条：content uri 的 getPath() 只是「/external/images/media/123」，
            // 拿它当文件路径 new File(...).exists() 永远是 false，缩略图格子就一片空白。
            // 直接用 ContentResolver 打开流解码。
            // 固定 8 倍太粗暴：手机拍的大图还好，截图/小图会被压得只剩一团糊。
            // 先读尺寸，再按格子需要的边长算取样倍数。
            BitmapFactory.Options b = new BitmapFactory.Options();
            b.inJustDecodeBounds = true;
            try (java.io.InputStream is = getContentResolver().openInputStream(uri)) {
                if (is == null) return null;
                BitmapFactory.decodeStream(is, null, b);
            }
            int sample = 1;
            int big = Math.max(b.outWidth, b.outHeight);
            int want = thumbSize.getWidth();
            // 尺寸没读出来（outWidth/outHeight 是 -1，或读到 0）：别再按 sample=1 整张解码，
            // 一张一亿像素的截图直接就把内存顶爆。取不到尺寸就当这张缩略图读不出来，走占位
            if (big <= 0) return null;
            while (big / sample > want * 2) sample *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            try (java.io.InputStream is = getContentResolver().openInputStream(uri)) {
                if (is == null) return null;
                return BitmapFactory.decodeStream(is, null, o);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
