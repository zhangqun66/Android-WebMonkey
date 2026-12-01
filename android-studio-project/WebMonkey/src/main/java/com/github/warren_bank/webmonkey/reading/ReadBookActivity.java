package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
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
    // 超长章（比如 TXT 没分出章，一章就是整本）一次塞进 TextView 会卡死/闪退，
    // 按 3 万字一段显示，用“上页/下页”翻段。
    private static final int SEG_CHARS = 30000;
    private String chapterText = "";
    private int segIndex = 0;
    private Button btnSegPrev;
    private Button btnSegNext;

    private static int dp(Activity a, int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);
        book = ReadBookHolder.fromIntent(this, getIntent());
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
                ReadBookHolder.putIntent(in, book, 0);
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
        btnSegPrev = makeBarBtn(theme, "上页");
        btnSegPrev.setVisibility(View.GONE);
        btnSegPrev.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (segIndex > 0) { segIndex--; showSegment(); }
            }
        });
        btnSegNext = makeBarBtn(theme, "下页");
        btnSegNext.setVisibility(View.GONE);
        btnSegNext.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int total = chapterText.length() == 0 ? 1 : (chapterText.length() + SEG_CHARS - 1) / SEG_CHARS;
                if (segIndex + 1 < total) { segIndex++; showSegment(); }
                else if (book.chapters != null && chapterIndex + 1 < book.chapters.size()) loadChapter(chapterIndex + 1);
                else Toast.makeText(ReadBookActivity.this, "已经是最后一章", Toast.LENGTH_SHORT).show();
            }
        });
        bar.addView(btnSegPrev);
        bar.addView(btnSegNext);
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

    private void showSegment() {
        if (chapterText == null) chapterText = "";
        int total = chapterText.length() == 0 ? 1 : (chapterText.length() + SEG_CHARS - 1) / SEG_CHARS;
        if (segIndex < 0) segIndex = 0;
        if (segIndex >= total) segIndex = total - 1;
        int from = segIndex * SEG_CHARS;
        int to = Math.min(chapterText.length(), from + SEG_CHARS);
        tvContent.setText(chapterText.substring(from, to));
        if (book != null && book.chapters != null && chapterIndex >= 0 && chapterIndex < book.chapters.size()) {
            tvTitle.setText(book.chapters.get(chapterIndex).name + (total > 1 ? "（" + (segIndex + 1) + "/" + total + " 页）" : ""));
        }
        boolean chunked = total > 1;
        btnSegPrev.setVisibility(chunked ? View.VISIBLE : View.GONE);
        btnSegNext.setVisibility(chunked ? View.VISIBLE : View.GONE);
        scrollView.scrollTo(0, 0);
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
                    SpiderLog.log("native reading content ok book=" + book.name + " chapter=" + chapter.name + " chars=" + (text == null ? 0 : text.length()));
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            chapterText = text == null || text.length() == 0 ? "这一章是空的" : text;
                            segIndex = 0;
                            showSegment();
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
