package com.github.warren_bank.webmonkey.reading;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.github.warren_bank.webmonkey.spider.SpiderTheme;

import java.util.List;

/**
 * ReadBookAdapter：带封面的书列表行（封面 + 书名 + 作者/书源）。
 * 搜索结果、发现列表、书架共用。没封面地址时只显示文字，不占图位。
 */
public class ReadBookAdapter extends BaseAdapter {
    private final Context ctx;
    private final SpiderTheme theme;
    private final List<ReadBook> books;

    public ReadBookAdapter(Context ctx, SpiderTheme theme, List<ReadBook> books) {
        this.ctx = ctx;
        this.theme = theme;
        this.books = books;
    }

    private static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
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
        Holder h;
        if (convertView == null) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            int pad = dp(ctx, 8);
            row.setPadding(pad, pad, pad, pad);
            ImageView cover = new ImageView(ctx);
            cover.setLayoutParams(new LinearLayout.LayoutParams(dp(ctx, 48), dp(ctx, 64)));
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            row.addView(cover);
            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            cp.setMargins(dp(ctx, 10), 0, 0, 0);
            col.setLayoutParams(cp);
            TextView title = new TextView(ctx);
            title.setTextSize(16);
            title.setTextColor(theme.text);
            col.addView(title);
            TextView sub = new TextView(ctx);
            sub.setTextSize(13);
            sub.setTextColor(theme.textSub);
            col.addView(sub);
            row.addView(col);
            h = new Holder();
            h.cover = cover;
            h.title = title;
            h.sub = sub;
            row.setTag(h);
            convertView = row;
        } else {
            h = (Holder) convertView.getTag();
        }
        ReadBook b = books.get(position);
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
