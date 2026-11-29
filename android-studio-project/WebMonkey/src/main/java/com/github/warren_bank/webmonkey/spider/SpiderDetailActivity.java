package com.github.warren_bank.webmonkey.spider;

import com.github.warren_bank.webmonkey.R;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * SpiderDetailActivity：第 5 期原生详情页（替代 WebView 版 index.html 的 #/detail）。
 *
 * 海报 + 标题 / 年份地区导演演员备注 / 可展开的简介 / 播放源横滑条 / 选集按钮。
 * 点一集直接 Intent 进 SpiderPlayerActivity，不走 hash 路由
 * （网页版点播放要等 hashchange 事件，实测慢 4~17 秒，原生点开就是）。
 * 剧集名很长（比如央视的“《今日说法》 20261127 ……”），所以选集按钮按行排布、
 * 自动换行，超宽的独占一行、末尾省略。
 */
public class SpiderDetailActivity extends Activity {

    private String siteKey;
    private String vodId;
    private String vodName;
    private String vodPic;

    private SpiderHelper.Vod vod;
    private List<SpiderHelper.Source> sources = new ArrayList<SpiderHelper.Source>();
    private int srcIdx = 0;
    private boolean descExpanded = false;

    private ImageView ivPoster;
    private TextView tvInitial;
    private TextView tvTitle;
    private TextView tvMeta;
    private TextView tvDesc;
    private Button btnDescToggle;
    private LinearLayout srcRow;
    private LinearLayout epsBox;
    private ProgressBar progress;
    private LinearLayout errorBox;
    private TextView tvError;
    private Button btnRetry;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        SpiderLog.init(this);

        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);

        Intent in = getIntent();
        siteKey = in.getStringExtra("siteKey");
        vodId = in.getStringExtra("vodId");
        vodName = in.getStringExtra("vodName");
        vodPic = in.getStringExtra("vodPic");
        if (siteKey == null) siteKey = "";
        if (vodId == null) vodId = "";
        if (vodName == null) vodName = "";
        SpiderLog.log("native detail onCreate id=" + vodId);

        setContentView(R.layout.activity_spider_detail);

        ivPoster = (ImageView) findViewById(R.id.iv_poster);
        tvInitial = (TextView) findViewById(R.id.tv_initial);
        tvTitle = (TextView) findViewById(R.id.tv_title);
        tvMeta = (TextView) findViewById(R.id.tv_meta);
        tvDesc = (TextView) findViewById(R.id.tv_desc);
        btnDescToggle = (Button) findViewById(R.id.btn_desc_toggle);
        srcRow = (LinearLayout) findViewById(R.id.src_row);
        epsBox = (LinearLayout) findViewById(R.id.eps_box);
        progress = (ProgressBar) findViewById(R.id.progress);
        errorBox = (LinearLayout) findViewById(R.id.error_box);
        tvError = (TextView) findViewById(R.id.tv_error);
        btnRetry = (Button) findViewById(R.id.btn_retry);

        // 先把列表页带来的名字和海报画出来，详情到了再补全
        tvTitle.setText(vodName);
        tvInitial.setText(vodName.length() > 0 ? String.valueOf(vodName.charAt(0)) : "?");
        PosterLoader.loadInto(ivPoster, vodPic);

        btnDescToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                descExpanded = !descExpanded;
                tvDesc.setMaxLines(descExpanded ? Integer.MAX_VALUE : 4);
                btnDescToggle.setText(descExpanded ? "收起简介" : "展开简介");
            }
        });
        btnRetry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                loadDetail();
            }
        });

        loadDetail();
    }

    private void loadDetail() {
        progress.setVisibility(View.VISIBLE);
        errorBox.setVisibility(View.GONE);
        SpiderLog.log("native detail loadDetail start id=" + vodId);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    SiteApi api = SpiderHelper.getApi(SpiderDetailActivity.this);
                    if (api == null) {
                        postError("SiteApi 拿不到");
                        return;
                    }
                    String json = api.detailContent(siteKey, vodId);
                    final String err = api.getLastError();
                    final SpiderHelper.Vod v = SpiderHelper.parseDetail(json);
                    SpiderLog.log("native detail detailContent done hasVod=" + (v != null) + " err=" + err);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            progress.setVisibility(View.GONE);
                            if (v == null) {
                                postError("详情为空" + (err.length() > 0 ? "\n" + err : ""));
                                return;
                            }
                            render(v);
                        }
                    });
                } catch (final Throwable e) {
                    SpiderLog.log("native detail loadDetail fail: " + e);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            progress.setVisibility(View.GONE);
                            postError("加载失败：" + e.getMessage());
                        }
                    });
                }
            }
        }).start();
    }

    private void postError(String msg) {
        tvError.setText(msg);
        errorBox.setVisibility(View.VISIBLE);
    }

    private void render(SpiderHelper.Vod v) {
        vod = v;
        tvTitle.setText(v.vod_name);
        tvInitial.setText(v.vod_name != null && v.vod_name.length() > 0
                ? String.valueOf(v.vod_name.charAt(0)) : "?");
        PosterLoader.loadInto(ivPoster, v.vod_pic);

        StringBuilder meta = new StringBuilder();
        appendMeta(meta, "年份", v.vod_year);
        appendMeta(meta, "地区", v.vod_area);
        appendMeta(meta, "导演", v.vod_director);
        appendMeta(meta, "演员", v.vod_actor);
        appendMeta(meta, "备注", v.vod_remarks);
        tvMeta.setText(meta.toString().trim());

        if (v.vod_content != null && v.vod_content.length() > 0) {
            tvDesc.setVisibility(View.VISIBLE);
            tvDesc.setText(v.vod_content);
            tvDesc.setMaxLines(4);
            descExpanded = false;
            btnDescToggle.setVisibility(View.VISIBLE);
            btnDescToggle.setText("展开简介");
        } else {
            tvDesc.setVisibility(View.GONE);
            btnDescToggle.setVisibility(View.GONE);
        }

        sources = SpiderHelper.splitSources(v.vod_play_from, v.vod_play_url);
        srcIdx = 0;
        renderSrcTabs();
        renderEps(0);
    }

    private void appendMeta(StringBuilder sb, String label, String val) {
        if (val != null && val.length() > 0) {
            sb.append(label).append("：").append(val).append("\n");
        }
    }

    /** 播放源横滑条。 */
    private void renderSrcTabs() {
        srcRow.removeAllViews();
        for (int i = 0; i < sources.size(); i++) {
            final int idx = i;
            final TextView chip = new TextView(this);
            chip.setText(sources.get(i).from);
            chip.setTextSize(13);
            chip.setPadding(dp(13), dp(6), dp(13), dp(6));
            chip.setSingleLine(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            chip.setLayoutParams(lp);
            setChipOn(chip, idx == srcIdx);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (idx == srcIdx) return;
                    srcIdx = idx;
                    renderSrcTabs();
                    renderEps(idx);
                }
            });
            srcRow.addView(chip);
        }
    }

    private void setChipOn(TextView chip, boolean on) {
        chip.setBackgroundResource(on ? R.drawable.bg_spider_chip_on : R.drawable.bg_spider_chip);
        chip.setTextColor(on ? 0xFFFFFFFF : 0xFFC3CADB);
    }

    /** 选集：按钮按行排布自动换行，超宽的独占一行、末尾省略。 */
    private void renderEps(int idx) {
        epsBox.removeAllViews();
        if (sources.isEmpty() || idx >= sources.size()) return;
        SpiderHelper.Source src = sources.get(idx);
        List<Button> buttons = new ArrayList<Button>();
        for (final SpiderHelper.Episode ep : src.eps) {
            Button b = new Button(this);
            b.setText(ep.name);
            b.setTextSize(13);
            b.setTextColor(0xFFDFE3EE);
            b.setBackgroundResource(R.drawable.bg_spider_chip);
            b.setAllCaps(false);
            b.setMinWidth(dp(64));
            b.setPadding(dp(12), dp(8), dp(12), dp(8));
            b.setMaxLines(1);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openPlayer(src, ep);
                }
            });
            buttons.add(b);
        }
        addFlowButtons(epsBox, buttons);
    }

    private void addFlowButtons(LinearLayout parent, List<Button> buttons) {
        int maxW = getResources().getDisplayMetrics().widthPixels - dp(28);
        LinearLayout row = newRow();
        int rowW = 0;
        for (Button b : buttons) {
            b.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int w = b.getMeasuredWidth();
            if (w > maxW) w = maxW;
            if (rowW > 0 && rowW + dp(8) + w > maxW) {
                parent.addView(row);
                row = newRow();
                rowW = 0;
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    w >= maxW ? ViewGroup.LayoutParams.MATCH_PARENT : ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            if (rowW > 0) lp.leftMargin = dp(8);
            lp.bottomMargin = dp(8);
            row.addView(b, lp);
            rowW += (rowW > 0 ? dp(8) : 0) + w;
        }
        if (row.getChildCount() > 0) parent.addView(row);
    }

    private LinearLayout newRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private void openPlayer(SpiderHelper.Source src, SpiderHelper.Episode ep) {
        SpiderLog.log("native detail openPlayer flag=" + src.from + " ep=" + ep.name);
        Intent in = new Intent(this, SpiderPlayerActivity.class);
        in.putExtra("siteKey", siteKey);
        in.putExtra("flag", src.from);
        in.putExtra("epUrl", ep.url);
        in.putExtra("title", vod == null ? vodName : vod.vod_name);
        in.putExtra("epName", ep.name);
        startActivity(in);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
