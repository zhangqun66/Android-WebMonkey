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
import java.util.List;

/**
 * ReadingSearchActivity：多书源并行搜索。每个启用的书源开一个线程搜，
 * 结果陆续回主线程追加；点一本进详情页。书源里用了 JS 规则的会单独
 * 在结果里提示“不支持 JS 规则”，不让它拖垮整页。
 *
 * 外观走 ReadTheme 浅色暖纸主题：顶部搜索框（可换关键词再搜）、结果按书源
 * 分组（分组头写书源名和条数）、卡片书行、失败只在小字里写一行。
 */
public class ReadingSearchActivity extends Activity {
    private String keyword = "";
    private List<Object> rows = new ArrayList<Object>();
    private List<String> diags = new ArrayList<String>();
    private SectionAdapter adapter;
    private ListView listView;
    private LinearLayout emptyView;
    private EditText etSearch;
    private TextView tvStatus;
    private TextView tvDiag;
    private int searchGen = 0;
    private int searchTotal = 0;
    private int[] searchDone = new int[]{0};
    private int bookCount = 0;
    private int sectionCount = 0;

    /** 分组列表：行要么是 String 分组头（书源名 · N 条），要么是 ReadBook。 */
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
            return rows.get(position) instanceof String ? 0 : 1;
        }
        @Override public boolean isEnabled(int position) {
            return rows.get(position) instanceof ReadBook;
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
            return ReadBookAdapter.buildCardRow(act, (ReadBook) o, convertView, parent, false);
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
                if (!(o instanceof ReadBook)) return;
                Intent in = new Intent(ReadingSearchActivity.this, ReadingDetailActivity.class);
                ReadBookHolder.putIntent(in, (ReadBook) o, 0);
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
        searchGen++;
        final int gen = searchGen;
        rows.clear();
        diags.clear();
        bookCount = 0;
        sectionCount = 0;
        searchDone[0] = 0;
        adapter.notifyDataSetChanged();
        emptyView.setVisibility(View.GONE);
        listView.setVisibility(View.VISIBLE);
        tvDiag.setVisibility(View.GONE);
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
        for (int i = 0; i < sources.size(); i++) {
            final ReadSource src = sources.get(i);
            if (!src.enabled) continue;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        final List<ReadBook> list = ReadEngine.search(src, key, 1);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (gen != searchGen) return;
                                if (!list.isEmpty()) {
                                    rows.add(src.name + "  ·  " + list.size() + " 条");
                                    for (int j = 0; j < list.size(); j++) {
                                        rows.add(list.get(j));
                                    }
                                    bookCount += list.size();
                                    sectionCount++;
                                } else {
                                    diags.add(src.name + "：0 条（可能是书源失效或规则不匹配）");
                                }
                                adapter.notifyDataSetChanged();
                                finishOne();
                            }
                        });
                    } catch (final Throwable t) {
                        SpiderLog.log("native reading search fail src=" + src.name + " err=" + t);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (gen != searchGen) return;
                                diags.add(src.name + "：失败（" + shortMsg(t) + "）");
                                finishOne();
                            }
                        });
                    }
                }
            }).start();
        }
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
