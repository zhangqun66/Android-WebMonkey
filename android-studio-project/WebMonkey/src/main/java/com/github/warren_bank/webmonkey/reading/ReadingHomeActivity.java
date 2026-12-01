package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.github.warren_bank.webmonkey.spider.SpiderLog;
import com.github.warren_bank.webmonkey.spider.SpiderTheme;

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
 */
public class ReadingHomeActivity extends Activity {
    private static final int REQ_TXT = 1001;
    private SpiderTheme theme;
    private ListView listView;
    private ReadBookAdapter adapter;
    private List<ReadBook> shelf = new ArrayList<ReadBook>();
    private EditText etSearch;

    private static int dp(Activity a, int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }

    private Button makeBtn(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(14);
        b.setTextColor(theme.text);
        b.setBackgroundDrawable(SpiderTheme.btnNormal(this, theme));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p.setMargins(dp(this, 4), 0, dp(this, 4), 0);
        b.setLayoutParams(p);
        return b;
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

        TextView title = new TextView(this);
        title.setText("阅读 · 书架");
        title.setTextSize(20);
        title.setTextColor(theme.text);
        root.addView(title);

        etSearch = new EditText(this);
        etSearch.setHint("点这里输入书名，再点“搜索”");
        etSearch.setTextColor(theme.text);
        etSearch.setHintTextColor(theme.textSub);
        etSearch.setFocusable(true);
        etSearch.setFocusableInTouchMode(true);
        etSearch.setInputType(InputType.TYPE_CLASS_TEXT);
        etSearch.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        etSearch.setMinHeight(dp(this, 48));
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
        etSearch.setBackgroundDrawable(SpiderTheme.roundedStroke(this, theme.inputBg, theme.border, 8));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sp.setMargins(0, dp(this, 10), 0, dp(this, 10));
        etSearch.setLayoutParams(sp);
        root.addView(etSearch);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button btnSearch = makeBtn("搜索");
        btnSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doSearch();
            }
        });
        Button btnSource = makeBtn("书源");
        btnSource.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(ReadingHomeActivity.this, ReadingSourceActivity.class));
            }
        });
        Button btnExplore = makeBtn("发现");
        btnExplore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(ReadingHomeActivity.this, ReadingExploreActivity.class));
            }
        });
        Button btnTxt = makeBtn("导入 TXT");
        btnTxt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent in = new Intent(Intent.ACTION_GET_CONTENT);
                in.setType("text/*");
                in.addCategory(Intent.CATEGORY_OPENABLE);
                try {
                    startActivityForResult(Intent.createChooser(in, "选择 TXT 小说"), REQ_TXT);
                } catch (Throwable t) {
                    Toast.makeText(ReadingHomeActivity.this, "没有可用的文件选择器", Toast.LENGTH_SHORT).show();
                }
            }
        });
        row.addView(btnSearch);
        row.addView(btnSource);
        row.addView(btnExplore);
        row.addView(btnTxt);
        root.addView(row);

        TextView hint = new TextView(this);
        hint.setText("书源为空时先点“书源”导入（Legado 格式 JSON，单个或数组都行）；\n本地 TXT 不用书源，直接导入就能读。");
        hint.setTextSize(13);
        hint.setTextColor(theme.textSub);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.setMargins(0, dp(this, 10), 0, dp(this, 10));
        hint.setLayoutParams(hp);
        root.addView(hint);

        listView = new ListView(this);
        adapter = new ReadBookAdapter(this, theme, shelf);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= shelf.size()) return;
                ReadBook book = shelf.get(position);
                Intent in = new Intent(ReadingHomeActivity.this, ReadBookActivity.class);
                ReadBookHolder.putIntent(in, book, ReadStore.loadProgressChapter(ReadingHomeActivity.this, book.bookUrl));
                startActivity(in);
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
                new AlertDialog.Builder(ReadingHomeActivity.this)
                        .setTitle(book.name)
                        .setItems(items, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                if (which == 0) {
                                    Intent in = new Intent(ReadingHomeActivity.this, ReadBookActivity.class);
                                    ReadBookHolder.putIntent(in, book, ReadStore.loadProgressChapter(ReadingHomeActivity.this, book.bookUrl));
                                    startActivity(in);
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
                        }).show();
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
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_TXT || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final android.net.Uri uri = data.getData();
        SpiderLog.log("native reading import txt start uri=" + uri);
        Toast.makeText(this, "正在导入 TXT，请稍等…", Toast.LENGTH_SHORT).show();
        // 大 TXT 不能在主线程读 + 分章，会 ANR 闪退重启；放后台线程做。
        new Thread(new Runnable() {
            @Override
            public void run() {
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
                    final ReadBook book = ReadLocalTxt.importText(ReadingHomeActivity.this, name, text);
                    if (book == null) {
                        SpiderLog.log("native reading import txt fail empty text");
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                Toast.makeText(ReadingHomeActivity.this, "导入失败：文件是空的", Toast.LENGTH_SHORT).show();
                            }
                        });
                        return;
                    }
                    ReadStore.addToShelf(ReadingHomeActivity.this, book);
                    SpiderLog.log("native reading import txt ok name=" + book.name + " chapters=" + book.chapters.size());
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            refreshShelf();
                            Toast.makeText(ReadingHomeActivity.this, "已导入：" + book.name + "（" + book.chapters.size() + " 章）", Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (final Throwable t) {
                    SpiderLog.log("native reading import txt fail err=" + t);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(ReadingHomeActivity.this, "导入失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }).start();
    }
}
