package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * ReadingSearchActivity：多书源并行搜索。每个启用的书源在有界线程池里搜，
 * 结果陆续回主线程跨源合并、按相关性排序后展示；点一本进详情页。书源里用了
 * JS 规则的会单独在结果里提示“不支持 JS 规则”，不让它拖垮整页。
 *
 * 合并与排序对齐 Legado SearchModel.mergeItems()：按 书名+作者 跨源合并
 * （多源结果合成一条并累积来源数），四档排序——书名/作者等于关键词 →
 * kind 含关键词 → 书名/作者包含关键词 → 其他（精确搜索时不收录其他档）；
 * 每档内按来源数倒序。单源内去重由引擎批在 search() 里做，这里只做跨源合并。
 *
 * 外观走 ReadTheme 浅色暖纸主题：顶部搜索框（可换关键词再搜）、结果是合并后
 * 的扁平列表（每行下标一行“来源：N 个源”）、失败只在小字里写一行。
 */
public class ReadingSearchActivity extends Activity {
    /** Legado SearchModel：单源搜索总超时 30 秒（withTimeout(30000L)）。 */
    private static final int SEARCH_TIMEOUT_MS = 30000;
    /** Legado SearchModel：有界线程池（min(threadCount, MAX_THREAD)），本批取 6。 */
    private static final int SEARCH_POOL_SIZE = 6;

    private String keyword = "";
    private String matchKey = "";
    private boolean preciseSearch = false;
    private List<Object> rows = new ArrayList<Object>();
    private List<ReadBook> allFound = new ArrayList<ReadBook>();
    private List<MergedBook> mergedBooks = new ArrayList<MergedBook>();
    private List<String> diags = new ArrayList<String>();
    private SectionAdapter adapter;
    private ListView listView;
    private LinearLayout emptyView;
    private EditText etSearch;
    private TextView tvStatus;
    private TextView tvDiag;
    private TextView tvPrecise;
    private int searchGen = 0;
    private int searchTotal = 0;
    private int[] searchDone = new int[]{0};
    private int bookCount = 0;
    private int sectionCount = 0;
    private ExecutorService searchPool;

    /** 跨源合并后的一条结果：代表书（首个来源的 ReadBook）+ 全部来源名。
     *  Legado 里叫 SearchBook.origins（addOrigin 累积）；这里只记来源名，
     *  详情页用代表书的 bookUrl/sourceUrl 打开，和 Legado 点主来源一致。 */
    static class MergedBook {
        ReadBook book;
        List<String> origins = new ArrayList<String>();
    }

    /**
     * 关键词预处理，对齐 Legado SearchModel.startSearch() 的 matchKey：
     * 剥掉 X: / X： 前缀，再剥掉 @... 后缀（取最后一个 @ 之前）。
     * 与 Legado 的一处放宽：Legado 只剥单字母前缀（第 2 个字符是 : 或 ： 时
     * 去掉前 2 字符）；本批按任务要求也剥 2 字符前缀（如 xx:斗罗 → 斗罗），
     * 即冒号在第 2 位时去前 2 字符、在第 3 位时去前 3 字符。注意这会把
     * “Re:从零开始”这类书名也剥掉前缀，属已知取舍。
     * 处理后的 matchKey 既发给书源搜索，也用于合并排序与精确过滤。
     */
    static String preprocessKeyword(String key) {
        if (key == null) return "";
        String s = key.trim();
        if (s.length() >= 2 && (s.charAt(1) == ':' || s.charAt(1) == '：')) {
            s = s.substring(2);
        } else if (s.length() >= 3 && (s.charAt(2) == ':' || s.charAt(2) == '：')) {
            s = s.substring(3);
        }
        int at = s.lastIndexOf('@');
        if (at > 0) s = s.substring(0, at);
        return s.trim();
    }

    /**
     * 书名规范化，对齐 Legado BookHelp.formatBookName() 的轻量版：
     * 去《》、去首尾空白、去掉书名尾巴的“ 作者xxx”/“ X 著”。
     * 与详情共用（详情页用不到时只搜索侧用）；引擎批未在别处实现，故放这里。
     */
    static String formatBookName(String name) {
        if (name == null) return "";
        String s = name.trim();
        s = s.replace("《", "").replace("》", "");
        s = s.replaceAll("\\s+作\\s*者.*$", "").replaceAll("\\s+\\S+\\s+著$", "");
        return s.trim();
    }

    /**
     * 作者规范化，对齐 Legado BookHelp.formatBookAuthor() 的轻量版：
     * 去“作者：”/“作者 ”前缀、去尾巴的“ 著”、去首尾空白。
     */
    static String formatBookAuthor(String author) {
        if (author == null) return "";
        String s = author.trim();
        s = s.replaceAll("^\\s*作\\s*者[:：\\s]+", "").replaceAll("\\s+著$", "");
        return s.trim();
    }

    /** 每档内按来源数倒序（Legado mergeItems 里 equal/tags/contains 三档同款；
     *  other 档 Legado 不排序，本批统一按来源数排）。稳定排序，同来源数时
     *  保持首次出现的顺序。 */
    private static void sortByOriginsDesc(List<MergedBook> list) {
        Collections.sort(list, new Comparator<MergedBook>() {
            @Override
            public int compare(MergedBook a, MergedBook b) {
                return b.origins.size() - a.origins.size();
            }
        });
    }

    /**
     * 跨源合并 + 四档排序，对齐 Legado SearchModel.mergeItems()：
     * 先按 规范化后的书名+作者 合并（同一本书多源合成一条，累积来源），
     * 再分四档——书名/作者等于关键词 → kind 含关键词（kind 为空时该档跳过）
     * → 书名/作者包含关键词 → 其他（精确搜索时不收录）；每档内按来源数倒序。
     * 注意 kind 由引擎批在 search() 里补读（ReadBook.kind），这里只读它。
     * 入参 books 会被就地规范化书名/作者（显示与合并共用同一份规范化结果）。
     */
    static List<MergedBook> mergeAndSort(List<ReadBook> books, String matchKey, boolean precise) {
        String key = matchKey == null ? "" : matchKey;
        Map<String, MergedBook> map = new LinkedHashMap<String, MergedBook>();
        if (books != null) {
            for (int i = 0; i < books.size(); i++) {
                ReadBook b = books.get(i);
                if (b == null) continue;
                b.name = formatBookName(b.name);
                b.author = formatBookAuthor(b.author);
                if (b.name.length() == 0) continue;
                String mergeKey = b.name + "\n" + b.author;
                MergedBook mb = map.get(mergeKey);
                if (mb == null) {
                    mb = new MergedBook();
                    mb.book = b;
                    map.put(mergeKey, mb);
                }
                String origin = (b.sourceName != null && b.sourceName.length() > 0)
                        ? b.sourceName : b.sourceUrl;
                if (origin == null) origin = "";
                if (origin.length() > 0 && !mb.origins.contains(origin)) mb.origins.add(origin);
            }
        }
        List<MergedBook> equal = new ArrayList<MergedBook>();
        List<MergedBook> tags = new ArrayList<MergedBook>();
        List<MergedBook> contains = new ArrayList<MergedBook>();
        List<MergedBook> other = new ArrayList<MergedBook>();
        for (MergedBook mb : map.values()) {
            ReadBook b = mb.book;
            String kind = b.kind == null ? "" : b.kind;
            if (key.length() > 0 && (b.name.equals(key) || b.author.equals(key))) {
                equal.add(mb);
            } else if (key.length() > 0 && kind.length() > 0 && kind.contains(key)) {
                tags.add(mb);
            } else if (key.length() > 0 && (b.name.contains(key) || b.author.contains(key))) {
                contains.add(mb);
            } else if (!precise) {
                other.add(mb);
            }
            // 精确搜索（Legado precisionSearch）：只留书名/作者/kind 含关键词的，
            // 即上面三档；other 档直接丢弃。
        }
        sortByOriginsDesc(equal);
        sortByOriginsDesc(tags);
        sortByOriginsDesc(contains);
        sortByOriginsDesc(other);
        List<MergedBook> out = new ArrayList<MergedBook>();
        out.addAll(equal);
        out.addAll(tags);
        out.addAll(contains);
        out.addAll(other);
        return out;
    }

    /** 合并后的扁平列表：行要么是 String 分组头（保留类型，当前不再按源分组），
     *  要么是 MergedBook（代表书 + 来源数）。 */
    private static class SectionAdapter extends BaseAdapter {
        private final Activity act;
        private final List<Object> rows;

        SectionAdapter(Activity act, List<Object> rows) {
            this.act = act;
            this.rows = rows;
        }

        @Override public int getCount() { return rows == null ? 0 : rows.size(); }
        @Override public Object getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int position) {
            return rows.get(position) instanceof MergedBook ? 1 : 0;
        }
        @Override public boolean isEnabled(int position) {
            return rows.get(position) instanceof MergedBook;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Object o = rows.get(position);
            if (o instanceof String) {
                TextView tv;
                if (convertView instanceof TextView) {
                    tv = (TextView) convertView;
                } else {
                    tv = ReadUi.sectionHeader(act, "");
                    tv.setPadding(ReadUi.dp(act, 4), ReadUi.dp(act, 12), ReadUi.dp(act, 4), ReadUi.dp(act, 4));
                }
                tv.setText((String) o);
                return tv;
            }
            // 合并行：原有卡片行不动，下面加一行小字“来源：N 个源”
            // （最小改动：不改 ReadBookAdapter 的行布局，只在外层包一层）。
            MergedBook mb = (MergedBook) o;
            LinearLayout wrap;
            TextView tvCount;
            View cardView;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof TextView) {
                wrap = (LinearLayout) convertView;
                tvCount = (TextView) wrap.getTag();
                cardView = wrap.getChildAt(0);
            } else {
                wrap = new LinearLayout(act);
                wrap.setOrientation(LinearLayout.VERTICAL);
                tvCount = new TextView(act);
                tvCount.setTextSize(ReadTheme.SIZE_HINT);
                tvCount.setTextColor(ReadTheme.TEXT_SUB);
                tvCount.setPadding(ReadUi.dp(act, 4), ReadUi.dp(act, 2), ReadUi.dp(act, 4), ReadUi.dp(act, 6));
                wrap.addView(tvCount);
                wrap.setTag(tvCount);
                cardView = null;
            }
            View card = ReadBookAdapter.buildCardRow(act, mb.book, cardView, parent, false);
            if (card != cardView) {
                if (cardView != null) wrap.removeViewAt(0);
                wrap.addView(card, 0);
            }
            tvCount.setText("来源：" + mb.origins.size() + " 个源");
            return wrap;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);
        String k = getIntent().getStringExtra("keyword");
        keyword = k == null ? "" : k;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ReadTheme.BG);
        int pad = Math.round(ReadTheme.PAD_PAGE * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        // 顶部搜索框：可换关键词再搜，不用回书架
        LinearLayout searchBox = new LinearLayout(this);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setBackgroundDrawable(ReadUi.inputBackground(this));
        searchBox.setPadding(ReadUi.dp(this, 12), 0, ReadUi.dp(this, 4), 0);
        searchBox.setMinimumHeight(ReadUi.dp(this, 48));
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sbLp.setMargins(0, 0, 0, ReadUi.dp(this, ReadTheme.GAP));
        searchBox.setLayoutParams(sbLp);
        etSearch = new EditText(this);
        etSearch.setText(keyword);
        etSearch.setHint("搜书名、作者…");
        etSearch.setTextColor(ReadTheme.TEXT);
        etSearch.setHintTextColor(ReadTheme.TEXT_SUB);
        etSearch.setTextSize(ReadTheme.SIZE_BOOK);
        etSearch.setBackground(null);
        etSearch.setFocusable(true);
        etSearch.setFocusableInTouchMode(true);
        etSearch.setInputType(InputType.TYPE_CLASS_TEXT);
        etSearch.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        etSearch.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                    doSearch();
                    return true;
                }
                return false;
            }
        });
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        etSearch.setLayoutParams(etLp);
        searchBox.addView(etSearch);
        // 精确开关（Legado precisionSearch，默认关，保持现状行为）：
        // 搜索框旁的小开关，点一下切换，开时只留书名/作者/kind 含关键词的。
        tvPrecise = new TextView(this);
        tvPrecise.setText("精确");
        tvPrecise.setTextSize(ReadTheme.SIZE_SUB);
        tvPrecise.setPadding(ReadUi.dp(this, 8), ReadUi.dp(this, 4), ReadUi.dp(this, 4), ReadUi.dp(this, 4));
        refreshPreciseToggle();
        tvPrecise.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                preciseSearch = !preciseSearch;
                refreshPreciseToggle();
                if (keyword.length() > 0) searchAll(keyword);
            }
        });
        searchBox.addView(tvPrecise);
        final TextView tvClear = new TextView(this);
        tvClear.setText("×");
        tvClear.setTextSize(20);
        tvClear.setTextColor(ReadTheme.TEXT_SUB);
        tvClear.setPadding(ReadUi.dp(this, 8), ReadUi.dp(this, 4), ReadUi.dp(this, 8), ReadUi.dp(this, 4));
        tvClear.setVisibility(keyword.length() > 0 ? View.VISIBLE : View.GONE);
        tvClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                etSearch.setText("");
            }
        });
        searchBox.addView(tvClear);
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                tvClear.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
            }
        });
        root.addView(searchBox);

        tvStatus = new TextView(this);
        tvStatus.setText("正在搜索…");
        tvStatus.setTextSize(ReadTheme.SIZE_SUB);
        tvStatus.setTextColor(ReadTheme.TEXT_SUB);
        root.addView(tvStatus);
        tvDiag = new TextView(this);
        tvDiag.setTextColor(ReadTheme.TEXT_SUB);
        tvDiag.setTextSize(ReadTheme.SIZE_HINT);
        tvDiag.setVisibility(View.GONE);
        root.addView(tvDiag);

        emptyView = ReadUi.emptyView(this, "没搜到相关书籍", "换个关键词试试，或检查书源是否可用");
        emptyView.setVisibility(View.GONE);
        root.addView(emptyView);

        listView = new ListView(this);
        adapter = new SectionAdapter(this, rows);
        listView.setAdapter(adapter);
        ReadUi.styleCardList(listView, this);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= rows.size()) return;
                Object o = rows.get(position);
                if (!(o instanceof MergedBook)) return;
                Intent in = new Intent(ReadingSearchActivity.this, ReadingDetailActivity.class);
                ReadBookHolder.putIntent(in, ((MergedBook) o).book, 0);
                startActivity(in);
            }
        });
        root.addView(listView, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        ReadUi.avoidStatusBar(this, root);
        setContentView(root);
        if (keyword.length() > 0) {
            searchAll(keyword);
        } else {
            tvStatus.setText("在上面输入书名搜索");
        }
    }

    @Override
    protected void onDestroy() {
        searchGen++;
        if (searchPool != null) searchPool.shutdownNow();
        super.onDestroy();
    }

    private void refreshPreciseToggle() {
        if (tvPrecise == null) return;
        if (preciseSearch) {
            tvPrecise.setTextColor(ReadTheme.ACCENT);
            tvPrecise.getPaint().setFakeBoldText(true);
        } else {
            tvPrecise.setTextColor(ReadTheme.TEXT_SUB);
            tvPrecise.getPaint().setFakeBoldText(false);
        }
    }

    private void doSearch() {
        String key = etSearch.getText().toString().trim();
        if (key.length() == 0) {
            Toast.makeText(this, "先输入书名", Toast.LENGTH_SHORT).show();
            etSearch.requestFocus();
            return;
        }
        keyword = key;
        searchAll(key);
    }

    private void searchAll(final String key) {
        searchAll(key, 1);
    }

    /**
     * 多源并行搜索：有界线程池（6 线程）+ 每个源 30 秒总超时，对齐 Legado
     * SearchModel（mapParallelSafe + withTimeout(30000L)）。超时后该源记失败、
     * 其他源继续。无暂停/恢复（Legado 有，本批不做）。
     * 翻页参数已透传到 ReadEngine.search(src, key, page)；“加载更多”按钮本批
     * 先不加（page 恒为 1），后续接 UI 时直接调 searchAll(keyword, page)。
     */
    private void searchAll(final String rawKey, final int page) {
        searchGen++;
        final int gen = searchGen;
        if (searchPool != null) searchPool.shutdownNow();
        rows.clear();
        allFound.clear();
        mergedBooks.clear();
        diags.clear();
        bookCount = 0;
        sectionCount = 0;
        searchDone[0] = 0;
        adapter.notifyDataSetChanged();
        emptyView.setVisibility(View.GONE);
        listView.setVisibility(View.VISIBLE);
        tvDiag.setVisibility(View.GONE);
        keyword = rawKey == null ? "" : rawKey;
        matchKey = preprocessKeyword(keyword);
        if (matchKey.length() == 0) {
            tvStatus.setText("先输入书名");
            return;
        }
        final String key = matchKey;
        final boolean precise = preciseSearch;
        final List<ReadSource> sources = ReadStore.loadSources(this);
        if (sources.isEmpty()) {
            tvStatus.setText("还没有书源：回书架点“书源”导入");
            return;
        }
        int enabled = 0;
        for (int i = 0; i < sources.size(); i++) if (sources.get(i).enabled) enabled++;
        if (enabled == 0) {
            tvStatus.setText("书源都关了：去书源里启用一个");
            return;
        }
        searchTotal = enabled;
        tvStatus.setText("正在搜索…（0/" + searchTotal + " 个书源）");
        final ExecutorService pool = Executors.newFixedThreadPool(SEARCH_POOL_SIZE);
        searchPool = pool;
        final ExecutorCompletionService<List<ReadBook>> cs =
                new ExecutorCompletionService<List<ReadBook>>(pool);
        final long startMs = System.currentTimeMillis();
        final Map<Future<List<ReadBook>>, ReadSource> pending =
                new LinkedHashMap<Future<List<ReadBook>>, ReadSource>();
        for (int i = 0; i < sources.size(); i++) {
            final ReadSource src = sources.get(i);
            if (!src.enabled) continue;
            Future<List<ReadBook>> f = cs.submit(new Callable<List<ReadBook>>() {
                @Override
                public List<ReadBook> call() throws Exception {
                    return ReadEngine.search(src, key, page);
                }
            });
            pending.put(f, src);
        }
        // 收集线程：按完成顺序收结果；每个源自提交起 30 秒未完成即取消并记超时失败。
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    while (!pending.isEmpty()) {
                        if (gen != searchGen) return;
                        long now = System.currentTimeMillis();
                        long nearest = Long.MAX_VALUE;
                        for (Future<List<ReadBook>> f : pending.keySet()) {
                            long deadline = startMs + SEARCH_TIMEOUT_MS;
                            if (deadline < nearest) nearest = deadline;
                        }
                        long wait = nearest - now;
                        Future<List<ReadBook>> done =
                                wait <= 0 ? cs.poll() : cs.poll(wait, TimeUnit.MILLISECONDS);
                        if (done == null) {
                            // 有源超时：取消它并记失败，其他源继续
                            now = System.currentTimeMillis();
                            List<Future<List<ReadBook>>> expired =
                                    new ArrayList<Future<List<ReadBook>>>();
                            for (Map.Entry<Future<List<ReadBook>>, ReadSource> e : pending.entrySet()) {
                                if (startMs + SEARCH_TIMEOUT_MS <= now) expired.add(e.getKey());
                            }
                            for (int i = 0; i < expired.size(); i++) {
                                Future<List<ReadBook>> f = expired.get(i);
                                ReadSource src = pending.get(f);
                                if (f.cancel(true)) {
                                    pending.remove(f);
                                    postSourceTimeout(src, gen);
                                }
                            }
                            continue;
                        }
                        final ReadSource src = pending.remove(done);
                        if (src == null) continue;
                        try {
                            final List<ReadBook> list = done.get();
                            postSourceResult(src, list, gen, precise);
                        } catch (ExecutionException e) {
                            Throwable cause = e.getCause() == null ? e : e.getCause();
                            SpiderLog.log("native reading search fail src=" + src.name + " err=" + cause);
                            postSourceError(src, cause, gen);
                        }
                    }
                } catch (InterruptedException ignored) {
                } finally {
                    pool.shutdown();
                }
            }
        }).start();
    }

    /** 一个源出结果：合并进已收到的全部结果、重排、刷新列表。 */
    private void postSourceResult(final ReadSource src, final List<ReadBook> list,
                                  final int gen, final boolean precise) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (gen != searchGen) return;
                if (list == null || list.isEmpty()) {
                    diags.add(src.name + "：0 条（可能是书源失效或规则不匹配）");
                } else {
                    allFound.addAll(list);
                    mergedBooks = mergeAndSort(allFound, matchKey, precise);
                    sectionCount++;
                    rebuildRows();
                    bookCount = mergedBooks.size();
                }
                adapter.notifyDataSetChanged();
                finishOne();
            }
        });
    }

    /** 一个源失败：保留原有“失败（原因）”诊断行为，其他源继续。 */
    private void postSourceError(final ReadSource src, final Throwable t, final int gen) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (gen != searchGen) return;
                diags.add(src.name + "：失败（" + shortMsg(t) + "）");
                finishOne();
            }
        });
    }

    /** 一个源 30 秒超时：按失败记，其他源继续。 */
    private void postSourceTimeout(final ReadSource src, final int gen) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (gen != searchGen) return;
                diags.add(src.name + "：失败（30 秒超时）");
                finishOne();
            }
        });
    }

    /** 按合并排序结果重建扁平列表行（不再按源分组）。 */
    private void rebuildRows() {
        rows.clear();
        for (int i = 0; i < mergedBooks.size(); i++) rows.add(mergedBooks.get(i));
    }

    private void finishOne() {
        searchDone[0]++;
        if (!diags.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < diags.size(); i++) {
                if (i > 0) sb.append("\n");
                sb.append(diags.get(i));
            }
            tvDiag.setText(sb.toString());
            tvDiag.setVisibility(View.VISIBLE);
        } else {
            tvDiag.setVisibility(View.GONE);
        }
        if (searchDone[0] >= searchTotal) {
            if (rows.isEmpty()) {
                tvStatus.setText("没搜到");
                emptyView.setVisibility(View.VISIBLE);
                listView.setVisibility(View.GONE);
            } else {
                tvStatus.setText("共 " + bookCount + " 条结果  ·  来自 " + sectionCount + " 个书源");
            }
        } else {
            tvStatus.setText("正在搜索…（" + searchDone[0] + "/" + searchTotal + " 个书源）");
        }
    }

    private static String shortMsg(Throwable t) {
        String m = t == null ? "" : String.valueOf(t.getMessage());
        if (m == null) m = "";
        return m.length() > 40 ? m.substring(0, 40) : m;
    }
}
