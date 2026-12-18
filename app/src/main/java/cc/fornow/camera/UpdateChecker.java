package cc.fornow.camera;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 版本检查：从 GitHub 仓库的 version.json 读取最新版本（与「小羽扫描」「小羽自动触发」同一套机制）。
 * 多条线路并发查询，取 versionCode 最大的一条；全失败视为「查不到」。
 */
public class UpdateChecker {

    /** 版本清单所在仓库 owner/repo */
    public static final String REPO = "fornow330/XiaoYuCamera";

    /** 云盘文件夹：网络查不到版本时让用户手动去这里下载 */
    public static final String FOLDER_URL = "https://my.feishu.cn/drive/folder/WY8kfMOqElNWdjd9qFlc3TZInDd";

    private static long cacheBust() {
        return System.currentTimeMillis() / 60000;
    }

    public static List<String> sources() {
        long t = cacheBust();
        List<String> list = new ArrayList<>();
        list.add("https://raw.githubusercontent.com/" + REPO + "/main/version.json?t=" + t);
        list.add("https://cdn.jsdelivr.net/gh/" + REPO + "@main/version.json?t=" + t);
        list.add("https://fastly.jsdelivr.net/gh/" + REPO + "@main/version.json?t=" + t);
        list.add("https://testingcf.jsdelivr.net/gh/" + REPO + "@main/version.json?t=" + t);
        list.add("https://ghproxy.net/https://raw.githubusercontent.com/" + REPO + "/main/version.json");
        list.add("https://gh-proxy.com/https://raw.githubusercontent.com/" + REPO + "/main/version.json");
        list.add("https://ghfast.top/https://raw.githubusercontent.com/" + REPO + "/main/version.json");
        // apk 目录里再放一份清单：路径不同，绕过 CDN 对 version.json 的长期缓存
        list.add("https://raw.githubusercontent.com/" + REPO + "/main/apk/version.json?t=" + t);
        return list;
    }

    public static class Info {
        public int versionCode;
        public String versionName = "";
        public String notes = "";
        public String downloadUrl = "";
        /** 备用地址（云盘），直链下不动时让用户用浏览器打开 */
        public String backupUrl = "";

        public Info() {}

        public Info(int code, String name, String notes, String url) {
            this.versionCode = code;
            this.versionName = name;
            this.notes = notes;
            this.downloadUrl = url;
        }
    }

    /**
     * 阻塞调用，请放在后台线程。
     * 多源并发请求，取回结果里的最大 versionCode；一旦已经有源报出「比当前更高」的版本，
     * 就不再等其它源，提前结束返回（返回的仍是已收到结果里的最大值）。
     */
    public static Info fetchLatest() {
        return fetchLatest(BuildConfig.VERSION_CODE, 6000);
    }

    static Info fetchLatest(final int curCode, long timeoutMs) {
        final List<Info> results = Collections.synchronizedList(new ArrayList<Info>());
        final java.util.concurrent.atomic.AtomicBoolean hasNew =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicInteger alive =
                new java.util.concurrent.atomic.AtomicInteger(1);

        for (String url : sources()) {
            alive.incrementAndGet();
            Thread th = new Thread(() -> {
                try {
                    String body = get(url);
                    if (body != null && !body.trim().isEmpty()) {
                        Info info = parse(body);
                        if (info != null) {
                            results.add(info);
                            if (info.versionCode > curCode) hasNew.set(true);
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    alive.decrementAndGet();
                }
            });
            th.setDaemon(true);
            th.start();
        }
        alive.decrementAndGet(); // 主线程这一份

        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (hasNew.get()) break;        // 已经确认有新版：提前结束
            if (alive.get() <= 0) break;    // 所有源都已返回：不用再等
            try {
                Thread.sleep(30);
            } catch (InterruptedException e) {
                break;
            }
        }
        // 不管提前结束还是等满，都取已收到结果里的最大值
        synchronized (results) {
            Info best = null;
            for (Info i : results) {
                if (best == null || i.versionCode > best.versionCode) best = i;
            }
            return best;
        }
    }

    static Info parse(String body) {
        try {
            JSONObject json = new JSONObject(body);
            int code = json.optInt("versionCode", 0);
            if (code <= 0) return null;
            // 清单里可能写 downloadUrl，也可能只写 apk 相对路径（仓库里一直是后一种），
            // 以前只认 downloadUrl → 所有源都解析失败，「检查更新」永远说查不到
            String url = json.optString("downloadUrl", "").trim();
            if (url.isEmpty()) url = json.optString("url", "").trim();
            if (url.isEmpty()) {
                String apk = json.optString("apk", "").trim();
                if (!apk.isEmpty()) {
                    while (apk.startsWith("/")) apk = apk.substring(1);
                    url = "https://raw.githubusercontent.com/" + REPO + "/main/" + apk;
                }
            }
            if (url.isEmpty()) return null;
            Info info = new Info(code, json.optString("versionName", ""),
                    notesOf(json), url);
            info.backupUrl = json.optString("backupUrl", "");
            return info;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 更新说明：仓库里的 version.json 一直写的是 "changelog"，
     * 而这里以前只认 "notes"，结果「发现新版本」弹窗里更新内容永远是空的。
     * 几个常见键都认，谁先有内容用谁。
     */
    private static String notesOf(JSONObject json) {
        String[] keys = {"notes", "changelog", "changeLog", "changelogText", "updateInfo", "info"};
        for (String k : keys) {
            // changelog 在清单里常常写成数组：直接 optString 拿到的是 ["a","b"] 这种原文，
            // 弹窗里会带一堆方括号和引号。数组就一行一条拼起来
            org.json.JSONArray arr = json.optJSONArray(k);
            if (arr != null) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < arr.length(); i++) {
                    String one = arr.optString(i, "").trim();
                    if (one.isEmpty()) continue;
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(one);
                }
                String joined = sb.toString().trim();
                if (!joined.isEmpty()) return tidyNotes(joined);
                continue;
            }
            String v = json.optString(k, "").trim();
            if (!v.isEmpty()) return tidyNotes(v);
        }
        return "";
    }

    /** 把 \n 转成真换行、去掉行首多余的 - 号和空白，弹窗里才好看 */
    private static String tidyNotes(String s) {
        if (s == null) return "";
        String t = s.replace("\\n", "\n").replace("\\r", "").trim();
        StringBuilder sb = new StringBuilder();
        for (String line : t.split("\n")) {
            String one = line.trim();
            // 「- 修了什么」这种前缀在弹窗里看着像 Markdown 残留，剥掉。
            // 只认「符号 + 空格」，别把「-5℃ 小雨」这类正文开头的负号也吃掉
            while ((one.startsWith("- ") || one.startsWith("· ") || one.startsWith("* "))) {
                one = one.substring(1).trim();
            }
            if (one.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(one);
        }
        return sb.toString();
    }

    private static String get(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setInstanceFollowRedirects(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", "XiaoYuCamera/" + BuildConfig.VERSION_NAME);
            conn.setRequestProperty("Accept", "application/json");
            // 以前这里叫了两次 getResponseCode()（等价于发了两次请求头解析），
            // 而且流只在正常读完才关：读到一半抛 IOException 时连接就一直挂着没还。
            int code = conn.getResponseCode();
            if (code < 200 || code > 299) return null;
            try (InputStream in = conn.getInputStream();
                 ByteArrayOutputStream bos = new ByteArrayOutputStream(4096)) {
                byte[] buf = new byte[8192];
                int total = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 512 * 1024) return null;
                    bos.write(buf, 0, n);
                }
                return bos.toString("UTF-8");
            }
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}