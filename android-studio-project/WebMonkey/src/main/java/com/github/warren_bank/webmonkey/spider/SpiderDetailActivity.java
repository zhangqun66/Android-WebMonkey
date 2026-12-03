package com.github.warren_bank.webmonkey.spider;

import com.github.warren_bank.webmonkey.R;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * SpiderDetailActivity：第 6 期原生详情页（照网页版剧场重做）。
 *
 * 顶部导航条（← 返回 + 标题 + ✕ 关闭）/ 海报 + 标题 + meta 信息行
 * （备注/类型/演员，颜色用主题 accent）/ 简介区（标题“简介”+ 可展开/收起的正文）/
 * 线路区：多源时显示线路 chips（⚡ 源名），当前线路加一个 tag 显示“⚡ 当前线路名”，
 * 单源时只显示 tag 不显示列表 / 选集区标题“选集 (N)”+ 右侧“更多 >”（点开底抽屉列出全部剧集）。
 * 点一集进播放页时，把整条源的剧集列表 + 当前集下标一起传过去（下一集功能需要）。
 * 数据解析与 SpiderLog 埋点和第 5 期一样，不动。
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
    private SpiderTheme theme;

    private GlowBackgroundView glowBg;
    private LinearLayout navBar;
    private Button btnNavBack;
    private TextView tvNavTitle;
    private Button btnNavClose;
    private ImageView ivPoster;
    private TextView tvInitial;
    private TextView tvTitle;
    private TextView tvMeta;
    private TextView tvDescTitle;
    private TextView tvDesc;
    private Button btnDescToggle;
    private TextView tvSrcTag;
    private HorizontalScrollView srcScroll;
    private LinearLayout srcRow;
    private TextView tvEpsTitle;
    private Button btnEpsMore;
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

        theme = SpiderTheme.load(this);

        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setStatusBarColor(theme.topBg);
            getWindow().setNavigationBarColor(theme.bg);
        }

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

        glowBg = (GlowBackgroundView) findViewById(R.id.glow_bg);
        navBar = (LinearLayout) findViewById(R.id.nav_bar);
        btnNavBack = (Button) findViewById(R.id.btn_nav_back);
        tvNavTitle = (TextView) findViewById(R.id.tv_nav_title);
        btnNavClose = (Button) findViewById(R.id.btn_nav_close);
        ivPoster = (ImageView) findViewById(R.id.iv_poster);
        tvInitial = (TextView) findViewById(R.id.tv_initial);
        tvTitle = (TextView) findViewById(R.id.tv_title);
        tvMeta = (TextView) findViewById(R.id.tv_meta);
        tvDescTitle = (TextView) findViewById(R.id.tv_desc_title);
        tvDesc = (TextView) findViewById(R.id.tv_desc);
        btnDescToggle = (Button) findViewById(R.id.btn_desc_toggle);
        tvSrcTag = (TextView) findViewById(R.id.tv_src_tag);
        srcScroll = (HorizontalScrollView) findViewById(R.id.src_scroll);
        srcRow = (LinearLayout) findViewById(R.id.src_row);
        tvEpsTitle = (TextView) findViewById(R.id.tv_eps_title);
        btnEpsMore = (Button) findViewById(R.id.btn_eps_more);
        epsBox = (LinearLayout) findViewById(R.id.eps_box);
        progress = (ProgressBar) findViewById(R.id.progress);
        errorBox = (LinearLayout) findViewById(R.id.error_box);
        tvError = (TextView) findViewById(R.id.tv_error);
        btnRetry = (Button) findViewById(R.id.btn_retry);

        applyTheme();

        // 先把列表页带来的名字和海报画出来，详情到了再补全
        tvTitle.setText(vodName);
        tvNavTitle.setText(vodName);
        tvInitial.setText(vodName.length() > 0 ? String.valueOf(vodName.charAt(0)) : "?");
        PosterLoader.loadInto(ivPoster, vodPic);

        btnNavBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        btnNavClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        btnDescToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                descExpanded = !descExpanded;
                tvDesc.setMaxLines(descExpanded ? Integer.MAX_VALUE : 4);
                btnDescToggle.setText(descExpanded ? "收起简介" : "展开简介");
            }
        });
        btnEpsMore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (sources.isEmpty() || srcIdx >= sources.size()) return;
                final SpiderHelper.Source src = sources.get(srcIdx);
                SpiderSheet.showEpisodesSheet(SpiderDetailActivity.this, theme, src.eps, -1,
                        new SpiderSheet.EpisodeListener() {
                    @Override
                    public void onEpisodeSelected(int index) {
                        if (index >= 0 && index < src.eps.size()) {
                            openPlayer(src, src.eps.get(index), index);
                        }
                    }
                });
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

    private void applyTheme() {
        glowBg.setTheme(theme);
        navBar.setBackgroundColor(theme.topBg);
        tvNavTitle.setTextColor(theme.text);
        btnNavBack.setBackground(SpiderTheme.btnNormal(this, theme));
        btnNavBack.setTextColor(theme.text);
        btnNavClose.setBackground(SpiderTheme.btnNormal(this, theme));
        btnNavClose.setTextColor(theme.text);
        tvTitle.setTextColor(theme.text);
        tvMeta.setTextColor(theme.accent);
        tvDescTitle.setTextColor(theme.text);
        tvDesc.setTextColor(theme.textSub);
        btnDescToggle.setTextColor(theme.accent);
        tvEpsTitle.setTextColor(theme.text);
        btnEpsMore.setTextColor(theme.accent);
        btnRetry.setBackground(SpiderTheme.btnNormal(this, theme));
        btnRetry.setTextColor(theme.text);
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
        tvNavTitle.setText(v.vod_name);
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
            tvDescTitle.setVisibility(View.VISIBLE);
            tvDesc.setVisibility(View.VISIBLE);
            // 第 11 期 fix11：简介先去 HTML 标签再显示（有些站给的是
            // "<p>&nbsp;一个虔诚的…</p>"，直接显示会把标签原样露出来）。
            tvDesc.setText(SpiderHelper.stripHtml(v.vod_content));
            tvDesc.setMaxLines(4);
            descExpanded = false;
            btnDescToggle.setVisibility(View.VISIBLE);
            btnDescToggle.setText("展开简介");
        } else {
            tvDescTitle.setVisibility(View.GONE);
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

    /**
     * 线路区：当前线路 tag 总显示“⚡ 当前线路名”；
     * 多源时才显示线路 chips（⚡ 源名），单源时只显示 tag 不显示列表。
     */
    private void renderSrcTabs() {
        srcRow.removeAllViews();
        if (sources.isEmpty()) {
            tvSrcTag.setVisibility(View.GONE);
            srcScroll.setVisibility(View.GONE);
            return;
        }
        tvSrcTag.setVisibility(View.VISIBLE);
        tvSrcTag.setText("⚡ " + sources.get(srcIdx).from);
        tvSrcTag.setBackground(SpiderTheme.rounded(this, theme.accent, 16));
        tvSrcTag.setTextColor(theme.accentText);
        if (sources.size() > 1) {
            srcScroll.setVisibility(View.VISIBLE);
            for (int i = 0; i < sources.size(); i++) {
                final int idx = i;
                final TextView chip = new TextView(this);
                chip.setText("⚡ " + sources.get(i).from);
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
        } else {
            srcScroll.setVisibility(View.GONE);
        }
    }

    private void setChipOn(TextView chip, boolean on) {
        chip.setBackground(on ? SpiderTheme.chipOn(this, theme) : SpiderTheme.chipOff(this, theme));
        chip.setTextColor(on ? theme.accentText : theme.textSub);
    }

    /** 选集：标题“选集 (N)”+ 按钮按行排布自动换行，超宽的独占一行、末尾省略。 */
    private void renderEps(int idx) {
        epsBox.removeAllViews();
        if (sources.isEmpty() || idx >= sources.size()) {
            tvEpsTitle.setText("选集");
            return;
        }
        SpiderHelper.Source src = sources.get(idx);
        tvEpsTitle.setText("选集 (" + src.eps.size() + ")");
        List<Button> buttons = new ArrayList<Button>();
        for (int i = 0; i < src.eps.size(); i++) {
            final SpiderHelper.Episode ep = src.eps.get(i);
            final int epIndex = i;
            Button b = new Button(this);
            b.setText(ep.name);
            b.setTextSize(13);
            b.setTextColor(theme.text);
            b.setBackground(SpiderTheme.chipOff(this, theme));
            b.setAllCaps(false);
            b.setMinWidth(dp(64));
            b.setPadding(dp(12), dp(8), dp(12), dp(8));
            b.setMaxLines(1);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openPlayer(src, ep, epIndex);
                }
            });
            buttons.add(b);
        }
        addFlowButtons(epsBox, buttons);
        // fix58：详情页刚打开还没播，只预取第 1 集和第 2 集的头部（下标 0、1），
        // 点开就立刻起播；再往后的集等进了播放页、窗口滑过去再说。
        // 换线路切到别的源时也一样（只预取这个源的前两集）。
        try {
            SpiderEpisodePrefetch.prefetchDetailHeads(this, siteKey, src.from, src.eps);
        } catch (Throwable ignored) {
        }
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

    /** 进播放页：第 7 期 fix6 起默认用 MPV 播。整条源的剧集列表 + 当前集下标一起传过去（下一集功能需要）。 */
    private void openPlayer(SpiderHelper.Source src, SpiderHelper.Episode ep, int epIndex) {
        SpiderLog.log("native detail openPlayer flag=" + src.from + " ep=" + ep.name + " idx=" + epIndex);
        Intent in = new Intent(this, SpiderMpvPlayerActivity.class);
        in.putExtra("siteKey", siteKey);
        in.putExtra("flag", src.from);
        in.putExtra("epUrl", ep.url);
        in.putExtra("title", vod == null ? vodName : vod.vod_name);
        in.putExtra("epName", ep.name);
        in.putExtra("eps", new ArrayList<SpiderHelper.Episode>(src.eps));
        in.putExtra("epIndex", epIndex);
        // 第 9 期：下面详情区要用的数据（线路列表、简介、地区、演员、年份、导演）。
        in.putExtra("sources", new ArrayList<SpiderHelper.Source>(sources));
        in.putExtra("srcIdx", srcIdx);
        in.putExtra("vodContent", vod == null || vod.vod_content == null ? "" : vod.vod_content);
        in.putExtra("vodArea", vod == null || vod.vod_area == null ? "" : vod.vod_area);
        in.putExtra("vodActor", vod == null || vod.vod_actor == null ? "" : vod.vod_actor);
        in.putExtra("vodYear", vod == null || vod.vod_year == null ? "" : vod.vod_year);
        in.putExtra("vodDirector", vod == null || vod.vod_director == null ? "" : vod.vod_director);
        in.putExtra("vodPlayFrom", vod == null || vod.vod_play_from == null ? "" : vod.vod_play_from);
        // 第 11 期 fix9：纯音频播放时播放页显示封面（vod_pic；没有就传空，播放页保持黑屏）。
        in.putExtra("poster", vod == null || vod.vod_pic == null ? "" : vod.vod_pic);
        startActivity(in);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
