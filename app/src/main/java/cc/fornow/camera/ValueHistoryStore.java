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

    /**
     * key → 已解析好的历史。输入框每敲一个字都会来问候选（去抖 140ms 一次），
     * 以前每次都 SharedPreferences.getString + new JSONArray 把 60 条重新解析一遍，
     * 一个栏位连着改几行就等于白白解析几十遍。这份数据只有 record/remove/clear 会改，
     * 三处写入时同步更新缓存，所以不会读到旧值。
     */
    private static final java.util.HashMap<String, List<String>> cache = new java.util.HashMap<>();

    private static List<String> load(Context c, String key) {
        synchronized (cache) {
            List<String> hit = cache.get(key);
            if (hit != null) return new ArrayList<>(hit);
        }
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
        synchronized (cache) {
            cache.put(key, new ArrayList<>(out));
        }
        return out;
    }

    private static void save(Context c, String key, List<String> list) {
        JSONArray arr = new JSONArray();
        for (String s : list) arr.put(s);
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(key, arr.toString()).apply();
        // 写盘同时更新缓存：紧接着弹候选（record 之后立刻失焦重弹）就不会又解析一遍
        synchronized (cache) {
            cache.put(key, new ArrayList<>(list));
        }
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
        synchronized (cache) {
            cache.remove(key);
        }
    }

    public static int size(Context c, String key) {
        return load(c, key).size();
    }

    /**
     * 取最相近的 n 条。
     * 以前只做「历史以输入开头」或「历史包含输入」两种硬匹配：输入框里已经有半句话
     * （比如「墙体砌筑 三层」）时，历史里的「墙体砌筑」既不等于前缀也不包含整句，
     * 一条都匹配不到，弹层直接不出现，看着就像"有内容就不给备选"。
     * 现在按相似度分层：
     *   0 历史以输入开头 → 1 输入以历史开头（在补全） → 2 公共开头 ≥2 字 → 3 输入里的词出现在历史里
     * 全都不像时再按最近记录补齐，保证有历史就始终有候选可选。
     */
    public static List<String> suggest(Context c, String key, String query, int n) {
        List<String> all = load(c, key);
        if (all.isEmpty() || n <= 0) return new ArrayList<>();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return new ArrayList<>(all.subList(0, Math.min(n, all.size())));

        final List<String> out = new ArrayList<>();
        // 分桶收集，桶号越小越像
        List<String>[] tiers = new List[]{new ArrayList<>(), new ArrayList<>(),
                new ArrayList<>(), new ArrayList<>()};
        // 第 2 桶要按「开头相似度」排，否则填了半句话时，开头只搭两个字的那条会排在
        // 开头搭八个字的前面，看着像候选乱序
        final List<Integer> t2Score = new ArrayList<>();
        for (String s : all) {
            String low = s.toLowerCase(Locale.ROOT);
            if (low.startsWith(q)) {
                tiers[0].add(s);
                continue;
            }
            if (q.startsWith(low)) {
                tiers[1].add(s);
                continue;
            }
            int lcp = commonPrefix(low, q);
            if (lcp >= 2) {
                // 开头越像越前，同分时保留原来的「最近优先」顺序
                tiers[2].add(s);
                t2Score.add(lcp);
                continue;
            }
            if (low.contains(q) || sharesWord(low, q)) tiers[3].add(s);
        }
        if (tiers[2].size() > 1) {
            // 稳定的降序插入：分数相同就保持先来的（越近越先）
            List<String> sorted = new ArrayList<>();
            List<Integer> sortedScore = new ArrayList<>();
            for (int i = 0; i < tiers[2].size(); i++) {
                String sv = tiers[2].get(i);
                int sc = t2Score.get(i);
                int at = sorted.size();
                for (int j = 0; j < sortedScore.size(); j++) {
                    if (sc > sortedScore.get(j)) { at = j; break; }
                }
                sorted.add(at, sv);
                sortedScore.add(at, sc);
            }
            tiers[2] = sorted;
        }
        for (List<String> t : tiers) {
            for (String s : t) {
                if (out.size() >= n) return out;
                out.add(s);
            }
        }
        // 一条都不像：拿最近的几条兜底，用户至少能看到自己以前填过什么
        for (String s : all) {
            if (out.size() >= n) break;
            if (!out.contains(s)) out.add(s);
        }
        return out;
    }

    private static int commonPrefix(String a, String b) {
        int i = 0, max = Math.min(a.length(), b.length());
        while (i < max && a.charAt(i) == b.charAt(i)) i++;
        return i;
    }

    /** 输入里的词（按空格/标点切）有没有在历史里出现过 */
    private static boolean sharesWord(String low, String q) {
        for (String w : q.split("[\\s，,。.;；:：/·、]+")) {
            if (w.length() >= 2 && low.contains(w)) return true;
        }
        return false;
    }
}
