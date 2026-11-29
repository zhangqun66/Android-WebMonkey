package com.github.warren_bank.webmonkey.spider;

import com.github.warren_bank.webmonkey.R;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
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
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SpiderHomeActivity：第 6 期原生首页（网页版 index.html 设计语言的原生移植）。
 *
 * 布局是真 XML（activity_spider_home.xml）+ 流光背景 GlowBackgroundView：
 * 顶栏（品牌 ▶ 影视 + 圆角搜索框 + 搜索按钮 + 主题按钮 🎨）/
 * 站点下拉菜单（当前站点名 + ▼，点开列出当前线路的全部站点）/
 * 分类横滑条（单行）+ 右侧“☰”按钮（底抽屉列出全部）/
 * 筛选组 / 海报墙（5 种排版）/ 加载更多。
 * 进影视前先在 BrowserActivity_Base 里选线路（SpiderLine），
 * 首页后台线程里先 applyLine() 再拿 SiteApi；换线路后新 SiteApi
 * 自带全新的 spider 缓存。
 * 主题按钮点开底抽屉：📐 排版模式 + ✨ 全光谱流光主题（11 款），存在
 * SharedPreferences "spider_ui"，切主题后重建 Activity 生效，切排版即时生效。
 * 点视频直接 Intent 进 SpiderDetailActivity，不走 WebView 的 hash 路由。
 *
 * 安全区：根布局 fitsSystemWindows + 状态栏/导航栏按主题着色（API 21+ 才调），
 * GridView 和加载更多条底部留出导航栏高度；不用全屏 immersive 模式。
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
    private VideoAdapter adapter;

    private String currentTid;
    private String currentTidName;
    private int page = 1;
    private boolean noMore = false;
    private boolean loadingMore = false;
    private Map<String, String> extend = new HashMap<String, String>();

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
    private TextView tvBrand;
    private EditText etSearch;
    private Button btnSearch;
    private Button btnTheme;
    private Button btnAllCats;
    private Button btnSite;
    private PopupWindow sitePopup;
    private LinearLayout chipsRow;
    private HorizontalScrollView chipsScroll;
    private LinearLayout filterBox;
    private TextView tvSection;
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
        tvBrand = (TextView) findViewById(R.id.tv_brand);
        etSearch = (EditText) findViewById(R.id.et_search);
        btnSearch = (Button) findViewById(R.id.btn_search);
        btnTheme = (Button) findViewById(R.id.btn_theme);
        btnAllCats = (Button) findViewById(R.id.btn_all_cats);
        btnSite = (Button) findViewById(R.id.btn_site);
        chipsRow = (LinearLayout) findViewById(R.id.chips_row);
        chipsScroll = (HorizontalScrollView) findViewById(R.id.chips_scroll);
        filterBox = (LinearLayout) findViewById(R.id.filter_box);
        tvSection = (TextView) findViewById(R.id.tv_section);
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
        btnSite.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSitePopup();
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
    protected void onDestroy() {
        super.onDestroy();
        if (sitePopup != null) {
            try {
                sitePopup.dismiss();
            } catch (Throwable ignored) {
            }
            sitePopup = null;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 主题 + 排版（动态着色都在代码里做，静态 drawable 改不了主题色）
    // ---------------------------------------------------------------------------------------------

    /** 根背景、header、搜索框、按钮、文字主/次色、卡片背景都跟随主题。 */
    private void applyTheme() {
        glowBg.setTheme(theme);
        headerBar.setBackgroundColor(theme.topBg);
        tvBrand.setTextColor(theme.text);
        etSearch.setBackground(SpiderTheme.roundedStroke(this, theme.pillBg, theme.border, 20));
        etSearch.setTextColor(theme.text);
        etSearch.setHintTextColor(theme.textSub);
        btnSearch.setBackground(SpiderTheme.btnPrimary(this, theme));
        btnSearch.setTextColor(theme.accentText);
        btnTheme.setBackground(SpiderTheme.btnNormal(this, theme));
        btnAllCats.setBackground(SpiderTheme.btnNormal(this, theme));
        btnAllCats.setTextColor(theme.text);
        btnSite.setBackground(SpiderTheme.btnNormal(this, theme));
        btnSite.setTextColor(theme.text);
        tvSection.setTextColor(theme.text);
        tvSearchTitle.setTextColor(theme.text);
        btnBackToCat.setBackground(SpiderTheme.btnNormal(this, theme));
        btnBackToCat.setTextColor(theme.text);
        tvMoreStatus.setTextColor(theme.textSub);
        btnRetry.setBackground(SpiderTheme.btnNormal(this, theme));
        btnRetry.setTextColor(theme.text);
        emptyView.setTextColor(theme.textSub);
        // 底部留出导航栏高度，加载更多条不被导航栏遮住
        int navH = navBarHeight();
        grid.setPadding(dp(14), dp(6), dp(14), dp(12) + navH);
        moreBar.setPadding(0, dp(6), 0, dp(12) + navH);
        updateSiteButton();
        renderChips();
        renderChipsSelected();
        if (adapter != null) adapter.setTheme(theme);
    }

    /** 排版模式：3列/2列/巨幕 = GridView 列数 3/2/1 + 海报 item；图文快选/文字流 = 1 列行式/纯文字 item。 */
    private void applyLayoutMode() {
        int cols = 3;
        if (SpiderTheme.LAYOUT_COMPACT.equals(layoutMode)) cols = 2;
        if (SpiderTheme.LAYOUT_FEED.equals(layoutMode)
                || SpiderTheme.LAYOUT_LIST_IMG.equals(layoutMode)
                || SpiderTheme.LAYOUT_LIST_TEXT.equals(layoutMode)) cols = 1;
        grid.setNumColumns(cols);
        if (SpiderTheme.LAYOUT_LIST_IMG.equals(layoutMode)
                || SpiderTheme.LAYOUT_LIST_TEXT.equals(layoutMode)) {
            grid.setVerticalSpacing(dp(2));
            grid.setHorizontalSpacing(dp(0));
        } else {
            grid.setVerticalSpacing(dp(12));
            grid.setHorizontalSpacing(dp(12));
        }
        if (adapter != null) {
            adapter.setLayoutMode(layoutMode);
            adapter.notifyDataSetChanged();
        }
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
                    // 换了线路后，旧站点可能不在新配置里，要回到新线路的第一个站。
                    if (currentSite == null
                            || api.getConfig().getSite(currentSite.getKey()) == null) {
                        currentSite = sites.get(0);
                        currentTid = null;
                    }
                    String json = api.homeContent(currentSite.getKey());
                    final String err = api.getLastError();
                    final List<SpiderHelper.Category> list = SpiderHelper.parseClasses(json);
                    final Map<String, List<SpiderHelper.Filter>> f = SpiderHelper.parseFilters(json);
                    SpiderLog.log("native home homeContent done class=" + list.size() + " err=" + err);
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
                            if (list.isEmpty()) {
                                showError("首页没有栏目" + (err.length() > 0 ? "\n" + err : ""), new Runnable() {
                                    @Override
                                    public void run() {
                                        loadHome();
                                    }
                                });
                                return;
                            }
                            cats = list;
                            filtersByTid = f;
                            updateSiteButton();
                            renderChips();
                            if (currentTid == null) {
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

    /** 站点下拉菜单按钮：当前站点名 + ▼。 */
    private void updateSiteButton() {
        btnSite.setText((currentSite == null ? "选择源" : currentSite.getName()) + " ▼");
    }

    /** 点站点按钮弹出的下拉菜单：当前线路的全部站点，点一个切一个站。 */
    private void showSitePopup() {
        if (sites == null || sites.isEmpty()) {
            Toast.makeText(this, "还没有站点", Toast.LENGTH_SHORT).show();
            return;
        }
        if (sitePopup != null && sitePopup.isShowing()) {
            sitePopup.dismiss();
            return;
        }
        ListView list = new ListView(this);
        list.setBackground(SpiderTheme.card(this, theme, 12));
        list.setDividerHeight(0);
        list.setAdapter(new BaseAdapter() {
            @Override
            public int getCount() {
                return sites.size();
            }

            @Override
            public Object getItem(int position) {
                return sites.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv;
                if (convertView == null) {
                    tv = new TextView(SpiderHomeActivity.this);
                    tv.setTextSize(14);
                    tv.setPadding(dp(16), dp(12), dp(16), dp(12));
                } else {
                    tv = (TextView) convertView;
                }
                Site s = sites.get(position);
                boolean on = currentSite != null && s.getKey().equals(currentSite.getKey());
                tv.setText(s.getName() + (on ? "  ✓" : ""));
                tv.setTextColor(on ? theme.accent : theme.text);
                return tv;
            }
        });
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (sitePopup != null) sitePopup.dismiss();
                Site s = sites.get(position);
                if (currentSite != null && s.getKey().equals(currentSite.getKey())) return;
                currentSite = s;
                currentTid = null;
                extend.clear();
                exitSearchModeUi();
                updateSiteButton();
                loadHome();
            }
        });
        int w = Math.max(btnSite.getWidth(), dp(180));
        int h = Math.min(sites.size() * dp(48), dp(320));
        sitePopup = new PopupWindow(list, w, h, true);
        sitePopup.setBackgroundDrawable(new ColorDrawable(0x00000000));
        sitePopup.setOutsideTouchable(true);
        sitePopup.showAsDropDown(btnSite);
        SpiderLog.log("native home site popup show count=" + sites.size());
    }

    /** 分类横滑条：单行，只占一行，左右拉动（不要换行堆积）。 */
    private void renderChips() {
        chipsRow.removeAllViews();
        if (cats == null) return;
        tvSection.setText((currentSite == null ? "" : currentSite.getName()) + " · 栏目");
        for (final SpiderHelper.Category c : cats) {
            final TextView chip = makeChip(c.typeName);
            setChipOn(chip, c.typeId.equals(currentTid));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    // 第 6 期 fix7：从顶栏分类进来是回到顶级列表，文件夹栈清掉。
                    folderStack.clear();
                    loadCategory(c.typeId, c.typeName, true);
                }
            });
            chipsRow.addView(chip);
        }
    }

    private TextView makeChip(String text) {
        TextView chip = new TextView(this);
        chip.setText(text == null ? "" : text);
        chip.setTextSize(13);
        chip.setTextColor(theme.textSub);
        chip.setBackground(SpiderTheme.chipOff(this, theme));
        chip.setPadding(dp(13), dp(6), dp(13), dp(6));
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
            return;
        }
        // 第 6 期 fix8：burst 去重。见上面 lastCompletedKey 的注释。
        if (reqKey.equals(lastCompletedKey)
                && System.currentTimeMillis() - lastCompletedAt < 800) {
            SpiderLog.log("native home loadCategory burst skip tid=" + tid + " pg=" + pgForKey);
            return;
        }
        inFlightKey = reqKey;
        if (reset) {
            currentTid = tid;
            currentTidName = name;
            page = 1;
            noMore = false;
            extend.clear();
            videos.clear();
            adapter.notifyDataSetChanged();
        }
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
                            if (list.isEmpty()) {
                                noMore = true;
                            } else {
                                if (reset) videos.clear();
                                videos.addAll(list);
                            }
                            adapter.notifyDataSetChanged();
                            renderChipsSelected();
                            scrollChipIntoView();
                            renderFilters(tid);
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
        for (int i = 0; i < cats.size(); i++) {
            if (cats.get(i).typeId.equals(currentTid)) {
                idx = i;
                break;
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

    /** 筛选组：只画当前 tid 有的，每组一行“名字 + 横滑选项”。 */
    private void renderFilters(final String tid) {
        filterBox.removeAllViews();
        if (searchMode) return;
        List<SpiderHelper.Filter> list = filtersByTid.get(tid);
        if (list == null || list.isEmpty()) return;
        for (final SpiderHelper.Filter f : list) {
            TextView label = new TextView(this);
            label.setText(f.name);
            label.setTextSize(12);
            label.setTextColor(theme.textSub);
            label.setPadding(0, dp(6), 0, dp(6));
            filterBox.addView(label);
            HorizontalScrollView hsv = new HorizontalScrollView(this);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            hsv.addView(row);
            for (final SpiderHelper.FilterValue fv : f.values) {
                final TextView chip = makeChip(fv.n);
                String cur = extend.get(f.key);
                setChipOn(chip, fv.v != null && fv.v.equals(cur));
                chip.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        extend.put(f.key, fv.v);
                        page = 1;
                        noMore = false;
                        loadCategory(currentTid, currentTidName, false);
                    }
                });
                row.addView(chip);
            }
            filterBox.addView(hsv);
        }
    }

    private void loadMore() {
        if (searchMode || noMore || loadingMore || currentTid == null) return;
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
        searchMode = true;
        searchKey = key;
        tvSection.setVisibility(View.GONE);
        chipsScroll.setVisibility(View.GONE);
        btnAllCats.setVisibility(View.GONE);
        filterBox.setVisibility(View.GONE);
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
        exitSearchModeUi();
        if (currentTid != null) {
            loadCategory(currentTid, currentTidName, true);
        } else {
            loadHome();
        }
    }

    private void exitSearchModeUi() {
        searchMode = false;
        searchBar.setVisibility(View.GONE);
        tvSection.setVisibility(View.VISIBLE);
        chipsScroll.setVisibility(View.VISIBLE);
        btnAllCats.setVisibility(View.VISIBLE);
        filterBox.setVisibility(View.VISIBLE);
        emptyView.setText("这里什么都没有\n换个分类或站点试试");
        updateMoreButton();
    }

    // ---------------------------------------------------------------------------------------------
    // 文件夹导航（第 6 期 fix7）+ 跳转详情 + 小工具
    // ---------------------------------------------------------------------------------------------

    /** 点 vod_tag="folder" 的条目：把当前分类压栈，用它的 vod_id 再调一次分类列表。
     * 搜索结果里点文件夹也走同一条路：先退出搜索模式（恢复栏目条/筛选区），
     * 再进文件夹，这样进文件夹后的分页、筛选都按分类列表走。 */
    private void openFolder(SpiderHelper.Vod v) {
        folderStack.add(new String[]{currentTid, currentTidName});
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
            if (type == 2) {
                // 极速文字流：只有标题行
                TextHolder th;
                if (convertView == null) {
                    convertView = inflater.inflate(R.layout.item_spider_text, parent, false);
                    th = new TextHolder();
                    th.name = (TextView) convertView.findViewById(R.id.tv_name);
                    convertView.setTag(th);
                } else {
                    th = (TextHolder) convertView.getTag();
                }
                th.name.setText(name.length() > 0 ? name : "未知");
                th.name.setTextColor(theme.text);
                return convertView;
            }
            if (type == 1) {
                // 图文快选：56dp 缩略图 + 标题 + 副标题
                RowHolder rh;
                if (convertView == null) {
                    convertView = inflater.inflate(R.layout.item_spider_row, parent, false);
                    rh = new RowHolder();
                    rh.poster = (ImageView) convertView.findViewById(R.id.iv_poster);
                    rh.initial = (TextView) convertView.findViewById(R.id.tv_initial);
                    rh.badge = (TextView) convertView.findViewById(R.id.tv_badge);
                    rh.name = (TextView) convertView.findViewById(R.id.tv_name);
                    rh.sub = (TextView) convertView.findViewById(R.id.tv_sub);
                    convertView.setTag(rh);
                } else {
                    rh = (RowHolder) convertView.getTag();
                }
                rh.name.setText(name.length() > 0 ? name : "未知");
                rh.name.setTextColor(theme.text);
                rh.sub.setText(rowSub(v));
                rh.sub.setTextColor(theme.textSub);
                rh.initial.setText(name.length() > 0 ? String.valueOf(name.charAt(0)) : "?");
                if (v.vod_remarks != null && v.vod_remarks.length() > 0) {
                    rh.badge.setVisibility(View.VISIBLE);
                    rh.badge.setText(v.vod_remarks);
                } else {
                    rh.badge.setVisibility(View.GONE);
                }
                PosterLoader.loadInto(rh.poster, v.vod_pic);
                return convertView;
            }
            // 海报：3列 / 2列 / 巨幕（只改海报高度）
            Holder h;
            if (convertView == null) {
                convertView = inflater.inflate(R.layout.item_spider_video, parent, false);
                h = new Holder();
                h.posterBox = (FrameLayout) convertView.findViewById(R.id.poster_box);
                h.poster = (ImageView) convertView.findViewById(R.id.iv_poster);
                h.initial = (TextView) convertView.findViewById(R.id.tv_initial);
                h.badge = (TextView) convertView.findViewById(R.id.tv_badge);
                h.name = (TextView) convertView.findViewById(R.id.tv_name);
                convertView.setTag(h);
            } else {
                h = (Holder) convertView.getTag();
            }
            int posterH = 150;
            if (SpiderTheme.LAYOUT_COMPACT.equals(layoutMode)) posterH = 200;
            if (SpiderTheme.LAYOUT_FEED.equals(layoutMode)) posterH = 300;
            ViewGroup.LayoutParams lp = h.posterBox.getLayoutParams();
            int px = Math.round(posterH * activity.getResources().getDisplayMetrics().density);
            if (lp.height != px) {
                lp.height = px;
                h.posterBox.setLayoutParams(lp);
            }
            h.name.setText(name.length() > 0 ? name : "未知");
            h.name.setTextColor(theme.text);
            h.initial.setText(name.length() > 0 ? String.valueOf(name.charAt(0)) : "?");
            if (v.vod_remarks != null && v.vod_remarks.length() > 0) {
                h.badge.setVisibility(View.VISIBLE);
                h.badge.setText(v.vod_remarks);
            } else {
                h.badge.setVisibility(View.GONE);
            }
            PosterLoader.loadInto(h.poster, v.vod_pic);
            return convertView;
        }

        private String rowSub(SpiderHelper.Vod v) {
            StringBuilder sb = new StringBuilder();
            if (v.vod_year != null && v.vod_year.length() > 0) sb.append(v.vod_year);
            if (v.vod_area != null && v.vod_area.length() > 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(v.vod_area);
            }
            if (v.vod_remarks != null && v.vod_remarks.length() > 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(v.vod_remarks);
            }
            return sb.toString();
        }

        private static class Holder {
            FrameLayout posterBox;
            ImageView poster;
            TextView initial;
            TextView badge;
            TextView name;
        }

        private static class RowHolder {
            ImageView poster;
            TextView initial;
            TextView badge;
            TextView name;
            TextView sub;
        }

        private static class TextHolder {
            TextView name;
        }
    }
}
