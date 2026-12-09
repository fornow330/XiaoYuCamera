package cc.fornow.camera;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 各栏目的历史填写记录：改过一次就记住，下次点输入框可选，也能搜。
 * 每个栏目单独存一份，最多 60 条，最近的排前面。
 */
public class ValueHistoryStore {

    private static final String PREF = "wm_history";
    private static final int MAX = 60;

    private static List<String> load(Context c, String key) {
        List<String> out = new ArrayList<>();
        SharedPreferences sp = c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String raw = sp.getString(key, null);
        if (raw == null) return out;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                String v = arr.optString(i, "");
                if (!v.trim().isEmpty()) out.add(v);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void save(Context c, String key, List<String> list) {
        JSONArray arr = new JSONArray();
        for (String s : list) arr.put(s);
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(key, arr.toString()).apply();
    }

    public static void record(Context c, String key, String value) {
        if (value == null) return;
        String v = value.trim();
        if (v.isEmpty() || key == null || key.isEmpty()) return;
        List<String> list = load(c, key);
        list.remove(v);
        list.add(0, v);
        while (list.size() > MAX) list.remove(list.size() - 1);
        save(c, key, list);
    }

    public static void remove(Context c, String key, String value) {
        List<String> list = load(c, key);
        list.remove(value);
        save(c, key, list);
    }

    public static void clear(Context c, String key) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(key).apply();
    }

    public static int size(Context c, String key) {
        return load(c, key).size();
    }

    /** 取最相近的 n 条：有查询词时先按包含匹配、再按前缀、再按长度差 */
    public static List<String> suggest(Context c, String key, String query, int n) {
        List<String> all = load(c, key);
        if (all.isEmpty()) return all;
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return all.subList(0, Math.min(n, all.size()));

        List<String> hit = new ArrayList<>();
        List<String> contains = new ArrayList<>();
        for (String s : all) {
            String low = s.toLowerCase(Locale.ROOT);
            if (low.startsWith(q)) hit.add(s);
            else if (low.contains(q)) contains.add(s);
        }
        List<String> out = new ArrayList<>();
        for (String s : hit) {
            if (out.size() >= n) break;
            out.add(s);
        }
        for (String s : contains) {
            if (out.size() >= n) break;
            out.add(s);
        }
        return out;
    }
}
