package cc.fornow.camera;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** 水印编辑页：行内直接改字，改完即保存（不弹输入框） */
@android.annotation.SuppressLint({"ViewConstructor", "ClickableViewAccessibility"})
public class WatermarkEditPage extends LinearLayout {

    public interface Host {
        void onCfgChanged();
        void onPickLogo();
        void onDone();
        void onCheckUpdate();
        void onExportStyles();
        void onImportStyles();

        /** 解锁了「点一下改时间」（连续点 7 次交流群），让照片页立刻把时间胶囊显示出来 */
        void onTimeEditUnlocked();
    }

    private final Context ctx;
    private final WmConfig cfg;
    private final Host host;
    private LinearLayout list;
    /** 输入历史建议的去抖计时器：每敲一个字都重排一遍太费，停手 140ms 再弹 */
    private android.os.Handler histHandler;
    private Runnable histRunnable;
    private String histKey;
    private String histQuery;

    private final android.os.Handler saveHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable persistRunnable;
    /** 栏目表（名字/开关/顺序）写回当前样式的去抖：改名时每敲一个字都写盘太频繁 */
    private Runnable rowsPersistRunnable;
    private LinearLayout styleBox;        // 水印样式设置（滑块）
    private boolean styleOpen = false;
    private LinearLayout stylePanel;      // 样式方案折叠面板
    private String focusRowId;
    /** 天气栏「空/非空」待写盘的值：见 persistWeatherFlags */
    private boolean weatherBlankPending;
    /** 上面那个开关有待写盘：flush 时才不会把「用户清空过天气」的状态误写回「要天气」 */
    private boolean weatherPersistPending;
    private Runnable weatherPersistRunnable;
    /**
     * 「点进栏目就清空」用到的三个变量：清的是哪一栏、原来是什么字、用户到底敲没敲。
     * 一个字都没敲就离开（多半是点错了）要把原来的内容放回去。
     */
    private String clearKey;
    private String clearVal;
    private boolean clearTyped;
    /** 我们在往输入框里写文本（清空 / 还原原值）：这一下不是用户输入，不能落盘、不能算「敲过」 */
    private boolean valueSetByUs;
    private WmConfig.Row draggingRow;
    private View draggingView;
    private boolean stylesOpen = false;

    public WatermarkEditPage(Context c, WmConfig cfg, Host host) {
        super(c);
        this.ctx = c;
        this.cfg = cfg;
        this.host = host;
        this.persistRunnable = () -> cfg.save(c);
        this.rowsPersistRunnable = () -> WmStyleStore.updateRows(c, cfg);
        setOrientation(VERTICAL);
        setBackgroundColor(UiKit.pageBg());
        build();
        // 点空白处：焦点离开输入框就顺手收键盘
        setOnTouchListener((v, e) -> {
            if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                View f = findFocus();
                if (f instanceof EditText) {
                    if (!inside((EditText) f, e.getRawX(), e.getRawY())) {
                        f.clearFocus();
                        UiKit.hideIme(f);
                    }
                }
            }
            return false;
        });
    }

    private boolean inside(View v, float rawX, float rawY) {
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        return rawX >= loc[0] && rawX <= loc[0] + v.getWidth()
                && rawY >= loc[1] && rawY <= loc[1] + v.getHeight();
    }

    private int d(float v) { return UiKit.dpi(ctx, v); }

    /** 配色列表是否展开（重建列表时保持展开状态） */
    /** 配色列表默认展开，进编辑页就能看见色卡 */
    private boolean paletteOpen = true;
    /** 配色行的即时更新用：点色卡只换色标与勾选，不重建整页（重建会把页面滚回顶部） */
    private final java.util.List<TextView> paletteChecks = new java.util.ArrayList<>();
    private TextView paletteNameView, paletteArrow;
    private TextView styleArrow, stylesArrow;
    private View palettePrimBlock, paletteAccBlock;

    /** 列表滚动位置：重建列表后要回到原处，否则点一下配色整页跳回顶部 */
    private ScrollView scroll;

    private void build() {
        scroll = new ScrollView(ctx);
        ScrollView sv = scroll;
        sv.setFillViewport(true);
        sv.setBackgroundColor(UiKit.pageBg());
        list = new LinearLayout(ctx);
        list.setOrientation(VERTICAL);
        list.setOnTouchListener((v, e) -> {
            if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                View f = findFocus();
                if (f instanceof EditText && !inside((EditText) f, e.getRawX(), e.getRawY())) {
                    f.clearFocus();
                    UiKit.hideIme(f);
                }
            }
            return false;
        });
        sv.addView(list, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));
        addView(sv, new LayoutParams(UiKit.MATCH, 0, 1f));

        rebuildList();

        View bdiv = new View(ctx);
        bdiv.setBackgroundColor(UiKit.divider());
        addView(bdiv, new LayoutParams(UiKit.MATCH, Math.max(1, d(0.6f))));

        LinearLayout bottom = new LinearLayout(ctx);
        bottom.setOrientation(HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setBackgroundColor(UiKit.pageBg());
        bottom.setPadding(d(20), d(10), d(20), d(12));

        TextView reset = UiKit.text(ctx, "恢复默认", 12, UiKit.fgSub(), false);
        reset.setGravity(Gravity.CENTER);
        reset.setPadding(d(10), d(6), d(10), d(6));
        reset.setOnClickListener(v -> confirmReset());
        bottom.addView(reset, new LayoutParams(UiKit.WRAP, UiKit.WRAP));

        View gap = new View(ctx);
        bottom.addView(gap, new LayoutParams(0, 1, 1f));

        TextView done = UiKit.text(ctx, "完成", 16, Color.WHITE, true);
        done.setGravity(Gravity.CENTER);
        done.setBackground(UiKit.round(UiKit.link(), d(8)));
        done.setOnClickListener(v -> {
            cfg.save(ctx);
            host.onCfgChanged();
            host.onDone();
        });
        bottom.addView(done, new LayoutParams(0, d(44), 1f));
        addView(bottom, new LayoutParams(UiKit.MATCH, UiKit.WRAP));
    }

    private void confirmReset() {
        new AlertDialog.Builder(ctx)
                .setTitle("恢复默认水印")
                .setMessage("项目名称、施工区域、施工内容、单位恢复为默认栏目和默认顺序，其他内容清空。")
                .setNegativeButton("取消", null)
                .setPositiveButton("恢复", (dd, w) -> {
                    cfg.project = WmConfig.DEF_PROJECT;
                    cfg.area = WmConfig.DEF_AREA;
                    cfg.content = WmConfig.DEF_CONTENT;
                    cfg.unit = WmConfig.DEF_UNIT;
                    cfg.problem = "";
                    cfg.weather = "";
                    // 恢复默认把天气也清空了，这里记成「用户不要天气」，否则一返回相机页，
                    // 自动天气立刻又把「毛毛雨 5℃」填回来，等于没恢复
                    WeatherFetcher.setOff(ctx, true);
                    WeatherFetcher.markFetched(ctx);
                    cfg.showLogo = true; cfg.showProject = true; cfg.showUnit = true;
                    cfg.rows = WmConfig.defaultRows();
                    // 以前只换了栏目，真凶在这儿：模板还是「极简/考勤」那些，配色还是自定义色，
                    // 点「恢复默认」看着完全没变
                    cfg.template = WmConfig.TPL_ENGINEERING;
                    cfg.colorPrimary = 0;
                    cfg.colorAccent = 0;
                    cfg.styleName = "";
                    cfg.resetLayout();
                    LogoStore.reset(ctx);
                    cfg.save(ctx);
                    host.onCfgChanged();
                    rebuildList();
                }).show();
    }

    public void rebuildList() {
        if (list == null) return;
        final int keepY = scroll == null ? 0 : scroll.getScrollY();
        list.removeAllViews();
        Bitmap logo = LogoStore.load(ctx);

        boolean isEng = WmConfig.TPL_ENGINEERING.equals(cfg.template);
        addStyleSection();
        addSettingsSection();
        addRow(rowProject());
        if (isEng) {
            addRow(rowLogo(logo));
            addRow(editRow("工程名称", cfg.project, cfg.showProject, v -> {
                cfg.showProject = v; flagsChanged(); }, "不填则水印不显示项目名", s -> {
                cfg.project = s; save(); }, false, "project"));
            addRowsSection();
            // 单位页脚只有工程卡会画；其它版式写「填了会印在水印页脚」是错的，
            // 用户填完照片上找不到单位，会以为没保存。这里按版式换提示，填的内容仍然记进台账
            addRow(editRow("单位名称", cfg.unit, cfg.showUnit, v -> {
                cfg.showUnit = v; flagsChanged(); },
                    WmConfig.templateUsesUnit(cfg.template)
                            ? "填了会印在水印页脚"
                            : "这个版式不印单位，只记进台账", s -> {
                cfg.unit = s; save(); }, false, "unit"));
        } else {
            if (WmConfig.templateUsesTitle(cfg.template)) {
                addRow(editRow("标题", cfg.project, true, null, "不填用默认标题", s -> {
                    cfg.project = s; save(); }, false, "project"));
            }
            addRowsSection();
            // 非工程版式一个单位字都不画（WatermarkTemplates 里根本没有 cfg.unit），
            // 以前这里还挂着一个「显示单位」开关：拨过来拨过去照片一点不变，看着像开关坏了。
            // 这些版式只保留「填了会记进台账」的输入，不给假开关
            addRow(editRow("单位名称", cfg.unit, cfg.showUnit, null,
                    "这个版式不印单位，填了只记进台账", s -> {
                cfg.unit = s; save(); }, false, "unit"));
        }
        // 自定义版式：校验码印不印由用户自己定（执勤、考勤是固定印，不用问）。
        // 以前这行写在「工程卡」分支里面，自定义版式根本进不去那个分支，开关永远出不来
        if (WmConfig.TPL_CUSTOM.equals(cfg.template)) addRow(rowVerifyToggle());


        // 底部一排：检查更新 / 云盘 / 开源地址，三等分
        LinearLayout bottomRow = new LinearLayout(ctx);
        bottomRow.setOrientation(HORIZONTAL);
        bottomRow.setGravity(Gravity.CENTER_VERTICAL);
        bottomRow.setPadding(d(12), d(10), d(12), d(4));

        TextView upd = UiKit.text(ctx, "检查更新", 14, UiKit.link(), false);
        upd.setGravity(Gravity.CENTER);
        upd.setPadding(d(4), d(12), d(4), d(12));
        upd.setOnClickListener(v -> host.onCheckUpdate());
        bottomRow.addView(upd, new LayoutParams(0, UiKit.WRAP, 1f));

        // 更新占位是 GitHub，国内经常打不开；这里给一个「云盘」直达，装包不用再记链接
        TextView cloud = UiKit.text(ctx, "云盘", 14, UiKit.link(), false);
        cloud.setGravity(Gravity.CENTER);
        cloud.setPadding(d(4), d(12), d(4), d(12));
        cloud.setOnClickListener(v -> {
            try {
                android.content.Intent i = new android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(UpdateChecker.FOLDER_URL));
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Throwable e) {
                // 没浏览器就把文件夹地址念出来，别点了没反应
                UiKit.hint(ctx, "打不开浏览器，云盘文件夹：" + UpdateChecker.FOLDER_URL);
            }
        });
        bottomRow.addView(cloud, new LayoutParams(0, UiKit.WRAP, 1f));

        TextView repo = UiKit.text(ctx, "开源地址", 14, UiKit.link(), false);
        repo.setGravity(Gravity.CENTER);
        repo.setPadding(d(4), d(12), d(4), d(12));
        repo.setOnClickListener(v -> {
            try {
                android.content.Intent i = new android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://github.com/fornow330/XiaoYuCamera"));
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Throwable e) {
                // 没有浏览器就退回到「把地址念出来」，别点了没反应
                UiKit.hint(ctx, "打不开浏览器，仓库地址：github.com/fornow330/XiaoYuCamera");
            }
        });
        bottomRow.addView(repo, new LayoutParams(0, UiKit.WRAP, 1f));
        list.addView(bottomRow);

        TextView tip = UiKit.text(ctx, "小羽水印相机 · fornow", 12, UiKit.fgSub(), false);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(d(4), d(6), d(4), d(2));
        list.addView(tip);

        // 版本号单独一行，紧挨在交流群上面
        TextView ver = UiKit.text(ctx, "版本 v" + BuildConfig.VERSION_NAME, 12, UiKit.fgSub(), false);
        ver.setGravity(Gravity.CENTER);
        ver.setPadding(d(4), 0, d(4), d(4));
        list.addView(ver);

        TextView group = UiKit.text(ctx, "交流群：728403008", 12, UiKit.fgSub(), false);
        group.setGravity(Gravity.CENTER);
        group.setPadding(d(4), 0, d(4), d(22));
        // 隐藏开关：连续点 7 次交流群才放出行时间胶囊，解锁一次就永久保留
        final int[] taps = {0};
        final Runnable resetTaps = () -> taps[0] = 0;
        group.setOnClickListener(v -> {
            taps[0]++;
            group.removeCallbacks(resetTaps);
            group.postDelayed(resetTaps, 2000);
            if (taps[0] >= 7) {
                taps[0] = 0;
                if (DevFlags.timeEditUnlocked(ctx)) {
                    UiKit.hint(ctx, "时间修改本来就是开着的");
                } else {
                    DevFlags.unlockTimeEdit(ctx);
                    UiKit.hint(ctx, "已开启：选照片后点时间胶囊可以改时间");
                }
                host.onTimeEditUnlocked();
            }
        });
        group.setOnLongClickListener(v -> {
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager)
                        ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("QQ群", "728403008"));
                UiKit.hint(ctx, "群号已复制" );
            } catch (Throwable ignored) { }
            return true;
        });
        list.addView(group);

        if (scroll != null) {
            final int targetY = keepY;
            scroll.post(() -> scroll.getViewTreeObserver().addOnGlobalLayoutListener(
                    new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                        @Override public void onGlobalLayout() {
                            scroll.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                            int max = Math.max(0, list.getHeight() - scroll.getHeight());
                            scroll.scrollTo(0, Math.max(0, Math.min(targetY, max)));
                        }
                    }));
        }
    }

    /** 预览立即刷新，落盘延迟合并（连续输入不再每个字都写一次磁盘） */
    /* ---------------- 水印样式方案 ---------------- */

    private void addSettingsSection() {
        LinearLayout styleHead = new LinearLayout(ctx);
        styleHead.setOrientation(HORIZONTAL);
        styleHead.setGravity(Gravity.CENTER_VERTICAL);
        styleHead.setPadding(d(24), d(20), d(22), d(14));
        TextView st = UiKit.text(ctx, "水印样式设置", 16, UiKit.fg(), true);
        styleHead.addView(st, new LayoutParams(0, UiKit.WRAP, 1f));
        TextView arrow = UiKit.text(ctx, styleOpen ? "收起 ▴" : "展开 ▾", 14, UiKit.fgSub(), false);
        styleArrow = arrow;
        styleHead.addView(arrow);
        styleHead.setOnClickListener(v -> {
            styleOpen = !styleOpen;
            arrow.setText(styleOpen ? "收起 ▴" : "展开 ▾");
            styleBox.setVisibility(styleOpen ? VISIBLE : GONE);
        });
        list.addView(styleHead);

        styleBox = new LinearLayout(ctx);
        styleBox.setOrientation(VERTICAL);
        styleBox.setPadding(d(24), 0, d(24), d(24));
        styleBox.setVisibility(styleOpen ? VISIBLE : GONE);

        TextView label = UiKit.text(ctx, "水印大小  " + Math.round(cfg.widthRatio * 100) + "%（占图片宽度）",
                14, UiKit.fgSub(), false);
        styleBox.addView(label);
        SeekBar sb = new SeekBar(ctx);
        sb.setMax(Math.round((WmConfig.MAX_RATIO - WmConfig.MIN_RATIO) * 100));
        sb.setProgress(Math.round(cfg.widthRatio * 100) - Math.round(WmConfig.MIN_RATIO * 100));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int prog, boolean fromUser) {
                int pct = Math.round(WmConfig.MIN_RATIO * 100) + prog;
                cfg.widthRatio = pct / 100f;
                label.setText("水印大小  " + pct + "%（占图片宽度）");
                host.onCfgChanged();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {
                // 水印大小是「尺寸/位置」这一组，要写回 updateLayout；以前这里调的是
                // updateLook（只存透明度/配色/校验码开关），拖完大小再切一趟样式回来，
                // 尺寸又被样式里的旧宽度顶回去，看着像滑杆白拖了
                WmStyleStore.updateLayout(ctx, cfg);
                cfg.save(ctx);
            }
        });
        styleBox.addView(sb, new LayoutParams(UiKit.MATCH, d(40)));

        TextView opLabel = UiKit.text(ctx, "水印透明度  " + Math.round(cfg.opacity * 100) + "%",
                14, UiKit.fgSub(), false);
        opLabel.setPadding(0, d(6), 0, 0);
        styleBox.addView(opLabel);
        SeekBar opSb = new SeekBar(ctx);
        opSb.setMax(Math.round((WmConfig.MAX_OPACITY - WmConfig.MIN_OPACITY) * 100));
        opSb.setProgress(Math.round(cfg.opacity * 100) - Math.round(WmConfig.MIN_OPACITY * 100));
        opSb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int prog, boolean fromUser) {
                int pct = Math.round(WmConfig.MIN_OPACITY * 100) + prog;
                cfg.opacity = pct / 100f;
                opLabel.setText("水印透明度  " + pct + "%");
                host.onCfgChanged();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {
                // 透明度是样式的一部分：只 cfg.save 的话，切到别的样式再切回来，
                // 样式里存的旧透明度会把刚调的盖回去（上一根「水印大小」滑杆就是这么写回的）
                WmStyleStore.updateLook(ctx, cfg);
                cfg.save(ctx);
            }
        });
        styleBox.addView(opSb, new LayoutParams(UiKit.MATCH, d(40)));

        // 卡底浓度：配色自带的半透明固定不变，但强光下的水泥地、浅色白墙常常要另调一档
        LinearLayout capRow = baseRow();
        final int[] capVals = {0, 0xFF, 0xD9, 0xB3, 0x8C};
        final String[] capNames = {"默认", "浓", "中", "淡", "极淡"};
        // 导进来的样式包（或旧版本）里的浓度值不一定落在这五档上：
        // 以前五个 chip 全不高亮，用户看不出当前到底多浓，点一下还以为是「没效果」
        boolean capOffGrid = cfg.cardAlpha != 0;
        for (int v : capVals) if (v == cfg.cardAlpha) capOffGrid = false;
        capRow.addView(UiKit.text(ctx, capOffGrid
                ? "卡底浓度 · 当前 " + Math.round(cfg.cardAlpha * 100f / 255f) + "%"
                : "卡底浓度", 16, UiKit.fg(), false),
                new LayoutParams(0, UiKit.WRAP, 1f));
        for (int i = 0; i < capVals.length; i++) {
            final int v = capVals[i];
            final boolean on = cfg.cardAlpha == v;
            TextView chip = UiKit.text(ctx, capNames[i], 13,
                    on ? UiKit.link() : UiKit.fgSub(), on);
            chip.setPadding(d(8), d(6), d(8), d(6));
            chip.setOnClickListener(x -> {
                cfg.cardAlpha = v;
                // 卡底浓度跟配色一样属于外观：写回样式，否则切一趟样式回来又变回默认
                WmStyleStore.updateLook(ctx, cfg);
                cfg.save(ctx);
                host.onCfgChanged();
                rebuildList();
            });
            capRow.addView(chip);
        }
        styleBox.addView(capRow);

        TextView tipDrag = UiKit.text(ctx, "照片上可拖动水印改位置、拖四角改大小，长按水印可快速摆到四角或居中。",
                13, UiKit.fgSub(), false);
        tipDrag.setPadding(0, d(2), 0, d(10));
        styleBox.addView(tipDrag);

        // 版式配色：主色（卡底/色块）+ 强调色（竖线/标签）
        LinearLayout colorRow = baseRow();
        TextView cLabel = UiKit.text(ctx, "模板配色", 16, UiKit.fg(), false);
        colorRow.addView(cLabel, new LayoutParams(0, UiKit.WRAP, 1f));
        final TextView cName = UiKit.text(ctx, WmPalette.label(cfg), 14, UiKit.fgSub(), false);
        cName.setPadding(0, 0, d(8), 0);
        colorRow.addView(cName);
        paletteNameView = cName;
        View bPrim = block(0xFF000000 | (WmPalette.primary(cfg) & 0xFFFFFF), d(18));
        colorRow.addView(bPrim, new LayoutParams(d(18), d(18)));
        palettePrimBlock = bPrim;
        LinearLayout.LayoutParams g1 = new LayoutParams(d(18), d(18));
        g1.leftMargin = d(4);
        View bAcc = block(0xFF000000 | (WmPalette.accent(cfg) & 0xFFFFFF), d(18));
        colorRow.addView(bAcc, g1);
        paletteAccBlock = bAcc;
        TextView cArrow = UiKit.text(ctx, paletteOpen ? "收起 ▴" : "展开 ▾", 14, UiKit.fgSub(), false);
        paletteArrow = cArrow;
        cArrow.setPadding(d(6), 0, 0, 0);
        colorRow.addView(cArrow);
        colorRow.setTag("paletteRow");
        colorRow.setOnClickListener(v -> {
            paletteOpen = !paletteOpen;
            // 只把这一块展开/收起，不重建整页：以前重建会把滚动位置归到最上面
            View box = list.findViewWithTag("paletteBox");
            if (box != null) box.setVisibility(paletteOpen ? VISIBLE : GONE);
            cArrow.setText(paletteOpen ? "收起 ▴" : "展开 ▾");
            if (paletteOpen) {
                scroll.post(() -> {
                    View anchor = list.findViewWithTag("paletteRow");
                    if (anchor == null) return;
                    int max = Math.max(0, list.getHeight() - scroll.getHeight());
                    int want = Math.min(max, Math.max(0, anchor.getTop() - d(16)));
                    // 需要的话往下带一点就够了，不多滚
                    if (want > scroll.getScrollY()) scroll.smoothScrollTo(0, want);
                });
            }
        });
        styleBox.addView(colorRow);

        // 色卡列表：就地向下展开，不弹窗，点一行即换一套
        LinearLayout paletteBox = new LinearLayout(ctx);
        paletteBox.setOrientation(VERTICAL);
        paletteBox.setVisibility(paletteOpen ? VISIBLE : GONE);
        paletteBox.setTag("paletteBox");
        paletteBox.setPadding(d(14), d(2), d(14), d(10));
        fillPaletteItems(paletteBox);
        paletteBox.addView(collapseBtn("收起 ▴", () -> {
            paletteOpen = false;
            paletteBox.setVisibility(GONE);
            if (paletteArrow != null) paletteArrow.setText("展开 ▾");
        }));
        styleBox.addView(paletteBox);

        TextView posReset = UiKit.text(ctx, "水印位置复位", 14, UiKit.link(), false);
        posReset.setGravity(Gravity.CENTER);
        posReset.setPadding(d(4), d(8), d(4), d(4));
        posReset.setOnClickListener(v -> {
            cfg.resetLayout();
            // 样式的尺寸/位置也要一起改：拖动水印时会写回样式，复位以前只写 cfg，
            // 切到别的样式再切回来，刚复位的位置又被样式里的旧值顶回去
            WmStyleStore.updateLayout(ctx, cfg);
            // resetLayout 连透明度也一起回了默认，样式里却还存着旧透明度 ——
            // 不一起写回，切一趟样式回来透明度又跳回去
            WmStyleStore.updateLook(ctx, cfg);
            cfg.save(ctx);
            host.onCfgChanged();
            rebuildList();
        });
        styleBox.addView(posReset);

        LinearLayout ioRow = new LinearLayout(ctx);
        ioRow.setOrientation(LinearLayout.HORIZONTAL);
        ioRow.setPadding(0, d(6), 0, d(2));
        TextView exp = UiKit.text(ctx, "导出样式包", 14, UiKit.link(), false);
        exp.setGravity(Gravity.CENTER);
        exp.setPadding(d(4), d(8), d(4), d(8));
        exp.setOnClickListener(v -> host.onExportStyles());
        ioRow.addView(exp, new LayoutParams(0, UiKit.WRAP, 1f));
        TextView imp = UiKit.text(ctx, "导入样式包", 14, UiKit.link(), false);
        imp.setGravity(Gravity.CENTER);
        imp.setPadding(d(4), d(8), d(4), d(8));
        imp.setOnClickListener(v -> host.onImportStyles());
        ioRow.addView(imp, new LayoutParams(0, UiKit.WRAP, 1f));
        styleBox.addView(ioRow);
        styleBox.addView(collapseBtn("收起 ▴", () -> {
            styleOpen = false;
            styleBox.setVisibility(GONE);
            if (styleArrow != null) styleArrow.setText("展开 ▾");
        }));

        list.addView(styleBox);
    }

    private void addStyleSection() {
        java.util.List<WmStyleStore.Style> styles = WmStyleStore.load(ctx);

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(d(24), d(20), d(22), d(14));
        TextView t = UiKit.text(ctx, "水印样式方案", 16, UiKit.fg(), true);
        head.addView(t, new LayoutParams(0, UiKit.WRAP, 1f));
        TextView cur = UiKit.text(ctx, "当前：" + curStyleName(styles), 13, UiKit.link(), false);
        head.addView(cur);
        TextView arrow = UiKit.text(ctx, stylesOpen ? " ▴" : " ▾", 14, UiKit.fgSub(), false);
        stylesArrow = arrow;
        head.addView(arrow);
        head.setOnClickListener(v -> {
            stylesOpen = !stylesOpen;
            arrow.setText(stylesOpen ? " ▴" : " ▾");
            if (stylePanel != null) stylePanel.setVisibility(stylesOpen ? VISIBLE : GONE);
        });
        list.addView(head);

        stylePanel = new LinearLayout(ctx);
        stylePanel.setOrientation(VERTICAL);
        stylePanel.setPadding(0, 0, 0, d(6));
        stylePanel.setVisibility(stylesOpen ? VISIBLE : GONE);

        for (final WmStyleStore.Style st : styles) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(d(24), d(10), d(22), d(10));

            boolean active = st.name.equals(cfg.styleName);
            TextView dot = UiKit.text(ctx, active ? "●" : "○", 14,
                    active ? UiKit.link() : UiKit.fgSub(), false);
            row.addView(dot, new LayoutParams(d(20), UiKit.WRAP));

            // 小样要按这套样式自己的配色画：以前一律用版式默认色，列表里看到的色带和
            // 应用之后照片上印的颜色不是一个色，用户挑「蓝色那套」结果出来是别的配色
            MiniPreview pv = new MiniPreview(ctx, st.template, paletteCfgOf(st));
            LayoutParams plp = new LayoutParams(d(52), d(34));
            plp.rightMargin = d(10);
            row.addView(pv, plp);

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(VERTICAL);
            TextView nm = UiKit.text(ctx, st.name, 15,
                    active ? UiKit.link() : UiKit.fg(), active);
            col.addView(nm);
            TextView tp = UiKit.text(ctx, MiniPreview.label(st.template) + "版式", 11, UiKit.fgSub(), false);
            col.addView(tp);
            row.addView(col, new LayoutParams(0, UiKit.WRAP, 1f));

            if (active) {
                TextView tag = UiKit.text(ctx, "使用中", 12, UiKit.fgSub(), false);
                row.addView(tag);
            } else {
                TextView use = UiKit.text(ctx, "应用", 14, UiKit.link(), false);
                use.setPadding(d(8), d(4), d(8), d(4));
                row.addView(use);
            }

            row.setOnClickListener(v -> {
                if (st.name.equals(cfg.styleName)) {
                    UiKit.hint(ctx, "已经在使用「" + st.name + "」" );
                    return;
                }
                WmStyleStore.applyTo(st, cfg);
                cfg.save(ctx);
                host.onCfgChanged();
                rebuildList();
                UiKit.hint(ctx, "已切换到「" + st.name + "」" );
            });
            row.setOnLongClickListener(v -> {
                confirmDeleteStyle(st.name);
                return true;
            });
            stylePanel.addView(row);

            View sep = new View(ctx);
            sep.setBackgroundColor(UiKit.chipBg());
            LinearLayout.LayoutParams slp = new LayoutParams(UiKit.MATCH, Math.max(1, d(0.6f)));
            slp.leftMargin = d(18);
            sep.setLayoutParams(slp);
            stylePanel.addView(sep);
        }

        TextView addNew = UiKit.text(ctx, "＋ 保存当前为新样式", 15, UiKit.link(), false);
        addNew.setGravity(Gravity.CENTER);
        addNew.setPadding(d(4), d(14), d(4), d(12));
        addNew.setOnClickListener(v -> askStyleName(styles));
        stylePanel.addView(addNew);

        TextView tip = UiKit.text(ctx,
                "样式只管版式和项目信息，检查问题与天气按当前内容保留；拖动改过的位置和大小会记到当前样式。",
                12, UiKit.fgSub(), false);
        tip.setPadding(d(24), 0, d(24), d(12));
        stylePanel.addView(tip);
        stylePanel.addView(collapseBtn("收起 ▴", () -> {
            stylesOpen = false;
            stylePanel.setVisibility(GONE);
            if (stylesArrow != null) stylesArrow.setText(" ▾");
        }));

        list.addView(stylePanel);
    }

    /** 只为了让 MiniPreview 取到该样式的主色/强调色，不参与排版，别拿去画水印 */
    private static WmConfig paletteCfgOf(WmStyleStore.Style st) {
        WmConfig tmp = new WmConfig();
        tmp.template = st.template;
        tmp.colorPrimary = st.colorPrimary;
        tmp.colorAccent = st.colorAccent;
        tmp.cardAlpha = st.cardAlpha;
        return tmp;
    }

    private String curStyleName(java.util.List<WmStyleStore.Style> styles) {
        if (WmStyleStore.find(styles, cfg.styleName) != null) return cfg.styleName;
        return cfg.styleName == null || cfg.styleName.isEmpty() ? "自定义" : cfg.styleName;
    }

    private void askStyleName(final java.util.List<WmStyleStore.Style> styles) {
        final EditText et = new EditText(ctx);
        et.setHint("例如 质量巡检 / 夜间施工");
        et.setTextSize(16);
        et.setSingleLine(true);
        et.setPadding(d(20), d(12), d(20), d(12));
        new AlertDialog.Builder(ctx)
                .setTitle("保存为新样式")
                .setView(et)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (dd, w) -> {
                    String name = WmStyleStore.uniqueName(styles, et.getText().toString());
                    WmStyleStore.Style st = WmStyleStore.fromConfig(cfg, name);
                    styles.add(st);
                    WmStyleStore.save(ctx, styles);
                    cfg.styleName = name;
                    cfg.save(ctx);
                    stylesOpen = true;
                    host.onCfgChanged();
                    rebuildList();
                    UiKit.hint(ctx, "已保存样式「" + name + "」" );
                })
                .show();
    }

    private void confirmDeleteStyle(final String name) {
        if (WmStyleStore.load(ctx).size() <= 1) {
            UiKit.hint(ctx, "至少保留一个样式" );
            return;
        }
        new AlertDialog.Builder(ctx)
                .setTitle("删除样式")
                .setMessage("确定删除「" + name + "」？水印内容不受影响。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dd, w) -> {
                    WmStyleStore.remove(ctx, name);
                    // 置空表示「这套设置不再归属任何样式」。以前写死「自定义」，删了之后
                    // 一改栏目 updateRows 又按这个名字补建一条，看着像删不掉；
                    // 而且用户自己存过叫「自定义」的样式时还会被顺手改写
                    if (name.equals(cfg.styleName)) cfg.styleName = "";
                    cfg.save(ctx);
                    rebuildList();
                    UiKit.hint(ctx, "已删除「" + name + "」" );
                })
                .show();
    }

    /** 显示开关改了：写回当前样式，否则切一趟样式回来又被旧值盖掉 */
    private void flagsChanged() {
        WmStyleStore.updateFlags(ctx, cfg);
        save();
    }

    private void save() {
        host.onCfgChanged();
        saveHandler.removeCallbacks(persistRunnable);
        saveHandler.postDelayed(persistRunnable, 400);
    }

    /** 页面被移除时收尾：关掉历史弹层、取消待写盘、马上存一次，避免泄漏和丢配置 */
    @Override
    protected void onDetachedFromWindow() {
        if (histPop != null && histPop.isShowing()) {
            try {
                histPop.dismiss();
            } catch (Throwable ignored) {
            }
        }
        saveHandler.removeCallbacks(persistRunnable);
        if (histHandler != null && histRunnable != null) histHandler.removeCallbacks(histRunnable);
        if (cfg != null) {
            // 刚改完栏目名就退出时，那条 500ms 去抖的写回还没跑，这里补上
            saveHandler.removeCallbacks(rowsPersistRunnable);
            if (weatherPersistRunnable != null) {
                saveHandler.removeCallbacks(weatherPersistRunnable);
            }
            runWeatherPersist();
            WmStyleStore.updateRows(ctx, cfg);
            cfg.save(getContext());
        }
        super.onDetachedFromWindow();
    }

    /** 天气栏状态（空=不要天气）与「刚确定过天气」的时间戳攒一次写盘 */
    private void persistWeatherFlags(String val) {
        weatherBlankPending = val == null || val.trim().isEmpty();
        weatherPersistPending = true;
        if (weatherPersistRunnable == null) {
            weatherPersistRunnable = this::runWeatherPersist;
        }
        saveHandler.removeCallbacks(weatherPersistRunnable);
        saveHandler.postDelayed(weatherPersistRunnable, 300);
    }

    /**
     * 只有真的在等写盘时才落这两个标记。flush()/onDetachedFromWindow() 为了不丢改动会无条件
     * 跑一次这个动作，可 weatherBlankPending 默认是 false：用户此前把天气栏清空过
     * （WeatherFetcher 里记着「不要自动天气」），进来只是看看没动天气，退出页就被写回
     * setOff(false)——「不要天气」被悄悄撤销，回到相机页天气又自己冒出来。
     */
    private void runWeatherPersist() {
        if (!weatherPersistPending) return;
        weatherPersistPending = false;
        WeatherFetcher.setOff(ctx, weatherBlankPending);
        WeatherFetcher.markFetched(ctx);
    }

    /** 离开页面前立刻落盘 */
    public void flush() {
        saveHandler.removeCallbacks(persistRunnable);
        saveHandler.removeCallbacks(rowsPersistRunnable);
        if (weatherPersistRunnable != null) {
            saveHandler.removeCallbacks(weatherPersistRunnable);
        }
        runWeatherPersist();
        if (cfg != null && ctx != null) {
            WmStyleStore.updateRows(ctx, cfg);
            cfg.save(ctx);
        }
    }

    /* ---------------- 行 ---------------- */

    /** 小圆角色块，用于配色行与选项里展示颜色 */
    private View block(int color, int size) {
        View v = new View(ctx);
        v.setBackground(UiKit.round(color, size * 0.28f));
        return v;
    }

    /** 配色选项列表：色标（主色+强调色）+ 名称，当前生效的打勾 */
    private void fillPaletteItems(LinearLayout box) {
        paletteChecks.clear();
        java.util.List<WmPalette.Preset> presets = WmPalette.presets();
        // 主色、强调色都是 0 才真的是「跟模板默认」：只改了强调色时这里以前也打勾，
        // 看着像没改过，点一下还把用户自己选的强调色抹回默认
        boolean usingDefault = cfg.colorPrimary == 0 && cfg.colorAccent == 0;
        box.addView(paletteItem("跟模板默认",
                WmPalette.defaultPrimary(cfg.template),
                WmPalette.defaultAccent(cfg.template), usingDefault, 0));
        for (int i = 0; i < presets.size(); i++) {
            WmPalette.Preset p = presets.get(i);
            boolean hit = cfg.colorPrimary == p.primary && cfg.colorAccent == p.accent;
            box.addView(paletteItem(p.name, p.primary, p.accent, hit, i + 1));
        }
    }

    private View paletteItem(String name, int primary, int accent, boolean selected, int which) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(d(48));
        row.setPadding(d(6), d(4), d(6), d(4));

        // 色标：左主色右强调色拼在一起，像一条色带
        LinearLayout swatch = new LinearLayout(ctx);
        swatch.setOrientation(HORIZONTAL);
        swatch.addView(block(0xFF000000 | (primary & 0xFFFFFF), d(26)),
                new LayoutParams(d(26), d(24)));
        LinearLayout.LayoutParams lp2 = new LayoutParams(d(26), d(24));
        lp2.leftMargin = d(2);
        swatch.addView(block(0xFF000000 | (accent & 0xFFFFFF), d(26)), lp2);
        row.addView(swatch, new LayoutParams(d(54), d(24)));

        TextView tv = UiKit.text(ctx, name, 15, UiKit.fg(), false);
        LinearLayout.LayoutParams tlp = new LayoutParams(0, UiKit.WRAP, 1f);
        tlp.leftMargin = d(12);
        row.addView(tv, tlp);

        TextView check = UiKit.text(ctx, selected ? "✓" : "", 16, UiKit.link(), true);
        row.addView(check);
        paletteChecks.add(check);

        row.setOnClickListener(v -> {
            if (which == 0) {
                cfg.colorPrimary = 0;
                cfg.colorAccent = 0;
            } else {
                WmPalette.Preset p = WmPalette.presets().get(which - 1);
                cfg.colorPrimary = p.primary;
                cfg.colorAccent = p.accent;
            }
            // 配色同样属于样式：写回样式，切别的样式再切回来不会被旧配色盖掉
            WmStyleStore.updateLook(ctx, cfg);
            save();
            host.onCfgChanged();
            // 勾选、顶部色标、配色名就地更新
            for (int i = 0; i < paletteChecks.size(); i++) {
                paletteChecks.get(i).setText(i == which ? "✓" : "");
            }
            if (paletteNameView != null) paletteNameView.setText(WmPalette.label(cfg));
            if (palettePrimBlock != null) {
                palettePrimBlock.setBackground(UiKit.round(
                        0xFF000000 | (WmPalette.primary(cfg) & 0xFFFFFF), d(18) * 0.28f));
            }
            if (paletteAccBlock != null) {
                paletteAccBlock.setBackground(UiKit.round(
                        0xFF000000 | (WmPalette.accent(cfg) & 0xFFFFFF), d(18) * 0.28f));
            }
        });
        return row;
    }

    private LinearLayout baseRow() {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(UiKit.cardBg());
        row.setPadding(d(20), 0, d(18), 0);
        row.setMinimumHeight(d(58));
        row.setLayoutParams(new LayoutParams(UiKit.MATCH, UiKit.WRAP));
        return row;
    }

    private void addRow(View row) {
        list.addView(row);
        View v = new View(ctx);
        v.setBackgroundColor(UiKit.divider());
        LinearLayout.LayoutParams lp = new LayoutParams(UiKit.MATCH, Math.max(1, d(0.6f)));
        lp.leftMargin = d(16);
        v.setLayoutParams(lp);
        list.addView(v);
    }

    private Switch makeSwitch(boolean checked) {
        Switch sw = new Switch(ctx);
        sw.setChecked(checked);
        sw.setScaleX(0.82f);
        sw.setScaleY(0.82f);
        ColorStateList thumb = new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{UiKit.GREEN, 0xFFFFFFFF});
        ColorStateList track = new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{UiKit.GREEN, UiKit.divider()});
        sw.setThumbTintList(thumb);
        sw.setTrackTintList(track);
        return sw;
    }

    /** 自定义版式专用：照片右下角要不要印校验码 */
    private View rowVerifyToggle() {
        LinearLayout row = baseRow();
        Switch sw = makeSwitch(cfg.verifyOnPhoto);
        sw.setOnCheckedChangeListener((b, c) -> {
            cfg.verifyOnPhoto = c;
            WmStyleStore.updateLook(ctx, cfg);   // 记进当前样式，别被切样式时的旧值盖回去
            save();
            UiKit.hint(ctx, c ? "照片右下角会印一枚小校验码" : "照片上不印校验码（台账里照样有）");
        });
        row.addView(sw, new LayoutParams(d(52), UiKit.WRAP));
        TextView tv = UiKit.text(ctx, "照片上印校验码", 16, UiKit.fg(), false);
        tv.setMaxLines(1);
        row.addView(tv, new LayoutParams(0, UiKit.WRAP, 1f));
        TextView sub = UiKit.text(ctx, "右下角小字", 12, UiKit.fgSub(), false);
        row.addView(sub, new LayoutParams(UiKit.WRAP, UiKit.WRAP));
        return row;
    }

    private View rowLogo(Bitmap logo) {
        LinearLayout row = baseRow();
        Switch sw = makeSwitch(cfg.showLogo);
        sw.setOnCheckedChangeListener((b, c) -> { cfg.showLogo = c; flagsChanged(); });
        row.addView(sw, new LayoutParams(d(52), UiKit.WRAP));

        TextView tv = UiKit.text(ctx, "品牌图（logo）", 16, UiKit.fg(), false);
        tv.setMaxLines(1);
        row.addView(tv, new LayoutParams(0, UiKit.WRAP, 1f));

        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setImageBitmap(logo);
        row.addView(iv, new LayoutParams(d(34), d(34)));
        row.addView(UiKit.chevron(ctx), new LayoutParams(d(20), UiKit.WRAP));
        row.setOnClickListener(v -> host.onPickLogo());
        return row;
    }

    /** 可编辑行：点行内文字直接改，改完即存 */
    private View editRow(String name, String value, boolean checked,
                         final java.util.function.Consumer<Boolean> onToggle,
                         String hint, final java.util.function.Consumer<String> onChange,
                         boolean withAutoWeather, String histKey) {
        LinearLayout row = baseRow();
        // onToggle 为 null 表示这一行没有「显不显示」的开关（比如执勤/双色块/自定义版式的标题
        // 是版式固定印的，以前给了个假开关：拨一下界面动了、照片一点不变，重建后又自己弹回来）
        if (onToggle != null) {
            Switch sw = makeSwitch(checked);
            sw.setOnCheckedChangeListener((b, c) -> onToggle.accept(c));
            row.addView(sw, new LayoutParams(d(52), UiKit.WRAP));
        } else {
            View pad = new View(ctx);
            row.addView(pad, new LayoutParams(d(6), 1));
        }

        TextView lb = UiKit.text(ctx, name + "：", 16, UiKit.fg(), false);
        lb.setSingleLine(true);
        row.addView(lb);

        final EditText et = new EditText(ctx);
        et.setText(value);
        et.setHint(hint);
        et.setHintTextColor(UiKit.fgSub());
        et.setTextSize(16);
        et.setTextColor(UiKit.fg());
        et.setSingleLine(true);
        et.setBackground(null);
        et.setPadding(d(2), 0, d(2), 0);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setImeOptions(EditorInfo.IME_ACTION_DONE);
        et.setGravity(Gravity.CENTER_VERTICAL);
        bindValueField(et, histKey, name);
        et.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                et.clearFocus();
                UiKit.hideIme(et);
                return true;
            }
            return false;
        });
        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                onChange.accept(s == null ? "" : s.toString());
            }
        });
        row.addView(et, new LayoutParams(0, d(48), 1f));

        if (withAutoWeather) {
            TextView auto = UiKit.text(ctx, "⟳", 20, UiKit.link(), false);
            auto.setGravity(Gravity.CENTER);
            auto.setPadding(d(6), 0, d(6), 0);
            auto.setOnClickListener(v -> {
                if (!WeatherFetcher.hasPermission(ctx)) {
                    UiKit.hint(ctx, "请先给本应用定位权限（系统设置-应用-权限）" );
                    return;
                }
                // 用 hint 显「获取中…」，别往输入框里塞占位字：塞进去会触发 onChange，
                // 「获取中…」就被存进配置，这期间拍的照片水印上就印着它
                final CharSequence oldHint = et.getHint();
                et.setHint("获取中…");
                WeatherFetcher.fetch(ctx, (text, ok) -> {
                    et.setHint(oldHint);
                    if (ok && text != null) {
                        et.setText(text);
                        et.setSelection(text.length());
                        WeatherFetcher.setOff(ctx, false);
                        WeatherFetcher.markFetched(ctx);
                        // 记成「自动值」：之后自动刷新可以更新它，但用户手改过的就不算
                        WeatherFetcher.markAuto(ctx, text);
                    } else {
                        // 不再顺手清空：用户可能已经手填了天气，一次取失败就把内容抹掉，
                        // 还得重新敲一遍。保留原来的文字，只提示这次没取到
                        String why = WeatherFetcher.lastError();
                        UiKit.hint(ctx, (why.isEmpty() ? "这次没取到天气" : "没取到天气：" + why)
                                + "。原来填的保留着，可以手动改");
                    }
                });
            });
            row.addView(auto, new LayoutParams(d(30), d(44)));
        }

        row.setOnClickListener(v -> {
            et.requestFocus();
            et.setSelection(et.getText().length());
            InputMethodManager imm =
                    (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT);
        });
        return row;
    }

    /* ---------------- 水印栏目（可增删 / 可排序 / 可改名） ---------------- */

    /** 项目切换：多项目各存一套项目名/区域/单位/内容 */
    private View rowProject() {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(d(24), d(12), d(22), d(12));

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(VERTICAL);
        TextView t1 = UiKit.text(ctx, "项目", 13, UiKit.fgSub(), false);
        String cur = ProjectStore.currentName(ctx, cfg);
        String nm = cur.isEmpty() ? (cfg.project.isEmpty() ? "未命名项目" : cfg.project) : cur;
        // 锁了/归档了就在标题上带个标记，进来一眼知道这个工程不该再拍
        int pst = ProjectStore.stateOf(ctx, cfg);
        TextView t2 = UiKit.text(ctx,
                pst == ProjectStore.ST_NORMAL ? nm : ProjectStore.stateLabel(pst) + " " + nm,
                15, UiKit.fg(), true);
        col.addView(t1);
        col.addView(t2);
        box.addView(col, new LayoutParams(0, UiKit.WRAP, 1f));

        TextView sw = UiKit.text(ctx, "切换 ▾", 14, UiKit.link(), false);
        sw.setPadding(d(8), d(6), d(4), d(6));
        sw.setOnClickListener(v -> showProjectPicker());
        box.addView(sw);
        return box;
    }

    private void showProjectPicker() {
        final java.util.List<ProjectStore.P> list = ProjectStore.load(ctx);
        String[] names = new String[list.size() + 1];
        int cur = -1;
        for (int i = 0; i < list.size(); i++) {
            // 区域没填时以前会拼出「3号楼改造（）」，看着像项目名少了字
            String area = list.get(i).area == null ? "" : list.get(i).area.trim();
            String nm = area.isEmpty() ? list.get(i).name : list.get(i).name + "（" + area + "）";
            // 锁定/归档直接标在名字上：不标的话切过去按快门没反应，用户以为相机出故障
            String tag = ProjectStore.stateLabel(list.get(i).state);
            names[i] = tag.isEmpty() ? nm : tag + " " + nm;
            ProjectStore.P p = list.get(i);
            if (cur < 0 && p.project != null && p.project.equals(cfg.project == null ? "" : cfg.project)
                    && p.unit != null && p.unit.equals(cfg.unit == null ? "" : cfg.unit)
                    && p.area != null && p.area.equals(cfg.area == null ? "" : cfg.area)) cur = i;
        }
        final int curIdx = cur;
        names[list.size()] = "＋ 新建项目…";
        new android.app.AlertDialog.Builder(ctx)
                .setTitle("切换项目")
                .setItems(names, (dg, which) -> {
                    if (which == list.size()) {
                        askNewProject();
                    } else {
                        ProjectStore.apply(ctx, cfg, list.get(which));
                        cfg.save(ctx);
                        rebuildList();
                        host.onCfgChanged();
                        String block = ProjectStore.blockReason(ctx, cfg);
                        if (!block.isEmpty()) UiKit.hint(ctx, block);
                    }
                })
                .setPositiveButton(curIdx < 0 ? "锁定当前"
                        : (list.get(curIdx).state == ProjectStore.ST_LOCKED ? "解锁当前"
                        : (list.get(curIdx).state == ProjectStore.ST_ARCHIVED ? "取消归档当前" : "锁定当前")),
                        (dg, w) -> {
                            // 归档比锁定更强：对它点「锁定」等于把归档降级（之后一解锁就能接着拍），
                            // 所以这一条上的按钮直接变成「取消归档」
                            boolean unlock = curIdx >= 0
                                    && list.get(curIdx).state == ProjectStore.ST_LOCKED;
                            boolean archived = curIdx >= 0
                                    && list.get(curIdx).state == ProjectStore.ST_ARCHIVED;
                            if (ProjectStore.setState(ctx, cfg,
                                    (unlock || archived) ? ProjectStore.ST_NORMAL
                                            : ProjectStore.ST_LOCKED)) {
                                rebuildList();
                                UiKit.hint(ctx, unlock ? "已解锁这个工程，可以接着拍"
                                        : archived ? "已取消归档，可以接着拍" : "已锁定：只能查不能拍");
                            } else {
                                // 两种失败：配置对不上哪条项目 / 项目表写不进磁盘。以前一律说成
                                // 前者，可存储满的时候用户去存新项目同样会失败，越弄越糊涂
                                UiKit.hint(ctx, ProjectStore.current(ctx, cfg) == null
                                        ? "当前配置没对上任何项目，先在项目里存一条"
                                        : "没存住：项目表写不进磁盘，清一下手机空间再试");
                            }
                        })
                .setNeutralButton("删除项目", (dg, w) -> askDeleteProject(list))
                .show();
    }

    private void askNewProject() {
        final android.widget.EditText et = new android.widget.EditText(ctx);
        et.setHint("项目名称，例如 3号楼改造");
        int pad = d(16);
        et.setPadding(pad, pad, pad, pad);
        new android.app.AlertDialog.Builder(ctx)
                .setTitle("新建项目")
                .setView(et)
                .setPositiveButton("保存当前配置", (dg, w) -> {
                    String name = et.getText().toString().trim();
                    if (name.isEmpty()) {
                        UiKit.hint(ctx, "项目名不能为空" );
                        return;
                    }
                    java.util.List<ProjectStore.P> list = ProjectStore.load(ctx);
                    // 同名项目会在切换菜单和删除菜单里出现两条一模一样的条目，切哪个都对不上
                    for (ProjectStore.P p : list) {
                        if (p != null && p.name != null && p.name.trim().equals(name)) {
                            UiKit.hint(ctx, "已经有叫「" + name + "」的项目了，换个名字" );
                            return;
                        }
                    }
                    list.add(ProjectStore.fromConfig(cfg, name));
                    // 存不进去（可用空间不足）时以前照样刷新列表、看着像加上了，退出就没了
                    if (!ProjectStore.save(ctx, list)) {
                        UiKit.hint(ctx, "项目没存住：项目表写不进磁盘了，清一下手机空间再试");
                        return;
                    }
                    rebuildList();
                    host.onCfgChanged();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void askDeleteProject(java.util.List<ProjectStore.P> list) {
        if (list.isEmpty()) return;
        String[] names = new String[list.size()];
        String cur = ProjectStore.currentName(ctx, cfg);
        int checked = 0;
        for (int i = 0; i < list.size(); i++) {
            names[i] = list.get(i).name;
            if (names[i].equals(cur)) checked = i;
        }
        new android.app.AlertDialog.Builder(ctx)
                .setTitle("删除哪个项目")
                .setSingleChoiceItems(names, checked, (dg, which) -> {
                    String del = which >= 0 && which < names.length ? names[which] : "";
                    dg.dismiss();
                    // 点一下就删、还没有确认：手指搭错行，整套区域/单位/内容就没了，找不回来
                    new AlertDialog.Builder(ctx)
                            .setTitle("删除项目")
                            .setMessage("确定删除「" + del + "」？存着的区域/单位/内容会一起删掉，不能撤销。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("删除", (d2, w2) -> {
                                java.util.List<ProjectStore.P> l = ProjectStore.load(ctx);
                                if (which >= 0 && which < l.size()) l.remove(which);
                                // 删是「不能撤销」的操作：写不进去就必须当场说，否则列表看着删了、
                                // 重启又冒回来，用户会以为删不掉是 bug
                                if (!ProjectStore.save(ctx, l)) {
                                    UiKit.hint(ctx, "删除没生效：项目表写不进磁盘了，清一下手机空间再试");
                                    return;
                                }
                                rebuildList();
                            })
                            .show();
                })
                .show();
    }

    /** 一键清空「施工内容 / 检查问题」，项目/区域/单位保留 */
    private View rowClearValues() {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(d(24), d(12), d(22), d(12));
        TextView t1 = UiKit.text(ctx, "清空内容", 15, UiKit.fg(), true);
        box.addView(t1, new LayoutParams(0, UiKit.WRAP, 1f));
        TextView t2 = UiKit.text(ctx, "清掉内容与问题", 12, UiKit.fgSub(), false);
        box.addView(t2);
        box.setOnClickListener(v -> {
            // 这一下会把两个栏位的字一起抹掉，现场点偏一次就得重新敲一遍，
            // 所以先问一句再动手；问的时候把「哪些保留」写清楚，免得以为连项目名一起清空了
            new AlertDialog.Builder(ctx)
                    .setTitle("清空内容与问题？")
                    .setMessage("「施工内容」「检查问题」两栏会清空，项目、区域、单位、拍摄时间等其它栏保留。"
                            + "清空后照片上这两栏不再印字。")
                    .setPositiveButton("清空", (d1, w1) -> doClearValues())
                    .setNegativeButton("取消", null)
                    .show();
        });
        return box;
    }

    /** 真的把施工内容/检查问题清掉（含行内的值），其它栏一律不动 */
    private void doClearValues() {
        cfg.content = "";
        cfg.problem = "";
        for (WmConfig.Row r : cfg.rows) {
            if (r == null) continue;
            if (WmConfig.ID_CONTENT.equals(r.id) || WmConfig.ID_PROBLEM.equals(r.id)) r.value = "";
        }
        cfg.save(ctx);
        rebuildList();
        host.onCfgChanged();
        UiKit.hint(ctx, "内容已清空");
    }

    /* ---------------- 输入历史候选 ---------------- */

    private android.widget.PopupWindow histPop;
    /** 刚被叉掉的历史：字段记下来，免得输入框失焦时又把它自动记回去 */
    private String histDelKey;
    private String histDelVal;
    private long histDelMs;

    /** 绑定一个值输入框：聚焦出历史候选，输入即筛选，失焦落记录 */
    private void bindValueField(final EditText et, final WmConfig.Row row) {
        bindValueField(et, row.id, row.label, true);
    }

    /** 项目名、单位名这类稳定字段：聚焦只弹历史候选，文本原样不动（点哪改哪） */
    private void bindValueField(final EditText et, final String key, final String label) {
        bindValueField(et, key, label, false);
    }

    /**
     * @param clearOnFocus 点进输入框时是否把旧内容清掉。栏目内容（施工内容、检查问题、
     *                     施工区域等）每张照片基本整段换新，先删一遍旧字最费劲，清掉更省事；
     *                     项目名/单位名这种整本册子不变的字段不清，误清代价太大
     */
    private void bindValueField(final EditText et, final String key, final String label,
                               final boolean clearOnFocus) {
        et.setOnFocusChangeListener((v, has) -> {
            if (has) {
                if (clearOnFocus) {
                    String old = et.getText() == null ? "" : et.getText().toString();
                    if (!old.trim().isEmpty()) {
                        clearKey = key;
                        clearVal = old;
                        clearTyped = false;
                        // 这一下是我们自己在改文本：不算用户输入，别去写台账、别清天气开关
                        valueSetByUs = true;
                        try {
                            et.setText("");
                            et.setSelection(0);
                        } finally {
                            valueSetByUs = false;
                        }
                    }
                } else {
                    // 稳定字段（项目名/单位名）一个字的改动都可能改错结论，这里不动文本：
                    // 光标落在点到的位置，想改哪个字就改哪个字
                }
                showHistory(et, key, label);
            } else {
                UiKit.hideIme(et);
                // 点进来清掉了旧内容、又一个字没敲就离开：多半只是点到了一下，
                // 把原内容放回去，不让「点错一下」把写好的现场描述弄丢
                if (clearKey != null && clearKey.equals(key) && !clearTyped && clearVal != null) {
                    final String back = clearVal;
                    valueSetByUs = true;
                    try {
                        et.setText(back);
                        et.setSelection(back.length());
                    } finally {
                        valueSetByUs = false;
                    }
                    UiKit.hint(ctx, "没改就离开，原内容已放回");
                }
                clearKey = null;
                clearVal = null;
                clearTyped = false;
                String t = et.getText() == null ? "" : et.getText().toString().trim();
                // 刚点叉删掉的那条，如果正好还是输入框里的文字，失焦时别再记回去，
                // 否则「删了又自动加回来」，用户永远删不干净
                boolean justDeleted = histDelKey != null && histDelKey.equals(key)
                        && histDelVal != null && histDelVal.equals(t)
                        && System.currentTimeMillis() - histDelMs < 4000;
                if (!t.isEmpty() && !justDeleted) ValueHistoryStore.record(ctx, key, t);
                hideHistory();
            }
        });
        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                if (et.hasFocus()) scheduleHistory(et, key, label);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
    }

    /** 去抖：连续输入时只弹一次，避免每个字符都解析偏好、重建弹层 */
    private void scheduleHistory(final EditText et, final String key, final String label) {
        if (histHandler == null) histHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        if (histRunnable != null) histHandler.removeCallbacks(histRunnable);
        histRunnable = () -> {
            if (et.getParent() == null || !et.hasFocus()) return;
            showHistory(et, key, label);
        };
        histHandler.postDelayed(histRunnable, 140);
    }

    private void hideHistory() {
        // 弹层收起来后清掉「上次弹过什么」，下次同样内容还能再弹
        histKey = null;
        histQuery = null;
        // 点候选/删候选会改文字并触发去抖，那个 140ms 后的任务会把弹层又弹回来，这里先撤掉
        if (histHandler != null && histRunnable != null) histHandler.removeCallbacks(histRunnable);
        if (histPop != null && histPop.isShowing()) {
            try {
                histPop.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    private void showHistory(final EditText et, final String key, final String label) {
        String q = et.getText() == null ? "" : et.getText().toString();
        // 同一栏位、同样的输入内容，弹层已经在显示就不再重建
        if (histPop != null && histPop.isShowing() && key.equals(histKey) && q.equals(histQuery)) return;
        histKey = key;
        histQuery = q;
        final java.util.List<String> list = ValueHistoryStore.suggest(ctx, key, q, 3);
        if (list.isEmpty()) {
            hideHistory();
            return;
        }

        LinearLayout panel = new LinearLayout(ctx);
        panel.setOrientation(VERTICAL);
        panel.setBackground(UiKit.round(UiKit.cardBg(), d(10), UiKit.divider(), d(0.8f)));
        panel.setPadding(d(2), d(4), d(2), d(4));

        for (final String v : list) {
            LinearLayout r1 = new LinearLayout(ctx);
            r1.setOrientation(HORIZONTAL);
            r1.setGravity(Gravity.CENTER_VERTICAL);
            r1.setPadding(d(12), d(8), d(6), d(8));

            TextView tv = UiKit.text(ctx, v, 14, UiKit.fg(), false);
            tv.setSingleLine(true);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            r1.addView(tv, new LayoutParams(0, UiKit.WRAP, 1f));

            // 叉号做成 40dp 的独立点击区：以前只有 13sp 的字加几个 dp 内边距，
            // 手指点不准就落到整行的「填入」上，看着像删除按钮失灵
            TextView x = UiKit.text(ctx, "✕", 13, UiKit.fgSub(), false);
            x.setGravity(Gravity.CENTER);
            x.setPadding(d(6), 0, d(6), 0);
            x.setOnClickListener(vv -> {
                // 先确认真的写进去了，再给一句反馈：以前删完悄悄重建，面板一瞬消失，
                // 到底删没删用户完全看不出来
                ValueHistoryStore.remove(ctx, key, v);
                histDelKey = key;
                histDelVal = v;
                histDelMs = System.currentTimeMillis();
                if (ValueHistoryStore.size(ctx, key) == 0) {
                    hideHistory();
                    UiKit.hint(ctx, "已清空「" + label + "」的历史");
                    return;
                }
                UiKit.hint(ctx, "已删除「" + v + "」");
                // 不在同一帧 dismiss+show：popup 重建会被这一次抬手的 ACTION_UP
                // 当成「点了外面」直接关掉，面板闪一下就没了，看着像没删掉。
                // 先收起，等这一帧过去再按新内容弹回来
                histKey = null;
                histQuery = null;
                hideHistory();
                if (histHandler == null) histHandler = new android.os.Handler(android.os.Looper.getMainLooper());
                histHandler.postDelayed(() -> {
                    // 这 140ms 里用户可能切走了页签：输入框还留着焦点，但整页已经不可见，
                    // 这时重建会把历史浮层弹在一个看不见的页面上，切回来才冒出来、位置还是旧的
                    if (et.getParent() != null && et.hasFocus() && et.isShown()) {
                        showHistory(et, key, label);
                    }
                }, 140);
            });
            r1.addView(x, new LayoutParams(d(40), UiKit.MATCH));

            r1.setOnClickListener(vv -> {
                et.setText(v);
                et.setSelection(v.length());
                ValueHistoryStore.record(ctx, key, v);
                hideHistory();
            });
            panel.addView(r1, new LayoutParams(UiKit.MATCH, UiKit.WRAP));
        }

        View line = new View(ctx);
        line.setBackgroundColor(UiKit.divider());
        panel.addView(line, new LayoutParams(UiKit.MATCH, Math.max(1, d(0.6f))));

        final int total = ValueHistoryStore.size(ctx, key);
        TextView clear = UiKit.text(ctx, "全部删除（" + total + " 条）", 12, UiKit.fgSub(), false);
        clear.setGravity(Gravity.CENTER);
        clear.setPadding(d(8), d(9), d(8), d(9));
        clear.setOnClickListener(vv -> {
            new AlertDialog.Builder(ctx)
                    .setTitle("清空「" + label + "」的历史记录")
                    .setMessage("共 " + total + " 条，清空后不可恢复。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("全部删除", (dd, ww) -> {
                        ValueHistoryStore.clear(ctx, key);
                        // 清空后输入框里那串字还在：失焦时会按当前文字自动再记一条，
                        // 表现就是「全部删除」点了、过一会儿历史里又冒出一条一模一样的。
                        // 借用点叉那套防回填窗口挡住这一条
                        histDelKey = key;
                        histDelVal = et.getText() == null ? "" : et.getText().toString().trim();
                        histDelMs = System.currentTimeMillis();
                        hideHistory();
                        UiKit.hint(ctx, "已清空「" + label + "」的全部历史");
                    })
                    .show();
        });
        panel.addView(clear, new LayoutParams(UiKit.MATCH, UiKit.WRAP));

        int margin = d(12);
        int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
        int w = Math.min(screenW - margin * 2, Math.max(et.getWidth(), d(220)));

        if (histPop == null) {
            histPop = new android.widget.PopupWindow(ctx);
            histPop.setOutsideTouchable(true);
            histPop.setFocusable(false);
            histPop.setInputMethodMode(android.widget.PopupWindow.INPUT_METHOD_NEEDED);
            try {
                histPop.setElevation(d(8));
            } catch (Throwable ignored) {
            }
            // 透明背景必须给：PopupWindow 没有 background drawable 时，
            // 点弹层外面那一块收不起来，弹层会一直浮在输入框上挡视线
            histPop.setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(0x00000000));
        }
        histPop.setContentView(panel);
        histPop.setWidth(w);
        if (histPop.isShowing()) {
            try {
                histPop.dismiss();
            } catch (Throwable ignored) {
            }
        }
        try {
            histPop.showAsDropDown(et, 0, d(2));
        } catch (Throwable ignored) {
        }
    }

    private void addRowsSection() {
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(VERTICAL);
        head.setPadding(d(24), d(22), d(22), d(8));
        TextView t = UiKit.text(ctx, "水印栏目", 16, UiKit.fg(), true);
        head.addView(t);
        boolean isEng = WmConfig.TPL_ENGINEERING.equals(cfg.template);
        String subText = (isEng
                ? "名称和内容都在行内直接改 · 长按一行拖动可调顺序 · 开关控制是否显示"
                : "当前版式（" + MiniPreview.label(cfg.template)
                + "）只用到下面这几栏，改了立刻生效；把某栏的开关关掉，照片上就不再印这一栏")
                + "\n点内容框就把旧内容清掉（换部位不用再删一遍）；没输入任何字就离开，原内容会自动放回";
        TextView sub = UiKit.text(ctx, subText, 12, UiKit.fgSub(), false);
        sub.setPadding(0, d(4), 0, 0);
        head.addView(sub);
        list.addView(head);

        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(VERTICAL);
        wrap.setPadding(d(10), 0, d(8), 0);

        final java.util.List<WmConfig.Row> rows = cfg.rows;
        java.util.Set<String> used = WmConfig.usedRows(cfg.template);
        boolean isEngTpl = WmConfig.TPL_ENGINEERING.equals(cfg.template);
        for (int i = 0; i < rows.size(); i++) {
            final int idx = i;
            final WmConfig.Row r = rows.get(i);
            if (!isEngTpl && !used.contains(r.id)) continue;
            final View item = rowItem(r, idx);
            item.setOnDragListener((v, event) -> {
                switch (event.getAction()) {
                    case android.view.DragEvent.ACTION_DRAG_STARTED:
                        return true;
                    case android.view.DragEvent.ACTION_DRAG_ENTERED:
                        v.setBackgroundColor(UiKit.chipSelBg());
                        return true;
                    case android.view.DragEvent.ACTION_DRAG_EXITED:
                        v.setBackgroundColor(UiKit.cardBg());
                        return true;
                    case android.view.DragEvent.ACTION_DROP:
                        v.setBackgroundColor(UiKit.cardBg());
                        Object tag = v.getTag();
                        if (tag instanceof WmConfig.Row) moveRowTo(draggingRow, (WmConfig.Row) tag);
                        return true;
                    case android.view.DragEvent.ACTION_DRAG_ENDED:
                        if (draggingView != null) draggingView.setAlpha(1f);
                        draggingRow = null;
                        draggingView = null;
                        return true;
                }
                return false;
            });
            wrap.addView(item);
            View sep = new View(ctx);
            sep.setBackgroundColor(UiKit.chipBg());
            LinearLayout.LayoutParams slp = new LayoutParams(UiKit.MATCH, Math.max(1, d(0.6f)));
            slp.leftMargin = d(6);
            sep.setLayoutParams(slp);
            wrap.addView(sep);
        }

        // 「添加栏目」只对工程卡片有意义：其它版式是固定排版，压根不读自定义栏目，
        // 以前不管什么版式都摆着这个按钮，加完在自己的版式里连看都看不见（列表还会把它过滤掉），
        // 用户以为加上了，照片上什么都没变
        if (isEngTpl) {
            TextView add = UiKit.text(ctx, "＋ 添加栏目", 15, UiKit.link(), false);
            add.setGravity(Gravity.CENTER);
            add.setPadding(d(4), d(14), d(4), d(12));
            add.setOnClickListener(v -> askAddRow());
            wrap.addView(add);
        } else {
            TextView note = UiKit.text(ctx,
                    "自定义栏目只在「工程卡」版式里显示，其它版式是固定排版，换了版式再加也印不出来",
                    12, UiKit.fgSub(), false);
            note.setGravity(Gravity.CENTER);
            note.setPadding(d(16), d(14), d(16), d(12));
            wrap.addView(note);
        }

        // 「一键清空内容与问题」：这个方法早写好了，但一直没挂到页面上，等于没有入口。
        // 一个工地换检查部位时，最常做的就是「内容、问题清掉重填」，逐行删字太慢。
        // 没有这两栏的版式不摆，免得点了才发现没东西可清
        if (cfg.hasRow(WmConfig.ID_CONTENT) || cfg.hasRow(WmConfig.ID_PROBLEM)) {
            wrap.addView(rowClearValues());
        }

        list.addView(wrap);
    }

    private View rowItem(final WmConfig.Row r, final int idx) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(UiKit.cardBg());
        row.setMinimumHeight(d(56));

        Switch sw = makeSwitch(r.show);
        sw.setOnCheckedChangeListener((b, c) -> {
            r.show = c;
            rowsChanged();
        });
        row.addView(sw, new LayoutParams(d(48), UiKit.WRAP));

        // 栏目名：行内直接改，不弹框；字多就把字号调小，不截断
        final EditText nameEt = new EditText(ctx);
        nameEt.setText(r.label);
        nameEt.setHint("栏目名");
        nameEt.setHintTextColor(UiKit.fgSub());
        nameEt.setSingleLine(true);
        nameEt.setBackground(null);
        nameEt.setPadding(d(2), 0, d(6), 0);
        nameEt.setTextColor(UiKit.fg());
        nameEt.setTypeface(r.isCustom() ? Typeface.DEFAULT
                : Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        nameEt.setTextSize(nameSize(r.label.length()));
        nameEt.setInputType(InputType.TYPE_CLASS_TEXT);
        nameEt.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        nameEt.setFilters(new android.text.InputFilter[]{
                new android.text.InputFilter.LengthFilter(6)});
        nameEt.setGravity(Gravity.CENTER_VERTICAL);
        UiKit.hideImeOnBlur(nameEt);
        nameEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                String v = s == null ? "" : s.toString();
                nameEt.setTextSize(nameSize(v.length()));
                // 全删光时不把空名写进配置：空栏目印出来就是一行孤零零的「：」，
                // 列表里这一行也认不出是哪一栏了；等用户离手再把原名放回框里
                if (v.trim().isEmpty()) return;
                r.label = v;
                save();
                // 栏目名同时是样式的一部分：只写 cfg 的话，切到别的样式再切回来，
                // 刚改的名字又变回旧的
                saveHandler.removeCallbacks(rowsPersistRunnable);
                saveHandler.postDelayed(rowsPersistRunnable, 500);
            }
        });
        nameEt.setOnFocusChangeListener((vv, hasFocus) -> {
            if (hasFocus) return;
            CharSequence now = nameEt.getText();
            if (now != null && !now.toString().trim().isEmpty()) return;
            // 名字被删空了：把原名字放回框里，别留一个空白栏目在照片上
            nameEt.setText(r.label);
            UiKit.hint(ctx, "栏目名不能空着，已放回原名");
        });
        row.addView(nameEt, new LayoutParams(d(96), d(46)));
        bindDrag(nameEt, r);

        if (focusRowId != null && focusRowId.equals(r.id)) {
            focusRowId = null;
            nameEt.post(() -> {
                nameEt.requestFocus();
                nameEt.selectAll();
                InputMethodManager imm =
                        (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(nameEt, InputMethodManager.SHOW_IMPLICIT);
            });
        }

        // 内容
        if (r.readOnly()) {
            TextView val = UiKit.text(ctx, "拍照时刻 · 不可改", 13, UiKit.fgSub(), false);
            val.setSingleLine(true);
            row.addView(val, new LayoutParams(0, UiKit.WRAP, 1f));
            row.setOnClickListener(v -> UiKit.hint(ctx, "拍摄时间取拍照那一刻，不可修改（留痕要求）"));
        } else {
            final EditText et = new EditText(ctx);
            et.setText(cfg.valueOf(r, ""));
            et.setHint(hintOf(r));
            et.setHintTextColor(UiKit.fgSub());
            et.setTextSize(15);
            et.setTextColor(UiKit.fg());
            et.setSingleLine(true);
            et.setBackground(null);
            et.setPadding(d(2), 0, d(2), 0);
            et.setInputType(InputType.TYPE_CLASS_TEXT);
            et.setImeOptions(EditorInfo.IME_ACTION_DONE);
            et.setGravity(Gravity.CENTER_VERTICAL);
            bindValueField(et, r);
            et.setOnEditorActionListener((v, actionId, ev) -> {
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    et.clearFocus();
                    UiKit.hideIme(et);
                    return true;
                }
                return false;
            });
            et.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
                @Override public void afterTextChanged(Editable s) {
                    // 「点进栏目清空」是我们自己改的文本：不算用户输入。这一步若照样往下走，
                    // 空值会先被 cfg.setValue/save 写成「这一栏用户清空了」，天气那栏还会把
                    // 「不要天气」的开关写进偏好；用户随后什么都没输就离开，等于把原内容白抹掉
                    if (valueSetByUs) return;
                    String val = s == null ? "" : s.toString();
                    if (clearKey != null && clearKey.equals(r.id)) clearTyped = true;
                    cfg.setValue(r, val);
                    if (r.isWeather()) {
                        // 空 = 用户不要天气（别自动填回）；非空 = 用户手填或刚取的，30 分钟内别再动它。
                        // 以前每个按键都写两次 SharedPreferences（敲「晴 8℃」就写十几次），
                        // 这里攒成一个 300ms 的写入，离开页面前再补一次
                        persistWeatherFlags(val);
                    }
                    // 别的栏目不再按每个按键去清「刚查过天气」的时间戳：那是 SharedPreferences
                    // 写盘，敲一句话就写十几次；而且时间戳一直是 0，等于把 30 分钟节流彻底废掉。
                    // 改完统一在「完成」/切走页面时清一次，再由相机页强制取最新
                    save();
                }
            });
            row.addView(et, new LayoutParams(0, d(46), 1f));

            if (r.isLoc()) {
                TextView rf = UiKit.text(ctx, "⟳", 18, UiKit.link(), false);
                rf.setGravity(Gravity.CENTER);
                rf.setOnClickListener(v -> {
                    // 以前是在点击里同步查定位：provider 一个个问下来要几秒，
                    // 界面就卡在那里，看着像按钮没反应。改成后台查、回来再填。
                    if ("…".contentEquals(rf.getText())) return;   // 正在取，连点不再起线程
                    rf.setText("…");
                    new Thread(() -> {
                        final String g = WeatherFetcher.geoText(ctx);
                        et.post(() -> {
                            rf.setText("⟳");
                            if (g == null || g.isEmpty()) {
                                UiKit.hint(ctx, "取不到位置，先到外面等定位");
                                return;
                            }
                            et.setText(g);
                            et.setSelection(g.length());
                        });
                    }, "geo-btn").start();
                });
                row.addView(rf, new LayoutParams(d(26), d(44)));
            }

            if (r.isWeather()) {
                TextView auto = UiKit.text(ctx, "⟳", 18, UiKit.link(), false);
                auto.setGravity(Gravity.CENTER);
                auto.setOnClickListener(v -> {
                    if (!WeatherFetcher.hasPermission(ctx)) {
                        UiKit.hint(ctx, "请先给本应用定位权限（系统设置-应用-权限）" );
                        return;
                    }
                    // 同上：占位字走 hint，不写进输入框，免得被存成天气内容
                    final CharSequence oldHint2 = et.getHint();
                    et.setHint("获取中…");
                    WeatherFetcher.fetch(ctx, (text, ok) -> {
                        et.setHint(oldHint2);
                        if (ok && text != null && !text.trim().isEmpty()) {
                            et.setText(text);
                            et.setSelection(text.length());
                            WeatherFetcher.setOff(ctx, false);
                            WeatherFetcher.markFetched(ctx);
                            WeatherFetcher.markAuto(ctx, text);
                        } else if (et.getText().length() > 0) {
                            // 手填过的天气不能因为一次取失败就被清掉
                            String why = WeatherFetcher.lastError();
                            UiKit.hint(ctx, (why.isEmpty() ? "这次没取到天气" : "没取到天气：" + why)
                                    + "，原来填的保留着");
                        } else {
                            String why = WeatherFetcher.lastError();
                            UiKit.hint(ctx, (why.isEmpty() ? "这次没取到天气" : "没取到天气：" + why)
                                    + "，先手动填吧");
                        }
                    });
                });
                row.addView(auto, new LayoutParams(d(26), d(44)));
            }

            row.setOnClickListener(v -> {
                et.requestFocus();
                et.setSelection(et.getText().length());
                InputMethodManager imm =
                        (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT);
            });
        }

        // 自定义栏目可删
        if (r.isCustom()) {
            TextView del = UiKit.text(ctx, "✕", 15, 0xFFE05B5B, false);
            del.setGravity(Gravity.CENTER);
            del.setOnClickListener(v -> confirmDeleteRow(r));
            row.addView(del, new LayoutParams(d(24), d(44)));
        }
        bindDrag(row, r);
        row.setTag(r);
        if (row.getChildCount() > 0) {
            // 编辑框里长按也能拖动整行（输入框内选词仍是双击，不影响水印）
            for (int i = 0; i < row.getChildCount(); i++) {
                View ch = row.getChildAt(i);
                if (ch instanceof EditText) bindDrag(ch, r);
            }
        }
        return row;
    }

    /* ---------------- 长按拖动排序 ---------------- */

    private void bindDrag(final View handle, final WmConfig.Row r) {
        handle.setOnLongClickListener(v -> {
            draggingRow = r;
            draggingView = v;
            v.setAlpha(0.35f);
            // 起了拖动给一下触感，手指按着也能知道"已经拿起来了"
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            android.view.View.DragShadowBuilder sb = new android.view.View.DragShadowBuilder(v);
            // 不能带文字：EditText 收到带文本的拖放会把它插进去（"天气"变成"天气problem"就是这么来的）
            android.content.ClipData cd = android.content.ClipData.newPlainText("row", "");
            v.startDragAndDrop(cd, sb, null, 0);
            UiKit.hint(ctx, "拖到目标栏目上松手即可换位置" );
            return true;
        });
        // 长按的可能是行本身，也可能是行里的输入框；输入框必须自己消费掉拖放，
        // 否则 TextView 的默认拖放会把文本插进用户正在编辑的内容里
        handle.setOnDragListener((v, event) -> {
            switch (event.getAction()) {
                case android.view.DragEvent.ACTION_DROP:
                    moveRowTo(draggingRow, r);
                    return true;
                case android.view.DragEvent.ACTION_DRAG_ENDED:
                    if (draggingView != null) draggingView.setAlpha(1f);
                    draggingRow = null;
                    draggingView = null;
                    return true;
                default:
                    return true;   // 一律吃掉，不让 TextView 插入拖放文本
            }
        });
    }

    private void moveRowTo(WmConfig.Row dragged, WmConfig.Row target) {
        if (dragged == null || target == null || dragged.id.equals(target.id)) return;
        int from = -1, to = -1;
        for (int i = 0; i < cfg.rows.size(); i++) {
            if (cfg.rows.get(i).id.equals(dragged.id)) from = i;
            if (cfg.rows.get(i).id.equals(target.id)) to = i;
        }
        if (from < 0 || to < 0 || from == to) return;
        WmConfig.Row mv = cfg.rows.remove(from);
        // 先移除后面的行会把目标下标前移一位：不补这一下，往下拖就只能落在目标行下面，
        // 往上拖却能占到目标行的位置，两个方向的手感不一致
        if (from < to) to--;
        cfg.rows.add(Math.max(0, Math.min(to, cfg.rows.size())), mv);
        draggingRow = null;   // 同一次松手只会移动一次
        rowsChanged();
        // 落位给个明确回执，不用自己数现在排第几
        String nm = (mv.label == null || mv.label.trim().isEmpty()) ? "栏目" : mv.label.trim();
        // 只数「照片上真的会显示」的行：隐藏栏目也算进去的话，用户照着提示数对不上。
        // 口径是「第几个显示出来的栏目」：被拖的这行自己得先算上，隐藏行根本不上照片，就不报位次
        java.util.Set<String> usedNow = WmConfig.usedRows(cfg.template);
        boolean engTpl = WmConfig.TPL_ENGINEERING.equals(cfg.template);
        boolean mvShown = mv.show && (engTpl || usedNow.contains(mv.id));
        int shown = 0;
        for (int i = 0; i <= to && i < cfg.rows.size(); i++) {
            WmConfig.Row rr = cfg.rows.get(i);
            if (!rr.show) continue;
            if (!engTpl && !usedNow.contains(rr.id)) continue;
            shown++;
        }
        if (mvShown) {
            UiKit.hint(ctx, "「" + nm + "」已排到第 " + Math.max(1, shown) + " 位");
        } else {
            UiKit.hint(ctx, "「" + nm + "」位置已调整，这栏现在是关着的，打开开关才印到照片上");
        }
    }

    private float nameSize(int len) {
        if (len >= 6) return 12f;
        if (len == 5) return 13f;
        return 15f;
    }

    private String hintOf(WmConfig.Row r) {
        if (WmConfig.ID_AREA.equals(r.id)) return "如 3号楼2层 18轴 G轴";
        if (WmConfig.ID_CONTENT.equals(r.id)) return "如 屋面防水卷材铺贴";
        if (WmConfig.ID_PROBLEM.equals(r.id)) return "如 未佩戴有效的安全防护用具";
        if (WmConfig.ID_WEATHER.equals(r.id)) return "如 小雨 6℃";
        if (WmConfig.ID_LOC.equals(r.id)) return "点右侧 ⟳ 自动取经纬度";
        return "填这一栏的内容";
    }

    /** 展开区底部的「收起」按钮 */
    private View collapseBtn(String label, Runnable onClick) {
        TextView v = UiKit.text(ctx, label, 13, UiKit.fgSub(), false);
        v.setGravity(Gravity.CENTER);
        v.setPadding(d(4), d(12), d(4), d(10));
        v.setOnClickListener(x -> onClick.run());
        return v;
    }

    /** 栏目表变了：立即刷新预览 + 记进当前样式 + 重建列表 */
    private void rowsChanged() {
        cfg.save(ctx);
        WmStyleStore.updateRows(ctx, cfg);
        host.onCfgChanged();
        rebuildList();
    }


    /** 添加栏目：直接多一行，行内自己写名字和内容（不弹框） */
    private void askAddRow() {
        // 栏目无限加下去，卡片高度会一路涨，测量那里最多收三轮、字号下限 12，
        // 加到十几条时照片上的字已经小到看不清、还容易超出画面。自定义栏目封顶 6 条
        int custom = 0;
        for (WmConfig.Row row : cfg.rows) if (row != null && row.isCustom()) custom++;
        if (custom >= 6) {
            UiKit.hint(ctx, "自定义栏目最多 6 条，再多照片上就挤成一片了");
            return;
        }
        WmConfig.Row r = cfg.addCustomRow("新栏目");
        focusRowId = r.id;
        cfg.save(ctx);
        WmStyleStore.updateRows(ctx, cfg);
        host.onCfgChanged();
        rebuildList();
    }

    private void confirmDeleteRow(final WmConfig.Row r) {
        new AlertDialog.Builder(ctx)
                .setTitle("删除栏目")
                .setMessage("确定删除「" + r.label + "」这一栏？")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dd, w) -> {
                    cfg.rows.remove(r);
                    rowsChanged();
                })
                .show();
    }
}
