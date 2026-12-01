package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.github.warren_bank.webmonkey.spider.SpiderLog;
import com.github.warren_bank.webmonkey.spider.SpiderTheme;

/**
 * ReadBookActivity：阅读页。ScrollView + TextView 滚动阅读（v1 不做
 * 仿真翻页），上一章 / 下一章 / 目录 / 字号 +/- 四个操作都在顶部。
 * 每次换章都把进度（章节下标）存进 ReadStore，书架里点书能继续读。
 * 本地 TXT 章节直接按偏移读文件；在线章节走书源的 ruleContent。
 */
public class ReadBookActivity extends Activity {
    private ReadBook book;
    private int chapterIndex = 0;
    private TextView tvTitle;
    private TextView tvContent;
    private ScrollView scrollView;
    private float fontSp = 18f;

    private static int dp(Activity a, int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        book = (ReadBook) getIntent().getSerializableExtra("book");
        chapterIndex = getIntent().getIntExtra("chapter", 0);
        if (book == null) {
            finish();
            return;
        }
        fontSp = ReadStore.loadFontSizeSp(this);
        final SpiderTheme theme = SpiderTheme.load(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.bg);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(this, 8), dp(this, 8), dp(this, 8), dp(this, 8));
        Button btnPrev = makeBarBtn(theme, "上一章");
        btnPrev.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (chapterIndex > 0) loadChapter(chapterIndex - 1);
                else Toast.makeText(ReadBookActivity.this, "已经是第一章", Toast.LENGTH_SHORT).show();
            }
        });
        Button btnNext = makeBarBtn(theme, "下一章");
        btnNext.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (book.chapters != null && chapterIndex + 1 < book.chapters.size()) loadChapter(chapterIndex + 1);
                else Toast.makeText(ReadBookActivity.this, "已经是最后一章", Toast.LENGTH_SHORT).show();
            }
        });
        Button btnToc = makeBarBtn(theme, "目录");
        btnToc.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent in = new Intent(ReadBookActivity.this, ReadingDetailActivity.class);
                in.putExtra("book", book);
                startActivity(in);
            }
        });
        Button btnFontMinus = makeBarBtn(theme, "A-");
        btnFontMinus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fontSp = Math.max(12f, fontSp - 1f);
                applyFont();
            }
        });
        Button btnFontPlus = makeBarBtn(theme, "A+");
        btnFontPlus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fontSp = Math.min(28f, fontSp + 1f);
                applyFont();
            }
        });
        bar.addView(btnPrev);
        bar.addView(btnNext);
        bar.addView(btnToc);
        bar.addView(btnFontMinus);
        bar.addView(btnFontPlus);
        root.addView(bar);
        tvTitle = new TextView(this);
        tvTitle.setTextSize(18);
        tvTitle.setTextColor(theme.text);
        tvTitle.setPadding(dp(this, 12), dp(this, 4), dp(this, 12), dp(this, 4));
        root.addView(tvTitle);
        scrollView = new ScrollView(this);
        tvContent = new TextView(this);
        tvContent.setTextColor(theme.text);
        tvContent.setPadding(dp(this, 12), dp(this, 4), dp(this, 12), dp(this, 16));
        tvContent.setLineSpacing(0, 1.5f);
        applyFont();
        scrollView.addView(tvContent);
        root.addView(scrollView, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        ReadUi.avoidStatusBar(this, root);
        setContentView(root);
        loadChapter(chapterIndex);
    }

    private Button makeBarBtn(SpiderTheme theme, String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(13);
        b.setTextColor(theme.text);
        b.setBackgroundDrawable(SpiderTheme.btnNormal(this, theme));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p.setMargins(dp(this, 2), 0, dp(this, 2), 0);
        b.setLayoutParams(p);
        return b;
    }

    private void applyFont() {
        if (tvContent != null) tvContent.setTextSize(fontSp);
        ReadStore.saveFontSizeSp(this, fontSp);
    }

    private void loadChapter(final int index) {
        if (book.chapters == null || index < 0 || index >= book.chapters.size()) {
            Toast.makeText(this, "没有这一章", Toast.LENGTH_SHORT).show();
            return;
        }
        chapterIndex = index;
        final ReadBook.ReadChapter chapter = book.chapters.get(index);
        tvTitle.setText(chapter.name);
        tvContent.setText("正在加载…");
        scrollView.scrollTo(0, 0);
        ReadStore.saveProgress(this, book.bookUrl, index);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final String text;
                    if (book.local) {
                        text = ReadLocalTxt.readChapter(ReadBookActivity.this, chapter);
                    } else {
                        ReadSource src = findSource(book.sourceUrl);
                        if (src == null) throw new Exception("找不到该书的书源");
                        text = ReadEngine.content(src, chapter);
                    }
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            tvContent.setText(text == null || text.length() == 0 ? "这一章是空的" : text);
                            scrollView.scrollTo(0, 0);
                        }
                    });
                } catch (final Throwable t) {
                    SpiderLog.log("native reading content fail book=" + book.name + " chapter=" + chapter.name + " err=" + t);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            tvContent.setText("正文加载失败：" + t.getMessage());
                            Toast.makeText(ReadBookActivity.this, "正文失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }).start();
    }

    private ReadSource findSource(String url) {
        java.util.List<ReadSource> list = ReadStore.loadSources(this);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).url.equals(url)) return list.get(i);
        }
        return null;
    }
}
