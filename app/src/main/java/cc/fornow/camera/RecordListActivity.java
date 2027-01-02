package cc.fornow.camera;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 台账浏览：按时间倒序列出拍过的照片记录，点一条直接跳到那张照片。
 * 之前台账只有「导出 CSV」，想核对某条记录得自己在相册里翻文件名。
 */
public class RecordListActivity extends Activity {

    private final List<RecordStore.Rec> rows = new ArrayList<>();   // 过滤后的结果
    private final List<RecordStore.Rec> all = new ArrayList<>();    // 全部记录
    /** 0 全部、1 今日、2 只看有问题 */
    private int scope = 0;
    private String projectFilter;

    /** 上次筛的项目/范围记下来，下次进台账接着用（不然每次都要重新点一遍） */
    private static final String SP_STATE = "ledger_state";
    private static final String SP_PROJECT = "project";
    private static final String SP_SCOPE = "scope";
    private static final String SP_ASC = "timeAsc";

    private void saveFilterState() {
        getSharedPreferences(SP_STATE, MODE_PRIVATE).edit()
                .putString(SP_PROJECT, projectFilter == null ? "" : projectFilter)
                .putInt(SP_SCOPE, scope)
                .putBoolean(SP_ASC, timeAsc).apply();
    }
    private String query = "";
    private android.widget.EditText search;
    private final List<TextView> chips = new ArrayList<>();
    /** 按时间正序（旧→新）看台账；默认新→旧，跟拍照的时间感一致 */
    private boolean timeAsc;
    private TextView orderBtn;
    private TextView titleView;
    /** 标题的「基准串」（总条数 + 今日 + 已删），筛选后在此基础上补一句「筛出 N 条」 */
    private String titleBase = "照片台账";
    private ListView list;
    private TextView empty;
    private Adapter adapter;
    /** 搜索命中用的时间格式：每条记录第一次被搜到时都要格式化，原来每次 new 一个 */
    private static final ThreadLocal<java.text.SimpleDateFormat> HIT_FMT =
            new ThreadLocal<java.text.SimpleDateFormat>() {
                @Override protected java.text.SimpleDateFormat initialValue() {
                    return new java.text.SimpleDateFormat("yy-MM-dd HH:mm", Locale.US);
                }
            };
    /** 列表行绑定反复用到的时间对象，复用避免滚动时每行分配 */
    private final Date rowDate = new Date();
    // 带年份（省两位）：工地上的台账常常跨年，一册里去年 12 月和今年 12 月都只写「12-18」时
    // 根本分不出是哪一年，翻回去核对就错行。左侧那列也因此加宽到 66dp
    private final SimpleDateFormat dayFmt = new SimpleDateFormat("yy-MM-dd", Locale.US);
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.US);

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
        titleView = UiKit.text(this, "照片台账", 17, UiKit.fg(), true);
        titleView.setOnClickListener(v -> onTitleTap());
        head.addView(titleView, new LinearLayout.LayoutParams(0, UiKit.WRAP, 1f));

        TextView add = UiKit.text(this, "补录", 13, UiKit.link(), false);
        add.setPadding(d(8), d(4), d(6), d(4));
        add.setOnClickListener(v -> manualAdd());
        head.addView(add);

        TextView export = UiKit.text(this, "导出", 13, UiKit.link(), false);
        export.setPadding(d(8), d(4), d(2), d(4));
        export.setOnClickListener(v -> promptExport());
        head.addView(export);
        root.addView(head, new LinearLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));

        // 搜索框：即时过滤施工内容/区域/项目/问题
        LinearLayout searchBox = new LinearLayout(this);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setPadding(d(14), d(2), d(14), d(6));
        FrameLayout sb = new FrameLayout(this);
        sb.setBackground(UiKit.round(UiKit.chipBg(), d(9)));
        search = new android.widget.EditText(this);
        search.setSingleLine(true);
        search.setBackground(null);
        search.setTextSize(13.5f);
        search.setHint("搜区域 / 内容 / 问题 / 地点 / 日期 / 来源（多词空格隔开）");
        search.setHintTextColor(UiKit.fgSub());
        search.setTextColor(UiKit.fg());
        search.setPadding(d(12), d(8), d(34), d(8));
        sb.addView(search, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));
        TextView clear = UiKit.text(this, "×", 16, UiKit.fgSub(), false);
        clear.setPadding(d(8), d(4), d(10), d(4));
        clear.setVisibility(TextView.GONE);
        clear.setOnClickListener(v -> {
            search.setText("");
            clear.setVisibility(TextView.GONE);
        });
        sb.addView(clear, new FrameLayout.LayoutParams(UiKit.WRAP, UiKit.WRAP,
                Gravity.RIGHT | Gravity.CENTER_VERTICAL));
        searchBox.addView(sb, new LinearLayout.LayoutParams(0, UiKit.WRAP, 1f));
        root.addView(searchBox, new LinearLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                query = e.toString().trim();
                clear.setVisibility(query.isEmpty() ? TextView.GONE : TextView.VISIBLE);
                // 记录多时每敲一个字都全量筛会跟不上手速，停手 180ms 再筛
                ui.removeCallbacks(filterTask);
                ui.postDelayed(filterTask, 180);
            }
        });

        // 筛选条：全部 / 今日 / 有问题 / 昨天 / 补录 / 项目 + 排序，一共 7 个按钮，
        // 360dp 的小屏上横排要 420dp 左右，以前是普通 LinearLayout：不换行也不滚动，
        // 最后一个「时间↑」直接被挤出屏幕，看不见也点不到（加「补录」之后更明显）。
        // 换成可横向滑动，档位再多也不会掉出屏幕
        android.widget.HorizontalScrollView barScroll =
                new android.widget.HorizontalScrollView(this);
        barScroll.setHorizontalScrollBarEnabled(false);
        barScroll.setFillViewport(false);
        barScroll.setClipToPadding(false);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(d(14), 0, d(14), d(8));
        // 切范围时把项目筛选一并清掉：以前只改 scope，项目还筛着，
        // 按钮显示「全部」却只剩一个项目的记录，看着像台账丢了数据
        // 接上上次的筛选：项目名/范围都存过。项目已经没了的话，下面 load 回来会退回全部
        projectFilter = getSharedPreferences(SP_STATE, MODE_PRIVATE)
                .getString(SP_PROJECT, "");
        if (projectFilter != null && projectFilter.trim().isEmpty()) projectFilter = null;
        scope = getSharedPreferences(SP_STATE, MODE_PRIVATE).getInt(SP_SCOPE, 0);
        if (scope < 0 || scope > 5) scope = 0;   // 0全部 1今日 2有问题 3昨天 4补录 5近7天
        timeAsc = getSharedPreferences(SP_STATE, MODE_PRIVATE).getBoolean(SP_ASC, false);

        addChip(bar, "全部", () -> { scope = 0; projectFilter = null; saveFilterState(); applyFilter(); });
        addChip(bar, "今日", () -> { scope = 1; projectFilter = null; saveFilterState(); applyFilter(); });
        addChip(bar, "有问题", () -> { scope = 2; projectFilter = null; saveFilterState(); applyFilter(); });
        // 「昨天」跟导出里的「昨天」同一口径（昨天 0 点到今天 0 点前），
        // 现场白天在工地、晚上回来复盘昨天，是最常用的一个范围
        addChip(bar, "昨天", () -> { scope = 3; projectFilter = null; saveFilterState(); applyFilter(); });
        // 「补录」= 没有照片、只有文字的记录。核账时要单独看这批（对不上照片的、
        // 需要补拍的都在里面），以前只能一条条点开看有没有「对应照片」
        addChip(bar, "补录", () -> { scope = 4; projectFilter = null; saveFilterState(); applyFilter(); });
        // 「近 7 天」：相册早就有这一档（复盘最近一周），台账却没有，同一个人两个页面
        // 数着不一样的档位；周会上要翻一周的照片和记录时，台账只能一档档点
        addChip(bar, "近7天", () -> { scope = 5; projectFilter = null; saveFilterState(); applyFilter(); });
        addChip(bar, "项目", () -> pickProject());
        // 排序：现场复盘常要从最早那张往后看，默认新→旧；点一下换向，选了就记住
        orderBtn = UiKit.text(this, timeAsc ? "时间↑" : "时间↓", 12.5f, UiKit.fgSub(), false);
        orderBtn.setGravity(Gravity.CENTER);
        orderBtn.setPadding(d(12), d(5), d(12), d(5));
        orderBtn.setBackground(UiKit.round(UiKit.chipBg(), d(11)));
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(UiKit.WRAP, UiKit.WRAP);
        olp.rightMargin = d(7);
        bar.addView(orderBtn, olp);
        orderBtn.setOnClickListener(v -> {
            timeAsc = !timeAsc;
            orderBtn.setText(timeAsc ? "时间↑" : "时间↓");
            saveFilterState();
            applyFilter();
        });
        barScroll.addView(bar, new android.widget.FrameLayout.LayoutParams(
                UiKit.WRAP, UiKit.WRAP));
        root.addView(barScroll, new LinearLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));

        empty = UiKit.text(this, "还没有拍照记录，拍一张就有了", 15, UiKit.fgSub(), false);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, d(40), 0, 0);

        list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> openRecord(rows.get(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            itemMenu(rows.get(pos));
            return true;
        });
        root.addView(list, new LinearLayout.LayoutParams(UiKit.MATCH, 0, 1f));
        root.addView(empty, new LinearLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));

        // 页面最上层加一条透明提示，跟主界面保持一致
        android.widget.FrameLayout shell = new android.widget.FrameLayout(this);
        shell.addView(root, new android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT));
        hint = UiKit.topHint(this, shell);
        setContentView(shell);
        load();
    }

    /** 加一个筛选按钮，返回它便于改文案（项目按钮会显示当前选的项目） */
    private TextView addChip(LinearLayout bar, String label, Runnable onClick) {
        TextView t = UiKit.text(this, label, 12.5f, UiKit.fgSub(), false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(d(12), d(5), d(12), d(5));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(UiKit.WRAP, UiKit.WRAP);
        lp.rightMargin = d(7);
        bar.addView(t, lp);
        t.setBackground(UiKit.round(UiKit.chipBg(), d(11)));
        t.setOnClickListener(v -> onClick.run());
        chips.add(t);
        return t;
    }

    private void pickProject() {
        final List<String> names = new ArrayList<>();
        java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<>();
        for (RecordStore.Rec r : all) {
            if (r.project != null && !r.project.trim().isEmpty()) set.add(r.project.trim());
        }
        names.add("全部项目");
        names.addAll(set);
        // 单选并标出当前选的是哪个：以前用 setItems，看不出现在筛的是谁，
        // 想确认一下就得挨个点
        int checked = 0;
        if (projectFilter != null) {
            int at = names.indexOf(projectFilter);
            if (at > 0) checked = at;
        }
        new AlertDialog.Builder(this)
                .setTitle("按项目筛选")
                .setSingleChoiceItems(names.toArray(new String[0]), checked, (d, which) -> {
                    projectFilter = which == 0 ? null : names.get(which);
                    saveFilterState();
                    d.dismiss();
                    applyFilter();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable filterTask = this::applyFilter;

    /** 台账可能有上千条，解析和统计放后台，主线程只贴结果 */
    private final java.util.concurrent.ExecutorService exec =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    /** 首帧先别喊「还没有记录」，异步读盘回来前显示读取中 */
    private boolean loaded;

    /** 照片已不在相簿里的记录：列表不显示，数量挂在标题上，点标题可手动清掉 */
    private final java.util.List<RecordStore.Rec> dead = new java.util.ArrayList<>();
    /** 本相簿名字表的短期缓存（见 load 里的注释）：只用来少查几次 MediaStore，不落盘 */
    private volatile java.util.Set<String> liveCache;
    private volatile long liveCacheMs;

    private void load() {
        load(false);
    }

    private long lastLoadAt;

    /**
     * silent：回来刷新时别再闪一次「正在读取台账…」、也别把列表藏起来，
     * 数据回来直接换上去。
     */
    private void load(boolean silent) {
        lastLoadAt = System.currentTimeMillis();
        if (!silent) {
            loaded = false;
            if (empty != null) {
                empty.setText("正在读取台账…");
                empty.setVisibility(View.VISIBLE);
            }
            if (list != null) list.setVisibility(View.GONE);
        }
        exec.execute(() -> {
            // 本相簿全量名字只查一次，拿这一份同时解决两件事：
            // ①「照片还在不在」——以前先查一份全设备 LIKE '小羽水印%' 的粗名单，
            //   不在名单里还要再查一次本相簿全量，一条记录最多两次跨进程 query，
            //   而且粗名单不限目录：「小羽水印相机备份」里留了同名照片时，
            //   本相簿早删干净了这条却一直显示在列表里，永远清不掉；
            // ②用户改过名/老版本命名/从别处导入的照片——按全量名字比对一样能判准，
            //   不再需要「不在粗名单里就查一次全量」这条补丁
            // 本相簿名字表 5 秒内复用：台账在 相机↔台账 之间来回切时 onResume 都会刷一次，
            // 每次都跨进程把整本相簿名字查一遍，照片多的时候（几千张）切页明显顿一下。
            // 真删了照片要立刻看到「已删」标记的，靠下拉刷新/重进页面即可，5 秒窗口不会瞒太久
            java.util.Set<String> live = liveCache;
            long cacheAge = System.currentTimeMillis() - liveCacheMs;
            if (live == null || cacheAge > 5000L || cacheAge < 0L) {
                live = ImageSaver.albumNames(this);
                if (live != null) {
                    liveCache = live;
                    liveCacheMs = System.currentTimeMillis();
                }
            }
            // 这份名单是什么时候查的：比它新的台账记录（刚拍完就切回台账）名字当然不在这份名单里，
            // 绝不能因此判成「照片已删」而藏起来
            final long liveMs = live != null ? liveCacheMs : 0L;
            final java.util.List<RecordStore.Rec> got = new java.util.ArrayList<>();
            final java.util.List<RecordStore.Rec> gone = new java.util.ArrayList<>();
            // 查不动（null）或一张都没查到（相册索引/权限异常）：都不做「已删」判断，
            // 免得把整本台账藏起来
            final boolean canJudge = live != null && !live.isEmpty();
            for (RecordStore.Rec r : RecordStore.list(this)) {
                // 照片在相簿里已经删掉的，台账列表里不再列（导出和日报仍用全量，留痕不丢）
                if (canJudge && !r.file.isEmpty() && r.ts < liveMs && !live.contains(r.file)) {
                    gone.add(r);
                    continue;
                }
                got.add(r);
            }
            final long start = startOfToday();
            int today = 0;
            for (RecordStore.Rec r : got) if (r.ts >= start) today++;
            final int todayN = today;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                loaded = true;
                dead.clear();
                dead.addAll(gone);
                all.clear();
                all.addAll(got);
                // 上次筛的项目在现有记录里一条都没有了（项目改名/记录被清）：退回全部，
                // 否则进来就是空列表，容易以为台账丢了
                if (projectFilter != null) {
                    boolean found = false;
                    for (RecordStore.Rec r : got) {
                        if (projectFilter.equals(r.project == null ? "" : r.project.trim())) {
                            found = true;
                            break;
                        }
                    }
                    if (!found) {
                        projectFilter = null;
                        saveFilterState();
                    }
                }
                titleBase = (got.isEmpty() ? "照片台账" : "照片台账 " + got.size()
                        + "（今日 " + todayN + "）")
                        + (gone.isEmpty() ? "" : " · 已删 " + gone.size());
                titleView.setText(titleBase);
                applyFilter();
            });
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 以前只有 onCreate 读一次台账：去相机拍几张再切回来，列表还是进页面时那几条，
        // 容易以为照片没进台账。读盘走 mtime 缓存，回来刷一次很便宜
        if (loaded && System.currentTimeMillis() - lastLoadAt > 800) load(true);
    }

    @Override
    protected void onDestroy() {
        exec.shutdownNow();
        ui.removeCallbacks(filterTask);
        super.onDestroy();
    }

    private void applyFilter() {
        if (!loaded) return;
        rows.clear();
        long start = startOfToday();
        long startY = UiKit.dayStart(1);
        // 与相册「近 7 天」同一口径：今天 0 点往前推 6 天（含今天共 7 天）
        long start7 = UiKit.dayStart(6);
        // 多个关键词用空格隔开：现场想「3号楼 钢筋」这种交叉着找，
        // 以前整串当一个子串去匹配，中间只要有空格就一条都搜不到
        String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
        String[] tokens = q.isEmpty() ? new String[0] : q.split("\\s+");
        for (RecordStore.Rec r : all) {
            if (scope == 1 && r.ts < start) continue;
            if (scope == 2 && (r.problem == null || r.problem.trim().isEmpty())) continue;
            if (scope == 3 && (r.ts < startY || r.ts >= start)) continue;
            // 与行内「【补录】」、详情页「无（文字补录）」、复制文本用的是同一个判据
            // （file 空即补录）：这里若自己再加 trim，file 里带空格时会出现
            // 列表说它是补录、行内却显示有图名的自相矛盾
            if (scope == 4 && r.file != null && !r.file.isEmpty()) continue;
            if (scope == 5 && r.ts < start7) continue;
            if (projectFilter != null && !projectFilter.equals(
                    r.project == null ? "" : r.project.trim())) continue;
            if (tokens.length > 0) {
                boolean miss = false;
                for (String tk : tokens) {
                    if (tk.isEmpty()) continue;
                    if (!hit(r, tk)) { miss = true; break; }
                }
                if (miss) continue;
            }
            rows.add(r);
        }
        // RecordStore.list 出来就是新→旧，反一下就是旧→新
        if (timeAsc) java.util.Collections.reverse(rows);
        adapter.notifyDataSetChanged();
        empty.setVisibility(rows.isEmpty() ? View.VISIBLE :
                (all.isEmpty() ? View.VISIBLE : View.GONE));
        if (rows.isEmpty() && !all.isEmpty()) {
            // 筛到一档没有记录时，只写「没有匹配的记录」等于让人自己猜是档位筛空了还是数据没了。
            // 按当前档位说一句该往哪点，比统一一句废话有用
            boolean searching = query != null && !query.trim().isEmpty();
            if (searching) {
                empty.setText("没有匹配的记录，换个关键词或筛选条件");
            } else if (scope == 3) {
                empty.setText("昨天没有记录；点「今日」或「全部」看看");
            } else if (scope == 4) {
                empty.setText("台账里没有只有文字的补录记录，每条都带着照片");
            } else if (scope == 5) {
                empty.setText("最近 7 天没有记录；点「全部」看更早的");
            } else if (projectFilter != null) {
                empty.setText("「" + projectFilter + "」在这个范围里没有记录，点「全部」换范围试试");
            } else {
                empty.setText("没有匹配的记录，换个关键词或筛选条件");
            }
        } else if (all.isEmpty() && !dead.isEmpty()) {
            // 记录都在，只是照片被删光了：以前这里照样写「还没有拍照记录」，
            // 看着像台账被清空了，其实标题上还挂着「已删 N」，点标题能清掉
            empty.setText("照片已从相册删掉了，" + dead.size()
                    + " 条记录还留在台账里（点标题可以清掉）");
        } else {
            empty.setText("还没有拍照记录，拍一张就有了");
        }
        list.setVisibility(rows.isEmpty() ? View.GONE : View.VISIBLE);
        // 筛选按钮高亮
        for (int i = 0; i < chips.size(); i++) {
            TextView t = chips.get(i);
            if (i < 6) {
                boolean on = (scope == i);
                t.setTextColor(on ? UiKit.link() : UiKit.fgSub());
                t.setBackground(UiKit.round(on ? UiKit.chipSelBg() : UiKit.chipBg(), d(11)));
            }
        }
        TextView projChip = chips.get(chips.size() - 1);
        // 项目名普遍很长：整串塞进筛选条会把这一行挤得换行、别的按钮跑出屏幕，
        // 只留前 6 个字加省略号，点开弹窗里能看到完整名字
        String pj = projectFilter == null ? "项目" : projectFilter;
        // 按码点截：项目名里带 emoji 时 substring 会把代理对劈成半个字符
        if (pj.codePointCount(0, pj.length()) > 6) {
            pj = pj.substring(0, pj.offsetByCodePoints(0, 6)) + "…";
        }
        projChip.setText(pj);
        projChip.setTextColor(projectFilter == null ? UiKit.fgSub() : UiKit.link());
        projChip.setBackground(UiKit.round(
                projectFilter == null ? UiKit.chipBg() : UiKit.chipSelBg(), d(11)));
        // 筛选/搜索之后标题还写着「共 320 条（今日 5）」，看的人分不清眼前这 3 条
        // 到底是整本台账还是筛出来的；导出菜单里已经写「当前筛选结果（N 条）」，
        // 标题这里一直缺这一句。改成筛过之后补一段「筛出 N 条」
        if (titleView != null) {
            titleView.setText(rows.size() != all.size()
                    ? titleBase + " · 筛出 " + rows.size() + " 条" : titleBase);
        }
    }

    /** 点标题：有已删照片的记录时，问一句要不要从台账里清掉（清掉会先备份） */
    private void onTitleTap() {
        if (dead.isEmpty()) {
            toast("台账里没有照片已删的记录");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("有 " + dead.size() + " 条照片已删的记录")
                .setMessage("这些照片已经不在相簿里了，所以列表里没有列出来。\n\n"
                        + "要不要从台账里彻底清掉？清掉前会先备份到应用目录的 records_deleted.jsonl，"
                        + "需要时还能捞回来；清掉后导出 CSV 和日报也不再包含它们。")
                .setPositiveButton("清掉", (d, w) -> purgeDead())
                .setNegativeButton("先留着", null)
                .show();
    }

    private void purgeDead() {
        final java.util.List<RecordStore.Rec> gone = new java.util.ArrayList<>(dead);
        final java.util.List<String> names = new java.util.ArrayList<>();
        for (RecordStore.Rec r : gone) if (!r.file.isEmpty()) names.add(r.file);
        if (names.isEmpty()) return;
        exec.execute(() -> {
            RecordStore.archive(this, gone);
            RecordStore.removeByNames(this, names);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                dead.clear();
                toast("已清掉 " + names.size() + " 条（备份在应用目录）");
                load();
            });
        });
    }

    /** 每个条目的七个字段拼成一份小写文本缓存，敲一个键只扫一遍，不再 7 次 toLowerCase */
    private static boolean hit(RecordStore.Rec r, String q) {
        String low = r.lowText;
        if (low == null) {
            // 文件名也要进搜索：台账、CSV、日报里都列着「小羽水印_20261218_083506.jpg」，
            // 想按照片名把某一条翻出来时，以前只搜文字字段，文件名里的数字一个都搜不到
            // 日期也要能搜：台账每行都印着「26-12-30 14:22」，想按某一天把记录捞出来时，
            // 以前输入日期一条都搜不到。格式跟行里显示的一致，yy-MM-dd 和 MM-dd 都能命中
            low = (r.ts > 0 ? HIT_FMT.get().format(new Date(r.ts)) : "")
                    + "\u0001" + (r.file == null ? "" : r.file)
                    + "\u0001" + (r.area == null ? "" : r.area)
                    + "\u0001" + (r.content == null ? "" : r.content)
                    + "\u0001" + (r.project == null ? "" : r.project)
                    + "\u0001" + (r.problem == null ? "" : r.problem)
                    + "\u0001" + (r.loc == null ? "" : r.loc)
                    + "\u0001" + (r.unit == null ? "" : r.unit)
                    + "\u0001" + (r.weather == null ? "" : r.weather)
                    // 来源也要能搜：核一遍「哪些是文字补录、没有照片」时，
                    // 输入「补录」就该一次捞出来，不用逐条点开看
                    + "\u0001" + srcText(r);
            low = low.toLowerCase(Locale.US);
            r.lowText = low;
        }
        return low.contains(q);
    }

    private static long startOfToday() {
        return UiKit.dayStart(0);
    }

    /** 按文件名反查相册里的 uri，找到了就打开看大图 */
    private void openRecord(RecordStore.Rec r) {
        if (r.file == null || r.file.isEmpty()) {
            toast("这条是文字补录，没有照片");
            return;
        }
        Uri u = uriOf(r.file);
        if (u == null) {
            toast("这张照片在相册里找不到了，可能已被删除");
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(u, "image/*");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Throwable t) {
            toast("这台手机没有看图的应用");
        }
    }

    /** 在本相簿里定位这条记录的那张照片（限定目录，实现见 {@link ImageSaver#findInAlbum}） */
    private Uri uriOf(String name) {
        return ImageSaver.findInAlbum(this, name, null);
    }

    /**
     * 文字补录：现场漏了、晚上巡视没灯拍不了，就手工登记一条，
     * 台账、CSV、日报里都算进去，只是没有照片。
     */
    private void manualAdd() {
        final WmConfig cfg = WmConfig.load(this);
        // 锁定/归档的工程是「封存、只许查看」：补录会往这条工程里新增一条今天的记录，
        // 台账上就出现「锁定之后还冒出来的记录」，跟承诺的锁定语义直接冲突，
        // 事后也没法凭台账判断哪条是封存前的。这里先拦住，告诉用户怎么恢复
        String block = ProjectStore.blockReason(this, cfg);
        if (!block.isEmpty()) {
            toast(block + "；文字补录也算往这条工程里加新记录，先解锁或取消归档再补");
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(20), d(8), d(20), 0);

        final android.widget.EditText eArea = field(box, "施工区域", cfg.area);
        final android.widget.EditText eContent = field(box, "施工内容", cfg.content);
        final android.widget.EditText eProblem = field(box, "检查问题（没有问题就留空）", cfg.problem);

        TextView note = UiKit.text(this, "这条没有照片，只是在台账里登记文字，导出 CSV 和生成日报时会算进去。",
                11, UiKit.fgSub(), false);
        note.setPadding(0, d(8), 0, 0);
        box.addView(note);

        // 校验不通过时只提示、不关闭弹窗：以前点「登记」直接关掉对话框，刚填的字全没了，得重来一遍
        final android.app.AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("文字补录")
                .setView(new android.widget.ScrollView(this) {{ addView(box); }})
                .setPositiveButton("登记", null)
                .setNegativeButton("取消", null)
                .create();
        dlg.setOnShowListener(shown -> dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String area = eArea.getText().toString().trim();
                    String content = eContent.getText().toString().trim();
                    if (area.isEmpty() && content.isEmpty()) {
                        toast("区域和内容至少填一个，不然日报里认不出是什么");
                        return;
                    }
                    RecordStore.Rec r = new RecordStore.Rec();
                    r.ts = System.currentTimeMillis();
                    // 项目名要和拍照记录一致：以前这里取的是「项目条的名字」（简称），
                    // 而拍照记录存的是项目全名，日报/CSV 里同一个项目会被拆成两行，
                    // 项目条没匹配上时干脆是空的。优先用当前配置里的全名。
                    String pj = cfg.project == null ? "" : cfg.project.trim();
                    if (pj.isEmpty()) pj = ProjectStore.currentName(this, cfg);
                    r.project = pj;
                    r.unit = cfg.unit == null ? "" : cfg.unit;
                    r.area = area;
                    r.content = content;
                    r.problem = eProblem.getText().toString().trim();
                    r.loc = cfg.loc == null ? "" : cfg.loc;
                    r.weather = cfg.weather == null ? "" : cfg.weather;
                    r.file = "";
                    r.src = "manual";
                    // add 返回 false（存储满、目录不可写）时以前照样提示「已登记」、
                    // 还往内存列表里插了一条，看着像记录成功了，退出页面重进就没了
                    if (!RecordStore.add(this, r)) {
                        toast("登记失败：台账文件写不进去，检查一下可用存储空间");
                        return;
                    }
                    // 以前 load() 会把整本台账重读一遍（几千条时卡一下、闪「正在读取」）
                    // 新记录本来就排最前，直接插进去重算筛选即可
                    if (loaded) {
                        all.add(0, r);
                        int today = 0;
                        long start = startOfToday();
                        for (RecordStore.Rec x : all) if (x.ts >= start) today++;
                        titleBase = (all.isEmpty() ? "照片台账"
                                : "照片台账 " + all.size() + "（今日 " + today + "）")
                                + (dead.isEmpty() ? "" : " · 已删 " + dead.size());
                        // 先把基准串更新好再 applyFilter：反过来的话标题上的「筛出 N 条」会被旧串盖掉
                        applyFilter();
                        // 补录的是今天这一刻的记录，而当前筛的可能是「昨天 / 有问题 / 某个项目」，
                        // 列表里根本看不到它。以前一律只说「已登记到台账」，用户翻不到会以为没存上
                        toast(rows.contains(r) ? "已登记到台账"
                                : "已登记，但它不在当前筛选里，点「全部」能看到");
                    } else {
                        load();
                        toast("已登记到台账");
                    }
                    dlg.dismiss();
                }));
        dlg.show();
    }

    /** 长按一条：看详情 / 改记录 / 打开照片 / 复制信息（现场直接粘到微信里发给施工方核对） */
    private void itemMenu(final RecordStore.Rec r) {
        // 这条记录带着能解析的坐标时才多给一项「地图上查看位置」：老记录、没给定位权限时
        // 地点栏是空的或者只有地址文字，摆个点了就报错的菜单项没意义
        final double[] geo = WeatherFetcher.parseGeo(r.loc);
        // 「重新加水印」放最后：水印上项目名/时间写错了，重新套一遍比重新拍一张省事，
        // 也不动原照片（新存的是一张新照片，老记录还留着）
        final String[] items = geo == null
                ? new String[]{"查看详情", "修改记录", "打开照片", "复制这条信息", "分享这条记录",
                "重新加水印"}
                : new String[]{"查看详情", "修改记录", "打开照片", "复制这条信息", "分享这条记录",
                "在地图上查看位置", "重新加水印"};
        new AlertDialog.Builder(this)
                .setTitle("这条记录")
                .setItems(items, (d, which) -> {
                    if (which == 0) detail(r);
                    else if (which == 1) edit(r);
                    else if (which == 2) openRecord(r);
                    else if (which == 3) copyRecord(r);
                    else if (which == 4) shareRecord(r);
                    else if (which == 5 && geo != null) openMap(r, geo);
                    else rewater(r);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 用台账里记下的坐标打开地图：现场核对「这张到底在哪个位置拍的」时，
     * 以前只能把「北纬30.12345 东经111.23456」自己复制出去找地图输一遍
     */
    /** 把这条记录的照片送回「加水印」页重新套一遍水印（改错的栏目不用重拍） */
    private void rewater(final RecordStore.Rec r) {
        if (r.file == null || r.file.isEmpty()) {
            toast("这条是文字补录，没有照片，没法重新加水印");
            return;
        }
        Uri u = uriOf(r.file);
        if (u == null) {
            toast("这张照片在相册里找不到了，可能已被删除");
            return;
        }
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.putExtra(MainActivity.EXTRA_ADD_PHOTO, u.toString());
            // 复用已有的主界面实例，别在后台栈里再叠一个
            i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            startActivity(i);
        } catch (Throwable t) {
            toast("打不开加水印页");
        }
    }

    private void openMap(final RecordStore.Rec r, double[] geo) {
        if (geo == null) return;
        String label = raw(r.area).isEmpty() ? raw(r.project) : raw(r.area);
        // 只编码标签文字，经纬度和 q= 里的逗号保持原样：整个 q 一起编码，有些地图 App 认不出来
        String uri = "geo:" + geo[0] + "," + geo[1] + "?q=" + geo[0] + "," + geo[1]
                + (label.isEmpty() ? "" : "(" + Uri.encode(label) + ")");
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(uri)));
        } catch (Throwable t) {
            // 没装地图应用，或者系统把这台机器上的 geo: 拦掉了
            toast("这台手机没有能打开地图的应用");
        }
    }

    /** 拼文本用的时间格式：整份台账一起复制时，原来是每条记录 new 一个格式化器 */
    private static final ThreadLocal<java.text.SimpleDateFormat> SUMMARY_FMT =
            new ThreadLocal<java.text.SimpleDateFormat>() {
                @Override protected java.text.SimpleDateFormat initialValue() {
                    return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                            java.util.Locale.US);
                }
            };

    /** 一条记录的可粘贴文本：时间、项目、区域、内容、问题、照片名、校验码，一眼能对 */
    private static String summaryOf(RecordStore.Rec r) {
        java.text.SimpleDateFormat f = SUMMARY_FMT.get();
        StringBuilder sb = new StringBuilder();
        // 时间戳缺失时别印 1970-01-01 / 1970-01-01 08:00，那看着像一条真记录
        sb.append("时间：").append(r.ts > 0 ? f.format(new java.util.Date(r.ts))
                : "缺失（这条记录没有时间戳）").append('\n');
        String pj = raw(r.project);
        if (!pj.isEmpty()) sb.append("项目：").append(pj).append('\n');
        String area = raw(r.area);
        if (!area.isEmpty()) sb.append("区域：").append(area).append('\n');
        String ct = raw(r.content);
        if (!ct.isEmpty()) sb.append("内容：").append(ct).append('\n');
        String pb = raw(r.problem);
        if (!pb.isEmpty()) sb.append("问题：").append(pb).append('\n');
        sb.append("照片：").append(r.file == null || r.file.isEmpty() ? "无（文字补录）" : r.file);
        String code = RecordStore.code(r);
        if (!code.isEmpty()) sb.append('\n').append("校验码：").append(code);
        return sb.toString();
    }

    /** 把当前筛选结果整段拼成文字复制走（发群、贴日志都省得一条条点） */
    private void copyAllRows() {
        if (rows.isEmpty()) {
            toast("当前筛选没有记录，没什么可复制的");
            return;
        }
        // 先拍快照：拼串和写剪贴板期间，用户还可能继续改筛选
        final java.util.List<RecordStore.Rec> snap = new java.util.ArrayList<>(rows);
        StringBuilder sb = new StringBuilder();
        for (RecordStore.Rec r : snap) {
            if (sb.length() > 0) sb.append("\n\n");
            sb.append(summaryOf(r));
        }
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (cm == null) {
                toast("这台手机没有可用的剪贴板");
                return;
            }
            cm.setPrimaryClip(android.content.ClipData.newPlainText("水印台账", sb.toString()));
            // 这条提示带条数，和系统「已复制」预览说的不是同一件事，33 以上也照说
            toast("已复制 " + snap.size() + " 条，去微信/文档里粘贴");
        } catch (Throwable t) {
            toast("复制失败：" + (t == null ? "系统剪贴板不可用" : UiKit.err(t)));
        }
    }

    private void copyRecord(RecordStore.Rec r) {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (cm == null) {
                toast("这台手机没有可用的剪贴板");
                return;
            }
            cm.setPrimaryClip(android.content.ClipData.newPlainText("水印记录", summaryOf(r)));
            // Android 13 起系统自己会在屏幕底部弹一个「已复制」的预览，再 toast 一句就是两条重叠
            if (Build.VERSION.SDK_INT < 33) toast("已复制，去微信/文档里粘贴就行");
        } catch (Throwable t) {
            toast("复制失败：" + (t.getMessage() == null ? "系统剪贴板不可用" : t.getMessage()));
        }
    }

    /**
     * 把这条记录整条发出去（微信、钉钉、邮件、备忘录都能接）。
     * 以前只能先「复制这条信息」再自己找地方粘贴：临时给施工方发一条、
     * 或往监理群里报一条，手上没有输入法可用的时候就很别扭。
     */
    private void shareRecord(RecordStore.Rec r) {
        String text = summaryOf(r);
        // 照片还在相簿里就一起发出去：监理群里报一条，光有文字对方还得再要图，
        // 图里本来就印着项目、区域、时间、天气和校验码
        Uri photo = null;
        if (r.file != null && !r.file.isEmpty()) {
            photo = uriOf(r.file);
            // 照片被系统清理或用户自己删了：原来这里静默降级成「只发文字」，
            // 发的人以为图一起发出去了，对方收到的却是一条没图的记录。
            // 和「打开照片」「重新加水印」两处保持同一口径，先明说一句
            if (photo == null) toast("照片已不在相册里，这条只发文字");
        }
        try {
            Intent it = new Intent(Intent.ACTION_SEND);
            if (photo != null) {
                it.setType("image/jpeg");
                it.putExtra(Intent.EXTRA_STREAM, photo);
                // 一部分系统要求把 uri 也放进 clipData 才真正授出读权限
                it.setClipData(android.content.ClipData.newRawUri("水印照片", photo));
                it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } else {
                it.setType("text/plain");
            }
            // 主题带上日期：收到邮件/消息列表里一眼能认出是哪一天的哪条
            it.putExtra(Intent.EXTRA_SUBJECT, "水印记录 "
                    + new SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                    .format(new java.util.Date(r.ts)));
            it.putExtra(Intent.EXTRA_TEXT, text);
            startActivity(Intent.createChooser(it, "分享这条记录"));
        } catch (Throwable t) {
            // 没有能接收的应用时 createChooser 会抛 ActivityNotFoundException；
            // 带图失败再退一步，只发文字，总比什么都没发出去强
            if (photo != null) {
                try {
                    Intent it = new Intent(Intent.ACTION_SEND);
                    it.setType("text/plain");
                    it.putExtra(Intent.EXTRA_TEXT, text);
                    startActivity(Intent.createChooser(it, "分享这条记录"));
                    return;
                } catch (Throwable ignored) {
                }
            }
            toast("这台手机没有能接收这条记录的应用");
        }
    }

    /** 改区域 / 内容 / 问题（照片上的水印改不了，这里只改台账数据） */
    private void edit(final RecordStore.Rec src) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(20), d(8), d(20), 0);

        final android.widget.EditText eArea = field(box, "施工区域", src.area);
        final android.widget.EditText eContent = field(box, "施工内容", src.content);
        final android.widget.EditText eProblem = field(box, "检查问题", src.problem);

        if (src.file != null && !src.file.isEmpty()) {
            TextView fnote = UiKit.text(this, "对应照片：" + src.file, 11, UiKit.fgSub(), false);
            fnote.setPadding(0, d(8), 0, 0);
            box.addView(fnote);
        }
        TextView note = UiKit.text(this, "只改台账里的文字记录，照片上已经印上去的水印不会变；要改水印请重拍。",
                11, UiKit.fgSub(), false);
        note.setPadding(0, d(8), 0, 0);
        box.addView(note);

        // 同样：改成空值或没写成功都不关窗，别让用户白填一遍
        final android.app.AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("修改记录")
                .setView(new android.widget.ScrollView(this) {{ addView(box); }})
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();
        dlg.setOnShowListener(shown -> dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String oa = src.area, oc = src.content, op = src.problem;
                    src.area = eArea.getText().toString().trim();
                    src.content = eContent.getText().toString().trim();
                    src.problem = eProblem.getText().toString().trim();
                    if (src.area.isEmpty() && src.content.isEmpty()) {
                        src.area = oa;
                        src.content = oc;
                        src.problem = op;
                        toast("区域和内容至少要留一个，不然这条记录就认不出是什么了");
                        return;
                    }
                    if (RecordStore.update(this, src)) {
                        toast("已改，台账/导出/日报都按新内容");
                        // 条目数没变、时间也没变，只要重算一遍筛选，不用把整本台账重读一遍
                        if (loaded) {
                            src.lowText = null;      // 内容变了，搜索缓存要重算
                            applyFilter();
                        } else {
                            load();
                        }
                    } else {
                        // 没写进文件就把内存里改的先还原，免得界面显示假象
                        src.area = oa;
                        src.content = oc;
                        src.problem = op;
                        toast("没改成功：这条可能已经不在了，或者台账文件写不进去（看下存储空间）");
                        // 弹窗不关：上面那句注释写的就是「没写成功也不关窗」，
                        // 以前这里一路 dismiss，用户辛苦打的字跟着没了，得重填一遍
                        return;
                    }
                    dlg.dismiss();
                }));
        dlg.show();
    }

    private android.widget.EditText field(LinearLayout box, String label, String value) {
        TextView l = UiKit.text(this, label, 12, UiKit.fgSub(), false);
        l.setPadding(0, d(10), 0, d(4));
        box.addView(l);
        android.widget.EditText e = new android.widget.EditText(this);
        e.setText(value == null ? "" : value);
        e.setTextSize(14);
        e.setTextColor(UiKit.fg());
        e.setBackground(UiKit.round(UiKit.chipBg(), d(9)));
        e.setPadding(d(12), d(9), d(12), d(9));
        e.setMinLines(1);
        e.setMaxLines(3);
        box.addView(e, new LinearLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));
        return e;
    }

    private void detail(RecordStore.Rec r) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        StringBuilder sb = new StringBuilder();
        sb.append("时间：").append(r.ts > 0 ? f.format(new Date(r.ts))
                : "缺失（这条记录没有时间戳）").append('\n');
        // 栏目没填就留空，不要拿「—」顶上去：空着才是真的空
        sb.append("项目：").append(raw(r.project)).append('\n');
        sb.append("单位：").append(raw(r.unit)).append('\n');
        sb.append("区域：").append(raw(r.area)).append('\n');
        sb.append("内容：").append(raw(r.content)).append('\n');
        sb.append("问题：").append(raw(r.problem)).append('\n');
        sb.append("地点：").append(raw(r.loc)).append('\n');
        sb.append("天气：").append(raw(r.weather)).append('\n');
        // 来源一眼能分清是拍的、从相册加的，还是纯文字补录的，对账时省得猜
        // 老记录或外部写入的 src 可能认不出来，这里别硬当成「相机拍摄」：
        // CSV 那头的兜底写的是「相册加水印」，两处对不上会让人怀疑记录被改过
        sb.append("来源：").append(srcText(r)).append('\n');
        // 补录没有照片，码本来就是空的（尺寸+文字才算出码），直接留白会让人以为码丢了
        String code = RecordStore.code(r);
        sb.append("校验码：").append(code.isEmpty() ? "无（文字补录没有照片指纹）" : code);
        if (!RecordStore.consistent(r)) {
            // 校验码是拍照时按当时的水印文字算的。之后在台账里改过区域/内容/问题，
            // 照片上印的还是老文字，两边就对不上了——这里说清楚，别让甲方验码时一头雾水
            sb.append("（台账文字已改，与照片上印的不一致）");
        }
        sb.append('\n');
        // 签名单独一行说清楚：校验码谁都能重算，签名只有这台机器签得出来，
        // 两者都通过才算「照片文字没被改、而且是本机拍的」
        int sig = RecordStore.sigState(r);
        // 文字补录没有照片、也没有宽高，签名本来就不适用：以前落到「未签名（老记录…）」那档，
        // 用户会以为这条记录漏签了、想补签也补不了
        boolean noPhoto = r.w <= 0 || r.h <= 0;
        sb.append("数字签名：").append(
                        noPhoto ? "无（文字补录没有照片，不需要签名）"
                                : sig == 2 ? "✓ 验签通过（本机私钥签的，内容与拍照时一致）"
                                : sig == 0 ? "✗ 验签不通过（内容被改过，或不是这台机器签的）"
                                : sig == 3 ? "本机验不了（换过设备或重装，钥匙不在了，签名本身还在）"
                                : "未签名（老记录，或这台机器不支持签名）")
                .append('\n');
        String fp = SealKey.fingerprint();
        if (!fp.isEmpty()) sb.append("公钥指纹：").append(fp).append('\n');
        // 文字补录本来就没有图，直接说明清楚
        if (r.w > 0 && r.h > 0) {
            sb.append("文件：").append(raw(r.file)).append('\n');
            sb.append("尺寸：").append(r.w).append("×").append(r.h);
        } else {
            sb.append("照片：无（文字补录，台账/日报/CSV 都计入）");
        }
        android.app.AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("记录详情")
                .setMessage(sb.toString())
                .setPositiveButton("关闭", null);
        // 文字补录本来就没有照片，给个「打开照片」按钮点下去只会提示找不到
        if (r.w > 0 && r.h > 0 && r.file != null && !r.file.trim().isEmpty()) {
            b.setNeutralButton("打开照片", (d, w) -> openRecord(r));
        }
        b.show();
    }

    /** 导出还是走原来的范围 + 项目选择，这里只是给个入口 */
    private void promptExport() {
        // 「昨天」单列：给甲方补一份前一天的台账时，以前只能导「近7天」再自己删掉今天的行
        // 第一项导「屏幕上这一份」：按项目/问题/关键词筛过之后，只想把这个子集交给甲方，
        // 以前只能导全部再回 Excel 里删行
        final String[] scopes = {"当前筛选结果（" + rows.size() + " 条）", "今天", "昨天", "近7天", "全部",
                "复制当前筛选结果（文字）"};
        new AlertDialog.Builder(this)
                .setTitle("导出 CSV 台账")
                .setItems(scopes, (d, which) -> {
                    // 最后一项是复制文字：往监理群报一批记录时，导出 CSV 还得再打开电脑，
                    // 这里直接一整段贴进微信/文档
                    if (which == scopes.length - 1) {
                        copyAllRows();
                        return;
                    }
                    if (which == 0) {
                        // 主线程先拍一份快照：后台线程写文件期间用户还可能继续改筛选
                        doExport(0L, Long.MAX_VALUE, "_筛选",
                                new java.util.ArrayList<>(rows));
                        return;
                    }
                    int w = which - 1;
                    long now = System.currentTimeMillis();
                    long from;
                    long to = now;
                    if (w == 0) {
                        from = startOfToday();
                    } else if (w == 1) {
                        // 昨天 0 点到今天 0 点前 1 毫秒：和日报「昨天」同一口径，今天的记录不能混进来
                        from = UiKit.dayStart(1);
                        to = UiKit.dayStart(0) - 1L;
                    } else if (w == 2) {
                        from = UiKit.dayStart(6);
                    } else {
                        from = 0L;
                    }
                    final String tag = w == 0 ? "_今天"
                            : w == 1 ? "_昨天" : w == 2 ? "_近7天" : "";
                    doExport(from, to, tag, null);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** @param only 非空时按这份记录集合导出（当前筛选结果），忽略 from/to/projectFilter */
    private void doExport(final long from, final long to, final String tag,
                          final java.util.List<RecordStore.Rec> only) {
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("导出中")
                .setMessage("正在写 CSV…")
                .setCancelable(false)
                .create();
        dlg.show();
        new Thread(() -> {
            String msg;
            try {
                // exportCsv 自己会在名字后面拼「_日期_时分.csv」，这里再拼一遍时间戳，
                // 导出的文件就变成「照片台账_今天_20261218_1243_20261218_1243.csv」
                // 当前正在按项目筛选时，导出的也该是这一个项目：
                // 以前传 null，界面上只看 A 项目，导出来的 CSV 里混着别的项目
                String pj = only != null ? null
                        : (projectFilter == null ? null : projectFilter.trim());
                int n = only != null
                        ? RecordStore.exportCsv(this, only, "照片台账" + tag)
                        : RecordStore.exportCsv(this, from, to, pj, "照片台账" + tag);
                // 0 条时 exportCsv 直接返回、根本没写文件，再说「已导出 0 条」会让人去下载目录里翻空文件；
                // 写盘失败它返回 -1，以前和 0 一起被说成「没有记录」，用户会以为真没数据
                msg = n == 0 ? (only != null ? "当前筛选没有记录，没有生成文件"
                        : "这个时间段没有记录，没有生成文件")
                        : n < 0 ? "导出失败：下载目录写不进去，检查一下存储权限和空间"
                        : "已导出 " + n + " 条 · 下载/小羽水印相机"
                          + (pj == null ? "" : "（项目：" + pj + "）")
                          + (only != null ? "（筛选结果）" : "");
            } catch (Throwable t) {
                msg = "导出失败：" + UiKit.err(t);
            }
            final String m = msg;
            runOnUiThread(() -> {
                // 先关框再判页面：这个「导出中」框不可取消，页面提前退出时直接 return，
                // 框就挂在这个已销毁的 Activity 上，系统报窗口泄漏
                try { if (dlg.isShowing()) dlg.dismiss(); } catch (Throwable ignored) { }
                if (isFinishing() || isDestroyed()) return;
                toast(m);
                load();
            });
        }).start();
    }

    /** 来源的中文说法：详情显示、台账搜索共用一处，别两处口径不一样 */
    private static String srcText(RecordStore.Rec r) {
        String s = r.src == null ? "" : r.src.trim();
        return "manual".equals(s) ? "文字补录"
                : "add".equals(s) ? "相册加水印"
                : "cam".equals(s) ? "相机拍摄" : "未标注";
    }

    /** 原样返回（去掉首尾空白），空就是空字符串 */
    private static String raw(String s) {
        return s == null ? "" : s.trim();
    }

    private TextView hint;
    private Runnable hintHide;

    private void toast(String s) {
        if (s == null || s.isEmpty()) return;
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

    /** 「小羽水印_20261212_091000.jpg」→「20261212_091000」，只留能对着相册看的部分 */
    private static String shortFileOf(String file) {
        if (file == null || file.isEmpty()) return "";
        String s = file;
        // 「小羽水印_」是 5 个字符，以前写 substring(6)，多砍掉一位，
        // 于是 20261212_091002 显示成 0261212_091002，看着像少了个 2
        if (s.startsWith("小羽水印_")) s = s.substring(5);
        int dot = s.lastIndexOf('.');
        if (dot > 0) s = s.substring(0, dot);
        return s;
    }

    private int d(float dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    private class Adapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int pos, View cv, ViewGroup parent) {
            Holder h;
            if (cv instanceof LinearLayout) {
                h = (Holder) cv.getTag();
            } else {
                LinearLayout row = new LinearLayout(RecordListActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(d(16), d(11), d(16), d(11));
                row.setBackgroundColor(UiKit.cardBg());

                LinearLayout left = new LinearLayout(RecordListActivity.this);
                left.setOrientation(LinearLayout.VERTICAL);
                TextView t1 = UiKit.text(RecordListActivity.this, "", 12, UiKit.fgSub(), false);
                TextView t2 = UiKit.text(RecordListActivity.this, "", 11, UiKit.fgSub(), false);
                left.addView(t1);
                left.addView(t2);
                row.addView(left, new LinearLayout.LayoutParams(d(66), UiKit.WRAP));

                LinearLayout mid = new LinearLayout(RecordListActivity.this);
                mid.setOrientation(LinearLayout.VERTICAL);
                TextView main = UiKit.text(RecordListActivity.this, "", 14, UiKit.fg(), true);
                main.setSingleLine(true);
                main.setEllipsize(android.text.TextUtils.TruncateAt.END);
                TextView sub = UiKit.text(RecordListActivity.this, "", 11.5f, UiKit.fgSub(), false);
                // 项目名普遍很长，单行会被截成「…综合整治项…」，看着像名字写错了；改成两行
                sub.setSingleLine(false);
                sub.setMaxLines(2);
                sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
                mid.addView(main);
                mid.addView(sub);
                row.addView(mid, new LinearLayout.LayoutParams(0, UiKit.WRAP, 1f));

                TextView arrow = UiKit.text(RecordListActivity.this, "›", 18, UiKit.fgSub(), false);
                arrow.setPadding(d(6), 0, 0, 0);
                row.addView(arrow);

                h = new Holder(t1, t2, main, sub, row);
                row.setTag(h);
                cv = row;
            }
            RecordStore.Rec r = rows.get(pos);
            // 同一行的时间/日期共用一个 Date：滚动时每行原来要 new 两个 Date 对象
            // 同上：没有时间戳的记录别在列表里显示成 1970 年那一行
            rowDate.setTime(r.ts);
            h.day.setText(r.ts > 0 ? dayFmt.format(rowDate) : "--");
            h.time.setText(r.ts > 0 ? timeFmt.format(rowDate) : "--");
            // 标题只拼真实填过的栏目：施工内容没填就只显示区域，不要拿「—」或者别的栏目顶上
            String a = r.area == null ? "" : r.area.trim();
            String c = r.content == null ? "" : r.content.trim();
            boolean manual = r.file == null || r.file.isEmpty();
            String title = a.isEmpty() ? c : (c.isEmpty() ? a : a + " · " + c);
            h.main.setText((manual ? "【补录】" : "") + title);
            // 副标题同样按「有才拼、没有就不拼」：以前项目名没填时会显示「— · 问题：…」
            String pj = raw(r.project);
            String loc = raw(r.loc);
            StringBuilder sb = new StringBuilder(pj);
            if (r.problem != null && !r.problem.trim().isEmpty()) {
                sb.append(sb.length() > 0 ? " · " : "").append("问题：").append(r.problem.trim());
                h.sub.setTextColor(UiKit.danger());
            } else if (manual) {
                sb.append(sb.length() > 0 ? " · " : "").append("无照片");
                h.sub.setTextColor(UiKit.fgSub());
            } else {
                if (!loc.isEmpty()) sb.append(sb.length() > 0 ? " · " : "").append(loc);
                h.sub.setTextColor(UiKit.fgSub());
            }
            if (!manual) {
                // 把照片文件名（20261212_091000）挂在后面，一眼就能对上相册里那张。
                // 拼接放在同一次 setText 里：以前先 setText(项目/地点) 再 getText()+图名
                // 设第二次，每行都多一次 measure/layout；项目、地点、问题全空时还会在
                // 副标题开头留下「  · 」两个空格加一个点，看着像排版坏了
                String fn = shortFileOf(r.file);
                if (!fn.isEmpty()) sb.append(sb.length() > 0 ? "  · 图 " : "图 ").append(fn);
            }
            h.sub.setText(sb);
            h.row.setBackgroundColor(pos % 2 == 0 ? UiKit.cardBg() : UiKit.rowAlt());
            return cv;
        }
    }

    private static class Holder {
        final TextView day, time, main, sub;
        final LinearLayout row;

        Holder(TextView a, TextView b, TextView c, TextView e, LinearLayout r) {
            day = a;
            time = b;
            main = c;
            sub = e;
            row = r;
        }
    }
}
