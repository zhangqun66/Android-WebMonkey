package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.github.warren_bank.webmonkey.spider.SpiderLog;
import com.github.warren_bank.webmonkey.spider.SpiderTheme;

import java.util.ArrayList;
import java.util.List;

/**
 * ReadingExploreActivity：发现（分类浏览）。三级：有发现功能的书源 → 该书源的
 * 分类（exploreUrl 里 “分类名::地址” 或 JSON 对象）→ 该分类的书列表（带封面）。
 * 点一本进详情页。没有 exploreUrl / ruleExplore 的书源不出现在这里。
 */
public class ReadingExploreActivity extends Activity {
    private static final int MODE_SOURCES = 0;
    private static final int MODE_CATS = 1;
    private static final int MODE_BOOKS = 2;

    private int mode = MODE_SOURCES;
    private SpiderTheme theme;
    private TextView tvTitle;
    private TextView tvStatus;
    private ListView listView;
    private ArrayAdapter<String> textAdapter;
    private ReadBookAdapter bookAdapter;
    private List<String> labels = new ArrayList<String>();
    private List<ReadBook> books = new ArrayList<ReadBook>();
    private List<ReadSource> exploreSources = new ArrayList<ReadSource>();
    private ReadSource curSource;
    private List<String[]> curCats = new ArrayList<String[]>();
    private String curCatName = "";
    private String curCatUrl = "";
    private int curPage = 0;
    private boolean loading = false;
    private boolean hasMore = true;

    private static int dp(Activity a, int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        theme = SpiderTheme.load(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.bg);
        int pad = dp(this, 12);
        root.setPadding(pad, pad, pad, pad);
        tvTitle = new TextView(this);
        tvTitle.setTextSize(20);
        tvTitle.setTextColor(theme.text);
        root.addView(tvTitle);
        tvStatus = new TextView(this);
        tvStatus.setTextColor(theme.textSub);
        tvStatus.setTextSize(13);
        root.addView(tvStatus);
        Button btnBack = new Button(this);
        btnBack.setText("返回上一级");
        btnBack.setTextColor(theme.text);
        btnBack.setBackgroundDrawable(SpiderTheme.btnNormal(this, theme));
        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                goBack();
            }
        });
        root.addView(btnBack);
        listView = new ListView(this);
        textAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels);
        listView.setAdapter(textAdapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                onPick(position);
            }
        });
        listView.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
            }

            @Override
            public void onScroll(AbsListView view, int firstVisibleItem, int visibleItemCount, int totalItemCount) {
                // 只在书单页、没在拉、还有下一页时触发；留 2 条提前量，滑到底前就开始拉。
                // 首次布局也会调一次（书不够一屏时自动补下一页，直到铺满屏幕为止）。
                if (mode == MODE_BOOKS && !loading && hasMore && totalItemCount > 0
                        && firstVisibleItem + visibleItemCount >= totalItemCount - 2) {
                    loadMore();
                }
            }
        });
        root.addView(listView, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        ReadUi.avoidStatusBar(this, root);
        setContentView(root);
        showSources();
    }

    @Override
    public void onBackPressed() {
        if (mode != MODE_SOURCES) {
            goBack();
        } else {
            super.onBackPressed();
        }
    }

    private void goBack() {
        if (mode == MODE_BOOKS) {
            showCats();
        } else if (mode == MODE_CATS) {
            showSources();
        }
    }

    private void showSources() {
        mode = MODE_SOURCES;
        curSource = null;
        tvTitle.setText("发现 · 选书源");
        List<ReadSource> all = ReadStore.loadSources(this);
        exploreSources.clear();
        labels.clear();
        for (int i = 0; i < all.size(); i++) {
            ReadSource s = all.get(i);
            if (!s.enabled) continue;
            if (s.exploreUrl != null && s.exploreUrl.trim().length() > 0 && s.ruleExplore != null) {
                exploreSources.add(s);
                labels.add(s.name);
            }
        }
        if (labels.isEmpty()) {
            tvStatus.setText("没有带发现功能的书源：要书源里有 exploreUrl 和 ruleExplore 才行");
        } else {
            tvStatus.setText("共 " + labels.size() + " 个书源支持分类浏览");
        }
        listView.setAdapter(textAdapter);
        textAdapter.notifyDataSetChanged();
    }

    private void showCats() {
        mode = MODE_CATS;
        tvTitle.setText("发现 · " + curSource.name);
        curCats = ReadEngine.exploreCategories(curSource);
        labels.clear();
        for (int i = 0; i < curCats.size(); i++) labels.add(curCats.get(i)[0]);
        tvStatus.setText(curCats.isEmpty() ? "这个书源没有可浏览的分类" : "共 " + curCats.size() + " 个分类");
        listView.setAdapter(textAdapter);
        textAdapter.notifyDataSetChanged();
    }

    private void showBooks(final String catName, final String catUrl) {
        mode = MODE_BOOKS;
        curCatName = catName;
        curCatUrl = catUrl;
        curPage = 0;
        hasMore = true;
        loading = false;
        tvTitle.setText("发现 · " + catName);
        books.clear();
        bookAdapter = new ReadBookAdapter(this, theme, books);
        listView.setAdapter(bookAdapter);
        bookAdapter.notifyDataSetChanged();
        loadMore();
    }

    /** 无限滚动：拉下一页往下追加，不清空；一页拉空说明到底了，不再拉；
     *  拉失败不推进页码，往下再滑一次可以重试。 */
    private void loadMore() {
        if (loading || !hasMore) return;
        loading = true;
        final int page = curPage + 1;
        tvStatus.setText(page == 1 ? "正在拉书单…" : "正在拉第 " + page + " 页…（已 " + books.size() + " 本）");
        final ReadSource src = curSource;
        final String catName = curCatName;
        final String catUrl = curCatUrl;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<ReadBook> list = ReadEngine.explore(src, catUrl, page);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            loading = false;
                            if (list.isEmpty()) {
                                hasMore = false;
                                tvStatus.setText(books.isEmpty() ? "这个分类没拉到书，可能是规则不匹配，详见日志" : "已到底 · 共 " + books.size() + " 本");
                            } else {
                                curPage = page;
                                books.addAll(list);
                                bookAdapter.notifyDataSetChanged();
                                tvStatus.setText("共 " + books.size() + " 本（已拉到第 " + curPage + " 页，继续往下翻自动加载）");
                            }
                        }
                    });
                } catch (final Throwable t) {
                    SpiderLog.log("native reading explore fail src=" + src.name + " cat=" + catName + " page=" + page + " err=" + t);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            loading = false;
                            tvStatus.setText("第 " + page + " 页拉取失败：" + t.getMessage() + "，再往下翻一次重试");
                            Toast.makeText(ReadingExploreActivity.this, "拉取失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }).start();
    }

    private void onPick(int position) {
        if (mode == MODE_SOURCES) {
            if (position < 0 || position >= exploreSources.size()) return;
            curSource = exploreSources.get(position);
            showCats();
        } else if (mode == MODE_CATS) {
            if (position < 0 || position >= curCats.size()) return;
            showBooks(curCats.get(position)[0], curCats.get(position)[1]);
        } else {
            if (position < 0 || position >= books.size()) return;
            Intent in = new Intent(this, ReadingDetailActivity.class);
            ReadBookHolder.putIntent(in, books.get(position), 0);
            startActivity(in);
        }
    }
}
