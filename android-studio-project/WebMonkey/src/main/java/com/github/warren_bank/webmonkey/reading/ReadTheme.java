package com.github.warren_bank.webmonkey.reading;

/**
 * ReadTheme：阅读外围页的统一浅色暖纸主题（书架 / 搜索 / 详情 / 书源 / 发现共用）。
 * 颜色、圆角、间距、字号全集中在这里，改一行全站生效。
 * 小说阅读器（NovelUiManager）有自己的设置，不走这套；旧版阅读器也不走。
 */
public final class ReadTheme {
    private ReadTheme() {}

    // ---- 颜色 ----
    public static final int BG = 0xFFF7F3EC;          // 页面底：暖纸白
    public static final int CARD = 0xFFFFFFFF;        // 卡片底：白
    public static final int TEXT = 0xFF1F1B16;        // 主字：近黑
    public static final int TEXT_SUB = 0xFF8A8378;    // 次字：暖灰
    public static final int BORDER = 0xFFE8E0D2;      // 分割线 / 描边：浅米
    public static final int ACCENT = 0xFFC75B39;      // 主色：陶土红
    public static final int ACCENT_TEXT = 0xFFFFFFFF; // 主色上的字：白
    public static final int INPUT_BG = 0xFFFFFFFF;    // 输入框底：白
    public static final int COVER_PH = 0xFFEFE9DC;    // 封面占位：浅米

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
