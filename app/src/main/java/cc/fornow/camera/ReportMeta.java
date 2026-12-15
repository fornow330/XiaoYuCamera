package cc.fornow.camera;

import android.content.Context;
import android.content.SharedPreferences;

/** 报告封面上的通用要素：单位名称、编制人。单独存，不跟水印配置混在一起，任何行业都能用 */
public class ReportMeta {

    private static final String PREF = "wm_report";

    public String unit = "";
    public String author = "";

    public static ReportMeta load(Context c) {
        SharedPreferences sp = c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        ReportMeta m = new ReportMeta();
        m.unit = sp.getString("unit", "");
        m.author = sp.getString("author", "");
        return m;
    }

    public void save(Context c) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString("unit", unit == null ? "" : unit.trim())
                .putString("author", author == null ? "" : author.trim())
                .apply();
    }

    /**
     * 报告编号：XY-日期-时分-张数。
     * 原来只有日期+张数，同一天选同样张数做两本，编号会一模一样，甲方拿两本册子没法区分哪本是哪本。
     */
    public static String serial(String date, String hhmm, int count) {
        return "XY-" + date + "-" + hhmm + "-"
                + (count < 10 ? "0" + count : String.valueOf(count));
    }
}
