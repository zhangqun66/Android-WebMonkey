package com.github.warren_bank.webmonkey.reading;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * ReadBookAdapter：带封面的书列表行，卡片式（白底圆角 + 封面 + 书名 + 副文 + 右箭头）。
 * 搜索结果、发现列表、书架共用；搜索页的分组列表复用 buildCardRow。
 * 没封面地址时只显示文字，不占图位。
 */
public class ReadBookAdapter extends BaseAdapter {
    private final Context ctx;
    private final List<ReadBook> books;
    private boolean showProgress = false;

    /** 老构造：theme 参数已不用（改走 ReadTheme 暖纸主题），留着只为兼容未改的调用方。 */
    public ReadBookAdapter(Context ctx, com.github.warren_bank.webmonkey.spider.SpiderTheme theme, List<ReadBook> books) {
        this(ctx, books);
    }

    public ReadBookAdapter(Context ctx, List<ReadBook> books) {
        this.ctx = ctx;
        this.books = books;
    }

    /** 书架用：副文里追加“已读到第 N 章”。 */
    public void setShowProgress(boolean show) {
        showProgress = show;
    }

    @Override public int getCount() { return books == null ? 0 : books.size(); }
    @Override public Object getItem(int position) { return books.get(position); }
    @Override public long getItemId(int position) { return position; }

    private static class Holder {
        ImageView cover;
        TextView title;
        TextView sub;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        return buildCardRow(ctx, books.get(position), convertView, parent, showProgress);
    }

    /** 卡片式书行（白底圆角 + 封面 + 书名 + 副文 + 右箭头），供本适配器和
     *  搜索页的分组列表共用；convertView 复用和 Holder 都在这里处理。 */
    public static View buildCardRow(Context ctx, ReadBook b, View convertView, ViewGroup parent, boolean showProgress) {
        Holder h;
        if (convertView == null || !(convertView.getTag() instanceof Holder)) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setBackgroundDrawable(ReadUi.cardBackground(ctx));
            int pad = ReadUi.dp(ctx, ReadTheme.PAD_CARD);
            row.setPadding(pad, pad, pad, pad);
            ImageView cover = new ImageView(ctx);
            cover.setLayoutParams(new LinearLayout.LayoutParams(ReadUi.dp(ctx, 56), ReadUi.dp(ctx, 76)));
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setBackgroundDrawable(ReadUi.rounded(ctx, ReadTheme.COVER_PH, ReadTheme.RADIUS_COVER));
            cover.setClipToOutline(true);
            row.addView(cover);
            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            cp.setMargins(ReadUi.dp(ctx, 12), 0, 0, 0);
            col.setLayoutParams(cp);
            TextView title = new TextView(ctx);
            title.setTextSize(ReadTheme.SIZE_BOOK);
            title.setTextColor(ReadTheme.TEXT);
            title.setMaxLines(1);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            col.addView(title);
            TextView sub = new TextView(ctx);
            sub.setTextSize(ReadTheme.SIZE_SUB);
            sub.setTextColor(ReadTheme.TEXT_SUB);
            sub.setMaxLines(2);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            sp.setMargins(0, ReadUi.dp(ctx, 4), 0, 0);
            sub.setLayoutParams(sp);
            col.addView(sub);
            row.addView(col);
            TextView chevron = new TextView(ctx);
            chevron.setText("›");
            chevron.setTextSize(20);
            chevron.setTextColor(ReadTheme.TEXT_SUB);
            LinearLayout.LayoutParams chevLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            chevLp.setMargins(ReadUi.dp(ctx, 8), 0, 0, 0);
            chevron.setLayoutParams(chevLp);
            row.addView(chevron);
            h = new Holder();
            h.cover = cover;
            h.title = title;
            h.sub = sub;
            row.setTag(h);
            convertView = row;
        } else {
            h = (Holder) convertView.getTag();
        }
        h.title.setText(b.name == null ? "" : b.name);
        StringBuilder sb = new StringBuilder();
        if (b.author != null && b.author.length() > 0) sb.append(b.author);
        if (b.sourceName != null && b.sourceName.length() > 0) {
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(b.sourceName);
        }
        if (b.local) {
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append("本地");
        }
        if (showProgress) {
            try {
                int p = ReadStore.loadProgressChapter(ctx, b.bookUrl);
                if (p > 0) sb.append("  ·  已读到第").append(p + 1).append("章");
            } catch (Throwable ignored) {
            }
        }
        h.sub.setText(sb.toString());
        if (b.coverUrl != null && b.coverUrl.length() > 0) {
            h.cover.setVisibility(View.VISIBLE);
            ReadCover.loadInto(h.cover, b.coverUrl);
        } else {
            h.cover.setVisibility(View.GONE);
            h.cover.setTag(null);
        }
        return convertView;
    }
}
