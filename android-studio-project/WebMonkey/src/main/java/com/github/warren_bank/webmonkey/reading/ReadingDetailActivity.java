package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import java.util.ArrayList;
import java.util.List;

/**
 * ReadingDetailActivity：书详情 + 目录。进页先按书源的 ruleBookInfo
 * 补简介/目录地址，再按 ruleToc 拉目录；本地书直接用自带的章节。
 *
 * 外观走 ReadTheme 浅色暖纸主题：顶部一张卡片（封面 + 书名 + 作者 + 书源 +
 * 章数 + 简介，简介点一下展开），“开始阅读”是主按钮，目录是带分割线的
 * 清单，当前读到的章用主色高亮。
 */
public class ReadingDetailActivity extends Activity {
    private ReadBook book;
    private List<ReadBook.ReadChapter> chapters = new ArrayList<ReadBook.ReadChapter>();
    private List<String> labels = new ArrayList<String>();
    private ChapterAdapter adapter;
    private TextView tvAuthor;
    private TextView tvSource;
    private TextView tvCount;
    private TextView tvIntro;
    private TextView tvTocHeader;
    private ImageView ivCover;
    private boolean introExpanded = false;
    private int progressChapter = 0;

    private static int dp(Activity a, int v) {
        return ReadUi.dp(a, v);
    }

    /** 目录行：16sp 清单，当前读到的章用主色加粗高亮。 */
    private class ChapterAdapter extends ArrayAdapter<String> {
        ChapterAdapter() {
            super(ReadingDetailActivity.this, 0, labels);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView tv;
            if (convertView instanceof TextView) {
                tv = (TextView) convertView;
            } else {
                tv = new TextView(ReadingDetailActivity.this);
                tv.setTextSize(ReadTheme.SIZE_BOOK);
                tv.setPadding(dp(ReadingDetailActivity.this, 4), dp(ReadingDetailActivity.this, 12),
                        dp(ReadingDetailActivity.this, 4), dp(ReadingDetailActivity.this, 12));
            }
            tv.setText(getItem(position));
            if (position == progressChapter && progressChapter > 0) {
                tv.setTextColor(ReadTheme.ACCENT);
                tv.getPaint().setFakeBoldText(true);
            } else {
                tv.setTextColor(ReadTheme.TEXT);
                tv.getPaint().setFakeBoldText(false);
            }
            return tv;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);
        book = ReadBookHolder.fromIntent(this, getIntent());
        if (book == null) {
            finish();
            return;
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ReadTheme.BG);
        int pad = dp(this, ReadTheme.PAD_PAGE);
        root.setPadding(pad, pad, pad, pad);

        // 顶部卡片：书名 + 封面 + 作者/书源/章数 + 简介
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundDrawable(ReadUi.cardBackground(this));
        card.setPadding(dp(this, ReadTheme.PAD_CARD), dp(this, ReadTheme.PAD_CARD), dp(this, ReadTheme.PAD_CARD), dp(this, ReadTheme.PAD_CARD));
        TextView tvTitle = new TextView(this);
        tvTitle.setText(book.name);
        tvTitle.setTextSize(18);
        tvTitle.setTextColor(ReadTheme.TEXT);
        tvTitle.getPaint().setFakeBoldText(true);
        card.addView(tvTitle);
        LinearLayout coverRow = new LinearLayout(this);
        coverRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams coverRowLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        coverRowLp.setMargins(0, dp(this, ReadTheme.GAP_LARGE), 0, 0);
        coverRow.setLayoutParams(coverRowLp);
        ivCover = new ImageView(this);
        ivCover.setLayoutParams(new LinearLayout.LayoutParams(dp(this, 110), dp(this, 150)));
        ivCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        ivCover.setBackgroundDrawable(ReadUi.rounded(this, ReadTheme.COVER_PH, ReadTheme.RADIUS_COVER));
        ivCover.setClipToOutline(true);
        ivCover.setVisibility(View.GONE);
        coverRow.addView(ivCover);
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.setMargins(dp(this, ReadTheme.GAP_LARGE), 0, 0, 0);
        meta.setLayoutParams(metaLp);
        tvAuthor = new TextView(this);
        tvAuthor.setTextSize(14);
        tvAuthor.setTextColor(ReadTheme.TEXT);
        meta.addView(tvAuthor);
        tvSource = new TextView(this);
        tvSource.setTextSize(ReadTheme.SIZE_SUB);
        tvSource.setTextColor(ReadTheme.TEXT_SUB);
        LinearLayout.LayoutParams srcLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        srcLp.setMargins(0, dp(this, 4), 0, 0);
        tvSource.setLayoutParams(srcLp);
        meta.addView(tvSource);
        tvCount = new TextView(this);
        tvCount.setTextSize(ReadTheme.SIZE_SUB);
        tvCount.setTextColor(ReadTheme.TEXT_SUB);
        LinearLayout.LayoutParams cntLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cntLp.setMargins(0, dp(this, 4), 0, 0);
        tvCount.setLayoutParams(cntLp);
        meta.addView(tvCount);
        coverRow.addView(meta);
        card.addView(coverRow);
        tvIntro = new TextView(this);
        tvIntro.setTextSize(14);
        tvIntro.setTextColor(ReadTheme.TEXT);
        tvIntro.setMaxLines(3);
        tvIntro.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvIntro.setVisibility(View.GONE);
        tvIntro.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                introExpanded = !introExpanded;
                tvIntro.setMaxLines(introExpanded ? Integer.MAX_VALUE : 3);
                tvIntro.setEllipsize(introExpanded ? null : android.text.TextUtils.TruncateAt.END);
            }
        });
        LinearLayout.LayoutParams introLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        introLp.setMargins(0, dp(this, ReadTheme.GAP_LARGE), 0, 0);
        tvIntro.setLayoutParams(introLp);
        card.addView(tvIntro);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(0, 0, 0, dp(this, ReadTheme.GAP_LARGE));
        card.setLayoutParams(cardLp);
        root.addView(card);

        // 操作行：开始阅读是主按钮，其余是次按钮
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button btnRead = ReadUi.primaryButton(this, "开始阅读");
        btnRead.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openRead(0);
            }
        });
        Button btnShelf = ReadUi.secondaryButton(this, "加入书架");
        btnShelf.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ReadStore.addToShelf(ReadingDetailActivity.this, book);
                Toast.makeText(ReadingDetailActivity.this, "已加入书架", Toast.LENGTH_SHORT).show();
            }
        });
        Button btnRefresh = ReadUi.secondaryButton(this, "刷新目录");
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fetchToc();
            }
        });
        LinearLayout.LayoutParams bpRead = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bpRead.setMargins(dp(this, 4), 0, dp(this, 4), 0);
        btnRead.setLayoutParams(bpRead);
        LinearLayout.LayoutParams bpShelf = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bpShelf.setMargins(dp(this, 4), 0, dp(this, 4), 0);
        btnShelf.setLayoutParams(bpShelf);
        LinearLayout.LayoutParams bpRefresh = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bpRefresh.setMargins(dp(this, 4), 0, dp(this, 4), 0);
        btnRefresh.setLayoutParams(bpRefresh);
        row.addView(btnRead);
        row.addView(btnShelf);
        row.addView(btnRefresh);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.setMargins(0, 0, 0, dp(this, ReadTheme.GAP_LARGE));
        row.setLayoutParams(rowLp);
        root.addView(row);

        tvTocHeader = ReadUi.sectionHeader(this, "目录");
        LinearLayout.LayoutParams tocLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tocLp.setMargins(dp(this, 4), 0, 0, dp(this, 8));
        tvTocHeader.setLayoutParams(tocLp);
        root.addView(tvTocHeader);

        ListView listView = new ListView(this);
        adapter = new ChapterAdapter();
        listView.setAdapter(adapter);
        listView.setDivider(new ColorDrawable(ReadTheme.BORDER));
        listView.setDividerHeight(1);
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

    @Override
    protected void onResume() {
        super.onResume();
        // 从阅读器回来，当前章可能变了，刷新高亮。
        progressChapter = ReadStore.loadProgressChapter(this, book.bookUrl);
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    private void showInfo() {
        if (book.author != null && book.author.length() > 0) {
            tvAuthor.setText("作者：" + book.author);
            tvAuthor.setVisibility(View.VISIBLE);
        } else {
            tvAuthor.setVisibility(View.GONE);
        }
        if (book.sourceName != null && book.sourceName.length() > 0) {
            tvSource.setText("书源：" + book.sourceName);
            tvSource.setVisibility(View.VISIBLE);
        } else {
            tvSource.setVisibility(View.GONE);
        }
        if (book.coverUrl != null && book.coverUrl.length() > 0) {
            ivCover.setVisibility(View.VISIBLE);
            ReadCover.loadInto(ivCover, book.coverUrl);
        } else {
            ivCover.setVisibility(View.GONE);
            ivCover.setTag(null);
        }
        if (book.intro != null && book.intro.length() > 0) {
            tvIntro.setText(book.intro);
            tvIntro.setVisibility(View.VISIBLE);
        } else {
            tvIntro.setVisibility(View.GONE);
        }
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
                    final ReadBook detailed = ReadEngine.detail(src, book);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            book.intro = detailed.intro;
                            book.tocUrl = detailed.tocUrl;
                            if (detailed.coverUrl != null && detailed.coverUrl.length() > 0) book.coverUrl = detailed.coverUrl;
                            showInfo();
                        }
                    });
                    // fix50 流式拉目录：第一批到就显示，后面边抓边补；全部抓完存缓存。
                    // 回调在后台线程，改界面必须 runOnUiThread。
                    ReadEngine.tocStream(src, detailed, new ReadEngine.TocListener() {
                        @Override
                        public void onPage(final List<ReadBook.ReadChapter> batch, final int pageIndex) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    // 第一批到，清掉“正在拉目录…”占位。
                                    if (labels.size() == 1 && "正在拉目录…".equals(labels.get(0))) labels.clear();
                                    if (chapters == null) chapters = new ArrayList<ReadBook.ReadChapter>();
                                    for (int i = 0; i < batch.size(); i++) {
                                        chapters.add(batch.get(i));
                                        labels.add(batch.get(i).name);
                                    }
                                    book.chapters = chapters;
                                    if (tvTocHeader != null) tvTocHeader.setText("目录 · 共 " + chapters.size() + " 章");
                                    if (tvCount != null) tvCount.setText("共 " + chapters.size() + " 章");
                                    adapter.notifyDataSetChanged();
                                }
                            });
                        }

                        @Override
                        public void onDone(final List<ReadBook.ReadChapter> all) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    // 拉到 0 章别存，存了空缓存下次还得重拉，还占一次文件写。
                                    if (all != null && !all.isEmpty()) ReadStore.saveChapters(ReadingDetailActivity.this, book, all);
                                    chapters = all;
                                    book.chapters = all;
                                    showChapters();
                                }
                            });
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
        progressChapter = ReadStore.loadProgressChapter(this, book.bookUrl);
        if (tvCount != null) tvCount.setText("共 " + chapters.size() + " 章");
        if (tvTocHeader != null) tvTocHeader.setText("目录 · 共 " + chapters.size() + " 章");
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
