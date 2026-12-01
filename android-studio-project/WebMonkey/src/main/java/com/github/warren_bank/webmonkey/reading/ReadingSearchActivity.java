package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.github.warren_bank.webmonkey.spider.SpiderLog;
import com.github.warren_bank.webmonkey.spider.SpiderTheme;

import java.util.ArrayList;
import java.util.List;

/**
 * ReadingSearchActivity：多书源并行搜索。每个启用的书源开一个线程搜，
 * 结果陆续回主线程追加；点一本进详情页。书源里用了 JS 规则的会单独
 * 在结果里提示“不支持 JS 规则”，不让它拖垮整页。
 */
public class ReadingSearchActivity extends Activity {
    private List<ReadBook> results = new ArrayList<ReadBook>();
    private List<String> labels = new ArrayList<String>();
    private List<String> diags = new ArrayList<String>();
    private ArrayAdapter<String> adapter;
    private TextView tvStatus;
    private TextView tvDiag;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final String keyword = getIntent().getStringExtra("keyword");
        SpiderTheme theme = SpiderTheme.load(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.bg);
        int pad = Math.round(12 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);
        TextView title = new TextView(this);
        title.setText("搜索：" + keyword);
        title.setTextSize(18);
        title.setTextColor(theme.text);
        root.addView(title);
        tvStatus = new TextView(this);
        tvStatus.setText("正在搜索…");
        tvStatus.setTextColor(theme.textSub);
        root.addView(tvStatus);
        tvDiag = new TextView(this);
        tvDiag.setTextColor(theme.textSub);
        tvDiag.setTextSize(12);
        root.addView(tvDiag);
        ListView listView = new ListView(this);
        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= results.size()) return;
                Intent in = new Intent(ReadingSearchActivity.this, ReadingDetailActivity.class);
                ReadBookHolder.putIntent(in, results.get(position), 0);
                startActivity(in);
            }
        });
        root.addView(listView, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        ReadUi.avoidStatusBar(this, root);
        setContentView(root);
        searchAll(keyword);
    }

    private void searchAll(final String keyword) {
        final List<ReadSource> sources = ReadStore.loadSources(this);
        if (sources.isEmpty()) {
            tvStatus.setText("还没有书源：回书架点“书源”导入");
            return;
        }
        int enabled = 0;
        for (int i = 0; i < sources.size(); i++) if (sources.get(i).enabled) enabled++;
        if (enabled == 0) {
            tvStatus.setText("书源都关了：去书源里启用一个");
            return;
        }
        final int total = enabled;
        final int[] done = new int[]{0};
        for (int i = 0; i < sources.size(); i++) {
            final ReadSource src = sources.get(i);
            if (!src.enabled) continue;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        final List<ReadBook> list = ReadEngine.search(src, keyword, 1);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                for (int j = 0; j < list.size(); j++) {
                                    results.add(list.get(j));
                                    ReadBook b = list.get(j);
                                    String label = b.name;
                                    if (b.author != null && b.author.length() > 0) label += "  ·  " + b.author;
                                    label += "（" + b.sourceName + "）";
                                    labels.add(label);
                                }
                                diags.add(src.name + "：" + list.size() + " 条" + (list.isEmpty() ? "（返回 0 条，可能是书源失效或规则不匹配，详见日志）" : ""));
                                adapter.notifyDataSetChanged();
                                finishOne(total, done);
                            }
                        });
                    } catch (final Throwable t) {
                        SpiderLog.log("native reading search fail src=" + src.name + " err=" + t);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                diags.add(src.name + "：失败（" + shortMsg(t) + "）");
                                Toast.makeText(ReadingSearchActivity.this, src.name + "：搜失败（" + shortMsg(t) + "）", Toast.LENGTH_SHORT).show();
                                finishOne(total, done);
                            }
                        });
                    }
                }
            }).start();
        }
    }

    private void finishOne(int total, int[] done) {
        done[0]++;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < diags.size(); i++) {
            if (i > 0) sb.append("\n");
            sb.append(diags.get(i));
        }
        tvDiag.setText(sb.toString());
        if (done[0] >= total) {
            tvStatus.setText(results.isEmpty() ? "没搜到：换个关键词，或检查书源是否可用" : "共 " + results.size() + " 条结果");
        } else {
            tvStatus.setText("正在搜索…（" + done[0] + "/" + total + " 个书源）");
        }
    }

    private static String shortMsg(Throwable t) {
        String m = t == null ? "" : String.valueOf(t.getMessage());
        if (m == null) m = "";
        return m.length() > 40 ? m.substring(0, 40) : m;
    }
}
