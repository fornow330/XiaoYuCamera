package cc.fornow.camera;

import android.content.Context;
import android.content.SharedPreferences;

/** 报告封面上的报审要素：监理单位、编制人。单独存，不跟水印配置混在一起 */
public class ReportMeta {

    private static final String PREF = "wm_report";

    public String supervisor = "";
    public String author = "";

    public static ReportMeta load(Context c) {
        SharedPreferences sp = c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        ReportMeta m = new ReportMeta();
        m.supervisor = sp.getString("supervisor", "");
        m.author = sp.getString("author", "");
        return m;
    }

    public void save(Context c) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString("supervisor", supervisor == null ? "" : supervisor.trim())
                .putString("author", author == null ? "" : author.trim())
                .apply();
    }

    /** 报告编号：XY-日期-张数，够用且可追溯 */
    public static String serial(String date, int count) {
        return "XY-" + date + "-" + (count < 10 ? "0" + count : String.valueOf(count));
    }
}
