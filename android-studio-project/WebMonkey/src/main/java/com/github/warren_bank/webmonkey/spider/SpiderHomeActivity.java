package com.github.warren_bank.webmonkey.spider;

import com.github.warren_bank.webmonkey.R;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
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
 * SpiderHomeActivity：第 5 期原生首页（替代 WebView 版 index.html 的 #/home）。
 *
 * 布局是真 XML（activity_spider_home.xml），不是网页：
 * 顶栏（logo + 搜索）/ 站点横滑条 / 分类横滑条（单行，只占一行，左右拉动）/
 * 筛选组 / 海报墙（GridView 3 列）/ 加载更多。
 * 点视频直接 Intent 进 SpiderDetailActivity，不走 WebView 的 hash 路由
 * （网页版点详情要等 hashchange 事件，实测慢 4~17 秒，原生没有这个问题）。
 *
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

    private boolean searchMode = false;
    private String searchKey = "";

    private int homeSeq = 0;
    private int catSeq = 0;
    private Runnable retryAction;

    private EditText etSearch;
    private Button btnSearch;
    private LinearLayout tabsRow;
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
    private Button btnMore;
    private Button btnRetry;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        SpiderLog.init(this);
        SpiderLog.log("native home onCreate");

        // 状态栏：宿主浏览器是全屏主题，默认会让内容顶到状态栏下面去；
        // 这里把全屏/透过状态栏的旗子都清掉，内容从状态栏下面开始排。
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);

        setContentView(R.layout.activity_spider_home);

        etSearch = (EditText) findViewById(R.id.et_search);
        btnSearch = (Button) findViewById(R.id.btn_search);
        tabsRow = (LinearLayout) findViewById(R.id.tabs_row);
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
        btnMore = (Button) findViewById(R.id.btn_more);
        btnRetry = (Button) findViewById(R.id.btn_retry);

        adapter = new VideoAdapter(this, videos);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                SpiderHelper.Vod v = videos.get(position);
                openDetail(v);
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
        btnMore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                loadMore();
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

    // ---------------------------------------------------------------------------------------------
    // 首页：站点 + 分类
    // ---------------------------------------------------------------------------------------------

    private void loadHome() {
        final int seq = ++homeSeq;
        SpiderLog.log("native home loadHome start seq=" + seq);
        showLoading(true);
        hideError();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    api = SpiderHelper.getApi(SpiderHomeActivity.this);
                    if (api == null) {
                        postHomeError(seq, "SiteApi 拿不到", "");
                        return;
                    }
                    sites = api.getConfig().getSites();
                    if (sites == null || sites.isEmpty()) {
                        postHomeError(seq, "站点列表为空，请检查 spider-config.json", "");
                        return;
                    }
                    if (currentSite == null) currentSite = sites.get(0);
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
                            renderTabs();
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

    /** 站点横滑条：单行，点一个切一个站。 */
    private void renderTabs() {
        tabsRow.removeAllViews();
        if (sites == null) return;
        for (final Site s : sites) {
            final TextView tab = makeChip(s.getName());
            boolean on = currentSite != null && s.getKey().equals(currentSite.getKey());
            setChipOn(tab, on);
            tab.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (currentSite != null && s.getKey().equals(currentSite.getKey())) return;
                    currentSite = s;
                    currentTid = null;
                    extend.clear();
                    exitSearchModeUi();
                    renderTabs();
                    loadHome();
                }
            });
            tabsRow.addView(tab);
        }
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
        chip.setTextColor(0xFFC3CADB);
        chip.setBackgroundResource(R.drawable.bg_spider_chip);
        chip.setPadding(dp(13), dp(6), dp(13), dp(6));
        chip.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        chip.setLayoutParams(lp);
        return chip;
    }

    private void setChipOn(TextView chip, boolean on) {
        chip.setBackgroundResource(on ? R.drawable.bg_spider_chip_on : R.drawable.bg_spider_chip);
        chip.setTextColor(on ? 0xFFFFFFFF : 0xFFC3CADB);
    }

    // ---------------------------------------------------------------------------------------------
    // 分类列表 + 筛选 + 分页
    // ---------------------------------------------------------------------------------------------

    private void loadCategory(final String tid, final String name, final boolean reset) {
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
        SpiderLog.log("native home loadCategory tid=" + tid + " pg=" + pg + " reset=" + reset + " seq=" + seq);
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
                            renderFilters(tid);
                            updateMoreButton();
                        }
                    });
                } catch (final Throwable e) {
                    SpiderLog.log("native home loadCategory fail: " + e);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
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

    private void renderChipsSelected() {
        for (int i = 0; i < chipsRow.getChildCount(); i++) {
            View child = chipsRow.getChildAt(i);
            if (child instanceof TextView && i < cats.size()) {
                setChipOn((TextView) child, cats.get(i).typeId.equals(currentTid));
            }
        }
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
            label.setTextColor(0xFF7D8698);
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
        btnMore.setEnabled(false);
        btnMore.setText("加载中…");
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

    private void updateMoreButton() {
        if (searchMode) {
            btnMore.setVisibility(View.GONE);
            return;
        }
        btnMore.setVisibility(View.VISIBLE);
        if (noMore) {
            btnMore.setEnabled(false);
            btnMore.setText("没有更多了");
        } else if (loadingMore) {
            btnMore.setEnabled(false);
            btnMore.setText("加载中…");
        } else {
            btnMore.setEnabled(true);
            btnMore.setText("加载更多");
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
        filterBox.setVisibility(View.GONE);
        searchBar.setVisibility(View.VISIBLE);
        tvSearchTitle.setText("搜索「" + key + "」");
        btnMore.setVisibility(View.GONE);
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
        filterBox.setVisibility(View.VISIBLE);
        emptyView.setText("这里什么都没有\n换个分类或站点试试");
        updateMoreButton();
    }

    // ---------------------------------------------------------------------------------------------
    // 跳转详情 + 小工具
    // ---------------------------------------------------------------------------------------------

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
    // 海报墙适配器
    // ---------------------------------------------------------------------------------------------

    private static class VideoAdapter extends BaseAdapter {

        private final Activity activity;
        private final List<SpiderHelper.Vod> data;
        private final LayoutInflater inflater;

        VideoAdapter(Activity activity, List<SpiderHelper.Vod> data) {
            this.activity = activity;
            this.data = data;
            this.inflater = LayoutInflater.from(activity);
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
        public View getView(int position, View convertView, ViewGroup parent) {
            Holder h;
            if (convertView == null) {
                convertView = inflater.inflate(R.layout.item_spider_video, parent, false);
                h = new Holder();
                h.poster = (ImageView) convertView.findViewById(R.id.iv_poster);
                h.initial = (TextView) convertView.findViewById(R.id.tv_initial);
                h.badge = (TextView) convertView.findViewById(R.id.tv_badge);
                h.name = (TextView) convertView.findViewById(R.id.tv_name);
                convertView.setTag(h);
            } else {
                h = (Holder) convertView.getTag();
            }
            SpiderHelper.Vod v = data.get(position);
            String name = v.vod_name == null ? "" : v.vod_name;
            h.name.setText(name.length() > 0 ? name : "未知");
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

        private static class Holder {
            ImageView poster;
            TextView initial;
            TextView badge;
            TextView name;
        }
    }
}
