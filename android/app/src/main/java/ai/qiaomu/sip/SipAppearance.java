package ai.qiaomu.sip;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import java.util.Locale;

/**
 * Exact 5 desktop 4-character themes (`src/utils/tokens.ts`) + Light/Dark/System appearance
 * and 4 desktop UI locales (`zh-CN`, `en`, `zh-TW`, `ja` + `system`).
 */
public final class SipAppearance {
    public static final class Palette {
        public final int paper;
        public final int list;
        public final int card;
        public final int border;
        public final int ink;
        public final int muted;
        public final int accentText;
        public final int accentDot;

        Palette(String paper, String list, String card, String border,
                String ink, String muted, String accentText, String accentDot) {
            this.paper = Color.parseColor(paper);
            this.list = Color.parseColor(list);
            this.card = Color.parseColor(card);
            this.border = Color.parseColor(border);
            this.ink = Color.parseColor(ink);
            this.muted = Color.parseColor(muted);
            this.accentText = Color.parseColor(accentText);
            this.accentDot = Color.parseColor(accentDot);
        }
    }

    public static final class ThemePreset {
        public final String id;
        public final String name;
        public final String description;
        public final Palette light;
        public final Palette dark;

        ThemePreset(String id, String name, String description, Palette light, Palette dark) {
            this.id = id;
            this.name = name;
            this.description = description;
            this.light = light;
            this.dark = dark;
        }
    }

    public static final ThemePreset[] THEMES = {
            new ThemePreset(
                    "frost-amber", "霜银琥珀", "冷锌银灰 × 细品琥珀橙",
                    new Palette("#FFFFFF", "#F6F7F9", "#EFF1F5", "#D8DEE8", "#14161A", "#545B68", "#B44508", "#D96814"),
                    new Palette("#0F1115", "#15181E", "#1C2028", "#2B3240", "#F1F3F7", "#949DAA", "#F59E56", "#F59E56")),
            new ThemePreset(
                    "pure-ink", "素纸纯墨", "瑞士纯黑白灰，零彩色干扰",
                    new Palette("#FFFFFF", "#F5F5F5", "#ECECEC", "#D6D6D6", "#111111", "#525252", "#111111", "#111111"),
                    new Palette("#0E0E0E", "#141414", "#1C1C1C", "#2E2E2E", "#F2F2F2", "#9A9A9A", "#F2F2F2", "#F2F2F2")),
            new ThemePreset(
                    "cloud-indigo", "云石深靛", "原生冷银石墨 × 深海出版靛蓝",
                    new Palette("#FFFFFF", "#F4F6F9", "#EBEEF3", "#D2D9E6", "#111622", "#525C6E", "#1A50B8", "#1D58C9"),
                    new Palette("#0D1017", "#131822", "#1B2230", "#2A3548", "#EEF2F8", "#93A0B5", "#6AAEFF", "#6AAEFF")),
            new ThemePreset(
                    "bone-seal", "骨瓷朱印", "温润骨瓷暖白 × 官窑朱砂正红",
                    new Palette("#FAF9F5", "#F3F1EB", "#EAE7DF", "#D6D1C6", "#1B1917", "#57534E", "#9F1239", "#BE123C"),
                    new Palette("#131211", "#1A1816", "#23201E", "#36322E", "#F5F3EE", "#A19C94", "#F4728A", "#F4728A")),
            new ThemePreset(
                    "celadon-rain", "雨霁天青", "极淡矿物青瓷 × 墨玉松青",
                    new Palette("#FFFFFF", "#F2F6F4", "#E8EEEC", "#D2DCD8", "#121A18", "#4D5D58", "#175E56", "#1C6B5F"),
                    new Palette("#0E1312", "#141A18", "#1C2422", "#2B3734", "#EEF3F1", "#91A39E", "#45BDAA", "#45BDAA")),
    };

    public static final String[][] LANGUAGES = {
            {"system", "跟随系统 (System)"},
            {"zh-CN", "简体中文"},
            {"en", "English"},
            {"zh-TW", "繁體中文"},
            {"ja", "日本語"},
    };

    public static ThemePreset findTheme(String themeId) {
        if (themeId != null) {
            for (ThemePreset t : THEMES) {
                if (t.id.equals(themeId)) return t;
            }
        }
        return THEMES[0];
    }

    public static boolean isDarkActive(Context context, String colorMode) {
        if ("dark".equals(colorMode)) return true;
        if ("light".equals(colorMode)) return false;
        int mask = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mask == Configuration.UI_MODE_NIGHT_YES;
    }

    public static Palette resolvePalette(Context context, String themeId, String colorMode) {
        ThemePreset preset = findTheme(themeId);
        return isDarkActive(context, colorMode) ? preset.dark : preset.light;
    }

    public static String resolveLocale(String uiLanguage) {
        if (uiLanguage != null && !"system".equals(uiLanguage) && !uiLanguage.isEmpty()) {
            return matchBcp47(uiLanguage);
        }
        return matchBcp47(Locale.getDefault().toLanguageTag());
    }

    public static String matchBcp47(String tag) {
        if (tag == null) return "zh-CN";
        String lower = tag.trim().replace('_', '-').toLowerCase(Locale.ROOT);
        if (lower.startsWith("zh")) {
            if (lower.contains("hant") || lower.contains("-tw") || lower.contains("-hk") || lower.contains("-mo")) {
                return "zh-TW";
            }
            return "zh-CN";
        }
        if (lower.startsWith("ja")) return "ja";
        if (lower.startsWith("en")) return "en";
        return "zh-CN";
    }

    public static String navLabel(String sectionKey, String locale) {
        switch (locale) {
            case "en":
                switch (sectionKey) {
                    case "阅读": return "Read";
                    case "书库": return "Books";
                    case "音视频": return "Media";
                    case "生词": return "Vocab";
                    case "金句": return "Notes";
                    case "设置": return "More";
                    default: return sectionKey;
                }
            case "zh-TW":
                switch (sectionKey) {
                    case "阅读": return "閱讀";
                    case "书库": return "書庫";
                    case "音视频": return "音視頻";
                    case "生词": return "生詞";
                    case "金句": return "金句";
                    case "设置": return "更多";
                    default: return sectionKey;
                }
            case "ja":
                switch (sectionKey) {
                    case "阅读": return "購読";
                    case "书库": return "書庫";
                    case "音视频": return "音声";
                    case "生词": return "単語";
                    case "金句": return "抜粋";
                    case "设置": return "設定";
                    default: return sectionKey;
                }
            default:
                return "设置".equals(sectionKey) ? "更多" : sectionKey;
        }
    }

    public static String appTitle(String locale) {
        switch (locale) {
            case "en": return "Sip";
            case "ja": return "Sip · 細品";
            case "zh-TW": return "細品";
            default: return "细品";
        }
    }
}
