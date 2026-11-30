package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;

/**
 * SpiderTheme：第 6 期主题表（第 11 期按 builtin 模板 PRESET_THEMES 对齐）。
 *
 * 原样移植自网页版 index.html / media_2_lhsv.html 里的 PRESET_THEMES（11 款）。
 * rgba 转 Android 颜色时 alpha 乘 255 取整，例如 rgba(54,28,8,0.78) → 0xC7361C08。
 * running 表示模板里这款主题的光斑是否漂移（purewhite / oled 不动，其余 9 款动）。
 * 光斑（spots）只存位置 + 颜色，GlowBackgroundView 用 RadialGradient 画出来。
 *
 * 主题 key + 排版模式存在 SharedPreferences "spider_ui" 里：
 *   theme  默认 "purewhite"（builtin 默认）；layout 默认 "poster"。
 * 排版模式：poster（3列海报）/ compact（2列画报）/ feed（巨幕大图）
 *           / list_img（图文快选）/ list_text（极速文字流）。
 */
public class SpiderTheme {

    public static final String PREFS = "spider_ui";
    public static final String KEY_THEME = "theme";
    public static final String KEY_LAYOUT = "layout";

    public static final String DEFAULT_THEME = "purewhite";
    public static final String DEFAULT_LAYOUT = "poster";

    public static final String LAYOUT_POSTER = "poster";
    public static final String LAYOUT_COMPACT = "compact";
    public static final String LAYOUT_FEED = "feed";
    public static final String LAYOUT_LIST_IMG = "list_img";
    public static final String LAYOUT_LIST_TEXT = "list_text";

    public final String key;
    public final String label;
    public final int baseColor;
    public final int bg;
    public final int card;
    public final int topBg;
    public final int border;
    public final int text;
    public final int textSub;
    public final int accent;
    public final int accentText;
    public final int pillBg;
    /** 搜索框底色（模板 inputBg）：purewhite 0.05，oled 0.45，其余 0.35。 */
    public final int inputBg;
    /** 模板 running：光斑是否漂移。purewhite / oled 为 false，其余为 true。 */
    public final boolean running;
    /** 光斑：每点 x(0~1), y(0~1), r(相对短边倍数)；颜色是纯 rgb（不含 alpha）。 */
    public final float[] spotX;
    public final float[] spotY;
    public final float[] spotR;
    public final int[] spotColor;

    private SpiderTheme(String key, String label, int baseColor, int bg, int card, int topBg,
            int border, int text, int textSub, int accent, int accentText, int pillBg,
            int inputBg, boolean running,
            float[] spotX, float[] spotY, float[] spotR, int[] spotColor) {
        this.key = key;
        this.label = label;
        this.baseColor = baseColor;
        this.bg = bg;
        this.card = card;
        this.topBg = topBg;
        this.border = border;
        this.text = text;
        this.textSub = textSub;
        this.accent = accent;
        this.accentText = accentText;
        this.pillBg = pillBg;
        this.inputBg = inputBg;
        this.running = running;
        this.spotX = spotX;
        this.spotY = spotY;
        this.spotR = spotR;
        this.spotColor = spotColor;
    }

    private static float[] f(float a, float b, float c) {
        return new float[] { a, b, c };
    }

    private static float[] f4(float a, float b, float c, float d) {
        return new float[] { a, b, c, d };
    }

    private static float[] f5(float a, float b, float c, float d, float e) {
        return new float[] { a, b, c, d, e };
    }

    private static int[] c(int a, int b, int d) {
        return new int[] { a, b, d };
    }

    private static int[] c4(int a, int b, int d, int e) {
        return new int[] { a, b, d, e };
    }

    private static int[] c5(int a, int b, int d, int e, int f) {
        return new int[] { a, b, d, e, f };
    }

    private static final float[] NO_X = new float[0];
    private static final float[] NO_Y = new float[0];
    private static final float[] NO_R = new float[0];
    private static final int[] NO_C = new int[0];

    /** 11 款主题，顺序和网页版 PRESET_THEMES 一致。 */
    public static final SpiderTheme[] ALL = new SpiderTheme[] {
        // purewhite 极简纯白
        new SpiderTheme("purewhite", "极简纯白",
                0xFFF6F8FA, 0xFFF6F8FA, 0xF2FFFFFF, 0xF0FFFFFF,
                0x14000000, 0xFF1F2328, 0xA61F2328, 0xFF0969DA, 0xFFFFFFFF, 0x0D000000,
                0x0D000000, false,
                NO_X, NO_Y, NO_R, NO_C),
        // amber 琥珀落日
        new SpiderTheme("amber", "琥珀落日",
                0xFF261404, 0xFF261404, 0xC7361C08, 0xEB2A1204,
                0x40FFA726, 0xFFFFFFFF, 0xA6FFFFFF, 0xFFFFA726, 0xFF261404, 0x1FFFFFFF,
                0x59000000, true,
                f(0.2f, 0.8f, 0.5f), f(0.2f, 0.3f, 0.65f), f(0.9f, 0.9f, 0.95f),
                c(0xFFFFA726, 0xFFFF5722, 0xFFFBC02D)),
        // emerald 翡翠薄荷（模板 5 个光斑）
        new SpiderTheme("emerald", "翡翠薄荷",
                0xFF12332B, 0xFF12332B, 0xC7123028, 0xEB0A231C,
                0x3864FFDA, 0xFFFFFFFF, 0xA6FFFFFF, 0xFF64FFDA, 0xFF0C3830, 0x1FFFFFFF,
                0x59000000, true,
                f5(0.2f, 0.8f, 0.5f, 0.15f, 0.85f), f5(0.15f, 0.25f, 0.55f, 0.85f, 0.85f),
                f5(0.85f, 0.9f, 0.95f, 0.85f, 0.8f),
                c5(0xFF4ECDC4, 0xFF64FFDA, 0xFF00B4D8, 0xFF2A9D8F, 0xFF00E676)),
        // cyber 赛博霓虹（模板 4 个光斑）
        new SpiderTheme("cyber", "赛博霓虹",
                0xFF190A2E, 0xFF190A2E, 0xC7260E44, 0xEB190626,
                0x40FF2A85, 0xFFFFFFFF, 0xA6FFFFFF, 0xFFFF2A85, 0xFFFFFFFF, 0x1FFFFFFF,
                0x59000000, true,
                f4(0.2f, 0.8f, 0.5f, 0.2f), f4(0.2f, 0.3f, 0.6f, 0.85f),
                f4(0.9f, 0.95f, 0.85f, 0.9f),
                c4(0xFFFF2A85, 0xFF00F0FF, 0xFF9333EA, 0xFFFF0080)),
        // violet 魅夜极光
        new SpiderTheme("violet", "魅夜极光",
                0xFF0A1526, 0xFF0A1526, 0xC70F1E34, 0xEB081426,
                0x3800D2D3, 0xFFFFFFFF, 0xA6FFFFFF, 0xFF00D2D3, 0xFF0A1526, 0x1FFFFFFF,
                0x59000000, true,
                f(0.25f, 0.75f, 0.5f), f(0.2f, 0.3f, 0.7f), f(0.9f, 0.85f, 0.95f),
                c(0xFF00D2D3, 0xFF818CF8, 0xFFC084FC)),
        // red 朱砂红韵
        new SpiderTheme("red", "朱砂红韵",
                0xFF280A0B, 0xFF280A0B, 0xC7381012, 0xEB260A0C,
                0x40FF5252, 0xFFFFFFFF, 0xA6FFFFFF, 0xFFFF5252, 0xFFFFFFFF, 0x1FFFFFFF,
                0x59000000, true,
                f(0.25f, 0.75f, 0.5f), f(0.2f, 0.35f, 0.75f), f(0.9f, 0.9f, 0.95f),
                c(0xFFFF5252, 0xFFE91E63, 0xFFB71C1C)),
        // ocean 深海蔚蓝
        new SpiderTheme("ocean", "深海蔚蓝",
                0xFF05192D, 0xFF05192D, 0xC7082646, 0xEB04162A,
                0x4038BDF8, 0xFFFFFFFF, 0xA6FFFFFF, 0xFF38BDF8, 0xFF05192D, 0x1FFFFFFF,
                0x59000000, true,
                f(0.2f, 0.8f, 0.5f), f(0.2f, 0.3f, 0.7f), f(0.9f, 0.95f, 0.9f),
                c(0xFF38BDF8, 0xFF1D4ED8, 0xFF0284C7)),
        // sakura 暮色落樱
        new SpiderTheme("sakura", "暮色落樱",
                0xFF240F19, 0xFF240F19, 0xC7361424, 0xEB230C19,
                0x40F472B6, 0xFFFFFFFF, 0xA6FFFFFF, 0xFFF472B6, 0xFF240F19, 0x1FFFFFFF,
                0x59000000, true,
                f(0.25f, 0.75f, 0.5f), f(0.2f, 0.35f, 0.75f), f(0.9f, 0.9f, 0.95f),
                c(0xFFF472B6, 0xFFFB7185, 0xFFC084FC)),
        // matcha 幽林抹茶
        new SpiderTheme("matcha", "幽林抹茶",
                0xFF1A2410, 0xFF1A2410, 0xC7243416, 0xEB121C0A,
                0x40A3E635, 0xFFFFFFFF, 0xA6FFFFFF, 0xFFA3E635, 0xFF1A2410, 0x1FFFFFFF,
                0x59000000, true,
                f(0.2f, 0.8f, 0.5f), f(0.2f, 0.3f, 0.7f), f(0.9f, 0.9f, 0.95f),
                c(0xFFA3E635, 0xFF65A30D, 0xFFEAB308)),
        // titanium 钛金星际
        new SpiderTheme("titanium", "钛金星际",
                0xFF18191C, 0xFF18191C, 0xC726282D, 0xEB141619,
                0x40E2E8F0, 0xFFFFFFFF, 0xA6FFFFFF, 0xFFE2E8F0, 0xFF18191C, 0x1FFFFFFF,
                0x59000000, true,
                f(0.25f, 0.75f, 0.5f), f(0.2f, 0.3f, 0.7f), f(0.9f, 0.85f, 0.9f),
                c(0xFFCBD5E1, 0xFF94A3B8, 0xFFF59E0B)),
        // oled 曜黑极速（模板 cardBg 0.92，不动）
        new SpiderTheme("oled", "曜黑极速",
                0xFF080808, 0xFF080808, 0xEB141416, 0xF2101012,
                0x14FFFFFF, 0xFFFFFFFF, 0xA6FFFFFF, 0xFF00E676, 0xFF000000, 0x1FFFFFFF,
                0x73000000, false,
                NO_X, NO_Y, NO_R, NO_C),
    };

    /** 按 key 取主题，找不到就回默认 purewhite。 */
    public static SpiderTheme get(String key) {
        if (key != null) {
            for (int i = 0; i < ALL.length; i++) {
                if (ALL[i].key.equals(key)) return ALL[i];
            }
        }
        return ALL[0];
    }

    public static SpiderTheme load(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return get(p.getString(KEY_THEME, DEFAULT_THEME));
    }

    public static void saveTheme(Context ctx, String key) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_THEME, key).apply();
    }

    public static String loadLayout(Context ctx) {
        String v = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_LAYOUT, DEFAULT_LAYOUT);
        return isLayout(v) ? v : DEFAULT_LAYOUT;
    }

    public static void saveLayout(Context ctx, String layout) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_LAYOUT, layout).apply();
    }

    public static boolean isLayout(String v) {
        return LAYOUT_POSTER.equals(v) || LAYOUT_COMPACT.equals(v) || LAYOUT_FEED.equals(v)
                || LAYOUT_LIST_IMG.equals(v) || LAYOUT_LIST_TEXT.equals(v);
    }

    public static String layoutLabel(String layout) {
        if (LAYOUT_COMPACT.equals(layout)) return "2列画报";
        if (LAYOUT_FEED.equals(layout)) return "巨幕大图";
        if (LAYOUT_LIST_IMG.equals(layout)) return "图文快选";
        if (LAYOUT_LIST_TEXT.equals(layout)) return "极速文字流";
        return "3列海报";
    }

    // ---------------------------------------------------------------------------------------------
    // 代码动态着色：主题颜色运行时才定，静态 drawable 改不了色，所以圆角背景都在这里 new 出来。
    // ---------------------------------------------------------------------------------------------

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    /** 纯色圆角。 */
    public static GradientDrawable rounded(Context ctx, int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(dp(ctx, radiusDp));
        return d;
    }

    /** 纯色圆角 + 细边框。 */
    public static GradientDrawable roundedStroke(Context ctx, int color, int strokeColor, int radiusDp) {
        GradientDrawable d = rounded(ctx, color, radiusDp);
        d.setStroke(dp(ctx, 1), strokeColor);
        return d;
    }

    /**
     * 顶部圆角（只圆上面两个角，下面直角）+ 边框，给底部抽屉顶部用
     * （筛选抽屉 / 全部分类 / 主题抽屉，圆角 22dp、accent 顶边 1.5dp）。
     */
    public static GradientDrawable roundedTop(Context ctx, int color, int strokeColor,
            float strokeWidthDp, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        float r = dp(ctx, radiusDp);
        d.setCornerRadii(new float[] { r, r, r, r, 0f, 0f, 0f, 0f });
        if (strokeWidthDp > 0) {
            d.setStroke(Math.round(strokeWidthDp * ctx.getResources().getDisplayMetrics().density),
                    strokeColor);
        }
        return d;
    }

    /** 选中的 chip：accent 底 + accentText 字。 */
    public static GradientDrawable chipOn(Context ctx, SpiderTheme t) {
        return rounded(ctx, t.accent, 16);
    }

    /** 未选中的 chip：pillBg 底 + border 边框。 */
    public static GradientDrawable chipOff(Context ctx, SpiderTheme t) {
        return roundedStroke(ctx, t.pillBg, t.border, 16);
    }

    /** 主按钮：accent 底。 */
    public static GradientDrawable btnPrimary(Context ctx, SpiderTheme t) {
        return rounded(ctx, t.accent, 20);
    }

    /** 普通按钮：pillBg 底 + border 边框。 */
    public static GradientDrawable btnNormal(Context ctx, SpiderTheme t) {
        return roundedStroke(ctx, t.pillBg, t.border, 20);
    }

    /** 卡片底：card 色圆角 + border 边框。 */
    public static GradientDrawable card(Context ctx, SpiderTheme t, int radiusDp) {
        return roundedStroke(ctx, t.card, t.border, radiusDp);
    }
}
