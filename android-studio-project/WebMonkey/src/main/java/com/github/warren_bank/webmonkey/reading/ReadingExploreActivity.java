package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import java.util.ArrayList;
import java.util.List;

/**
 * ReadingExploreActivity：发现（分类浏览）。三级：有发现功能的书源 → 该书源的
 * 分类（exploreUrl 里 “分类名::地址” 或 JSON 对象）→ 该分类的书列表（带封面）。
 * 点一本进详情页。没有 exploreUrl、或被作者关掉发现（enabledExplore=false）
 * 的书源不出现在这里；没有 ruleExplore 的源仍可出现（引擎批已让 explore()
 * 在 ruleExplore==null 时回退搜索规则，见 G-6.2/A37）。
 *
 * 外观走 ReadTheme 浅色暖纸主题：书源/分类是卡片行，书单页顶部是横向可滑的
 * 分类 chip 栏（选中主色底），书行复用卡片式 ReadBookAdapter。
 */
public class ReadingExploreActivity extends Activity {
    private static final int MODE_SOURCES = 0;
    private static final int MODE_CATS = 1;
    private static final int MODE_BOOKS = 2;

    private int mode = MODE_SOURCES;
    private TextView tvTitle;
    private TextView tvStatus;
    private TextView tvBack;
    private HorizontalScrollView chipBar;
    private LinearLayout chipRow;
    private ListView listView;
    private LabelAdapter textAdapter;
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
        return ReadUi.dp(a, v);
    }

    /** 书源/分类行：卡片式，名字 + 右箭头。 */
    private static class LabelAdapter extends ArrayAdapter<String> {
        private final Activity act;

        LabelAdapter(Activity act, List<String> labels) {
            super(act, 0, labels);
            this.act = act;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView tv;
            if (convertView instanceof LinearLayout && ((LinearLayout) convertView).getTag() instanceof TextView) {
                row = (LinearLayout) convertView;
                tv = (TextView) row.getTag();
            } else {
                row = new LinearLayout(act);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackgroundDrawable(ReadUi.cardBackground(act));
                int pad = ReadUi.dp(act, ReadTheme.PAD_CARD);
                row.setPadding(pad, pad, pad, pad);
                tv = new TextView(act);
                tv.setTextSize(ReadTheme.SIZE_BOOK);
                tv.setTextColor(ReadTheme.TEXT);
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                tv.setLayoutParams(tp);
                row.addView(tv);
                TextView chev = new TextView(act);
                chev.setText("›");
                chev.setTextSize(20);
                chev.setTextColor(ReadTheme.TEXT_SUB);
                row.addView(chev);
                row.setTag(tv);
            }
            tv.setText(getItem(position));
            return row;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ReadTheme.BG);
        int pad = dp(this, ReadTheme.PAD_PAGE);
        root.setPadding(pad, pad, pad, pad);

        // 顶栏：返回箭头 + 标题
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        tvBack = new TextView(this);
        tvBack.setText("‹ 返回");
        tvBack.setTextSize(ReadTheme.SIZE_BOOK);
        tvBack.setTextColor(ReadTheme.ACCENT);
        tvBack.setPadding(0, dp(this, 4), dp(this, 12), dp(this, 4));
        tvBack.setVisibility(View.GONE);
        tvBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                goBack();
            }
        });
        titleRow.addView(tvBack);
        tvTitle = new TextView(this);
        tvTitle.setTextSize(ReadTheme.SIZE_TITLE);
        tvTitle.setTextColor(ReadTheme.TEXT);
        tvTitle.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tvTitle.setLayoutParams(titleLp);
        titleRow.addView(tvTitle);
        root.addView(titleRow);

        tvStatus = new TextView(this);
        tvStatus.setTextColor(ReadTheme.TEXT_SUB);
        tvStatus.setTextSize(ReadTheme.SIZE_SUB);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        statusLp.setMargins(0, dp(this, 8), 0, dp(this, ReadTheme.GAP));
        tvStatus.setLayoutParams(statusLp);
        root.addView(tvStatus);

        // 分类 chip 栏：只在书单页显示，横向可滑，选中主色底
        chipBar = new HorizontalScrollView(this);
        chipBar.setHorizontalScrollBarEnabled(false);
        chipBar.setVisibility(View.GONE);
        chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipBar.addView(chipRow);
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        chipLp.setMargins(0, 0, 0, dp(this, ReadTheme.GAP));
        chipBar.setLayoutParams(chipLp);
        root.addView(chipBar);

        listView = new ListView(this);
        textAdapter = new LabelAdapter(this, labels);
        listView.setAdapter(textAdapter);
        ReadUi.styleCardList(listView, this);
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
        tvBack.setVisibility(View.GONE);
        chipBar.setVisibility(View.GONE);
        tvTitle.setText("发现 · 选书源");
        List<ReadSource> all = ReadStore.loadSources(this);
        exploreSources.clear();
        labels.clear();
        for (int i = 0; i < all.size(); i++) {
            ReadSource s = all.get(i);
            if (!s.enabled) continue;
            // A11：被作者关掉发现的源（enabledExplore=false，默认 true）不出现在发现页。
            if (!s.enabledExplore) continue;
            // A37：不再要求 ruleExplore 非空（引擎批已让 explore() 在
            // ruleExplore==null 时回退搜索规则）；只保留 exploreUrl 非空的判断。
            if (s.exploreUrl != null && s.exploreUrl.trim().length() > 0) {
                exploreSources.add(s);
                labels.add(s.name);
            }
        }
        if (labels.isEmpty()) {
            tvStatus.setText("没有带发现功能的书源：要书源里有 exploreUrl 才行");
        } else {
            tvStatus.setText("共 " + labels.size() + " 个书源支持分类浏览");
        }
        listView.setAdapter(textAdapter);
        textAdapter.notifyDataSetChanged();
    }

    private void showCats() {
        mode = MODE_CATS;
        tvBack.setVisibility(View.VISIBLE);
        chipBar.setVisibility(View.GONE);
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
        tvBack.setVisibility(View.VISIBLE);
        tvTitle.setText("发现 · " + catName);
        buildChips();
        chipBar.setVisibility(View.VISIBLE);
        books.clear();
        bookAdapter = new ReadBookAdapter(this, books);
        listView.setAdapter(bookAdapter);
        bookAdapter.notifyDataSetChanged();
        loadMore();
    }

    /** 分类 chip 栏：当前分类主色底白字，其余白底描边；点一个切换分类。 */
    private void buildChips() {
        chipRow.removeAllViews();
        for (int i = 0; i < curCats.size(); i++) {
            final String[] cat = curCats.get(i);
            TextView chip = new TextView(this);
            chip.setText(cat[0]);
            chip.setTextSize(ReadTheme.SIZE_BUTTON);
            chip.setPadding(dp(this, 14), dp(this, 8), dp(this, 14), dp(this, 8));
            boolean sel = cat[0].equals(curCatName);
            if (sel) {
                chip.setTextColor(ReadTheme.ACCENT_TEXT);
                chip.setBackgroundDrawable(ReadUi.rounded(this, ReadTheme.ACCENT, ReadTheme.RADIUS_CHIP));
                chip.getPaint().setFakeBoldText(true);
            } else {
                chip.setTextColor(ReadTheme.TEXT);
                chip.setBackgroundDrawable(ReadUi.roundedStroke(this, ReadTheme.CARD, ReadTheme.BORDER, ReadTheme.RADIUS_CHIP));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, dp(this, 8), 0);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showBooks(cat[0], cat[1]);
                }
            });
            chipRow.addView(chip);
        }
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
