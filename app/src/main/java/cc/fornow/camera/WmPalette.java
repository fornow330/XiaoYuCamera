package cc.fornow.camera;

import java.util.ArrayList;
import java.util.List;

/**
 * 版式配色：每套模板有一个主色（卡底/色块）和一个强调色（竖线/标签/时间字）。
 * cfg.colorPrimary / cfg.colorAccent 为 0 时表示「跟模板默认走」，不为 0 时用用户选的色。
 */
public final class WmPalette {

    public static final class Preset {
        public final String name;
        public final int primary;
        public final int accent;

        Preset(String name, int primary, int accent) {
            this.name = name;
            this.primary = primary;
            this.accent = accent;
        }
    }

    /** 预置配色（主色带 alpha，保留半透明卡底的通透感） */
    private static final Preset[] LIST = {
            new Preset("工程蓝", 0xF03C79D6, 0xFFFFC83D),
            new Preset("工程藏蓝", 0xF01F4E8C, 0xFFF0F4FA),
            new Preset("安全橙", 0xF0E8681F, 0xFFFFE08A),
            new Preset("监理绿", 0xF01E8E5A, 0xFFFFF2B8),
            new Preset("警示红", 0xF0C62828, 0xFFFFE082),
            new Preset("墨黑", 0xE617191D, 0xFFFFC83D),
            new Preset("夜蓝", 0xE61B1F26, 0xFF9FE8FF),
            new Preset("山海青", 0xF00F6E7A, 0xFFFFD166),
            new Preset("咖啡棕", 0xF06B4A2F, 0xFFF2D9B1),
    };

    public static List<Preset> presets() {
        List<Preset> out = new ArrayList<>();
        for (Preset p : LIST) out.add(p);
        return out;
    }

    public static int primary(WmConfig cfg) {
        if (cfg == null) return defaultPrimary(null);
        int c = cfg.colorPrimary != 0 ? cfg.colorPrimary : defaultPrimary(cfg.template);
        // 卡底浓度：用户单独调过就换掉颜色的 alpha，RGB 不动（配色名与色块预览不受影响）
        if (cfg.cardAlpha > 0) c = (c & 0x00FFFFFF) | ((cfg.cardAlpha & 0xFF) << 24);
        return c;
    }

    public static int accent(WmConfig cfg) {
        if (cfg == null) return defaultAccent(null);
        return cfg.colorAccent != 0 ? cfg.colorAccent : defaultAccent(cfg.template);
    }

    /** 当前配色名（用于设置页显示；改了单个色值就算「自定义」） */
    public static String label(WmConfig cfg) {
        // 两个色值都为 0 才是「跟模板默认」；只改了强调色（主色仍是 0）时照片上是自定义色，
        // 以前这里直接返回「跟模板默认」，设置页显示的名字和实际印出来的颜色对不上
        if (cfg == null || (cfg.colorPrimary == 0 && cfg.colorAccent == 0)) return "跟模板默认";
        for (Preset p : LIST) {
            if (p.primary == cfg.colorPrimary && p.accent == cfg.colorAccent) return p.name;
        }
        return "自定义";
    }

    public static int defaultPrimary(String tpl) {
        String t = tpl == null ? WmConfig.TPL_ENGINEERING : tpl;
        switch (t) {
            case WmConfig.TPL_CLOCK:
                return 0x66000000;          // 半透明黑衬底
            case WmConfig.TPL_ATTENDANCE:
                return 0xE61B1F26;
            case WmConfig.TPL_CUSTOM:
                return 0x88000000;
            case WmConfig.TPL_DUTY:
                return 0xFF2B47A8;
            case WmConfig.TPL_STOPWATCH:
                return 0xCC0E1116;
            case WmConfig.TPL_BANNER:
                return 0xFF1F4E8C;
            case WmConfig.TPL_MINIMAL:
                return 0xFFFFFFFF;          // 极简没有底框，主色用在时间上
            case WmConfig.TPL_BADGE:
                return 0xCC101419;
            case WmConfig.TPL_DUO:
                return 0xFF17191D;
            default:
                return Watermark.C_THEME;
        }
    }

    public static int defaultAccent(String tpl) {
        String t = tpl == null ? WmConfig.TPL_ENGINEERING : tpl;
        switch (t) {
            case WmConfig.TPL_ATTENDANCE:
            case WmConfig.TPL_STOPWATCH:
                return 0xFFFFD95C;
            case WmConfig.TPL_MINIMAL:
                return 0xFFFFFFFF;
            case WmConfig.TPL_BANNER:
                return 0xFFFFFFFF;
            default:
                return 0xFFFFC83D;
        }
    }
}
