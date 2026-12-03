package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import java.util.ArrayList;
import java.util.List;

/**
 * ReadingSourceActivity：书源管理。导入是粘贴 Legado 格式 JSON（单个
 * 对象或数组都行），不内置任何书源，用户自己导入自己的书源。
 * 点一条可启用/停用，长按可删除。
 *
 * 外观走 ReadTheme 浅色暖纸主题：导入入口是卡片里的三行（标题+副文+箭头），
 * 书源列表是卡片行（名字+地址+启用圆点），弹框全部圆角。
 */
public class ReadingSourceActivity extends Activity {
    private static final int REQ_PICK_FILE = 1001;
    private List<ReadSource> sources = new ArrayList<ReadSource>();
    private SourceAdapter adapter;
    private ListView listView;
    private LinearLayout emptyView;
    private Button btnSelectAll; // fix70：全选按钮，文字随状态在“全选 / 取消全选”之间切换。

    private static int dp(Activity a, int v) {
        return ReadUi.dp(a, v);
    }

    /** 书源行：卡片式，名字 + 地址 + 右边启用圆点（陶土红=启用，浅灰=停用）。 */
    private static class SourceAdapter extends BaseAdapter {
        private final Activity act;
        private final List<ReadSource> sources;

        SourceAdapter(Activity act, List<ReadSource> sources) {
            this.act = act;
            this.sources = sources;
        }

        @Override public int getCount() { return sources == null ? 0 : sources.size(); }
        @Override public Object getItem(int position) { return sources.get(position); }
        @Override public long getItemId(int position) { return position; }

        private static class Holder {
            TextView name;
            TextView url;
            TextView dot;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Holder h;
            if (convertView == null) {
                LinearLayout row = new LinearLayout(act);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackgroundDrawable(ReadUi.cardBackground(act));
                int pad = ReadUi.dp(act, ReadTheme.PAD_CARD);
                row.setPadding(pad, pad, pad, pad);
                LinearLayout col = new LinearLayout(act);
                col.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                col.setLayoutParams(cp);
                TextView name = new TextView(act);
                name.setTextSize(ReadTheme.SIZE_BOOK);
                name.setMaxLines(1);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                col.addView(name);
                TextView url = new TextView(act);
                url.setTextSize(ReadTheme.SIZE_SUB);
                url.setTextColor(ReadTheme.TEXT_SUB);
                url.setMaxLines(1);
                url.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams up = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                up.setMargins(0, ReadUi.dp(act, 4), 0, 0);
                url.setLayoutParams(up);
                col.addView(url);
                row.addView(col);
                TextView dot = new TextView(act);
                dot.setText("●");
                dot.setTextSize(14);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                dlp.setMargins(ReadUi.dp(act, 8), 0, 0, 0);
                dot.setLayoutParams(dlp);
                row.addView(dot);
                h = new Holder();
                h.name = name;
                h.url = url;
                h.dot = dot;
                row.setTag(h);
                convertView = row;
            } else {
                h = (Holder) convertView.getTag();
            }
            ReadSource s = sources.get(position);
            h.name.setText(s.name == null ? "" : s.name);
            h.name.setTextColor(s.enabled ? ReadTheme.TEXT : ReadTheme.TEXT_SUB);
            StringBuilder sb = new StringBuilder();
            if (s.group != null && s.group.length() > 0) sb.append(s.group).append(" · ");
            sb.append(s.url == null ? "" : s.url);
            h.url.setText(sb.toString());
            h.dot.setTextColor(s.enabled ? ReadTheme.ACCENT : 0xFFD8D2C4);
            return convertView;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ReadTheme.BG);
        int pad = dp(this, ReadTheme.PAD_PAGE);
        root.setPadding(pad, pad, pad, pad);

        TextView hint = new TextView(this);
        hint.setText("粘贴 Legado 格式的书源 JSON 导入；用了 webJs/webView 的书源暂不支持，导入时会直接提示。");
        hint.setTextColor(ReadTheme.TEXT_SUB);
        hint.setTextSize(ReadTheme.SIZE_HINT);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hintLp.setMargins(0, dp(this, 8), 0, dp(this, ReadTheme.GAP_LARGE));
        hint.setLayoutParams(hintLp);
        root.addView(hint);

        // 导入入口卡片：三行（标题+副文+箭头），点一行进一种导入方式
        LinearLayout importCard = new LinearLayout(this);
        importCard.setOrientation(LinearLayout.VERTICAL);
        importCard.setBackgroundDrawable(ReadUi.cardBackground(this));
        addImportRow(importCard, "粘贴 JSON", "粘贴 Legado 格式的书源 JSON，单个或数组都行", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showImportDialog();
            }
        });
        addImportRow(importCard, "本地文件", "浏览目录，选一个 .json 文件导入", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickSourceFile();
            }
        });
        addImportRow(importCard, "网络地址", "输入书源 JSON 的网址，下载下来导入", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showUrlImportDialog();
            }
        });
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(0, 0, 0, dp(this, ReadTheme.GAP_LARGE));
        importCard.setLayoutParams(cardLp);
        root.addView(importCard);

        Button btnSearch = ReadUi.primaryButton(this, "回书架搜索");
        btnSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SpiderLog.log("native reading source back to home search");
                finish();
            }
        });
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        btnLp.setMargins(0, 0, 0, dp(this, ReadTheme.GAP_LARGE));
        btnSearch.setLayoutParams(btnLp);
        root.addView(btnSearch);

        TextView section = ReadUi.sectionHeader(this, "已导入的书源");
        LinearLayout.LayoutParams secLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        secLp.setMargins(dp(this, 4), 0, 0, dp(this, 8));
        section.setLayoutParams(secLp);
        root.addView(section);

        // fix46：操作提示（长按删除太隐蔽，用户没发现，跟收藏页 fix37 一样的问题）。
        TextView opHint = new TextView(this);
        opHint.setText("点一条：启用 / 停用；长按一条：复制书源 JSON / 删除");
        opHint.setTextColor(ReadTheme.TEXT_SUB);
        opHint.setTextSize(ReadTheme.SIZE_HINT);
        LinearLayout.LayoutParams opHintLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        opHintLp.setMargins(dp(this, 4), 0, 0, dp(this, 8));
        opHint.setLayoutParams(opHintLp);
        root.addView(opHint);

        // fix70：全选 / 取消全选切换，不用一个一个点。
        btnSelectAll = ReadUi.primaryButton(this, "全选");
        btnSelectAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleSelectAll();
            }
        });
        LinearLayout.LayoutParams selLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        selLp.setMargins(0, 0, 0, dp(this, ReadTheme.GAP_LARGE));
        btnSelectAll.setLayoutParams(selLp);
        root.addView(btnSelectAll);

        // fix46：批量删除已停用的书源（不能用的源先点一下停用，再一键删掉）。
        Button btnDeleteDisabled = ReadUi.primaryButton(this, "删除已停用的书源");
        btnDeleteDisabled.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                deleteDisabledSources();
            }
        });
        LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        delLp.setMargins(0, 0, 0, dp(this, ReadTheme.GAP_LARGE));
        btnDeleteDisabled.setLayoutParams(delLp);
        root.addView(btnDeleteDisabled);

        emptyView = ReadUi.emptyView(this, "还没有书源", "点上面导入一个，支持粘贴、本地文件、网络地址");
        emptyView.setVisibility(View.GONE);
        root.addView(emptyView);

        listView = new ListView(this);
        adapter = new SourceAdapter(this, sources);
        listView.setAdapter(adapter);
        ReadUi.styleCardList(listView, this);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= sources.size()) return;
                ReadSource s = sources.get(position);
                s.enabled = !s.enabled;
                ReadStore.saveSources(ReadingSourceActivity.this, sources);
                refresh();
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, final int position, long id) {
                if (position < 0 || position >= sources.size()) return true;
                final ReadSource s = sources.get(position);
                ReadUi.showItemDialog(ReadingSourceActivity.this, s.name,
                        new String[]{"复制书源 JSON", "删除"}, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            try {
                                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("bookSource", s.toJson().toString()));
                                Toast.makeText(ReadingSourceActivity.this, "已复制书源 JSON，粘贴发给我就能定位", Toast.LENGTH_SHORT).show();
                            } catch (Throwable t) {
                                Toast.makeText(ReadingSourceActivity.this, "复制失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
                            }
                        } else {
                            sources.remove(position);
                            ReadStore.saveSources(ReadingSourceActivity.this, sources);
                            refresh();
                        }
                    }
                });
                return true;
            }
        });
        root.addView(listView, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        ReadUi.avoidStatusBar(this, root);
        setContentView(root);
        refresh();
    }

    /** 导入卡片里的一行：标题 + 副文 + 右箭头，行与行之间一条浅色分割线。 */
    private void addImportRow(LinearLayout card, String title, String sub, boolean divider, View.OnClickListener l) {
        if (divider) {
            View div = new View(this);
            div.setBackgroundColor(ReadTheme.BORDER);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1);
            dlp.setMargins(dp(this, ReadTheme.PAD_CARD), 0, 0, 0);
            div.setLayoutParams(dlp);
            card.addView(div);
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(this, ReadTheme.PAD_CARD), dp(this, ReadTheme.PAD_CARD), dp(this, ReadTheme.PAD_CARD), dp(this, ReadTheme.PAD_CARD));
        android.util.TypedValue tv = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        row.setBackgroundResource(tv.resourceId);
        row.setOnClickListener(l);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        col.setLayoutParams(cp);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(ReadTheme.SIZE_BOOK);
        t.setTextColor(ReadTheme.TEXT);
        col.addView(t);
        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextSize(ReadTheme.SIZE_SUB);
        s.setTextColor(ReadTheme.TEXT_SUB);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, dp(this, 4), 0, 0);
        s.setLayoutParams(slp);
        col.addView(s);
        row.addView(col);
        TextView chev = new TextView(this);
        chev.setText("›");
        chev.setTextSize(20);
        chev.setTextColor(ReadTheme.TEXT_SUB);
        row.addView(chev);
        card.addView(row);
    }

    private void refresh() {
        // 不能 sources = loadSources()：适配器拿的是原来那个 list 对象，只能清掉重填。
        java.util.List<ReadSource> fresh = ReadStore.loadSources(this);
        sources.clear();
        sources.addAll(fresh);
        adapter.notifyDataSetChanged();
        boolean empty = sources.isEmpty();
        if (emptyView != null) emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (listView != null) listView.setVisibility(empty ? View.GONE : View.VISIBLE);
        // fix70：按钮文字跟着状态走，全部已启用就显示“取消全选”，否则“全选”。
        if (btnSelectAll != null) btnSelectAll.setText(allEnabled() ? "取消全选" : "全选");
    }

    /** fix70：是否全部已启用（空列表算没全选）。 */
    private boolean allEnabled() {
        if (sources.isEmpty()) return false;
        for (int i = 0; i < sources.size(); i++) {
            if (!sources.get(i).enabled) return false;
        }
        return true;
    }

    /** fix70：全选 / 取消全选切换。全部已启用就全停用，否则全启用；走单条切换同一条存储路径。 */
    private void toggleSelectAll() {
        if (sources.isEmpty()) {
            Toast.makeText(this, "还没有书源", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean target = !allEnabled();
        for (int i = 0; i < sources.size(); i++) sources.get(i).enabled = target;
        ReadStore.saveSources(this, sources);
        refresh();
        SpiderLog.log("native reading source select all enabled=" + target + " count=" + sources.size());
        Toast.makeText(this, target ? "已全选 " + sources.size() + " 个书源" : "已取消全选", Toast.LENGTH_SHORT).show();
    }

    /** fix46：批量删除已停用的书源。先数一下，0 个就不弹框；有就弹确认框，点了才删。 */
    private void deleteDisabledSources() {
        int count = 0;
        for (int i = 0; i < sources.size(); i++) {
            if (!sources.get(i).enabled) count++;
        }
        if (count == 0) {
            Toast.makeText(this, "没有已停用的书源", Toast.LENGTH_SHORT).show();
            return;
        }
        final int n = count;
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("删除已停用的书源")
                .setMessage("将删除 " + n + " 个已停用的书源，删了就找不回来了")
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        java.util.Iterator<ReadSource> it = sources.iterator();
                        while (it.hasNext()) {
                            if (!it.next().enabled) it.remove();
                        }
                        ReadStore.saveSources(ReadingSourceActivity.this, sources);
                        refresh();
                        SpiderLog.log("native reading source delete disabled count=" + n);
                        Toast.makeText(ReadingSourceActivity.this, "已删除 " + n + " 个书源", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        dlg.show();
        ReadUi.roundDialogWindow(dlg, this);
    }

    private void showImportDialog() {
        final EditText et = new EditText(this);
        et.setHint("粘贴书源 JSON");
        et.setMinLines(6);
        et.setTextColor(ReadTheme.TEXT);
        et.setHintTextColor(ReadTheme.TEXT_SUB);
        et.setBackgroundDrawable(ReadUi.inputBackground(this));
        et.setPadding(dp(this, 12), dp(this, 12), dp(this, 12), dp(this, 12));
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(this, 16), dp(this, 8), dp(this, 16), 0);
        wrap.addView(et);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("导入书源")
                .setView(wrap)
                .setPositiveButton("导入", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        importSources(et.getText().toString().trim());
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        dlg.show();
        ReadUi.roundDialogWindow(dlg, this);
    }

    /** 三种导入（粘贴 / 本地文件 / 网络地址）最后都走到这里解析。 */
    private void importSources(String text) {
        SpiderLog.log("native reading source import start chars=" + (text == null ? 0 : text.length()));
        List<ReadSource> added = ReadSource.parseMany(text);
        if (added.isEmpty()) {
            SpiderLog.log("native reading source import fail no source parsed");
            Toast.makeText(ReadingSourceActivity.this, "没解析出书源：检查 JSON 格式", Toast.LENGTH_SHORT).show();
            return;
        }
        int jsCount = 0;
        for (int i = 0; i < added.size(); i++) {
            ReadSource s = added.get(i);
            String all = (s.searchUrl == null ? "" : s.searchUrl)
                    + (s.ruleSearch == null ? "" : s.ruleSearch.toString())
                    + (s.ruleContent == null ? "" : s.ruleContent.toString());
            if (all.contains("webJs") || all.contains("webView(")) jsCount++;
        }
        ReadStore.addSources(ReadingSourceActivity.this, added);
        refresh();
        SpiderLog.log("native reading source import ok count=" + added.size() + " webJsCount=" + jsCount);
        Toast.makeText(ReadingSourceActivity.this,
                "已导入 " + added.size() + " 个书源" + (jsCount > 0 ? "（其中 " + jsCount + " 个用了 webJs/webView，暂不支持）" : ""),
                Toast.LENGTH_SHORT).show();
    }

    /** 本地文件：系统文件选择器里浏览目录、点一个 .json 文件导入。 */
    private void pickSourceFile() {
        Intent in = new Intent(Intent.ACTION_GET_CONTENT);
        in.setType("*/*");
        in.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(in, "选择书源 JSON 文件"), REQ_PICK_FILE);
        } catch (Throwable t) {
            Toast.makeText(this, "没有可用的文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_FILE || resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null) return;
        String text = readTextFromUri(uri);
        if (text != null) importSources(text.trim());
    }

    private String readTextFromUri(Uri uri) {
        java.io.InputStream in = null;
        try {
            in = getContentResolver().openInputStream(uri);
            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 4 * 1024 * 1024) throw new Exception("文件太大（超过 4MB）");
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            Toast.makeText(this, "读文件失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    /** 网络地址：输入一个书源 JSON 的网址，下载下来导入。 */
    private void showUrlImportDialog() {
        final EditText et = new EditText(this);
        et.setHint("https://…/bookSources.json");
        et.setMinLines(2);
        et.setTextColor(ReadTheme.TEXT);
        et.setHintTextColor(ReadTheme.TEXT_SUB);
        et.setBackgroundDrawable(ReadUi.inputBackground(this));
        et.setPadding(dp(this, 12), dp(this, 12), dp(this, 12), dp(this, 12));
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(this, 16), dp(this, 8), dp(this, 16), 0);
        wrap.addView(et);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("从网络地址导入书源")
                .setView(wrap)
                .setPositiveButton("下载并导入", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        final String url = et.getText().toString().trim();
                        if (url.length() == 0 || !(url.startsWith("http://") || url.startsWith("https://"))) {
                            Toast.makeText(ReadingSourceActivity.this, "先输入 http(s) 开头的地址", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        Toast.makeText(ReadingSourceActivity.this, "正在下载…", Toast.LENGTH_SHORT).show();
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    final String text = fetchUrlText(url);
                                    runOnUiThread(new Runnable() {
                                        @Override
                                        public void run() {
                                            importSources(text.trim());
                                        }
                                    });
                                } catch (final Throwable t) {
                                    SpiderLog.log("native reading source import url fail url=" + url + " err=" + t);
                                    runOnUiThread(new Runnable() {
                                        @Override
                                        public void run() {
                                            Toast.makeText(ReadingSourceActivity.this, "下载失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
                                        }
                                    });
                                }
                            }
                        }).start();
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        dlg.show();
        ReadUi.roundDialogWindow(dlg, this);
    }

    private static String fetchUrlText(String urlSpec) throws Exception {
        java.net.HttpURLConnection c = null;
        java.io.InputStream in = null;
        try {
            java.net.URL u = new java.net.URL(urlSpec);
            c = (java.net.HttpURLConnection) u.openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36");
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
            in = c.getInputStream();
            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 4 * 1024 * 1024) throw new Exception("文件太大（超过 4MB）");
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), "UTF-8");
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
            if (c != null) c.disconnect();
        }
    }
}
