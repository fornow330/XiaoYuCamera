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
    private final LruCache<String, Bitmap> cache = new LruCache<>(40);
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private GridView grid;
    private TextView empty;
    private Adapter adapter;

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
        TextView title = UiKit.text(this, "我的照片", 17, UiKit.TEXT, true);
        head.addView(title, new LinearLayout.LayoutParams(0, UiKit.WRAP, 1f));

        TextView report = UiKit.text(this, "生成报告", 13, 0xFF1677FF, false);
        report.setPadding(d(10), d(4), d(4), d(4));
        report.setOnClickListener(v -> pickForReport());
        head.addView(report);

        root.addView(head, new LinearLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP));

        empty = UiKit.text(this, "还没有拍过照片", 15, UiKit.SUB, false);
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
        grid.setOnItemClickListener((p, v, pos, id) -> openBig(items.get(pos)));
        grid.setOnItemLongClickListener((p, v, pos, id) -> {
            confirmDelete(items.get(pos));
            return true;
        });
        box.addView(grid, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.MATCH));
        box.addView(empty, new FrameLayout.LayoutParams(UiKit.MATCH, UiKit.WRAP,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        root.addView(box, new LinearLayout.LayoutParams(UiKit.MATCH, 0, 1f));

        setContentView(root);
        reload();
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    private void reload() {
        items.clear();
        Cursor c = null;
        try {
            Uri q = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            String[] proj = Build.VERSION.SDK_INT >= 29
                    ? new String[]{MediaStore.Images.Media._ID, MediaStore.Images.Media.RELATIVE_PATH}
                    : new String[]{MediaStore.Images.Media._ID, MediaStore.Images.Media.DATA};
            String where = Build.VERSION.SDK_INT >= 29
                    ? MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?"
                    : MediaStore.Images.Media.DATA + " LIKE ?";
            String[] arg = new String[]{"%" + ImageSaver.ALBUM + "%"};
            c = getContentResolver().query(q, proj, where, arg,
                    MediaStore.Images.Media.DATE_ADDED + " DESC");
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    items.add(ContentUris.withAppendedId(q, id));
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        adapter.notifyDataSetChanged();
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
    }

    /** 勾选要进报告的照片，按序号出 A4 影像记录 PDF */
    private void pickForReport() {
        if (items.isEmpty()) {
            toast("还没有照片");
            return;
        }
        final int max = Math.min(items.size(), 40);
        final boolean[] sel = new boolean[max];
        String[] names = new String[max];
        for (int i = 0; i < max; i++) {
            names[i] = (i + 1) + ". " + nameOf(items.get(i));
            sel[i] = i < 20;
        }
        new AlertDialog.Builder(this)
                .setTitle("生成影像记录报告")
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

    private void makeReport(final List<Uri> picked) {
        final WmConfig cfg = WmConfig.load(this);
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("生成报告")
                .setMessage("正在排版 " + picked.size() + " 张照片的 PDF…")
                .setCancelable(false)
                .create();
        dlg.show();
        pool.execute(() -> {
            String msg;
            Uri out = null;
            try {
                PdfReport.Result r = PdfReport.generate(this, cfg, picked);
                out = r.uri;
                msg = "报告已生成：" + r.pages + " 页，在 下载/小羽水印相机";
            } catch (Throwable t) {
                msg = "生成失败：" + t.getMessage();
            }
            final String m = msg;
            final Uri u = out;
            runOnUiThread(() -> {
                if (dlg.isShowing()) dlg.dismiss();
                toast(m);
                if (u != null) openReport(u);
            });
        });
    }

    private void openReport(Uri u) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(u, "application/pdf");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            toast("没有可打开 PDF 的应用，去 下载/小羽水印相机 里找");
        }
    }

    private String nameOf(Uri u) {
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

    private void confirmDelete(Uri uri) {
        new AlertDialog.Builder(this)
                .setTitle("删除这张照片？")
                .setMessage("只从手机相册里删掉，不影响已经归档到电脑上的。")
                .setPositiveButton("删除", (d, w) -> {
                    try {
                        getContentResolver().delete(uri, null, null);
                    } catch (Throwable ignored) { }
                    reload();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void toast(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
    }

    private int d(float dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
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
                iv.setBackgroundColor(0xFFF0F2F5);
            }
            final Uri uri = items.get(pos);
            final String key = uri.toString();
            Bitmap b = cache.get(key);
            if (b != null) {
                iv.setImageBitmap(b);
            } else {
                iv.setImageBitmap(null);
                final ImageView target = iv;
                pool.execute(() -> {
                    Bitmap t = thumb(uri);
                    if (t != null) {
                        cache.put(key, t);
                        runOnUiThread(() -> {
                            if (key.equals(String.valueOf(target.getTag()))) target.setImageBitmap(t);
                        });
                    }
                });
            }
            iv.setTag(key);
            return iv;
        }
    }

    private Bitmap thumb(Uri uri) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                return getContentResolver().loadThumbnail(uri, new android.util.Size(d(160), d(160)), null);
            }
            String path = uri.getPath();
            if (path != null && new File(path).exists()) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = 8;
                return BitmapFactory.decodeFile(path, o);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
