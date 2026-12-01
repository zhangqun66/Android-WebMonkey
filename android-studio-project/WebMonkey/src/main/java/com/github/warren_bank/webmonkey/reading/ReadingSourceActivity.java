package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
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

import java.util.ArrayList;
import java.util.List;

/**
 * ReadingSourceActivity：书源管理。导入是粘贴 Legado 格式 JSON（单个
 * 对象或数组都行），不内置任何书源，用户自己导入自己的书源。
 * 点一条可启用/停用，长按可删除。
 */
public class ReadingSourceActivity extends Activity {
    private static final int REQ_PICK_FILE = 1001;
    private List<ReadSource> sources = new ArrayList<ReadSource>();
    private List<String> labels = new ArrayList<String>();
    private ArrayAdapter<String> adapter;

    private static int dp(Activity a, int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final SpiderTheme theme = SpiderTheme.load(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.bg);
        int pad = dp(this, 12);
        root.setPadding(pad, pad, pad, pad);
        TextView title = new TextView(this);
        title.setText("书源管理");
        title.setTextSize(20);
        title.setTextColor(theme.text);
        root.addView(title);
        TextView hint = new TextView(this);
        hint.setText("粘贴 Legado 格式的书源 JSON 导入；用了 webJs/webView 的书源暂不支持，导入时会直接提示。\n导入完点下面“回书架搜索”，在书架顶上输入书名就能搜。");
        hint.setTextColor(theme.textSub);
        hint.setTextSize(13);
        root.addView(hint);
        Button btnSearch = new Button(this);
        btnSearch.setText("回书架搜索");
        btnSearch.setTextColor(theme.text);
        btnSearch.setBackgroundDrawable(SpiderTheme.btnPrimary(this, theme));
        btnSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SpiderLog.log("native reading source back to home search");
                finish();
            }
        });
        root.addView(btnSearch);
        Button btnImport = new Button(this);
        btnImport.setText("导入书源（粘贴 JSON）");
        btnImport.setTextColor(theme.text);
        btnImport.setBackgroundDrawable(SpiderTheme.btnPrimary(this, theme));
        btnImport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showImportDialog();
            }
        });
        root.addView(btnImport);
        Button btnFile = new Button(this);
        btnFile.setText("导入书源（本地文件）");
        btnFile.setTextColor(theme.text);
        btnFile.setBackgroundDrawable(SpiderTheme.btnPrimary(this, theme));
        btnFile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickSourceFile();
            }
        });
        root.addView(btnFile);
        Button btnUrl = new Button(this);
        btnUrl.setText("导入书源（网络地址）");
        btnUrl.setTextColor(theme.text);
        btnUrl.setBackgroundDrawable(SpiderTheme.btnPrimary(this, theme));
        btnUrl.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showUrlImportDialog();
            }
        });
        root.addView(btnUrl);
        ListView listView = new ListView(this);
        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels);
        listView.setAdapter(adapter);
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
                new AlertDialog.Builder(ReadingSourceActivity.this)
                        .setTitle(s.name)
                        .setItems(new String[]{"复制书源 JSON", "删除"}, new DialogInterface.OnClickListener() {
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
                        }).show();
                return true;
            }
        });
        root.addView(listView, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        ReadUi.avoidStatusBar(this, root);
        setContentView(root);
        refresh();
    }

    private void refresh() {
        sources = ReadStore.loadSources(this);
        labels.clear();
        for (int i = 0; i < sources.size(); i++) {
            ReadSource s = sources.get(i);
            String label = (s.enabled ? "✓ " : "✗ ") + s.name;
            if (s.group != null && s.group.length() > 0) label += "（" + s.group + "）";
            labels.add(label);
        }
        if (labels.isEmpty()) labels.add("还没有书源，点上面导入");
        adapter.notifyDataSetChanged();
    }

    private void showImportDialog() {
        final EditText et = new EditText(this);
        et.setHint("粘贴书源 JSON");
        et.setMinLines(6);
        new AlertDialog.Builder(this)
                .setTitle("导入书源")
                .setView(et)
                .setPositiveButton("导入", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        importSources(et.getText().toString().trim());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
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
        new AlertDialog.Builder(this)
                .setTitle("从网络地址导入书源")
                .setView(et)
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
                .show();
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
