package com.github.warren_bank.webmonkey.spider;

import com.github.warren_bank.webmonkey.MainTabs;
import com.github.warren_bank.webmonkey.R;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SpiderHomeActivity：第 11 期原生首页（builtin 模板 1:1 原生移植）。
 *
 * 布局是真 XML（activity_spider_home.xml）+ 流光背景 GlowBackgroundView：
 * 顶栏（源药丸 + 圆角搜索框 + 搜索按钮 + 主题按钮 🎨 + 关闭 ✕）/
 * 分类横滑条（单行，末尾一个搜索 chip）+ 右侧“▦”按钮（底抽屉列出全部）/
 * 筛选 FAB（有筛选时才显示，点开筛选抽屉）/ 海报墙（5 种排版）/ 加载更多。
 * 源药丸点开源选择弹窗（SpiderSources 现场扫 host/py/js/cj/xl 五组），
 * 选源后 loadHome 里按 pendingPick / 上次选中恢复站点，找不到回落到第一个宿主源。
 * homeContent 的 "list" 非空时分类最前面加一个“推荐”tab，不发网络直接显示。
 * 进影视前先在 BrowserActivity_Base 里选线路（SpiderLine），
 * 首页后台线程里先 applyLine() 再拿 SiteApi；换线路后新 SiteApi
 * 自带全新的 spider 缓存。
 * 主题按钮点开底抽屉：排版布局（5 种）+ 全光谱流光主题（11 款），存在
 * SharedPreferences "spider_ui"，切主题后重建 Activity 生效，切排版即时生效。
 * 点视频直接 Intent 进 SpiderDetailActivity，不走 WebView 的 hash 路由。
 * 网格左右滑动切换分类（和 chip 点击同一条路，文件夹栈清掉）。
 *
 * 安全区：根布局不 fitsSystemWindows，顶栏上 padding = 状态栏高 + 6dp；
 * GridView 和加载更多条底部留出导航栏高度 + 85dp；不用全屏 immersive 模式。
 * 所有 spider 调用都在后台线程做，结果回主线程画；失败返回 "{}"，原因用
 * SiteApi.getLastError() 取出来显示。序号（seq）用来丢弃过期结果。
 */
public class SpiderHomeActivity extends Activity {

    private SiteApi api;
    private List<Site> sites;
    private Site currentSite;
    private List<SpiderHelper.Category> cats = new ArrayList<SpiderHelper.Category>();
    private Map<String, List<SpiderHelper.Filter>> filtersByTid = new HashMap<String, List<SpiderHelper.Filter>>();
    private List<SpiderHelper.Vod> videos = new ArrayList<SpiderHelper.Vod>();
    // fix80i：上一次搜索的结果存在这里（“搜索”分类就是最后一个 tab）。
    // 点“搜索”chip 只切 tab 不重新搜，切回来还能看到上次的结果；
    // 搜新词时 doSearch 会把它换掉。
    private List<SpiderHelper.Vod> searchVideos = new ArrayList<SpiderHelper.Vod>();
    // fix80k：分类结果缓存——点过的分类再点回来直接显示缓存，不重新拿数据。
    // 键是 tid|extJson；值是当时累积的整个列表 + 页码 + 是否到底。
    // 换源时 loadHome 里清空。
    private static class CatCache {
        List<SpiderHelper.Vod> list;
        int page;
        boolean noMore;
        CatCache(List<SpiderHelper.Vod> list, int page, boolean noMore) {
            this.list = new ArrayList<SpiderHelper.Vod>(list);
            this.page = page;
            this.noMore = noMore;
        }
    }
    private Map<String, CatCache> catCache = new HashMap<String, CatCache>();
    private VideoAdapter adapter;

    private String currentTid;
    private String currentTidName;

    /** 第 11 期 fix7：搜索伪分类（模板的 t='__search__'）。分类条末尾的
     * “🔍 搜索”是一个真 tab：点它（没词时）切到搜索空态，不发网络。
     * searchPrevTid/searchPrevTidName 是进搜索前存的上一个真实分类，
     * 退出搜索时恢复；只在主线程读写。 */
    private static final String SEARCH_TID = "__search__";
    private String searchPrevTid;
    private String searchPrevTidName;
    private int page = 1;
    private boolean noMore = false;
    private boolean loadingMore = false;
    private Map<String, String> extend = new HashMap<String, String>();

    /** 第 11 期 fix6：筛选后一次性清列表标志。onFilterSelected / onFiltersReset
     * 调 loadCategory(..., false)，reset=false 时结果处理里不 videos.clear()，
     * 筛选后的第 1 页会被追加到原来未筛选的列表下面，屏幕顶上还是旧内容，看着
     * 就像“点了筛选没反应”。这个标志让 loadCategory 在 reset=false 时也清一
     * 次列表；被 dup/burst 去重跳过的请求要先消费掉它。只在主线程读写。 */
    private boolean clearListOnce = false;

    /** 第 6 期 fix7：文件夹返回栈，每项是 {tid, name}。
     * 点 vod_tag="folder" 的条目时把当前 (currentTid, currentTidName) 压栈，
     * 再进文件夹；按返回键弹栈回到上一级。嵌套文件夹任意层都行。 */
    private final List<String[]> folderStack = new ArrayList<String[]>();

    /** 第 6 期 fix7：loadCategory 在途请求的去重键（tid|pg|extendJson|reset），
     * 相同的请求还在跑时直接跳过，见 loadCategory。只在主线程读写。 */
    private String inFlightKey = null;

    /** 第 6 期 fix8：上一次跑完的 loadCategory 请求键 + 完成时间（毫秒）。
     * 在途去重只挡“还在跑”的，不管“刚跑完”的：筛选芯片连点时前一次 1 秒就
     * 回来了，下一次照样发，07:05 日志里华视影院 AVYYguoji5 就这样 8 秒连发
     * 10 次。所以再加一道 burst 去重：同一个键刚完成不到 800ms 又来，直接跳过。
     * 人正常点筛选两次间隔远大于 800ms，只有连点/滚动抖动才会撞上。只在主线程读写。 */
    private String lastCompletedKey = null;
    private long lastCompletedAt = 0;

    private boolean searchMode = false;
    private String searchKey = "";

    private int homeSeq = 0;
    private int catSeq = 0;
    private Runnable retryAction;

    private SpiderTheme theme;
    private String layoutMode;

    private GlowBackgroundView glowBg;
    private LinearLayout headerBar;
    private LinearLayout mainTabBar;
    private View headerDivider;
    private LinearLayout sitePill;
    private TextView pillBadge;
    private TextView pillName;
    private EditText etSearch;
    private Button btnSearch;
    private Button btnTheme;
    private Button btnClose;
    private Button btnAllCats;
    private Button btnFilterFab;
    private LinearLayout chipsRow;
    private HorizontalScrollView chipsScroll;
    private LinearLayout searchBar;
    private TextView tvSearchTitle;
    private Button btnBackToCat;
    private GridView grid;
    private ProgressBar progress;
    private LinearLayout errorBox;
    private TextView tvError;
    private TextView emptyView;
    private LinearLayout moreBar;
    private TextView tvMoreStatus;
    private Button btnRetry;

    /** 第 11 期：当前源的类型（host/py/js/cj/xl），源药丸徽章和源弹窗默认 tab 都用它。 */
    private String currentSourceType = SpiderSources.TYPE_HOST;
    /** 第 11 期：源弹窗里刚选中的源，等 loadHome 后台线程解析完新配置再定位；xl 不走这里。 */
    private SpiderSources.Source pendingPick = null;
    /** 第 11 期：homeContent 的 "list"（推荐 tab 的数据），不发网络直接显示。 */
    private List<SpiderHelper.Vod> homeList = new ArrayList<SpiderHelper.Vod>();
    /** 第 11 期：只有第一次 loadHome 才用上次选中的源恢复；换源/换线路后不再回读。 */
    private boolean firstHomeLoad = true;
    /** fix60：上次 loadHome 时应用的线路（保存的线路 pref 串）。浏览器菜单
     * 里切了线路再回影视时，onResume 拿它和保存的线路比，变了就重载，
     * 不然首页还停在旧线路（tab 切换是 SINGLE_TOP，不走 onCreate）。
     * 后台线程写、主线程读，加 volatile。 */
    private volatile String lastAppliedLinePref = null;
    /** 第 11 期：打开的源选择弹窗，onDestroy 里 dismiss。 */
    private Dialog sourcePickerDialog = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        SpiderLog.init(this);
        SpiderLog.log("native home onCreate");

        theme = SpiderTheme.load(this);
        layoutMode = SpiderTheme.loadLayout(this);

        // 状态栏/导航栏：宿主浏览器是全屏主题，默认会让内容顶到状态栏下面去；
        // 这里把全屏/透过状态栏的旗子都清掉，内容从状态栏下面开始排，
        // 再按当前主题给两个系统栏着色（API 21+ 才调）。
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setStatusBarColor(theme.topBg);
            getWindow().setNavigationBarColor(theme.bg);
        }

        setContentView(R.layout.activity_spider_home);

        glowBg = (GlowBackgroundView) findViewById(R.id.glow_bg);
        headerBar = (LinearLayout) findViewById(R.id.header_bar);
        headerDivider = findViewById(R.id.header_divider);
        sitePill = (LinearLayout) findViewById(R.id.site_pill);
        pillBadge = (TextView) findViewById(R.id.pill_badge);
        pillName = (TextView) findViewById(R.id.pill_name);
        etSearch = (EditText) findViewById(R.id.et_search);
        btnSearch = (Button) findViewById(R.id.btn_search);
        btnTheme = (Button) findViewById(R.id.btn_theme);
        btnClose = (Button) findViewById(R.id.btn_close);
        btnAllCats = (Button) findViewById(R.id.btn_all_cats);
        btnFilterFab = (Button) findViewById(R.id.btn_filter_fab);
        chipsRow = (LinearLayout) findViewById(R.id.chips_row);
        chipsScroll = (HorizontalScrollView) findViewById(R.id.chips_scroll);
        searchBar = (LinearLayout) findViewById(R.id.search_bar);
        tvSearchTitle = (TextView) findViewById(R.id.tv_search_title);
        btnBackToCat = (Button) findViewById(R.id.btn_back_to_cat);
        grid = (GridView) findViewById(R.id.grid);
        progress = (ProgressBar) findViewById(R.id.progress);
        errorBox = (LinearLayout) findViewById(R.id.error_box);
        tvError = (TextView) findViewById(R.id.tv_error);
        emptyView = (TextView) findViewById(R.id.empty_view);
        moreBar = (LinearLayout) findViewById(R.id.more_bar);
        tvMoreStatus = (TextView) findViewById(R.id.tv_more_status);
        btnRetry = (Button) findViewById(R.id.btn_retry);

        // 顶部标签栏（浏览/影视/阅读）：插到顶栏上面，状态栏的高度由标签栏自己留，
        // 顶栏的上 padding 就不用再加状态栏高了（见 applyTheme）。
        mainTabBar = MainTabs.buildTabBar(this, MainTabs.TAB_SPIDER,
                theme.topBg, theme.text, theme.textSub, theme.accent, theme.border);
        mainTabBar.setPadding(0, statusBarHeight(), 0, 0);
        ViewGroup tabParent = (ViewGroup) headerBar.getParent();
        if (tabParent != null) tabParent.addView(mainTabBar, 0);

        applyTheme();
        applyLayoutMode();

        adapter = new VideoAdapter(this, videos, theme, layoutMode);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                SpiderHelper.Vod v = videos.get(position);
                // 第 6 期 fix7：TVBox 里 vod_tag="folder" 的条目是文件夹，
                // 点它要再调一次 categoryContent（tid=vod_id），不是进详情页。
                if ("folder".equals(v.vod_tag)) {
                    openFolder(v);
                } else {
                    openDetail(v);
                }
            }
        });
        // 第 6 期 fix1：滑到底自动加载下一页，不再点“加载更多”按钮。
        // 防重入和分类切换的 seq 保护沿用 loadMore() 里的现有做法。
        grid.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
            }

            @Override
            public void onScroll(AbsListView view, int firstVisibleItem,
                    int visibleItemCount, int totalItemCount) {
                if (totalItemCount <= 0) return;
                if (firstVisibleItem + visibleItemCount >= totalItemCount) {
                    loadMore();
                }
            }
        });

        // 第 11 期：网格左右滑动切换分类（和 chip 点击同一条路，文件夹栈清掉）。
        // listener 一律返回 false，别吃掉 GridView 自己的滚动和点击。
        grid.setOnTouchListener(new View.OnTouchListener() {
            private float downX = 0f;
            private float downY = 0f;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getAction() == MotionEvent.ACTION_DOWN) {
                    downX = event.getX();
                    downY = event.getY();
                } else if (event.getAction() == MotionEvent.ACTION_UP) {
                    float dx = event.getX() - downX;
                    float dy = event.getY() - downY;
                    float threshold = dp(55);
                    if (!searchMode && cats != null && cats.size() > 1
                            && Math.abs(dx) > threshold && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        int idx = -1;
                        for (int i = 0; i < cats.size(); i++) {
                            if (cats.get(i).typeId.equals(currentTid)) {
                                idx = i;
                                break;
                            }
                        }
                        if (idx >= 0) {
                            SpiderHelper.Category next = null;
                            if (dx < 0 && idx < cats.size() - 1) next = cats.get(idx + 1);
                            if (dx > 0 && idx > 0) next = cats.get(idx - 1);
                            if (next != null) {
                                folderStack.clear();
                                loadCategory(next.typeId, next.typeName, true);
                            }
                        }
                    }
                }
                return false;
            }
        });

        btnSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doSearch();
            }
        });
        etSearch.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEARCH
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                    doSearch();
                    return true;
                }
                return false;
            }
        });
        btnTheme.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SpiderSheet.showHomeSheet(SpiderHomeActivity.this, theme, layoutMode,
                        new SpiderSheet.HomeSheetListener() {
                    @Override
                    public void onLayoutSelected(String layout) {
                        layoutMode = layout;
                        SpiderTheme.saveLayout(SpiderHomeActivity.this, layout);
                        applyLayoutMode();
                        SpiderLog.log("native home layout=" + layout);
                    }

                    @Override
                    public void onThemeSelected(String themeKey) {
                        SpiderTheme.saveTheme(SpiderHomeActivity.this, themeKey);
                        SpiderLog.log("native home theme=" + themeKey + " recreate");
                        recreate();
                    }
                });
            }
        });
        btnAllCats.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SpiderSheet.showCategoriesSheet(SpiderHomeActivity.this, theme, cats, currentTid,
                        new SpiderSheet.CategoryListener() {
                    @Override
                    public void onCategorySelected(SpiderHelper.Category c) {
                        // 第 6 期 fix7：从抽屉选分类也是回到顶级列表，文件夹栈清掉。
                        folderStack.clear();
                        loadCategory(c.typeId, c.typeName, true);
                    }
                });
            }
        });
        sitePill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSourcePicker();
            }
        });
        btnClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        btnFilterFab.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                List<SpiderHelper.Filter> list = currentTid == null
                        ? null : filtersByTid.get(currentTid);
                if (list == null || list.isEmpty()) {
                    Toast.makeText(SpiderHomeActivity.this, "当前分类没有可筛选的项目",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                SpiderSheet.showFilterSheet(SpiderHomeActivity.this, theme, list, extend,
                        new SpiderSheet.FilterSheetListener() {
                    @Override
                    public void onFilterSelected(String key, String value) {
                        extend.put(key, value);
                        page = 1;
                        noMore = false;
                        clearListOnce = true;
                        SpiderLog.log("native filter select key=" + key + " value=" + value);
                        loadCategory(currentTid, currentTidName, false);
                    }

                    @Override
                    public void onFiltersReset() {
                        extend.clear();
                        page = 1;
                        noMore = false;
                        clearListOnce = true;
                        SpiderLog.log("native filter reset");
                        loadCategory(currentTid, currentTidName, false);
                    }
                });
            }
        });
        btnRetry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (retryAction != null) retryAction.run();
            }
        });
        btnBackToCat.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exitSearchMode();
            }
        });

        loadHome();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // fix60：从浏览器菜单切了线路再回影视时，首页可能还停在旧线路
        // （tab 切换是 CLEAR_TOP|SINGLE_TOP，不走 onCreate）。保存的线路
        // 和上次 loadHome 应用的比，变了就重载，进影视直接看到新线路的源。
        // 第一次 onResume 时 lastAppliedLinePref 还是 null，不重载（onCreate
        // 里那次 loadHome 还在跑，别打架）。
        try {
            if (lastAppliedLinePref != null) {
                String saved = SpiderLine.getSavedLine(this).toPref();
                if (!saved.equals(lastAppliedLinePref)) {
                    SpiderLog.log("native home resume line changed "
                            + lastAppliedLinePref + " -> " + saved);
                    loadHome();
                }
            }
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (sourcePickerDialog != null) {
            try {
                sourcePickerDialog.dismiss();
            } catch (Throwable ignored) {
            }
            sourcePickerDialog = null;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 主题 + 排版（动态着色都在代码里做，静态 drawable 改不了主题色）
    // ---------------------------------------------------------------------------------------------

    /** 根背景、header、搜索框、按钮、文字主/次色、卡片背景都跟随主题。 */
    private void applyTheme() {
        glowBg.setTheme(theme);
        headerBar.setBackgroundColor(theme.topBg);
        // 顶栏上面是标签栏，状态栏的高度由标签栏留（onCreate 里设），这里只留 6dp。
        headerBar.setPadding(dp(10), dp(6), dp(10), dp(8));
        // 标签栏跟着主题换色
        MainTabs.styleTabBar(mainTabBar, MainTabs.TAB_SPIDER,
                theme.topBg, theme.text, theme.textSub, theme.accent, theme.border);
        if (headerDivider != null) headerDivider.setBackgroundColor(theme.border);
        sitePill.setBackground(SpiderTheme.roundedStroke(this, theme.pillBg, theme.border, 18));
        etSearch.setBackground(SpiderTheme.roundedStroke(this, theme.inputBg, theme.border, 16));
        etSearch.setTextColor(theme.text);
        etSearch.setHintTextColor(theme.textSub);
        btnSearch.setBackground(SpiderTheme.rounded(this, theme.accent, 16));
        btnSearch.setTextColor(theme.accentText);
        btnTheme.setBackground(SpiderTheme.roundedStroke(this, theme.pillBg, theme.border, 16));
        btnTheme.setTextColor(theme.text);
        btnClose.setBackground(SpiderTheme.roundedStroke(this, theme.pillBg, theme.border, 16));
        btnClose.setTextColor(theme.text);
        btnAllCats.setTextColor(theme.accent);
        tvSearchTitle.setTextColor(theme.text);
        btnBackToCat.setBackground(SpiderTheme.btnNormal(this, theme));
        btnBackToCat.setTextColor(theme.text);
        tvMoreStatus.setTextColor(theme.textSub);
        btnRetry.setBackground(SpiderTheme.btnNormal(this, theme));
        btnRetry.setTextColor(theme.text);
        emptyView.setTextColor(theme.textSub);
        // 筛选 FAB：48dp 圆，accent 底白字 + 60% 白边（模板 .filter-fab）；右 20dp，下 30dp + 导航栏高
        btnFilterFab.setBackground(SpiderTheme.roundedStroke(this, theme.accent, 0x99FFFFFF, 24));
        btnFilterFab.setTextColor(0xFFFFFFFF);
        ViewGroup.LayoutParams fabLp = btnFilterFab.getLayoutParams();
        if (fabLp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) fabLp;
            flp.rightMargin = dp(20);
            flp.bottomMargin = dp(30) + navBarHeight();
            btnFilterFab.setLayoutParams(flp);
        }
        // 源名最大宽度：药丸总宽不超过 38% 屏宽（徽章 + ▼ 另占约 8%）
        int sw = getResources().getDisplayMetrics().widthPixels;
        pillName.setMaxWidth((int) (sw * 0.30));
        // 底部留出导航栏高度，加载更多条不被导航栏遮住
        int navH = navBarHeight();
        moreBar.setPadding(0, dp(6), 0, dp(12) + navH);
        updateSitePill();
        renderChips();
        renderChipsSelected();
        updateFilterFab();
        if (adapter != null) adapter.setTheme(theme);
    }

    /** 排版模式（模板尺寸 1:1）：列数 + 间距 + grid padding（底部 85dp + 导航栏高）。 */
    private void applyLayoutMode() {
        int cols = 3;
        int vSpace = 4;
        int hSpace = 5;
        int padL = 6;
        int padR = 6;
        int padT = 6;
        if (SpiderTheme.LAYOUT_COMPACT.equals(layoutMode)) {
            cols = 2;
            vSpace = 9;
            hSpace = 6;
            padL = 8;
            padR = 8;
            padT = 8;
        } else if (SpiderTheme.LAYOUT_FEED.equals(layoutMode)) {
            cols = 1;
            vSpace = 12;
            hSpace = 0;
            padL = 8;
            padR = 8;
            padT = 8;
        } else if (SpiderTheme.LAYOUT_LIST_IMG.equals(layoutMode)) {
            cols = 1;
            vSpace = 7;
            hSpace = 0;
            padL = 8;
            padR = 8;
            padT = 6;
        } else if (SpiderTheme.LAYOUT_LIST_TEXT.equals(layoutMode)) {
            cols = 1;
            vSpace = 6;
            hSpace = 0;
            padL = 8;
            padR = 8;
            padT = 6;
        }
        grid.setNumColumns(cols);
        grid.setVerticalSpacing(dp(vSpace));
        grid.setHorizontalSpacing(dp(hSpace));
        grid.setPadding(dp(padL), dp(padT), dp(padR), dp(85) + navBarHeight());
        if (adapter != null) {
            adapter.setLayoutMode(layoutMode);
            adapter.notifyDataSetChanged();
        }
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (id > 0) return getResources().getDimensionPixelSize(id);
        return 0;
    }

    private int navBarHeight() {
        int id = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        if (id > 0) return getResources().getDimensionPixelSize(id);
        return 0;
    }

    // ---------------------------------------------------------------------------------------------
    // 首页：站点 + 分类
    // ---------------------------------------------------------------------------------------------

    private void loadHome() {
        // 第 6 期 fix7：重新加载首页就是回到顶级，文件夹栈清掉。
        folderStack.clear();
        // fix80j：换源时清空上个源的搜索结果，不然切到新源点“搜索”分类会
        // 显示上个源的结果。搜索结果是跟源走的，换源就作废。
        searchVideos.clear();
        searchKey = "";
        // fix80k：换源也清空分类缓存。
        catCache.clear();
        final int seq = ++homeSeq;
        SpiderLog.log("native home loadHome start seq=" + seq);
        showLoading(true);
        hideError();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // 先应用保存的线路（文件/链接线路读配置、换 SiteApi；失败就留旧线路）。
                    // 内置线路什么都不做，沿用 App 启动时建好的那份。
                    final boolean lineOk = SpiderLine.applyLine(SpiderHomeActivity.this);
                    // fix60：记下这次应用的线路，给 onResume 比对用（浏览器菜单
                    // 里切了线路再回影视，靠它发现线路变了要重载）。
                    lastAppliedLinePref = SpiderLine.getSavedLine(SpiderHomeActivity.this).toPref();
                    api = SpiderHelper.getApi(SpiderHomeActivity.this);
                    if (api == null) {
                        postHomeError(seq, "SiteApi 拿不到", "");
                        return;
                    }
                    sites = api.getConfig().getSites();
                    if (sites == null || sites.isEmpty()) {
                        postHomeError(seq, "站点列表为空，请检查线路配置", "");
                        return;
                    }
                    // fix68：不再把动态站点并进配置（和 applyLine 一样，
                    // 配置保持纯净，只含本线路 host 站）。原来这里再并一次
                    // 是防 applyLine 失败时旧配置里没有动态站、选了定位不到；
                    // 现在定位走 SpiderConfig.getSite 的回退（先查配置，
                    // 再查动态组缓存），不并也能定位到，兜底不再需要。
                    // 注意 getSites() 返回的是配置的原列表对象，addSite
                    // 会原地改它——留着这行合并，[线路] tab 还是 296 站。
                    // 动态源并入那个方法的定义本身不动（保留，供别的路用）。
                    // 第 11 期：源定位。pendingPick（源弹窗刚选的站）优先，在新配置里找；
                    // 找不到（文件刚被删了）就回落到第一个宿主源并提示。都没有且是第一次
                    // 加载时，试上次选中的源；再找不到也回落到第一个宿主源。
                    String oldKey = currentSite == null ? null : currentSite.getKey();
                    String pickMsgTmp = null;
                    SpiderSources.Source pick = pendingPick;
                    pendingPick = null;
                    boolean applyLast = firstHomeLoad;
                    firstHomeLoad = false;
                    Site target = null;
                    String targetType = null;
                    if (pick != null && pick.key != null) {
                        target = api.getConfig().getSite(pick.key);
                        if (target != null) {
                            targetType = pick.type;
                            SpiderLog.log("native home pick target found type=" + pick.type + " key=" + pick.key);
                        } else {
                            SpiderLog.log("native home pick target missing key=" + pick.key);
                        }
                    }
                    if (target == null && pick == null && applyLast) {
                        try {
                            String[] last = SpiderSources.getLastSelected(SpiderHomeActivity.this);
                            if (last != null && last.length >= 2 && last[1] != null) {
                                Site s = api.getConfig().getSite(last[1]);
                                if (s != null) {
                                    target = s;
                                    targetType = last[0];
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    if (target != null) {
                        if (oldKey == null || !target.getKey().equals(oldKey)) currentTid = null;
                        currentSite = target;
                        if (targetType != null) currentSourceType = targetType;
                    } else {
                        if (pick != null) pickMsgTmp = "源已失效，已切回默认源";
                        // 换了线路后，旧站点可能不在新配置里，要回到新线路的第一个宿主站。
                        if (currentSite == null
                                || api.getConfig().getSite(currentSite.getKey()) == null) {
                            currentSite = firstHostSite();
                            currentTid = null;
                        }
                    }
                    final String pickMsg = pickMsgTmp;
                    String json = api.homeContent(currentSite.getKey());
                    final String err = api.getLastError();
                    final List<SpiderHelper.Category> list = SpiderHelper.parseClasses(json);
                    final Map<String, List<SpiderHelper.Filter>> f = SpiderHelper.parseFilters(json);
                    // 第 11 期：home 的 "list" 非空时留作推荐 tab 的数据。
                    final List<SpiderHelper.Vod> home = SpiderHelper.parseVodList(json);
                    SpiderLog.log("native home homeContent done class=" + list.size()
                            + " homeList=" + home.size() + " err=" + err);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (seq != homeSeq) {
                                SpiderLog.log("native home stale seq=" + seq + ", skip");
                                return;
                            }
                            showLoading(false);
                            if (!lineOk) {
                                Toast.makeText(SpiderHomeActivity.this,
                                        "线路加载失败，已用内置线路", Toast.LENGTH_LONG).show();
                            }
                            if (pickMsg != null) {
                                Toast.makeText(SpiderHomeActivity.this, pickMsg,
                                        Toast.LENGTH_LONG).show();
                            }
                            if (list.isEmpty() && home.isEmpty()) {
                                showError("首页没有栏目" + (err.length() > 0 ? "\n" + err : ""), new Runnable() {
                                    @Override
                                    public void run() {
                                        loadHome();
                                    }
                                });
                                return;
                            }
                            homeList = home;
                            cats = list;
                            if (!home.isEmpty()) {
                                boolean hasHome = false;
                                for (int i = 0; i < cats.size(); i++) {
                                    if ("__home__".equals(cats.get(i).typeId)) hasHome = true;
                                }
                                if (!hasHome) {
                                    SpiderHelper.Category homeCat = new SpiderHelper.Category();
                                    homeCat.typeId = "__home__";
                                    homeCat.typeName = "推荐";
                                    cats.add(0, homeCat);
                                }
                            }
                            filtersByTid = f;
                            updateSitePill();
                            renderChips();
                            // 第 11 期 fix7：__search__ 是伪分类不是蜘蛛分类，loadHome 完成
                            // 时如果当前停在搜索 tab（比如同源重选），当成没分类、回到第一
                            // 个真实分类，绝不能把 __search__ 发给蜘蛛。
                            if (currentTid == null || SEARCH_TID.equals(currentTid)) {
                                loadCategory(cats.get(0).typeId, cats.get(0).typeName, true);
                            } else {
                                loadCategory(currentTid, currentTidName, false);
                            }
                        }
                    });
                } catch (final Throwable e) {
                    SpiderLog.log("native home loadHome fail: " + e);
                    postHomeError(seq, "加载失败：" + e.getMessage(), "");
                }
            }
        }).start();
    }

    /** 第 11 期：第一个宿主源（type==3 且 api 不以 .py/.js 结尾的站；没有就用 sites.get(0)）。 */
    private Site firstHostSite() {
        if (sites != null) {
            for (int i = 0; i < sites.size(); i++) {
                Site s = sites.get(i);
                if (s == null || s.getType() != 3) continue;
                String a = s.getApi();
                if (a == null || (!a.endsWith(".py") && !a.endsWith(".js"))) return s;
            }
            if (!sites.isEmpty()) return sites.get(0);
        }
        return null;
    }

    private void postHomeError(final int seq, final String msg, final String detail) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (seq != homeSeq) return;
                showLoading(false);
                showError(msg + (detail.length() > 0 ? "\n" + detail : ""), new Runnable() {
                    @Override
                    public void run() {
                        loadHome();
                    }
                });
            }
        });
    }

    /** 源药丸：类型徽章 + 源名 + ▼。 */
    private void updateSitePill() {
        String type = currentSourceType == null ? SpiderSources.TYPE_HOST : currentSourceType;
        pillBadge.setText(type);
        pillBadge.setBackground(SpiderTheme.rounded(this,
                SpiderSources.badgeBgColor(type), 5));
        pillBadge.setTextColor(SpiderSources.badgeTextColor(type));
        pillName.setText(currentSite == null ? "选择源" : currentSite.getName());
        pillName.setTextColor(theme.text);
    }

    /** 点源药丸打开源选择弹窗：分组走进程内一次性缓存（fix12，不再扫磁盘），工作线程里取好再回主线程弹。 */
    private void openSourcePicker() {
        if (sites == null || sites.isEmpty()) {
            Toast.makeText(this, "还没有站点", Toast.LENGTH_SHORT).show();
            return;
        }
        if (sourcePickerDialog != null && sourcePickerDialog.isShowing()) {
            sourcePickerDialog.dismiss();
            sourcePickerDialog = null;
            return;
        }
        final List<Site> hostSites = new ArrayList<Site>(sites);
        final String type = currentSourceType;
        final String key = currentSite == null ? null : currentSite.getKey();
        // 第 11 期 fix2：弹窗 4 个 tab，host/xl 旧值都归到“线路”。
        final String tabType;
        if (type == null || SpiderSources.TYPE_HOST.equals(type) || SpiderSources.TYPE_XL.equals(type)) {
            tabType = SpiderSources.TYPE_LINE;
        } else {
            tabType = type;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<SpiderSources.Group> groups =
                            SpiderSources.scanGroups(SpiderHomeActivity.this, hostSites);
                    // fix60：[线路] tab 列当前线路的源（宿主组在 groups 里），
                    // tab 名用当前线路名；线路列表不用再扫，选线路在浏览器菜单里。
                    final SpiderLine.Line currentLine = SpiderLine.getSavedLine(SpiderHomeActivity.this);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            sourcePickerDialog = SpiderSheet.showSourcePicker(
                                    SpiderHomeActivity.this, theme, groups, currentLine,
                                    tabType, key,
                                    new SpiderSheet.SourcePickerListener() {
                                @Override
                                public void onSourcePicked(SpiderSources.Source src) {
                                    // 第 11 期 fix2：这里必须写外层类限定。
                                    // 之前是无限定 onSourcePicked(src)，Java 把它解析成匿名类
                                    // 自己的方法，自己调自己无限递归，StackOverflowError，
                                    // 点任何源都马上闪退（2026-11-30 15:13 用户贴的堆栈）。
                                    SpiderHomeActivity.this.onSourcePicked(src);
                                }
                            });
                        }
                    });
                } catch (final Throwable e) {
                    SpiderLog.log("native home scanGroups fail: " + e);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(SpiderHomeActivity.this,
                                    "扫描数据源失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }).start();
    }

    /** 源弹窗里选了一个源：xl 存线路后 loadHome；否则记 pendingPick 再 loadHome。
     * 第 11 期 fix2：整段包 try/catch，出错只弹提示、绝不闪退；每步打日志，
     * 下次再死能从 Download/spider-debug.txt 看到死在哪一步之前。
     * （fix60：[线路] tab 里已经没有线路文件行了，全是源行；这里留着
     * src.line 分支只是兜底。） */
    private void onSourcePicked(SpiderSources.Source src) {
        try {
            if (src == null) {
                SpiderLog.log("native home pick null");
                return;
            }
            SpiderLog.log("native home pick tap type=" + src.type + " key=" + src.key + " name=" + src.name);
            currentSourceType = src.type == null ? SpiderSources.TYPE_HOST : src.type;
            extend.clear();
            SpiderLog.log("native home pick extend ok");
            exitSearchModeUi();
            SpiderLog.log("native home pick exit search ok");
            if (src.line != null) {
                SpiderLine.saveLine(this, src.line);
                currentSite = null;
                currentTid = null;
                SpiderLog.log("native home pick line saved " + src.line.toPref());
            } else {
                SpiderSources.saveLastSelected(this, src.type, src.key, src.name);
                pendingPick = src;
                SpiderLog.log("native home pick saved last");
            }
            updateSitePill();
            SpiderLog.log("native home pick pill ok");
            loadHome();
            SpiderLog.log("native home pick loadHome called");
        } catch (Throwable e) {
            SpiderLog.log("native home pick fail " + e);
            Toast.makeText(this, "切换失败：" + (e.getMessage() == null ? e.toString() : e.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    /** 筛选 FAB：只在当前分类有 filters 时显示。 */
    private void updateFilterFab() {
        if (btnFilterFab == null) return;
        if (searchMode || currentTid == null) {
            btnFilterFab.setVisibility(View.GONE);
            return;
        }
        List<SpiderHelper.Filter> list = filtersByTid.get(currentTid);
        btnFilterFab.setVisibility(list != null && !list.isEmpty() ? View.VISIBLE : View.GONE);
    }

    /** 分类横滑条：单行，只占一行，左右拉动（不要换行堆积）；末尾追加一个搜索 chip。 */
    private void renderChips() {
        chipsRow.removeAllViews();
        if (cats == null) return;
        for (final SpiderHelper.Category c : cats) {
            final TextView chip = makeChip(c.typeName);
            setChipOn(chip, c.typeId.equals(currentTid));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    // 第 6 期 fix7：从顶栏分类进来是回到顶级列表，文件夹栈清掉。
                    // 第 11 期 fix7：回到真实分类时，之前进搜索存的恢复位也要清掉。
                    searchPrevTid = null;
                    searchPrevTidName = null;
                    folderStack.clear();
                    loadCategory(c.typeId, c.typeName, true);
                }
            });
            chipsRow.addView(chip);
        }
        // 搜索 chip：最后一个分类 tab，只切 tab 不触发搜索。
        // fix80i：搜索只由搜索框（搜索按钮/回车）触发，搜完结果就放在
        // 这个“搜索”分类里；点这个 chip 只是切过来看上次的结果，
        // 没搜过就显示空态 + 弹键盘。
        final TextView searchChip = makeChip("🔍 搜索");
        searchChip.setTextColor(0xFF1E88E5);
        searchChip.setBackground(SpiderTheme.roundedStroke(this, theme.pillBg, 0x4D1E88E5, 18));
        searchChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enterSearchTab();
                etSearch.requestFocus();
                InputMethodManager imm = (InputMethodManager) getSystemService(
                        INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(etSearch, 0);
            }
        });
        chipsRow.addView(searchChip);
    }

    private TextView makeChip(String text) {
        TextView chip = new TextView(this);
        chip.setText(text == null ? "" : text);
        chip.setTextSize(13);
        chip.setTextColor(theme.textSub);
        chip.setBackground(SpiderTheme.chipOff(this, theme));
        chip.setPadding(dp(15), dp(6), dp(15), dp(6));
        chip.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        chip.setLayoutParams(lp);
        return chip;
    }

    private void setChipOn(TextView chip, boolean on) {
        chip.setBackground(on ? SpiderTheme.chipOn(this, theme) : SpiderTheme.chipOff(this, theme));
        chip.setTextColor(on ? theme.accentText : theme.textSub);
    }

    // ---------------------------------------------------------------------------------------------
    // 分类列表 + 筛选 + 分页
    // ---------------------------------------------------------------------------------------------

    private void loadCategory(final String tid, final String name, final boolean reset) {
        // 第 11 期：推荐 tab 不发网络，直接显示 home 的 list（hasMore=false）。
        if ("__home__".equals(tid)) {
            currentTid = tid;
            currentTidName = name;
            page = 1;
            noMore = true;
            loadingMore = false;
            videos.clear();
            videos.addAll(homeList);
            adapter.notifyDataSetChanged();
            showLoading(false);
            hideError();
            emptyView.setVisibility(videos.isEmpty() ? View.VISIBLE : View.GONE);
            renderChipsSelected();
            scrollChipIntoView();
            updateFilterFab();
            updateMoreButton();
            SpiderLog.log("native home loadCategory __home__ list=" + videos.size());
            return;
        }
        // fix80k：分类缓存命中——点过的分类（第 1 页、无筛选）再点回来，
        // 直接显示缓存，不发网络。加载更多翻过的页也一起恢复，继续翻页从缓存的页码接上。
        if (reset) {
            CatCache hit = catCache.get(tid + "|{}");
            if (hit != null) {
                searchPrevTid = null;
                searchPrevTidName = null;
                currentTid = tid;
                currentTidName = name;
                page = hit.page;
                noMore = hit.noMore;
                extend.clear();
                videos.clear();
                videos.addAll(hit.list);
                adapter.notifyDataSetChanged();
                showLoading(false);
                hideError();
                emptyView.setVisibility(videos.isEmpty() ? View.VISIBLE : View.GONE);
                renderChipsSelected();
                scrollChipIntoView();
                updateFilterFab();
                updateMoreButton();
                SpiderLog.log("native home loadCategory cache hit tid=" + tid + " list=" + videos.size());
                return;
            }
        }
        // 第 6 期 fix7：在途去重。证据（06:40:57–06:41:12 日志）：14 次完全相同的
        // loadCategory(tid=AVYYguoji5, pg=1, reset=false)，每条都新开线程在 py
        // 实例的单把锁上排队，后面发的 detailContent 等满 90 秒锁超时才返回空。
        // 相同的 (tid, pg, extendJson, reset) 还在跑时直接跳过；不同 tid 照旧走 seq 顶替。
        // 注意去重判断要在 reset 的清列表/清筛选之前做，不然跳过的那次已经把列表清了。
        final int pgForKey = reset ? 1 : page;
        final String extJsonForKey = reset ? "{}" : SpiderHelper.extendToJson(extend);
        final String reqKey = tid + "|" + pgForKey + "|" + extJsonForKey + "|" + reset;
        if (reqKey.equals(inFlightKey)) {
            SpiderLog.log("native home loadCategory dup skip tid=" + tid + " pg=" + pgForKey);
            clearListOnce = false;
            return;
        }
        // 第 6 期 fix8：burst 去重。见上面 lastCompletedKey 的注释。
        if (reqKey.equals(lastCompletedKey)
                && System.currentTimeMillis() - lastCompletedAt < 800) {
            SpiderLog.log("native home loadCategory burst skip tid=" + tid + " pg=" + pgForKey);
            clearListOnce = false;
            return;
        }
        inFlightKey = reqKey;
        // 第 11 期 fix9（切源卡顿）：reset / clearListOnce 的清表挪到结果回来那一刻
        //（下面结果处理里按 clearOnResult 清）。之前是请求一发就 videos.clear()，
        // 点源后旧列表立刻变空白、只剩转圈，等 homeContent + categoryContent 两轮
        // 回来才有新内容，切源就显得特别慢。现在旧内容一直留着（转圈盖在上面），
        // 新数据一到才换；请求失败旧列表也不丢，只弹错误框。
        final boolean clearOnResult = reset || clearListOnce;
        if (reset) {
            // 第 11 期 fix7：回到真实分类时，之前进搜索存的恢复位也要清掉。
            searchPrevTid = null;
            searchPrevTidName = null;
            currentTid = tid;
            currentTidName = name;
            page = 1;
            noMore = false;
            extend.clear();
        }
        clearListOnce = false;
        final int seq = ++catSeq;
        final String siteKey = currentSite == null ? "" : currentSite.getKey();
        final int pg = page;
        final String extJson = SpiderHelper.extendToJson(extend);
        // 第 6 期 fix8：日志行里加上 extJson（截断 200 字符），下次看日志就能
        // 分清连发到底是同一个筛选值被重复点了，还是每次换了不同的筛选值。
        String extForLog = extJson.length() > 200 ? extJson.substring(0, 200) : extJson;
        SpiderLog.log("native home loadCategory tid=" + tid + " pg=" + pg + " reset=" + reset
                + " ext=" + extForLog + " seq=" + seq);
        if (reset) {
            showLoading(true);
            hideError();
            emptyView.setVisibility(View.GONE);
        }
        updateMoreButton();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String json = api.categoryContent(siteKey, tid, String.valueOf(pg), true, extJson);
                    final String err = api.getLastError();
                    final List<SpiderHelper.Vod> list = SpiderHelper.parseVodList(json);
                    SpiderLog.log("native home categoryContent done tid=" + tid + " list=" + list.size() + " err=" + err);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            // 第 6 期 fix7：请求跑完就清在途键——过期那条也要清（网络调用
                            // 已经跑完了），不然下一次相同的请求会被一直挡住。
                            clearInFlightKey(reqKey);
                            // 第 6 期 fix8：记下这次跑完的键 + 时间，给 burst 去重用。
                            lastCompletedKey = reqKey;
                            lastCompletedAt = System.currentTimeMillis();
                            if (seq != catSeq) {
                                SpiderLog.log("native home category stale seq=" + seq + ", skip");
                                return;
                            }
                            showLoading(false);
                            // 第 11 期 fix9：清表挪到这里——新数据（或空结果）到了才清旧列表，
                            // 不是请求一发就清。空结果也要按 clearOnResult 清，不然筛选后 0 条
                            // 时旧列表还留着，会被当成新数据。
                            if (list.isEmpty()) {
                                noMore = true;
                                if (clearOnResult) {
                                    videos.clear();
                                }
                            } else {
                                if (clearOnResult) videos.clear();
                                videos.addAll(list);
                            }
                            if (reset && list.isEmpty() && videos.isEmpty()) {
                                if (err.length() > 0) {
                                    showError("加载失败：" + err, new Runnable() {
                                        @Override
                                        public void run() {
                                            loadCategory(tid, name, true);
                                        }
                                    });
                                } else {
                                    emptyView.setVisibility(View.VISIBLE);
                                }
                            } else {
                                emptyView.setVisibility(View.GONE);
                            }
                            adapter.notifyDataSetChanged();
                            // fix80k：把这次的结果存进分类缓存（键带 extJson，筛选用单独的项）。
                            catCache.put(tid + "|" + extJson, new CatCache(videos, pg, noMore));
                            renderChipsSelected();
                            scrollChipIntoView();
                            updateFilterFab();
                            updateMoreButton();
                        }
                    });
                } catch (final Throwable e) {
                    SpiderLog.log("native home loadCategory fail: " + e);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            clearInFlightKey(reqKey);
                            // 第 6 期 fix8：失败也算跑完了，同样记给 burst 去重。
                            lastCompletedKey = reqKey;
                            lastCompletedAt = System.currentTimeMillis();
                            if (seq != catSeq) return;
                            showLoading(false);
                            showError("加载失败：" + e.getMessage(), new Runnable() {
                                @Override
                                public void run() {
                                    loadCategory(tid, name, reset);
                                }
                            });
                            updateMoreButton();
                        }
                    });
                }
            }
        }).start();
    }

    /** 第 6 期 fix7：在途去重键只清自己的那份——后来的请求可能已经换了新键，
     * 过期结果的回调不能把新请求的键也清掉（不然去重就失效了）。 */
    private void clearInFlightKey(String key) {
        if (key != null && key.equals(inFlightKey)) inFlightKey = null;
    }

    private void renderChipsSelected() {
        for (int i = 0; i < chipsRow.getChildCount(); i++) {
            View child = chipsRow.getChildAt(i);
            if (child instanceof TextView && i < cats.size()) {
                setChipOn((TextView) child, cats.get(i).typeId.equals(currentTid));
            }
        }
        // 第 11 期 fix7：末尾的“🔍 搜索”chip 是 __search__ 伪分类的 tab。
        // renderChips 每次重建 chip 时它默认是未选中样式，这里每次重算：
        // 选中时蓝底白字加粗，没选中恢复蓝字 + 蓝边。
        int n = chipsRow.getChildCount();
        if (n > 0 && cats != null && n == cats.size() + 1) {
            View last = chipsRow.getChildAt(n - 1);
            if (last instanceof TextView) {
                TextView searchChip = (TextView) last;
                if (SEARCH_TID.equals(currentTid)) {
                    searchChip.setBackground(SpiderTheme.rounded(this, 0xFF1E88E5, 18));
                    searchChip.setTextColor(0xFFFFFFFF);
                    searchChip.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                } else {
                    searchChip.setTextColor(0xFF1E88E5);
                    searchChip.setBackground(SpiderTheme.roundedStroke(this, theme.pillBg, 0x4D1E88E5, 18));
                    searchChip.setTypeface(android.graphics.Typeface.DEFAULT);
                }
            }
        }
    }

    /**
     * 第 6 期 fix5：从“全部分类”抽屉里点了一个分类后，顶上的分类横滑条也要跟着
     * 滚到那个分类，让选中的 chip 露出来（不然抽屉里点了，条上还停在第一个，
     * 用户不知道当前是哪个分类）。chip 尽量居中；没布局好时 post 一下再滚。
     * 选中高亮本来就有（renderChipsSelected），这里只补滚动。
     */
    private void scrollChipIntoView() {
        if (chipsScroll == null || chipsRow == null || cats == null) return;
        int idx = -1;
        if (SEARCH_TID.equals(currentTid)) {
            // 第 11 期 fix7：搜索 tab 是分类条末尾那个 chip。
            idx = chipsRow.getChildCount() - 1;
        } else {
            for (int i = 0; i < cats.size(); i++) {
                if (cats.get(i).typeId.equals(currentTid)) {
                    idx = i;
                    break;
                }
            }
        }
        if (idx < 0 || idx >= chipsRow.getChildCount()) return;
        final View chip = chipsRow.getChildAt(idx);
        chipsScroll.post(new Runnable() {
            @Override
            public void run() {
                int left = chip.getLeft();
                int w = chip.getWidth();
                int sw = chipsScroll.getWidth();
                int x = left + w / 2 - sw / 2;
                if (x < 0) x = 0;
                chipsScroll.smoothScrollTo(x, 0);
                SpiderLog.log("native home chip scroll tid=" + currentTid + " x=" + x);
            }
        });
    }

    private void loadMore() {
        if (searchMode || noMore || loadingMore || currentTid == null
                || "__home__".equals(currentTid)) return;
        loadingMore = true;
        page += 1;
        final String tid = currentTid;
        final String name = currentTidName;
        updateMoreButton();
        final int seq = ++catSeq;
        final String siteKey = currentSite == null ? "" : currentSite.getKey();
        final int pg = page;
        final String extJson = SpiderHelper.extendToJson(extend);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String json = api.categoryContent(siteKey, tid, String.valueOf(pg), true, extJson);
                    final List<SpiderHelper.Vod> list = SpiderHelper.parseVodList(json);
                    SpiderLog.log("native home loadMore tid=" + tid + " pg=" + pg + " list=" + list.size());
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            loadingMore = false;
                            if (seq != catSeq) return;
                            if (list.isEmpty()) {
                                noMore = true;
                            } else {
                                videos.addAll(list);
                                adapter.notifyDataSetChanged();
                                // fix80k：加载更多也更新缓存，回来时翻过的页都在。
                                catCache.put(tid + "|" + extJson, new CatCache(videos, page, noMore));
                            }
                            updateMoreButton();
                        }
                    });
                } catch (final Throwable e) {
                    SpiderLog.log("native home loadMore fail: " + e);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            loadingMore = false;
                            page -= 1;
                            updateMoreButton();
                            Toast.makeText(SpiderHomeActivity.this, "加载更多失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }).start();
    }

    /** 底部状态文字：滑到底自动加载，这里只显示状态，不再是可点的按钮。 */
    private void updateMoreButton() {
        if (searchMode) {
            moreBar.setVisibility(View.GONE);
            return;
        }
        moreBar.setVisibility(View.VISIBLE);
        if (noMore) {
            tvMoreStatus.setText("— 已加载全部 —");
        } else if (loadingMore) {
            tvMoreStatus.setText("正在加载…");
        } else {
            tvMoreStatus.setText("上滑加载更多");
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 搜索
    // ---------------------------------------------------------------------------------------------

    /** 第 11 期 fix7：分类条末尾的“🔍 搜索”是一个真 tab（模板的 t='__search__'
     * 伪分类）：点它（没词时）切到搜索空态——清空列表、显示“在顶部输入关键词
     * 检索「源名」”空态、不发网络。退出搜索时恢复进搜索前那个真实分类，
     * 见 searchPrevTid。注意：空态 tab 不是搜索结果模式，不动 searchMode，
     * 也不调 loadCategory（__search__ 不是蜘蛛分类，绝不能发给蜘蛛）。
     * fix80i：切到“搜索”分类时恢复上次搜的结果（存在 searchVideos 里），
     * 没搜过才显示空态。点“搜索”chip 只切 tab，不触发搜索。 */
    private void enterSearchTab() {
        if (SEARCH_TID.equals(currentTid)) return;
        searchPrevTid = currentTid;
        searchPrevTidName = currentTidName;
        currentTid = SEARCH_TID;
        currentTidName = "搜索";
        page = 1;
        noMore = true;
        extend.clear();
        videos.clear();
        videos.addAll(searchVideos);
        adapter.notifyDataSetChanged();
        showLoading(false);
        hideError();
        String siteName = "";
        if (currentSite != null) {
            siteName = currentSite.getName() == null ? "" : currentSite.getName();
            if (siteName.length() == 0 && currentSite.getKey() != null) siteName = currentSite.getKey();
        }
        if (searchVideos.isEmpty()) {
            emptyView.setText("在顶部输入关键词检索「" + siteName + "」");
            emptyView.setVisibility(View.VISIBLE);
        } else {
            emptyView.setVisibility(View.GONE);
            tvSearchTitle.setText("搜索「" + searchKey + "」· " + searchVideos.size() + " 条结果");
        }
        renderChipsSelected();
        scrollChipIntoView();
        updateFilterFab();
        updateMoreButton();
        SpiderLog.log("native home enter search tab site=" + siteName);
    }

    private void doSearch() {
        final String key = etSearch.getText().toString().trim();
        if (key.length() == 0) {
            Toast.makeText(this, "先输入要搜的内容", Toast.LENGTH_SHORT).show();
            return;
        }
        if (api == null) {
            Toast.makeText(this, "还在加载站点，请稍等", Toast.LENGTH_SHORT).show();
            return;
        }
        // 第 11 期 fix7：搜完也落在 __search__ 搜索 tab 上；已经在搜索 tab
        // 里再搜（比如失败重试）时不覆盖之前存的那个真实分类。
        if (!SEARCH_TID.equals(currentTid)) {
            searchPrevTid = currentTid;
            searchPrevTidName = currentTidName;
        }
        currentTid = SEARCH_TID;
        currentTidName = "搜索";
        searchMode = true;
        searchKey = key;
        chipsScroll.setVisibility(View.GONE);
        btnAllCats.setVisibility(View.GONE);
        btnFilterFab.setVisibility(View.GONE);
        searchBar.setVisibility(View.VISIBLE);
        tvSearchTitle.setText("搜索「" + key + "」");
        moreBar.setVisibility(View.GONE);
        videos.clear();
        adapter.notifyDataSetChanged();
        emptyView.setVisibility(View.GONE);
        hideError();
        showLoading(true);
        final int seq = ++catSeq;
        final String siteKey = currentSite == null ? "" : currentSite.getKey();
        SpiderLog.log("native home search start key=" + key + " seq=" + seq);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String json = api.searchContent(siteKey, key, false, "1");
                    final String err = api.getLastError();
                    final List<SpiderHelper.Vod> list = SpiderHelper.parseVodList(json);
                    SpiderLog.log("native home search done results=" + list.size() + " err=" + err);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (seq != catSeq) return;
                            showLoading(false);
                            videos.clear();
                            videos.addAll(list);
                            // fix80i：搜完把结果存进“搜索”分类，下次点“搜索”chip
                            // 切回来还能看到，不用重新搜。
                            searchVideos.clear();
                            searchVideos.addAll(list);
                            adapter.notifyDataSetChanged();
                            tvSearchTitle.setText("搜索「" + key + "」· " + list.size() + " 条结果");
                            if (list.isEmpty()) {
                                emptyView.setVisibility(View.VISIBLE);
                                emptyView.setText("没有找到相关内容\n（有的站点本身不支持搜索）");
                            } else {
                                emptyView.setVisibility(View.GONE);
                            }
                        }
                    });
                } catch (final Throwable e) {
                    SpiderLog.log("native home search fail: " + e);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (seq != catSeq) return;
                            showLoading(false);
                            showError("搜索失败：" + e.getMessage(), new Runnable() {
                                @Override
                                public void run() {
                                    doSearch();
                                }
                            });
                        }
                    });
                }
            }
        }).start();
    }

    private void exitSearchMode() {
        // 第 11 期 fix7：退出搜索回到进搜索前那个真实分类；没存过就用当前 tid，
        // 都没有、或是 __search__ 伪分类本身，再 loadHome（绝不能把 __search__
        // 发给蜘蛛）。
        String tid = searchPrevTid != null ? searchPrevTid : currentTid;
        String name = searchPrevTidName != null ? searchPrevTidName : currentTidName;
        searchPrevTid = null;
        searchPrevTidName = null;
        exitSearchModeUi();
        if (tid != null && !SEARCH_TID.equals(tid)) {
            loadCategory(tid, name, true);
        } else {
            loadHome();
        }
    }

    private void exitSearchModeUi() {
        searchMode = false;
        searchBar.setVisibility(View.GONE);
        chipsScroll.setVisibility(View.VISIBLE);
        btnAllCats.setVisibility(View.VISIBLE);
        emptyView.setText("这里什么都没有\n换个分类或站点试试");
        updateFilterFab();
        updateMoreButton();
    }

    // ---------------------------------------------------------------------------------------------
    // 文件夹导航（第 6 期 fix7）+ 跳转详情 + 小工具
    // ---------------------------------------------------------------------------------------------

    /** 点 vod_tag="folder" 的条目：把当前分类压栈，用它的 vod_id 再调一次分类列表。
     * 搜索结果里点文件夹也走同一条路：先退出搜索模式（恢复栏目条/筛选区），
     * 再进文件夹，这样进文件夹后的分页、筛选都按分类列表走。 */
    private void openFolder(SpiderHelper.Vod v) {
        // 第 11 期 fix7：搜索结果里点文件夹，返回栈里不能是 __search__ 伪分类，
        // 要压进搜索前那个真实分类。
        String[] back = searchPrevTid != null
                ? new String[]{searchPrevTid, searchPrevTidName}
                : new String[]{currentTid, currentTidName};
        folderStack.add(back);
        if (searchMode) exitSearchModeUi();
        SpiderLog.log("native home folder open tid=" + v.vod_id + " name=" + v.vod_name);
        loadCategory(v.vod_id, v.vod_name, true);
    }

    @Override
    public void onBackPressed() {
        if (!folderStack.isEmpty()) {
            String[] parent = folderStack.remove(folderStack.size() - 1);
            SpiderLog.log("native home folder back tid=" + parent[0]);
            if (parent[0] == null) {
                loadHome();
            } else {
                loadCategory(parent[0], parent[1], true);
            }
            return;
        }
        super.onBackPressed();
    }

    private void openDetail(SpiderHelper.Vod v) {
        SpiderLog.log("native home openDetail id=" + v.vod_id);
        Intent in = new Intent(this, SpiderDetailActivity.class);
        in.putExtra("siteKey", currentSite == null ? "" : currentSite.getKey());
        in.putExtra("vodId", v.vod_id);
        in.putExtra("vodName", v.vod_name);
        in.putExtra("vodPic", v.vod_pic);
        startActivity(in);
    }

    private void showLoading(boolean show) {
        progress.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void showError(String msg, Runnable retry) {
        tvError.setText(msg);
        errorBox.setVisibility(View.VISIBLE);
        retryAction = retry;
    }

    private void hideError() {
        errorBox.setVisibility(View.GONE);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ---------------------------------------------------------------------------------------------
    // 海报墙适配器：5 种排版共用一个适配器，按 layoutMode 换 item 布局
    // ---------------------------------------------------------------------------------------------

    private static class VideoAdapter extends BaseAdapter {

        private final Activity activity;
        private final List<SpiderHelper.Vod> data;
        private final LayoutInflater inflater;
        private SpiderTheme theme;
        private String layoutMode;

        VideoAdapter(Activity activity, List<SpiderHelper.Vod> data,
                SpiderTheme theme, String layoutMode) {
            this.activity = activity;
            this.data = data;
            this.inflater = LayoutInflater.from(activity);
            this.theme = theme;
            this.layoutMode = layoutMode;
        }

        void setTheme(SpiderTheme t) {
            this.theme = t;
        }

        void setLayoutMode(String mode) {
            this.layoutMode = mode;
        }

        @Override
        public int getCount() {
            return data.size();
        }

        @Override
        public Object getItem(int position) {
            return data.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public int getViewTypeCount() {
            return 3;
        }

        @Override
        public int getItemViewType(int position) {
            if (SpiderTheme.LAYOUT_LIST_IMG.equals(layoutMode)) return 1;
            if (SpiderTheme.LAYOUT_LIST_TEXT.equals(layoutMode)) return 2;
            return 0;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            int type = getItemViewType(position);
            SpiderHelper.Vod v = data.get(position);
            String name = v.vod_name == null ? "" : v.vod_name;
            boolean isFolder = "folder".equals(v.vod_tag);
            String remarks = v.vod_remarks == null ? "" : v.vod_remarks;
            if (type == 2) {
                // 极速文字流：行首图标（视频 ▶ / 文件夹 📁）+ 标题行，行高 52dp，圆角 8dp
                TextHolder th;
                if (convertView == null) {
                    convertView = inflater.inflate(R.layout.item_spider_text, parent, false);
                    th = new TextHolder();
                    th.icon = (TextView) convertView.findViewById(R.id.tv_icon);
                    th.name = (TextView) convertView.findViewById(R.id.tv_name);
                    convertView.setTag(th);
                } else {
                    th = (TextHolder) convertView.getTag();
                }
                convertView.setBackground(SpiderTheme.card(activity, theme, 8));
                th.icon.setText(isFolder ? "📁" : "▶");
                th.icon.setTextColor(theme.accent);
                th.name.setText(name.length() > 0 ? name : "未知");
                th.name.setTextColor(theme.text);
                return convertView;
            }
            if (type == 1) {
                // 图文快选：82x52dp 缩略图 + 标题（13sp 加粗）+ 备注（11sp accent 色），行高 62dp
                RowHolder rh;
                if (convertView == null) {
                    convertView = inflater.inflate(R.layout.item_spider_row, parent, false);
                    rh = new RowHolder();
                    rh.poster = (ImageView) convertView.findViewById(R.id.iv_poster);
                    rh.initial = (TextView) convertView.findViewById(R.id.tv_initial);
                    rh.folder = (TextView) convertView.findViewById(R.id.tv_folder);
                    rh.name = (TextView) convertView.findViewById(R.id.tv_name);
                    rh.sub = (TextView) convertView.findViewById(R.id.tv_sub);
                    convertView.setTag(rh);
                } else {
                    rh = (RowHolder) convertView.getTag();
                }
                convertView.setBackground(SpiderTheme.card(activity, theme, 10));
                rh.name.setText(name.length() > 0 ? name : "未知");
                rh.name.setTextColor(theme.text);
                rh.sub.setText(remarks);
                rh.sub.setTextColor(theme.accent);
                rh.sub.setVisibility(remarks.length() > 0 ? View.VISIBLE : View.GONE);
                rh.folder.setVisibility(isFolder ? View.VISIBLE : View.GONE);
                rh.initial.setText(name.length() > 0 ? String.valueOf(name.charAt(0)) : "?");
                PosterLoader.loadInto(rh.poster, v.vod_pic);
                return convertView;
            }
            // 海报：poster 图 150dp 标题 11.5sp 居中 / compact 图 225dp 标题 13sp 居中 /
            // feed 图高 54% 屏宽（180~260dp）标题 15sp 加粗左对齐，卡片圆角 14dp
            Holder h;
            if (convertView == null) {
                convertView = inflater.inflate(R.layout.item_spider_video, parent, false);
                h = new Holder();
                h.posterBox = (FrameLayout) convertView.findViewById(R.id.poster_box);
                h.poster = (ImageView) convertView.findViewById(R.id.iv_poster);
                h.initial = (TextView) convertView.findViewById(R.id.tv_initial);
                h.folder = (TextView) convertView.findViewById(R.id.tv_folder);
                h.remark = (TextView) convertView.findViewById(R.id.tv_remark);
                h.name = (TextView) convertView.findViewById(R.id.tv_name);
                convertView.setTag(h);
            } else {
                h = (Holder) convertView.getTag();
            }
            boolean isFeed = SpiderTheme.LAYOUT_FEED.equals(layoutMode);
            boolean isCompact = SpiderTheme.LAYOUT_COMPACT.equals(layoutMode);
            int posterH = 150;
            if (isCompact) {
                posterH = 225;
            } else if (isFeed) {
                float density = activity.getResources().getDisplayMetrics().density;
                float swDp = activity.getResources().getDisplayMetrics().widthPixels / density;
                posterH = Math.round(swDp * 0.54f);
                if (posterH < 180) posterH = 180;
                if (posterH > 260) posterH = 260;
            }
            ViewGroup.LayoutParams lp = h.posterBox.getLayoutParams();
            int px = Math.round(posterH * activity.getResources().getDisplayMetrics().density);
            if (lp.height != px) {
                lp.height = px;
                h.posterBox.setLayoutParams(lp);
            }
            convertView.setBackground(isFeed ? SpiderTheme.card(activity, theme, 14) : null);
            h.name.setText(name.length() > 0 ? name : "未知");
            h.name.setTextColor(theme.text);
            if (isFeed) {
                h.name.setTextSize(15);
                h.name.setTypeface(Typeface.DEFAULT_BOLD);
                h.name.setGravity(Gravity.LEFT);
                h.name.setPadding(dp(12), dp(10), dp(12), dp(12));
            } else if (isCompact) {
                h.name.setTextSize(13);
                h.name.setTypeface(Typeface.DEFAULT_BOLD);
                h.name.setGravity(Gravity.CENTER);
                h.name.setPadding(dp(2), dp(4), dp(2), 0);
            } else {
                h.name.setTextSize(11.5f);
                h.name.setTypeface(Typeface.DEFAULT_BOLD);
                h.name.setGravity(Gravity.CENTER);
                h.name.setPadding(dp(1), dp(2), dp(1), 0);
            }
            h.initial.setText(name.length() > 0 ? String.valueOf(name.charAt(0)) : "?");
            h.folder.setVisibility(isFolder ? View.VISIBLE : View.GONE);
            if (remarks.length() > 0) {
                h.remark.setVisibility(View.VISIBLE);
                h.remark.setText(remarks);
            } else {
                h.remark.setVisibility(View.GONE);
            }
            PosterLoader.loadInto(h.poster, v.vod_pic);
            return convertView;
        }

        private int dp(int v) {
            return Math.round(v * activity.getResources().getDisplayMetrics().density);
        }

        private static class Holder {
            FrameLayout posterBox;
            ImageView poster;
            TextView initial;
            TextView folder;
            TextView remark;
            TextView name;
        }

        private static class RowHolder {
            ImageView poster;
            TextView initial;
            TextView folder;
            TextView name;
            TextView sub;
        }

        private static class TextHolder {
            TextView icon;
            TextView name;
        }
    }
}
