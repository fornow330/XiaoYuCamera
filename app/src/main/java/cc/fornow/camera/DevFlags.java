package cc.fornow.camera;

import android.content.Context;

/**
 * 隐藏彩蛋开关。存在 SharedPreferences 里，一旦打开就一直开着（卸载重装才会回到默认）。
 */
public class DevFlags {

    private static final String SP = "dev";

    /** 照片加水印页的「点一下改时间」是否已解锁 */
    public static boolean timeEditUnlocked(Context c) {
        if (c == null) return false;
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE)
                .getBoolean("timeEditUnlocked", false);
    }

    public static void unlockTimeEdit(Context c) {
        if (c == null) return;
        c.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
                .putBoolean("timeEditUnlocked", true).apply();
    }
}
