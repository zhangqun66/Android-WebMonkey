package com.github.warren_bank.webmonkey.reading;

/**
 * ReadTheme：阅读外围页的统一主题（书架 / 搜索 / 详情 / 书源 / 发现共用）。
 * 颜色、圆角、间距、字号全集中在这里，改一行全站生效。
 * 小说阅读器（NovelUiManager）有自己的设置，不走这套；旧版阅读器也不走。
 *
 * fix31：原来是浅色暖纸，现在改成深色，跟影视（SpiderTheme 的 oled
 * 曜黑）一个色系：页面底近黑、卡片深灰、字白、主色亮绿。注意这里是写死
 * 的颜色，不会跟着 SpiderTheme 的换肤走——换肤只影响影视那边。
 */
public final class ReadTheme {
    private ReadTheme() {}

    // ---- 颜色（深色，跟影视 oled 一个色系）----
    public static final int BG = 0xFF080808;          // 页面底：近黑
    public static final int CARD = 0xFF141416;        // 卡片底：深灰
    public static final int TEXT = 0xFFFFFFFF;        // 主字：白
    public static final int TEXT_SUB = 0xFF9E9E9E;    // 次字：中灰
    public static final int BORDER = 0xFF2A2A2E;      // 分割线 / 描边：深灰
    public static final int ACCENT = 0xFF00E676;      // 主色：亮绿
    public static final int ACCENT_TEXT = 0xFF000000; // 主色上的字：黑
    public static final int INPUT_BG = 0xFF1E1E1E;    // 输入框底：深灰
    public static final int COVER_PH = 0xFF1E1E1E;    // 封面占位：深灰

    // ---- 圆角（dp）----
    public static final int RADIUS_CARD = 12;
    public static final int RADIUS_BUTTON = 20;
    public static final int RADIUS_INPUT = 10;
    public static final int RADIUS_CHIP = 16;
    public static final int RADIUS_COVER = 6;

    // ---- 间距（dp）----
    public static final int PAD_PAGE = 16;
    public static final int PAD_CARD = 12;
    public static final int GAP = 8;
    public static final int GAP_LARGE = 12;

    // ---- 字号（sp）----
    public static final int SIZE_TITLE = 20;
    public static final int SIZE_BOOK = 16;
    public static final int SIZE_SUB = 13;
    public static final int SIZE_HINT = 12;
    public static final int SIZE_BUTTON = 14;
    public static final int SIZE_SECTION = 13;
}
