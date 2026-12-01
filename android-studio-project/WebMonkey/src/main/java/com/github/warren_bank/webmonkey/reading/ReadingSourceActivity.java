package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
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
                        String text = et.getText().toString().trim();
                        SpiderLog.log("native reading source import start chars=" + text.length());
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
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
