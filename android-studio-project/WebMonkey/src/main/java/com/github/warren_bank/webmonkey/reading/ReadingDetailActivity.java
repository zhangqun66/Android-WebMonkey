package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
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
 * ReadingDetailActivity：书详情 + 目录。进页先按书源的 ruleBookInfo
 * 补简介/目录地址，再按 ruleToc 拉目录；本地书直接用自带的章节。
 */
public class ReadingDetailActivity extends Activity {
    private ReadBook book;
    private List<ReadBook.ReadChapter> chapters = new ArrayList<ReadBook.ReadChapter>();
    private List<String> labels = new ArrayList<String>();
    private ArrayAdapter<String> adapter;
    private TextView tvInfo;
    private Button btnRead;
    private Button btnShelf;
    private Button btnRefresh;

    private static int dp(Activity a, int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        book = ReadBookHolder.fromIntent(this, getIntent());
        if (book == null) {
            finish();
            return;
        }
        final SpiderTheme theme = SpiderTheme.load(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.bg);
        int pad = dp(this, 12);
        root.setPadding(pad, pad, pad, pad);
        TextView title = new TextView(this);
        title.setText(book.name);
        title.setTextSize(20);
        title.setTextColor(theme.text);
        root.addView(title);
        if (book.coverUrl != null && book.coverUrl.length() > 0) {
            android.widget.ImageView ivCover = new android.widget.ImageView(this);
            ivCover.setLayoutParams(new LinearLayout.LayoutParams(dp(this, 96), dp(this, 128)));
            ivCover.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            ReadCover.loadInto(ivCover, book.coverUrl);
            root.addView(ivCover);
        }
        tvInfo = new TextView(this);
        tvInfo.setTextColor(theme.textSub);
        tvInfo.setTextSize(14);
        root.addView(tvInfo);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        btnRead = new Button(this);
        btnRead.setText("开始阅读");
        btnRead.setTextColor(theme.text);
        btnRead.setBackgroundDrawable(SpiderTheme.btnPrimary(this, theme));
        btnRead.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        btnRead.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openRead(0);
            }
        });
        btnShelf = new Button(this);
        btnShelf.setText("加入书架");
        btnShelf.setTextColor(theme.text);
        btnShelf.setBackgroundDrawable(SpiderTheme.btnNormal(this, theme));
        btnShelf.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        btnShelf.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ReadStore.addToShelf(ReadingDetailActivity.this, book);
                Toast.makeText(ReadingDetailActivity.this, "已加入书架", Toast.LENGTH_SHORT).show();
            }
        });
        btnRefresh = new Button(this);
        btnRefresh.setText("刷新目录");
        btnRefresh.setTextColor(theme.text);
        btnRefresh.setBackgroundDrawable(SpiderTheme.btnNormal(this, theme));
        btnRefresh.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fetchToc();
            }
        });
        row.addView(btnRead);
        row.addView(btnShelf);
        row.addView(btnRefresh);
        root.addView(row);
        ListView listView = new ListView(this);
        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                openRead(position);
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                openOldRead(position);
                return true;
            }
        });
        root.addView(listView, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        ReadUi.avoidStatusBar(this, root);
        setContentView(root);
        showInfo();
        loadToc();
    }

    private void showInfo() {
        StringBuilder sb = new StringBuilder();
        if (book.author != null && book.author.length() > 0) sb.append("作者：").append(book.author).append("\n");
        if (book.sourceName != null && book.sourceName.length() > 0) sb.append("书源：").append(book.sourceName).append("\n");
        if (book.intro != null && book.intro.length() > 0) sb.append("\n").append(book.intro);
        tvInfo.setText(sb.toString());
    }

    private void openRead(int chapter) {
        if (chapters != null && !chapters.isEmpty()) book.chapters = chapters;
        ReadNovelSource.openReader(this, book, chapter);
    }

    /** 旧版阅读器（长按章节进）：新版出问题时的退路。 */
    private void openOldRead(int chapter) {
        if (chapters != null && !chapters.isEmpty()) book.chapters = chapters;
        Toast.makeText(this, "旧版阅读器", Toast.LENGTH_SHORT).show();
        Intent in = new Intent(this, ReadBookActivity.class);
        ReadBookHolder.putIntent(in, book, 0);
        in.putExtra("chapter", chapter);
        startActivity(in);
    }

    private void loadToc() {
        if (book.local) {
            // 旧导入的本地书可能只有 1 章（整本当一章）：打开目录时自动按新规则重切，
            // 不用删了重导；短书重切后还是 1 章，不会变多。
            if (book.chapters == null || book.chapters.size() <= 1) {
                labels.clear();
                labels.add("正在重新分章…");
                adapter.notifyDataSetChanged();
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final java.util.List<ReadBook.ReadChapter> chapters2 = ReadLocalTxt.resplit(ReadingDetailActivity.this, book);
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (chapters2 != null && !chapters2.isEmpty()) {
                                        book.chapters = chapters2;
                                        ReadStore.addToShelf(ReadingDetailActivity.this, book);
                                    }
                                    chapters = book.chapters;
                                    showChapters();
                                }
                            });
                        } catch (final Throwable t) {
                            SpiderLog.log("native reading detail resplit fail book=" + book.name + " err=" + t);
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    chapters = book.chapters;
                                    showChapters();
                                }
                            });
                        }
                    }
                }).start();
                return;
            }
            chapters = book.chapters;
            showChapters();
            return;
        }
        // 目录先用缓存（有就直接显示，不用每次进书都联网重拉）；没有缓存才联网拉，拉完存起来。
        // 书更新了新章节，点“刷新目录”重新拉。
        java.util.List<ReadBook.ReadChapter> cached = ReadStore.loadChapters(this, book);
        if (cached != null && !cached.isEmpty()) {
            chapters = cached;
            book.chapters = cached;
            showChapters();
            return;
        }
        fetchToc();
    }

    private void fetchToc() {
        labels.clear();
        labels.add("正在拉目录…");
        adapter.notifyDataSetChanged();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ReadSource src = findSource(book.sourceUrl);
                    if (src == null) throw new Exception("找不到该书的书源");
                    ReadBook detailed = ReadEngine.detail(src, book);
                    final List<ReadBook.ReadChapter> toc = ReadEngine.toc(src, detailed);
                    // 拉到 0 章别存，存了空缓存下次还得重拉，还占一次文件写。
                    if (toc != null && !toc.isEmpty()) ReadStore.saveChapters(ReadingDetailActivity.this, book, toc);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            book.intro = detailed.intro;
                            book.tocUrl = detailed.tocUrl;
                            if (detailed.coverUrl != null && detailed.coverUrl.length() > 0) book.coverUrl = detailed.coverUrl;
                            showInfo();
                            chapters = toc;
                            book.chapters = toc;
                            showChapters();
                        }
                    });
                } catch (final Throwable t) {
                    SpiderLog.log("native reading toc fail book=" + book.name + " err=" + t);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            labels.clear();
                            labels.add("目录拉取失败：" + t.getMessage());
                            adapter.notifyDataSetChanged();
                            Toast.makeText(ReadingDetailActivity.this, "目录失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }).start();
    }

    private void showChapters() {
        labels.clear();
        for (int i = 0; i < chapters.size(); i++) labels.add(chapters.get(i).name);
        if (labels.isEmpty()) labels.add("没有目录");
        adapter.notifyDataSetChanged();
    }

    private ReadSource findSource(String url) {
        List<ReadSource> list = ReadStore.loadSources(this);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).url.equals(url)) return list.get(i);
        }
        return null;
    }
}
