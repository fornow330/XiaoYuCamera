package cc.fornow.camera;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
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

    private final List<RecordStore.Rec> rows = new ArrayList<>();
    private TextView titleView;
    private ListView list;
    private TextView empty;
    private Adapter adapter;
    private final SimpleDateFormat dayFmt = new SimpleDateFormat("MM-dd", Locale.US);
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.US);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(d(18), d(14), d(14), d(14));
        TextView back = UiKit.text(this, "‹", 24, UiKit.TEXT, true);
        back.setPadding(d(2), 0, d(14), 0);
        back.setOnClickListener(v -> finish());
        head.addView(back);
        titleView = UiKit.text(this, "照片台账", 17, UiKit.TEXT, true);
        head.addView(titleView, new LinearLayout.LayoutParams(0, UiKit.WRAP, 1f));

        TextView export = UiKit.text(this, "导出", 13, 0xFF1677FF, false);
        export.setPadding(d(8), d(4), d(2), d(4));
        export.setOnClickListener(v -> promptExport());
        head.addView(export);
        root.addView(head, new LinearLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));

        empty = UiKit.text(this, "还没有拍照记录，拍一张就有了", 15, UiKit.SUB, false);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, d(40), 0, 0);

        list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> openRecord(rows.get(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            detail(rows.get(pos));
            return true;
        });
        root.addView(list, new LinearLayout.LayoutParams(UiKit.MATCH, 0, 1f));
        root.addView(empty, new LinearLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));

        setContentView(root);
        load();
    }

    private void load() {
        rows.clear();
        rows.addAll(RecordStore.list(this));
        adapter.notifyDataSetChanged();
        int n = rows.size();
        int today = 0;
        long start = startOfToday();
        for (RecordStore.Rec r : rows) if (r.ts >= start) today++;
        titleView.setText(n == 0 ? "照片台账"
                : "照片台账 " + n + "（今日 " + today + "）");
        empty.setVisibility(n == 0 ? View.VISIBLE : View.GONE);
        list.setVisibility(n == 0 ? View.GONE : View.VISIBLE);
    }

    private static long startOfToday() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** 按文件名反查相册里的 uri，找到了就打开看大图 */
    private void openRecord(RecordStore.Rec r) {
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

    private Uri uriOf(String name) {
        if (name == null || name.isEmpty()) return null;
        ContentResolver cr = getContentResolver();
        Uri base = Build.VERSION.SDK_INT >= 29
                ? MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        try (Cursor c = cr.query(base, new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.DISPLAY_NAME + "=?", new String[]{name}, null)) {
            if (c != null && c.moveToFirst()) {
                return ContentUris.withAppendedId(base, c.getLong(0));
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void detail(RecordStore.Rec r) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        StringBuilder sb = new StringBuilder();
        sb.append("时间：").append(f.format(new Date(r.ts))).append('\n');
        sb.append("项目：").append(nz(r.project)).append('\n');
        sb.append("单位：").append(nz(r.unit)).append('\n');
        sb.append("区域：").append(nz(r.area)).append('\n');
        sb.append("内容：").append(nz(r.content)).append('\n');
        sb.append("问题：").append(nz(r.problem)).append('\n');
        sb.append("地点：").append(nz(r.loc)).append('\n');
        sb.append("天气：").append(nz(r.weather)).append('\n');
        sb.append("校验码：").append(nz(r.verify)).append('\n');
        sb.append("文件：").append(nz(r.file)).append('\n');
        sb.append("尺寸：").append(r.w).append("×").append(r.h);
        new AlertDialog.Builder(this)
                .setTitle("记录详情")
                .setMessage(sb.toString())
                .setPositiveButton("关闭", null)
                .setNeutralButton("打开照片", (d, w) -> openRecord(r))
                .show();
    }

    /** 导出还是走原来的范围 + 项目选择，这里只是给个入口 */
    private void promptExport() {
        final String[] scopes = {"今天", "近7天", "全部"};
        new AlertDialog.Builder(this)
                .setTitle("导出 CSV 台账")
                .setItems(scopes, (d, which) -> {
                    long now = System.currentTimeMillis();
                    long from = which == 0 ? startOfToday()
                            : which == 1 ? startOfToday() - 6L * 24 * 3600 * 1000 : 0L;
                    final String tag = which == 0 ? "_今天" : which == 1 ? "_近7天" : "";
                    doExport(from, now, tag);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void doExport(final long from, final long to, final String tag) {
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("导出中")
                .setMessage("正在写 CSV…")
                .setCancelable(false)
                .create();
        dlg.show();
        new Thread(() -> {
            String msg;
            try {
                int n = RecordStore.exportCsv(this, from, to, null,
                        "照片台账" + tag + "_" + new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US)
                                .format(new Date()) + ".csv");
                msg = "已导出 " + n + " 条 · 下载/小羽水印相机";
            } catch (Throwable t) {
                msg = "导出失败：" + t.getMessage();
            }
            final String m = msg;
            runOnUiThread(() -> {
                if (dlg.isShowing()) dlg.dismiss();
                toast(m);
                load();
            });
        }).start();
    }

    private static String nz(String s) {
        return s == null || s.trim().isEmpty() ? "—" : s.trim();
    }

    private void toast(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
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
                row.setBackgroundColor(Color.WHITE);

                LinearLayout left = new LinearLayout(RecordListActivity.this);
                left.setOrientation(LinearLayout.VERTICAL);
                TextView t1 = UiKit.text(RecordListActivity.this, "", 12, 0xFF8A919E, false);
                TextView t2 = UiKit.text(RecordListActivity.this, "", 11, 0xFFB0B6BF, false);
                left.addView(t1);
                left.addView(t2);
                row.addView(left, new LinearLayout.LayoutParams(d(52), UiKit.WRAP));

                LinearLayout mid = new LinearLayout(RecordListActivity.this);
                mid.setOrientation(LinearLayout.VERTICAL);
                TextView main = UiKit.text(RecordListActivity.this, "", 14, UiKit.TEXT, true);
                main.setSingleLine(true);
                main.setEllipsize(android.text.TextUtils.TruncateAt.END);
                TextView sub = UiKit.text(RecordListActivity.this, "", 11.5f, 0xFF8A919E, false);
                sub.setSingleLine(true);
                sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
                mid.addView(main);
                mid.addView(sub);
                row.addView(mid, new LinearLayout.LayoutParams(0, UiKit.WRAP, 1f));

                TextView arrow = UiKit.text(RecordListActivity.this, "›", 18, 0xFFC3C9D2, false);
                arrow.setPadding(d(6), 0, 0, 0);
                row.addView(arrow);

                h = new Holder(t1, t2, main, sub, row);
                row.setTag(h);
                cv = row;
            }
            RecordStore.Rec r = rows.get(pos);
            h.day.setText(dayFmt.format(new Date(r.ts)));
            h.time.setText(timeFmt.format(new Date(r.ts)));
            String a = nz(r.area);
            String c = nz(r.content);
            h.main.setText(a.equals("—") ? c : a + " · " + c);
            String pj = nz(r.project);
            if (r.problem != null && !r.problem.trim().isEmpty()) {
                h.sub.setText(pj + " · 问题：" + r.problem.trim());
                h.sub.setTextColor(0xFFE8453C);
            } else if (nz(r.loc).equals("—")) {
                h.sub.setText(pj);
                h.sub.setTextColor(0xFF8A919E);
            } else {
                h.sub.setText(pj + " · " + r.loc);
                h.sub.setTextColor(0xFF8A919E);
            }
            h.row.setBackgroundColor(pos % 2 == 0 ? Color.WHITE : 0xFFFAFBFC);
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
