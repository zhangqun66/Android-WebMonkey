package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.spider.SpiderTheme;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * 收藏管理：列出收藏的网页，点一下在浏览器里打开，长按可复制网址或删除。
 * 入口：浏览器菜单“收藏管理”。标题栏藏掉（跟浏览器/阅读主页面一样）。
 */
public class BrowserBookmarkActivity extends Activity {

    private List<BrowserBookmarks.Bookmark> bookmarks;
    private BookmarkAdapter adapter;
    private ListView listView;
    private TextView tvEmpty;
    private TextView tvCount;
    private SpiderTheme theme;

    private static int dp(Activity a, int v) {
        return (int) (v * a.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 系统状态栏高度（px）。收藏管理页是全屏无标题栏的，顶部要留出这段，
     * 不然“‹ 返回 收藏管理”那行会被状态栏（时间/电量那行）盖住。 */
    private static int statusBarHeight(Activity a) {
        try {
            int id = a.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) return a.getResources().getDimensionPixelSize(id);
        } catch (Throwable ignored) {}
        return dp(a, 24);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);
        theme = SpiderTheme.load(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.bg);
        int pad = dp(this, 16);
        // 顶部多留一个状态栏高度，不然顶栏会被系统状态栏盖住。
        root.setPadding(pad, pad + statusBarHeight(this), pad, pad);

        // 顶栏：返回 + 标题 + 数量
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvBack = new TextView(this);
        tvBack.setText("‹ 返回");
        tvBack.setTextSize(16);
        tvBack.setTextColor(theme.accent);
        tvBack.setPadding(0, dp(this, 4), dp(this, 12), dp(this, 4));
        tvBack.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        head.addView(tvBack);
        TextView tvTitle = new TextView(this);
        tvTitle.setText("收藏管理");
        tvTitle.setTextSize(20);
        tvTitle.setTextColor(theme.text);
        tvTitle.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tvTitle.setLayoutParams(titleLp);
        head.addView(tvTitle);
        tvCount = new TextView(this);
        tvCount.setTextSize(13);
        tvCount.setTextColor(theme.textSub);
        head.addView(tvCount);
        root.addView(head);

        // 提示：长按才能看到编辑/删除，不写出来没人知道。
        TextView tvHint = new TextView(this);
        tvHint.setText("长按一条：打开 / 编辑 / 复制网址 / 删除");
        tvHint.setTextSize(12);
        tvHint.setTextColor(theme.textSub);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hintLp.setMargins(0, dp(this, 4), 0, 0);
        tvHint.setLayoutParams(hintLp);
        root.addView(tvHint);

        tvEmpty = new TextView(this);
        tvEmpty.setText("还没有收藏\n在浏览器里打开网页，点菜单“收藏当前页”就能加进来。");
        tvEmpty.setTextSize(14);
        tvEmpty.setTextColor(theme.textSub);
        tvEmpty.setGravity(Gravity.CENTER);
        tvEmpty.setPadding(0, dp(this, 48), 0, 0);
        tvEmpty.setVisibility(View.GONE);
        root.addView(tvEmpty);

        listView = new ListView(this);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        listView.setSelector(android.R.color.transparent);
        LinearLayout.LayoutParams lvLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT);
        lvLp.setMargins(0, dp(this, 12), 0, 0);
        listView.setLayoutParams(lvLp);
        root.addView(listView);

        bookmarks = BrowserBookmarks.load(this);
        adapter = new BookmarkAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= bookmarks.size()) return;
                openBookmark(bookmarks.get(position).url);
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, final int position, long id) {
                if (position < 0 || position >= bookmarks.size()) return true;
                final BrowserBookmarks.Bookmark b = bookmarks.get(position);
                new AlertDialog.Builder(BrowserBookmarkActivity.this)
                        .setTitle(b.title)
                        .setItems(new String[]{"打开", "编辑", "复制网址", "删除"}, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                if (which == 0) {
                                    openBookmark(b.url);
                                } else if (which == 1) {
                                    showEditDialog(b);
                                } else if (which == 2) {
                                    copyText(b.url);
                                    Toast.makeText(BrowserBookmarkActivity.this, "网址已复制", Toast.LENGTH_SHORT).show();
                                } else {
                                    BrowserBookmarks.remove(BrowserBookmarkActivity.this, b.url);
                                    refresh();
                                    Toast.makeText(BrowserBookmarkActivity.this, "已删除", Toast.LENGTH_SHORT).show();
                                }
                            }
                        })
                        .show();
                return true;
            }
        });

        refresh();
        setContentView(root);
    }

    private void refresh() {
        bookmarks = BrowserBookmarks.load(this);
        adapter.notifyDataSetChanged();
        tvCount.setText("共 " + bookmarks.size() + " 条");
        boolean empty = bookmarks.isEmpty();
        tvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        listView.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private void openBookmark(String url) {
        try {
            Intent in = new Intent(BrowserBookmarkActivity.this, BrowserActivity.class);
            in.setAction(Intent.ACTION_VIEW);
            in.setData(Uri.parse(url));
            in.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(in);
            finish();
        } catch (Throwable e) {
            Toast.makeText(this, "打不开这个网址", Toast.LENGTH_SHORT).show();
        }
    }

    /** 编辑收藏：标题和网址都能改，网址不能为空。 */
    private void showEditDialog(final BrowserBookmarks.Bookmark b) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int p = dp(this, 16);
        form.setPadding(p, p, p, p);
        final android.widget.EditText etTitle = new android.widget.EditText(this);
        etTitle.setText(b.title);
        etTitle.setHint("标题");
        etTitle.setTextColor(theme.text);
        etTitle.setHintTextColor(theme.textSub);
        form.addView(etTitle);
        final android.widget.EditText etUrl = new android.widget.EditText(this);
        etUrl.setText(b.url);
        etUrl.setHint("网址");
        etUrl.setTextColor(theme.text);
        etUrl.setHintTextColor(theme.textSub);
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        urlLp.setMargins(0, dp(this, 12), 0, 0);
        etUrl.setLayoutParams(urlLp);
        form.addView(etUrl);
        new AlertDialog.Builder(this)
                .setTitle("编辑收藏")
                .setView(form)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String t = etTitle.getText().toString().trim();
                        String u = etUrl.getText().toString().trim();
                        if (u.length() == 0) {
                            Toast.makeText(BrowserBookmarkActivity.this, "网址不能为空", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        BrowserBookmarks.update(BrowserBookmarkActivity.this, b.url, t, u);
                        refresh();
                        Toast.makeText(BrowserBookmarkActivity.this, "已保存", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void copyText(String s) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("url", s));
        } catch (Throwable ignored) {}
    }

    private class BookmarkAdapter extends BaseAdapter {
        @Override public int getCount() { return bookmarks.size(); }
        @Override public Object getItem(int position) { return bookmarks.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView tvTitle;
            TextView tvUrl;
            if (convertView instanceof LinearLayout) {
                row = (LinearLayout) convertView;
                tvTitle = (TextView) row.getChildAt(0);
                tvUrl = (TextView) row.getChildAt(1);
            } else {
                row = new LinearLayout(BrowserBookmarkActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setBackgroundColor(theme.card);
                int p = dp(BrowserBookmarkActivity.this, 12);
                row.setPadding(p, p, p, p);
                tvTitle = new TextView(BrowserBookmarkActivity.this);
                tvTitle.setTextSize(16);
                tvTitle.setTextColor(theme.text);
                tvTitle.getPaint().setFakeBoldText(true);
                tvTitle.setSingleLine(true);
                tvTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(tvTitle);
                tvUrl = new TextView(BrowserBookmarkActivity.this);
                tvUrl.setTextSize(13);
                tvUrl.setTextColor(theme.textSub);
                tvUrl.setSingleLine(true);
                tvUrl.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                urlLp.setMargins(0, dp(BrowserBookmarkActivity.this, 4), 0, 0);
                tvUrl.setLayoutParams(urlLp);
                row.addView(tvUrl);
            }
            BrowserBookmarks.Bookmark b = bookmarks.get(position);
            tvTitle.setText(b.title);
            tvUrl.setText(b.url);
            return row;
        }
    }
}
