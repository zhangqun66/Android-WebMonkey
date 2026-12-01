package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.github.warren_bank.webmonkey.MainTabs;
import com.github.warren_bank.webmonkey.spider.SpiderLog;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * ReadingHomeActivity：轻量阅读模块的书架首页，菜单「阅读」进这里。
 * 布局全部代码建，不加 layout xml，和 Spider 的做法一致。
 * 功能：书架列表（点一本继续读）、搜索框（多书源并行搜，结果进搜索页）、
 * 书源管理、导入本地 TXT（按“第X章”分章，存到书架）。
 * 本地 TXT 不走 SAF，用 ACTION_GET_CONTENT 选文件，读完就存在
 * getFilesDir()/reading/ 下，书架里记文件名。
 *
 * 外观走 ReadTheme 浅色暖纸主题：暖纸底、卡片书行、主次按钮、空状态。
 */
public class ReadingHomeActivity extends Activity {
    private static final int REQ_TXT = 1001;
    private ListView listView;
    private ReadBookAdapter adapter;
    private List<ReadBook> shelf = new ArrayList<ReadBook>();
    private EditText etSearch;
    private TextView tvCount;
    private LinearLayout emptyView;

    private static int dp(Activity a, int v) {
        return ReadUi.dp(a, v);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ReadTheme.BG);
        int pad = dp(this, ReadTheme.PAD_PAGE);
        root.setPadding(pad, pad, pad, pad);

        // 顶部标签栏（浏览/影视/阅读），当前页是“阅读”
        root.addView(MainTabs.buildTabBar(this, MainTabs.TAB_READING,
                ReadTheme.CARD, ReadTheme.TEXT, ReadTheme.TEXT_SUB, ReadTheme.ACCENT, ReadTheme.BORDER));

        // 顶栏：标题 + 书架数量
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("书架");
        title.setTextSize(ReadTheme.SIZE_TITLE);
        title.setTextColor(ReadTheme.TEXT);
        title.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        title.setLayoutParams(titleLp);
        titleRow.addView(title);
        tvCount = new TextView(this);
        tvCount.setText("共 0 本");
        tvCount.setTextSize(ReadTheme.SIZE_SUB);
        tvCount.setTextColor(ReadTheme.TEXT_SUB);
        titleRow.addView(tvCount);
        root.addView(titleRow);

        // 搜索框：白底圆角 + 清除按钮
        LinearLayout searchBox = new LinearLayout(this);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setBackgroundDrawable(ReadUi.inputBackground(this));
        searchBox.setPadding(dp(this, 12), 0, dp(this, 4), 0);
        searchBox.setMinimumHeight(dp(this, 48));
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sbLp.setMargins(0, dp(this, ReadTheme.GAP_LARGE), 0, dp(this, ReadTheme.GAP_LARGE));
        searchBox.setLayoutParams(sbLp);
        etSearch = new EditText(this);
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
        tvClear.setPadding(dp(this, 8), dp(this, 4), dp(this, 8), dp(this, 4));
        tvClear.setVisibility(View.GONE);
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

        // 功能入口：搜索是主按钮，其余是次按钮
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button btnSearch = ReadUi.primaryButton(this, "搜索");
        btnSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doSearch();
            }
        });
        Button btnSource = ReadUi.secondaryButton(this, "书源");
        btnSource.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(ReadingHomeActivity.this, ReadingSourceActivity.class));
            }
        });
        Button btnExplore = ReadUi.secondaryButton(this, "发现");
        btnExplore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(ReadingHomeActivity.this, ReadingExploreActivity.class));
            }
        });
        Button btnTxt = ReadUi.secondaryButton(this, "导入 TXT");
        btnTxt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent in = new Intent(Intent.ACTION_GET_CONTENT);
                in.setType("text/*");
                in.addCategory(Intent.CATEGORY_OPENABLE);
                in.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try {
                    startActivityForResult(Intent.createChooser(in, "选择 TXT 小说（可多选）"), REQ_TXT);
                } catch (Throwable t) {
                    Toast.makeText(ReadingHomeActivity.this, "没有可用的文件选择器", Toast.LENGTH_SHORT).show();
                }
            }
        });
        LinearLayout.LayoutParams bpSearch = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bpSearch.setMargins(dp(this, 4), 0, dp(this, 4), 0);
        btnSearch.setLayoutParams(bpSearch);
        LinearLayout.LayoutParams bpSource = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bpSource.setMargins(dp(this, 4), 0, dp(this, 4), 0);
        btnSource.setLayoutParams(bpSource);
        LinearLayout.LayoutParams bpExplore = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bpExplore.setMargins(dp(this, 4), 0, dp(this, 4), 0);
        btnExplore.setLayoutParams(bpExplore);
        LinearLayout.LayoutParams bpTxt = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bpTxt.setMargins(dp(this, 4), 0, dp(this, 4), 0);
        btnTxt.setLayoutParams(bpTxt);
        row.addView(btnSearch);
        row.addView(btnSource);
        row.addView(btnExplore);
        row.addView(btnTxt);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.setMargins(0, 0, 0, dp(this, ReadTheme.GAP_LARGE));
        row.setLayoutParams(rowLp);
        root.addView(row);

        // 空状态：书架空时显示，代替原来常驻的那行提示
        emptyView = ReadUi.emptyView(this, "书架还是空的",
                "先点“书源”导入书源（Legado 格式 JSON），\n或点“导入 TXT”加本地小说");
        emptyView.setVisibility(View.GONE);
        root.addView(emptyView);

        listView = new ListView(this);
        adapter = new ReadBookAdapter(this, shelf);
        adapter.setShowProgress(true);
        listView.setAdapter(adapter);
        ReadUi.styleCardList(listView, this);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= shelf.size()) return;
                ReadBook book = shelf.get(position);
                ReadNovelSource.openReader(ReadingHomeActivity.this, book, ReadStore.loadProgressChapter(ReadingHomeActivity.this, book.bookUrl));
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, final int position, long id) {
                if (position < 0 || position >= shelf.size()) return true;
                final ReadBook book = shelf.get(position);
                final String[] items = book.local
                        ? new String[]{"继续阅读", "查看目录", "重新分章", "从书架移除"}
                        : new String[]{"继续阅读", "查看目录", "从书架移除"};
                ReadUi.showItemDialog(ReadingHomeActivity.this, book.name, items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            ReadNovelSource.openReader(ReadingHomeActivity.this, book, ReadStore.loadProgressChapter(ReadingHomeActivity.this, book.bookUrl));
                        } else if (which == 1) {
                            Intent in = new Intent(ReadingHomeActivity.this, ReadingDetailActivity.class);
                            ReadBookHolder.putIntent(in, book, 0);
                            startActivity(in);
                        } else if (book.local && which == 2) {
                            resplitBook(book);
                        } else {
                            ReadStore.removeFromShelf(ReadingHomeActivity.this, book.bookUrl);
                            refreshShelf();
                        }
                    }
                });
                return true;
            }
        });
        root.addView(listView, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        ReadUi.avoidStatusBar(this, root);
        setContentView(root);
    }

    /** 本地书重新分章：已在书架的旧书不用删了重导，直接按新规则重切目录。 */
    private void resplitBook(final ReadBook book) {
        Toast.makeText(this, "正在重新分章…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final java.util.List<ReadBook.ReadChapter> chapters = ReadLocalTxt.resplit(ReadingHomeActivity.this, book);
                    if (chapters == null || chapters.isEmpty()) throw new Exception("分章失败");
                    book.chapters = chapters;
                    ReadStore.addToShelf(ReadingHomeActivity.this, book);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            refreshShelf();
                            Toast.makeText(ReadingHomeActivity.this, "已重新分章：" + chapters.size() + " 章", Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (final Throwable t) {
                    com.github.warren_bank.webmonkey.spider.SpiderLog.log("native reading resplit fail book=" + book.name + " err=" + t);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(ReadingHomeActivity.this, "重新分章失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }).start();
    }

    private void doSearch() {
        String key = etSearch.getText().toString().trim();
        SpiderLog.log("native reading search start key=" + key);
        if (key.length() == 0) {
            Toast.makeText(this, "先在上面输入框里输入书名", Toast.LENGTH_SHORT).show();
            etSearch.requestFocus();
            return;
        }
        Intent in = new Intent(this, ReadingSearchActivity.class);
        in.putExtra("keyword", key);
        startActivity(in);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshShelf();
    }

    private void refreshShelf() {
        // 不能 shelf = loadShelf()：适配器拿的是原来那个 list 对象，重赋值就不同步了，
        // 只能清掉重填同一个 list。
        java.util.List<ReadBook> fresh = ReadStore.loadShelf(this);
        shelf.clear();
        shelf.addAll(fresh);
        adapter.notifyDataSetChanged();
        if (tvCount != null) tvCount.setText("共 " + shelf.size() + " 本");
        boolean empty = shelf.isEmpty();
        if (emptyView != null) emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (listView != null) listView.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_TXT || resultCode != RESULT_OK || data == null) return;
        // 多选：ClipData 里是多个文件；单选：getData() 只有一个。都收进一个 list 逐个导。
        final java.util.List<android.net.Uri> uris = new ArrayList<android.net.Uri>();
        if (data.getClipData() != null) {
            android.content.ClipData clip = data.getClipData();
            for (int i = 0; i < clip.getItemCount(); i++) {
                android.net.Uri u = clip.getItemAt(i).getUri();
                if (u != null) uris.add(u);
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        SpiderLog.log("native reading import txt start count=" + uris.size());
        Toast.makeText(this, "正在导入 " + uris.size() + " 个 TXT，请稍等…", Toast.LENGTH_SHORT).show();
        // 大 TXT 不能在主线程读 + 分章，会 ANR 闪退重启；放后台线程做。多个文件放一个线程里顺序导。
        new Thread(new Runnable() {
            @Override
            public void run() {
                int ok = 0;
                int fail = 0;
                StringBuilder names = new StringBuilder();
                for (int i = 0; i < uris.size(); i++) {
                    android.net.Uri uri = uris.get(i);
                    try {
                        InputStream in = getContentResolver().openInputStream(uri);
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int n;
                        long total = 0;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                            total += n;
                        }
                        in.close();
                        SpiderLog.log("native reading import txt read bytes=" + total);
                        String text = new String(out.toByteArray(), "UTF-8");
                        String name = "本地小说";
                        String path = uri.getLastPathSegment();
                        if (path != null && path.length() > 0) {
                            int slash = path.lastIndexOf('/');
                            name = slash >= 0 ? path.substring(slash + 1) : path;
                            if (name.endsWith(".txt")) name = name.substring(0, name.length() - 4);
                            try { name = java.net.URLDecoder.decode(name, "UTF-8"); } catch (Throwable ignored) {}
                        }
                        ReadBook book = ReadLocalTxt.importText(ReadingHomeActivity.this, name, text);
                        if (book == null) {
                            SpiderLog.log("native reading import txt fail empty text uri=" + uri);
                            fail++;
                            continue;
                        }
                        ReadStore.addToShelf(ReadingHomeActivity.this, book);
                        SpiderLog.log("native reading import txt ok name=" + book.name + " chapters=" + book.chapters.size());
                        ok++;
                        if (names.length() > 0) names.append("、");
                        names.append(book.name);
                    } catch (Throwable t) {
                        SpiderLog.log("native reading import txt fail uri=" + uri + " err=" + t);
                        fail++;
                    }
                }
                final int okCount = ok;
                final int failCount = fail;
                final String okNames = names.toString();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        refreshShelf();
                        if (okCount > 0 && failCount == 0) {
                            Toast.makeText(ReadingHomeActivity.this, "已导入 " + okCount + " 本：" + okNames, Toast.LENGTH_SHORT).show();
                        } else if (okCount > 0) {
                            Toast.makeText(ReadingHomeActivity.this, "已导入 " + okCount + " 本，" + failCount + " 本失败", Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(ReadingHomeActivity.this, "导入失败", Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        }).start();
    }
}
