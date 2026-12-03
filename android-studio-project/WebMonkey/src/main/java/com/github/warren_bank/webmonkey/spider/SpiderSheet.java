package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SpiderSheet：第 6 期底抽屉（framework Dialog 实现，不用 BottomSheetDialog）。
 *
 * window 贴底（Gravity.BOTTOM、宽 match_parent），里面分段列选项，点即选即关。
 * 三种抽屉：
 *   首页设置抽屉：📐 排版模式（5 种）+ ✨ 全光谱流光主题（11 款，每款一个色点 + 名字，当前款高亮）；
 *   全部分类抽屉：标题“☰ 全部分类 (N)”+ 全部类目，点即切换；
 *   选集抽屉：全部剧集按行排布，集数多时靠抽屉里的 ScrollView 滑。
 * 抽屉内容全部代码建，不另加布局文件；颜色全部取当前主题。
 */
public class SpiderSheet {

    public interface HomeSheetListener {
        void onLayoutSelected(String layout);
        void onThemeSelected(String themeKey);
    }

    public interface CategoryListener {
        void onCategorySelected(SpiderHelper.Category c);
    }

    public interface EpisodeListener {
        void onEpisodeSelected(int index);
    }

    public interface LineSheetListener {
        void onLineSelected(SpiderLine.Line line);
    }

    public interface FilterSheetListener {
        void onFilterSelected(String key, String value);
        void onFiltersReset();
    }

    public interface SourcePickerListener {
        void onSourcePicked(SpiderSources.Source src);
    }

    private static LinearLayout newGridRow(Activity activity) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private static int dp(Activity a, int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }

    /** 建一个贴底的 Dialog，返回后调用方往 content 里加东西再 show()。 */
    private static Dialog makeBottomDialog(Activity activity, SpiderTheme t) {
        final Dialog d = new Dialog(activity);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = d.getWindow();
        if (w != null) {
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT);
            w.setBackgroundDrawable(new ColorDrawable(0x00000000));
        }
        return d;
    }

    /**
     * 抽屉收尾（三个抽屉共用）：
     * 先量内容高度封顶到屏幕高的 70%，超了就让里面的 ScrollView 滑，抽屉看起来是
     * 个方方正正的盒子而不是通天长条；再 show()；show() 之后把 window 属性重设一
     * 次——宽 = 屏幕宽像素、高 = WRAP_CONTENT、贴底、背景透明。show() 之前设的
     * MATCH_PARENT 在部分机型上不生效（这就是第 6 期抽屉变窄长条的原因），
     * show() 之后再设一次才稳。
     */
    private static void finishSheet(Activity activity, Dialog d, ScrollView sv) {
        finishSheet(activity, d, sv, 0.7f);
    }

    /** 可传最大高度比例的版本：全部分类 65%、筛选/主题抽屉 60%。 */
    private static void finishSheet(Activity activity, Dialog d, ScrollView sv, float maxRatio) {
        int sw = activity.getResources().getDisplayMetrics().widthPixels;
        int maxH = (int) (activity.getResources().getDisplayMetrics().heightPixels * maxRatio);
        sv.measure(View.MeasureSpec.makeMeasureSpec(sw, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST));
        int h = Math.min(sv.getMeasuredHeight(), maxH);
        d.setContentView(sv, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h));
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            w.setGravity(Gravity.BOTTOM);
            w.setBackgroundDrawable(new ColorDrawable(0x00000000));
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = sw;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            w.setAttributes(lp);
        }
    }

    private static int navBarHeight(Activity activity) {
        int id = activity.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        if (id > 0) return activity.getResources().getDimensionPixelSize(id);
        return 0;
    }

    /** 抽屉外壳：圆角顶 + card 底色的 ScrollView 内容区，带一个小拖把。 */
    private static LinearLayout makeSheetBody(Activity activity, SpiderTheme t) {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackground(SpiderTheme.card(activity, t, 18));
        body.setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 24));
        View handle = new View(activity);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(activity, 40), dp(activity, 4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(activity, 12);
        handle.setLayoutParams(hlp);
        handle.setBackground(SpiderTheme.rounded(activity, t.border, 2));
        body.addView(handle);
        return body;
    }

    /** 抽屉外壳：顶部圆角 22dp（只要上面两个角）+ 1.5dp accent 顶边 + topBg 底色。
     * padding 单位 dp：上 / 左 / 右 / 下（调用方按模板给：筛选 16/20/20/30，
     * 全部分类 16/18/18/(24+导航栏)，主题 14/16/16/26）。 */
    private static LinearLayout makeSheetBodyTop(Activity activity, SpiderTheme t,
            int padTopDp, int padLeftDp, int padRightDp, int padBottomDp) {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackground(SpiderTheme.roundedTop(activity, t.topBg, t.accent, 1.5f, 22));
        body.setPadding(dp(activity, padLeftDp), dp(activity, padTopDp),
                dp(activity, padRightDp), dp(activity, padBottomDp));
        View handle = new View(activity);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(activity, 40), dp(activity, 4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(activity, 12);
        handle.setLayoutParams(hlp);
        handle.setBackground(SpiderTheme.rounded(activity, t.border, 2));
        body.addView(handle);
        return body;
    }

    private static TextView makeSectionTitle(Activity activity, SpiderTheme t, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(15);
        tv.setTextColor(t.text);
        tv.setPadding(0, dp(activity, 6), 0, dp(activity, 10));
        return tv;
    }

    /** 抽屉小标题（第 11 期）：12.5sp 加粗 accent 色。 */
    private static TextView makeSheetSectionTitle(Activity activity, SpiderTheme t, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(12.5f);
        tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tv.setTextColor(t.accent);
        tv.setPadding(0, dp(activity, 12), 0, dp(activity, 7));
        return tv;
    }

    /** 一行选项：左文字，当前选中时右打 ✓，整行可点。 */
    private static TextView makeOptionRow(Activity activity, SpiderTheme t, String text, boolean selected) {
        TextView tv = new TextView(activity);
        tv.setText(text + (selected ? "  ✓" : ""));
        tv.setTextSize(14);
        tv.setTextColor(selected ? t.accent : t.text);
        tv.setBackground(selected
                ? SpiderTheme.roundedStroke(activity, t.pillBg, t.accent, 10)
                : SpiderTheme.rounded(activity, t.pillBg, 10));
        tv.setPadding(dp(activity, 14), dp(activity, 11), dp(activity, 14), dp(activity, 11));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(activity, 8);
        tv.setLayoutParams(lp);
        return tv;
    }

    // ---------------------------------------------------------------------------------------------
    // 首页设置抽屉：排版 + 主题
    // ---------------------------------------------------------------------------------------------

    public static void showHomeSheet(final Activity activity, final SpiderTheme t,
            final String currentLayout, final HomeSheetListener listener) {
        final Dialog d = makeBottomDialog(activity, t);
        ScrollView sv = new ScrollView(activity);
        LinearLayout body = makeSheetBodyTop(activity, t, 14, 16, 16, 26);

        // 排版布局：5 个按钮，2 列网格，第 5 个占满整行宽。
        body.addView(makeSheetSectionTitle(activity, t, "排版布局"));
        String[] layouts = new String[] {
                SpiderTheme.LAYOUT_POSTER, SpiderTheme.LAYOUT_COMPACT, SpiderTheme.LAYOUT_FEED,
                SpiderTheme.LAYOUT_LIST_IMG, SpiderTheme.LAYOUT_LIST_TEXT };
        int gap = dp(activity, 7);
        int cellW = (activity.getResources().getDisplayMetrics().widthPixels
                - dp(activity, 32) - gap) / 2;
        LinearLayout layoutGrid = new LinearLayout(activity);
        layoutGrid.setOrientation(LinearLayout.VERTICAL);
        body.addView(layoutGrid);
        LinearLayout layoutRow = null;
        for (int i = 0; i < layouts.length; i++) {
            if (i % 2 == 0) {
                layoutRow = newGridRow(activity);
                layoutGrid.addView(layoutRow);
            }
            final String layout = layouts[i];
            boolean selected = layout.equals(currentLayout);
            TextView cell = new TextView(activity);
            cell.setText(SpiderTheme.layoutLabel(layout) + (selected ? " ✓" : ""));
            cell.setTextSize(11.5f);
            cell.setSingleLine(true);
            cell.setEllipsize(TextUtils.TruncateAt.END);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(dp(activity, 6), dp(activity, 8), dp(activity, 6), dp(activity, 8));
            cell.setBackground(selected
                    ? SpiderTheme.rounded(activity, t.accent, 10)
                    : SpiderTheme.roundedStroke(activity, t.pillBg, t.border, 10));
            cell.setTextColor(selected ? t.accentText : t.text);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    listener.onLayoutSelected(layout);
                }
            });
            LinearLayout.LayoutParams lp;
            if (i == layouts.length - 1 && i % 2 == 0) {
                // 第 5 个按钮占满整行宽
                lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            } else {
                lp = new LinearLayout.LayoutParams(
                        cellW, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i % 2 == 0) lp.rightMargin = gap;
            }
            lp.bottomMargin = gap;
            layoutRow.addView(cell, lp);
        }

        // 全光谱主题色系：11 个按钮，2 列网格，前面加一个 10dp 的色点圆点。
        body.addView(makeSheetSectionTitle(activity, t, "全光谱主题色系"));
        LinearLayout themeGrid = new LinearLayout(activity);
        themeGrid.setOrientation(LinearLayout.VERTICAL);
        body.addView(themeGrid);
        LinearLayout themeRow = null;
        for (int i = 0; i < SpiderTheme.ALL.length; i++) {
            if (i % 2 == 0) {
                themeRow = newGridRow(activity);
                themeGrid.addView(themeRow);
            }
            final SpiderTheme item = SpiderTheme.ALL[i];
            boolean selected = item.key.equals(t.key);
            LinearLayout cell = new LinearLayout(activity);
            cell.setOrientation(LinearLayout.HORIZONTAL);
            cell.setGravity(Gravity.CENTER_VERTICAL);
            cell.setBackground(selected
                    ? SpiderTheme.rounded(activity, t.accent, 10)
                    : SpiderTheme.roundedStroke(activity, t.pillBg, t.border, 10));
            cell.setPadding(dp(activity, 6), dp(activity, 8), dp(activity, 6), dp(activity, 8));
            View dot = new View(activity);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(activity, 10), dp(activity, 10));
            dlp.rightMargin = dp(activity, 5);
            dot.setLayoutParams(dlp);
            dot.setBackground(SpiderTheme.rounded(activity, item.accent, 5));
            cell.addView(dot);
            TextView name = new TextView(activity);
            name.setText(item.label + (selected ? " ✓" : ""));
            name.setTextSize(11.5f);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setTextColor(selected ? t.accentText : t.text);
            cell.addView(name, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            cell.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    listener.onThemeSelected(item.key);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    cellW, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i % 2 == 0) lp.rightMargin = gap;
            lp.bottomMargin = gap;
            themeRow.addView(cell, lp);
        }

        sv.addView(body);
        finishSheet(activity, d, sv, 0.6f);
        SpiderLog.log("native sheet home show layout=" + currentLayout + " theme=" + t.key);
    }

    // ---------------------------------------------------------------------------------------------
    // 全部分类抽屉
    // ---------------------------------------------------------------------------------------------

    public static void showCategoriesSheet(final Activity activity, final SpiderTheme t,
            final List<SpiderHelper.Category> cats, final String currentTid,
            final CategoryListener listener) {
        final Dialog d = makeBottomDialog(activity, t);
        ScrollView sv = new ScrollView(activity);
        int navH = navBarHeight(activity);
        int navHdp = Math.round(navH / activity.getResources().getDisplayMetrics().density);
        LinearLayout body = makeSheetBodyTop(activity, t, 16, 18, 18, 24 + navHdp);
        int n = cats == null ? 0 : cats.size();
        // 标题行：“☰ 全部分类 (N)”+ 右侧 "✕"（点一下关弹窗）
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(activity);
        title.setText("☰ 全部分类 (" + n + ")");
        title.setTextSize(15);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextColor(t.accent);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(title, tlp);
        TextView close = new TextView(activity);
        close.setText("✕");
        close.setTextSize(15);
        close.setTextColor(t.accent);
        close.setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 8), dp(activity, 4));
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
            }
        });
        header.addView(close);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(activity, 12);
        body.addView(header, hlp);
        // 3 列网格，行高 40dp，间距 10dp，网格 padding 4dp 2dp 30dp 2dp
        int gap = dp(activity, 10);
        int cellW = (activity.getResources().getDisplayMetrics().widthPixels
                - dp(activity, 36) - dp(activity, 4) - gap * 2) / 3;
        LinearLayout grid = new LinearLayout(activity);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(activity, 2), dp(activity, 4), dp(activity, 2), dp(activity, 30));
        body.addView(grid);
        if (cats != null) {
            LinearLayout row = null;
            for (int i = 0; i < cats.size(); i++) {
                if (i % 3 == 0) {
                    row = newGridRow(activity);
                    grid.addView(row);
                }
                final SpiderHelper.Category c = cats.get(i);
                final TextView chip = new TextView(activity);
                chip.setText(c.typeName);
                chip.setTextSize(13);
                chip.setSingleLine(true);
                chip.setEllipsize(TextUtils.TruncateAt.END);
                chip.setGravity(Gravity.CENTER);
                chip.setPadding(dp(activity, 6), 0, dp(activity, 6), 0);
                boolean on = c.typeId.equals(currentTid);
                chip.setBackground(on ? SpiderTheme.chipOn(activity, t) : SpiderTheme.chipOff(activity, t));
                chip.setTextColor(on ? t.accentText : t.text);
                chip.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        d.dismiss();
                        listener.onCategorySelected(c);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        cellW, dp(activity, 40));
                if (i % 3 != 2) lp.rightMargin = gap;
                lp.bottomMargin = gap;
                row.addView(chip, lp);
            }
        }
        sv.addView(body);
        finishSheet(activity, d, sv, 0.65f);
        SpiderLog.log("native sheet categories show count=" + n);
    }

    // ---------------------------------------------------------------------------------------------
    // 筛选抽屉（第 11 期）：FAB 点开，底部弹窗，最大高度 60% 屏高
    // ---------------------------------------------------------------------------------------------

    public static void showFilterSheet(final Activity activity, final SpiderTheme t,
            final List<SpiderHelper.Filter> filters, final Map<String, String> extend,
            final FilterSheetListener listener) {
        final Dialog d = makeBottomDialog(activity, t);
        ScrollView sv = new ScrollView(activity);
        LinearLayout body = makeSheetBodyTop(activity, t, 16, 20, 20, 30);
        // 标题“影视筛选”+ 右侧 "重置"（accent 色可点）
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(activity);
        title.setText("影视筛选");
        title.setTextSize(15);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextColor(t.text);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(title, tlp);
        TextView reset = new TextView(activity);
        reset.setText("重置");
        reset.setTextSize(13);
        reset.setTextColor(t.accent);
        reset.setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 8), dp(activity, 4));
        reset.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
                listener.onFiltersReset();
            }
        });
        header.addView(reset);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(activity, 14);
        body.addView(header, hlp);
        if (filters == null || filters.isEmpty()) {
            TextView hint = new TextView(activity);
            hint.setText("当前分类没有可筛选的项目");
            hint.setTextSize(12);
            hint.setTextColor(t.textSub);
            body.addView(hint);
        } else {
            for (int i = 0; i < filters.size(); i++) {
                final SpiderHelper.Filter f = filters.get(i);
                TextView groupTitle = new TextView(activity);
                groupTitle.setText(f.name);
                groupTitle.setTextSize(12);
                groupTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                groupTitle.setTextColor(t.accent);
                groupTitle.setPadding(0, dp(activity, 4), 0, dp(activity, 8));
                body.addView(groupTitle);
                HorizontalScrollView hsv = new HorizontalScrollView(activity);
                hsv.setHorizontalScrollBarEnabled(false);
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                hsv.addView(row);
                String cur = extend == null ? null : extend.get(f.key);
                if (f.values != null) {
                    for (int j = 0; j < f.values.size(); j++) {
                        final SpiderHelper.FilterValue fv = f.values.get(j);
                        final TextView chip = new TextView(activity);
                        chip.setText(fv.n);
                        chip.setTextSize(12);
                        chip.setSingleLine(true);
                        chip.setPadding(dp(activity, 14), dp(activity, 5), dp(activity, 14), dp(activity, 5));
                        boolean on = (fv.v != null && fv.v.equals(cur))
                                || (cur == null && (fv.v == null || fv.v.length() == 0));
                        if (on) {
                            // 第 11 期 fix7：选中项 accent 底 + accentText 字 + 加粗（模板 .filter-opt.active）。
                            chip.setBackground(SpiderTheme.chipOn(activity, t));
                            chip.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                        } else {
                            // 第 11 期 fix7：未选中项 accent 色 30% 透明边框（原来是 theme.border，
                            // purewhite 下只有 8% 黑、几乎看不见），字色保持主色。
                            chip.setBackground(SpiderTheme.roundedStroke(activity, t.pillBg,
                                    (t.accent & 0x00FFFFFF) | 0x4D000000, 16));
                        }
                        chip.setTextColor(on ? t.accentText : t.text);
                        chip.setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                d.dismiss();
                                listener.onFilterSelected(f.key, fv.v);
                            }
                        });
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                        if (j > 0) lp.leftMargin = dp(activity, 8);
                        row.addView(chip, lp);
                    }
                }
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = dp(activity, 14);
                body.addView(hsv, rlp);
            }
        }
        sv.addView(body);
        finishSheet(activity, d, sv, 0.6f);
        SpiderLog.log("native sheet filter show groups=" + (filters == null ? 0 : filters.size()));
    }

    // ---------------------------------------------------------------------------------------------
    // 源选择弹窗（第 11 期）：居中卡片对话框（不是贴底抽屉），宽 92% 屏宽（最大 420dp），
    // 高 78% 屏高，圆角 24dp，1.5dp accent 边。tab + 子 tab（已选/全部）+ 搜索 + 源列表。
    // 点项选源（调 listener 后关弹窗）；点每项右侧开关只切换排除状态，不切源。
    // 返回 Dialog，调用方（首页）记下来，onDestroy 里 dismiss。
    // 第 11 期 fix2：tab 从 5 个改成 4 个 [线路] [Py] [Js] [采集源]，去掉“额外线路”。
    // fix59：[线路] 是单层列表（lines.json 里定义的线路 + 内置线路），
    // 点一条线路 = 立即切换：存线路、后台读新线路的配置、取它的第一个源
    // （优先和当前同 key 的站），关弹窗调 listener 进首页；不用先点线路文件
    // 再进二级选源。Py/Js/采集源三 tab 和原来一样，每次打开现扫。
    // ---------------------------------------------------------------------------------------------

    public static Dialog showSourcePicker(final Activity activity, final SpiderTheme t,
            final List<SpiderSources.Group> groups, final List<SpiderLine.Line> lines,
            final SpiderLine.Line currentLine, final String currentType,
            final String currentKey, final SourcePickerListener listener) {
        final Dialog d = new Dialog(activity);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        final String[] types = new String[] { SpiderSources.TYPE_LINE, SpiderSources.TYPE_PY,
                SpiderSources.TYPE_JS, SpiderSources.TYPE_CJ };
        final String[] typeNames = new String[] { "线路", "Py", "Js", "采集源" };
        final String[] activeTab = new String[] { currentType };
        if (activeTab[0] == null || SpiderSources.TYPE_HOST.equals(activeTab[0])
                || SpiderSources.TYPE_XL.equals(activeTab[0])) {
            activeTab[0] = SpiderSources.TYPE_LINE;
        }
        boolean knownTab = false;
        for (int i = 0; i < types.length; i++) {
            if (types[i].equals(activeTab[0])) knownTab = true;
        }
        if (!knownTab) activeTab[0] = SpiderSources.TYPE_LINE;
        final String[] subTab = new String[] { "selected" };
        final String[] kw = new String[] { "" };

        GradientDrawable cardBg = SpiderTheme.rounded(activity, t.topBg, 24);
        cardBg.setStroke(Math.round(1.5f * activity.getResources().getDisplayMetrics().density),
                t.accent);
        final LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(cardBg);

        // 标题行：“数据源选择 (N)”+ 右侧 "✕"
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(activity, 18), dp(activity, 14), dp(activity, 18), dp(activity, 4));
        final TextView title = new TextView(activity);
        title.setText("数据源选择 (0)");
        title.setTextSize(15);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextColor(t.accent);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(title, tlp);
        TextView close = new TextView(activity);
        close.setText("✕");
        close.setTextSize(15);
        close.setTextColor(t.accent);
        close.setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 8), dp(activity, 4));
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
            }
        });
        header.addView(close);
        card.addView(header);

        // tab 栏：5 个 tab，横向可滑
        final HorizontalScrollView tabScroll = new HorizontalScrollView(activity);
        tabScroll.setHorizontalScrollBarEnabled(false);
        final LinearLayout tabRow = new LinearLayout(activity);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setBackground(SpiderTheme.rounded(activity, t.pillBg, 14));
        tabRow.setPadding(dp(activity, 3), dp(activity, 3), dp(activity, 3), dp(activity, 3));
        tabScroll.addView(tabRow);
        LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tabLp.setMargins(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 6));
        card.addView(tabScroll, tabLp);

        // 子 tab 栏：已选源 / 全部源 + 右侧“全部选中/取消全选”
        final LinearLayout subRow = new LinearLayout(activity);
        subRow.setOrientation(LinearLayout.HORIZONTAL);
        subRow.setGravity(Gravity.CENTER_VERTICAL);
        subRow.setBackground(SpiderTheme.rounded(activity, t.pillBg, 10));
        subRow.setPadding(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 2));
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.setMargins(dp(activity, 14), dp(activity, 4), dp(activity, 14), dp(activity, 6));
        card.addView(subRow, subLp);

        // 搜索框
        final EditText search = new EditText(activity);
        search.setHint("输入源名称快速过滤...");
        search.setTextSize(12);
        search.setTextColor(t.text);
        search.setHintTextColor(t.textSub);
        search.setSingleLine(true);
        search.setBackground(SpiderTheme.roundedStroke(activity, t.inputBg, t.border, 17));
        search.setPadding(dp(activity, 14), 0, dp(activity, 14), 0);
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 34));
        searchLp.setMargins(dp(activity, 14), dp(activity, 4), dp(activity, 14), dp(activity, 8));
        card.addView(search, searchLp);

        // 源列表
        final ScrollView listScroll = new ScrollView(activity);
        final LinearLayout listBox = new LinearLayout(activity);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(activity, 14), dp(activity, 4), dp(activity, 14), dp(activity, 20));
        listScroll.addView(listBox);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        card.addView(listScroll, listLp);

        // 第 11 期 fix8：打开 / 切 tab 时滚到当前源那行（Py 源多时不用自己翻）。
        final View[] currentItem = new View[1];
        final Runnable scrollToCurrent = new Runnable() {
            @Override
            public void run() {
                if (currentItem[0] != null) scrollIntoView(listScroll, currentItem[0]);
            }
        };

        final Runnable[] refresh = new Runnable[1];
        refresh[0] = new Runnable() {
            @Override
            public void run() {
                // tab 栏：每组总数（线路 tab 计线路文件数，内置 + 扫到的 *.json）
                tabRow.removeAllViews();
                for (int i = 0; i < types.length; i++) {
                    final String type = types[i];
                    List<SpiderSources.Source> list = SpiderSources.TYPE_LINE.equals(type)
                            ? buildLineSources(lines) : groupSites(groups, type);
                    int n = list == null ? 0 : list.size();
                    final TextView tab = new TextView(activity);
                    tab.setText(typeNames[i] + " (" + n + ")");
                    tab.setTextSize(11.5f);
                    tab.setSingleLine(true);
                    tab.setGravity(Gravity.CENTER);
                    tab.setPadding(dp(activity, 8), dp(activity, 7), dp(activity, 8), dp(activity, 7));
                    boolean on = type.equals(activeTab[0]);
                    tab.setBackground(on ? SpiderTheme.rounded(activity, t.accent, 10)
                            : SpiderTheme.rounded(activity, 0x00000000, 10));
                    tab.setTextColor(on ? t.accentText : t.textSub);
                    tab.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            activeTab[0] = type;
                            kw[0] = "";
                            search.setText("");
                            refresh[0].run();
                            // 第 11 期 fix8：切 tab 后也滚到当前源那行。
                            listScroll.post(scrollToCurrent);
                        }
                    });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (i > 0) lp.leftMargin = dp(activity, 4);
                    tabRow.addView(tab, lp);
                }
                // 子 tab 栏：线路 tab 是单层线路列表，没有“已选/全部”概念，整栏藏起来。
                final boolean isLineTab = SpiderSources.TYPE_LINE.equals(activeTab[0]);
                subRow.removeAllViews();
                subRow.setVisibility(isLineTab ? View.GONE : View.VISIBLE);
                // 当前 tab 的列表：线路 tab = lines.json 里的线路（单层），其余取 group。
                List<SpiderSources.Source> rawList = isLineTab
                        ? buildLineSources(lines)
                        : groupSites(groups, activeTab[0]);
                if (rawList == null) rawList = new ArrayList<SpiderSources.Source>();
                final List<SpiderSources.Source> curList = rawList;
                // 排除集合按“站”类型取：线路行没有排除概念，用 line 类型（恒为空集）。
                final String exType = isLineTab ? SpiderSources.TYPE_LINE : activeTab[0];
                Set<String> ex = getExcludedSafe(activity, exType);
                final int selectedCount = isLineTab ? curList.size() : Math.max(0, curList.size() - ex.size());
                final boolean allSelected = isLineTab || ex.isEmpty();
                final TextView subSelected = new TextView(activity);
                subSelected.setText("已选源 (" + selectedCount + ")");
                subSelected.setTextSize(11);
                subSelected.setSingleLine(true);
                subSelected.setGravity(Gravity.CENTER);
                subSelected.setPadding(dp(activity, 4), dp(activity, 6), dp(activity, 4), dp(activity, 6));
                boolean selOn = "selected".equals(subTab[0]);
                subSelected.setBackground(selOn ? SpiderTheme.rounded(activity, t.accent, 8)
                        : SpiderTheme.rounded(activity, 0x00000000, 8));
                subSelected.setTextColor(selOn ? t.accentText : t.textSub);
                subSelected.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        subTab[0] = "selected";
                        refresh[0].run();
                    }
                });
                LinearLayout.LayoutParams subSelLp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                subRow.addView(subSelected, subSelLp);
                final TextView subAll = new TextView(activity);
                subAll.setText("全部源 (" + curList.size() + ")");
                subAll.setTextSize(11);
                subAll.setSingleLine(true);
                subAll.setGravity(Gravity.CENTER);
                subAll.setPadding(dp(activity, 4), dp(activity, 6), dp(activity, 4), dp(activity, 6));
                boolean allOn = "all".equals(subTab[0]);
                subAll.setBackground(allOn ? SpiderTheme.rounded(activity, t.accent, 8)
                        : SpiderTheme.rounded(activity, 0x00000000, 8));
                subAll.setTextColor(allOn ? t.accentText : t.textSub);
                subAll.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        subTab[0] = "all";
                        refresh[0].run();
                    }
                });
                LinearLayout.LayoutParams subAllLp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                subRow.addView(subAll, subAllLp);
                final TextView toggleAll = new TextView(activity);
                toggleAll.setText(allSelected ? "取消全选" : "全部选中");
                toggleAll.setTextSize(11);
                toggleAll.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                toggleAll.setSingleLine(true);
                toggleAll.setTextColor(t.accent);
                toggleAll.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));
                toggleAll.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Set<String> next = new HashSet<String>();
                        if (allSelected) {
                            for (int i = 0; i < curList.size(); i++) next.add(curList.get(i).key);
                        }
                        SpiderSources.setExcluded(activity, exType, next);
                        refresh[0].run();
                    }
                });
                // fix59：线路 tab 整栏已藏（subRow GONE），这行只对站 tab 生效。
                subRow.addView(toggleAll);
                // 源列表：子 tab + 搜索过滤（线路行不过滤排除）
                List<SpiderSources.Source> filtered = new ArrayList<SpiderSources.Source>();
                String q = kw[0] == null ? "" : kw[0].trim().toLowerCase();
                Set<String> excluded = getExcludedSafe(activity, exType);
                for (int i = 0; i < curList.size(); i++) {
                    SpiderSources.Source s = curList.get(i);
                    if (!isLineTab && "selected".equals(subTab[0]) && excluded.contains(s.key)) continue;
                    if (q.length() > 0) {
                        String name = s.name == null ? "" : s.name.toLowerCase();
                        String key = s.key == null ? "" : s.key.toLowerCase();
                        if (!name.contains(q) && !key.contains(q)) continue;
                    }
                    filtered.add(s);
                }
                title.setText("数据源选择 (" + filtered.size() + ")");
                currentItem[0] = null;
                listBox.removeAllViews();
                if (filtered.isEmpty()) {
                    TextView empty = new TextView(activity);
                    empty.setText("selected".equals(subTab[0])
                            ? "未选择任何源，请到「全部源」页选中" : "无数据");
                    empty.setTextSize(12);
                    empty.setTextColor(t.textSub);
                    empty.setGravity(Gravity.CENTER);
                    empty.setPadding(0, dp(activity, 30), 0, dp(activity, 30));
                    listBox.addView(empty);
                } else {
                    for (int i = 0; i < filtered.size(); i++) {
                        final SpiderSources.Source s = filtered.get(i);
                        // 线路文件行：当前线路（存的那条）打 ✓；源行：当前源打 ✓。
                        final boolean isLineRow = SpiderSources.TYPE_LINE.equals(s.type);
                        final boolean isCurrent;
                        if (isLineRow) {
                            isCurrent = s.line != null && s.line.toPref().equals(
                                    SpiderLine.getSavedLine(activity).toPref());
                        } else {
                            isCurrent = s.key != null && s.key.equals(currentKey)
                                    && s.type != null && s.type.equals(currentType);
                        }
                        final LinearLayout item = new LinearLayout(activity);
                        item.setOrientation(LinearLayout.HORIZONTAL);
                        item.setGravity(Gravity.CENTER_VERTICAL);
                        GradientDrawable itemBg = SpiderTheme.rounded(activity, t.pillBg, 12);
                        itemBg.setStroke(dp(activity, 1), isCurrent ? t.accent : t.border);
                        item.setBackground(itemBg);
                        item.setPadding(dp(activity, 14), dp(activity, 10),
                                dp(activity, 14), dp(activity, 10));
                        TextView badge = new TextView(activity);
                        badge.setText(isLineRow ? "线路" : (s.type == null ? "" : s.type));
                        badge.setTextSize(9.5f);
                        badge.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                        badge.setPadding(dp(activity, 4), dp(activity, 1), dp(activity, 4), dp(activity, 1));
                        badge.setBackground(SpiderTheme.rounded(activity,
                                SpiderSources.badgeBgColor(s.type), 5));
                        badge.setTextColor(SpiderSources.badgeTextColor(s.type));
                        item.addView(badge);
                        TextView name = new TextView(activity);
                        String nameText = s.name == null ? (s.key == null ? "" : s.key) : s.name;
                        if (isLineRow && isCurrent) nameText += "（当前线路）";
                        name.setText(nameText);
                        name.setTextSize(13.5f);
                        name.setSingleLine(true);
                        name.setEllipsize(TextUtils.TruncateAt.END);
                        name.setTextColor(isCurrent ? t.accent : t.text);
                        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0,
                                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                        nlp.leftMargin = dp(activity, 8);
                        item.addView(name, nlp);
                        if (isCurrent) {
                            TextView check = new TextView(activity);
                            check.setText("✓");
                            check.setTextSize(14);
                            check.setTextColor(t.accent);
                            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
                            clp.leftMargin = dp(activity, 6);
                            item.addView(check, clp);
                        }
                        // 单源开关只对站生效，线路文件行没有开关。
                        if (!isLineRow) {
                            final boolean checked = !excluded.contains(s.key);
                            final TextView toggle = new TextView(activity);
                            toggle.setText(checked ? "✅" : "⭕");
                            toggle.setTextSize(18);
                            toggle.setPadding(dp(activity, 4), dp(activity, 4),
                                    dp(activity, 4), dp(activity, 4));
                            toggle.setOnClickListener(new View.OnClickListener() {
                                @Override
                                public void onClick(View v) {
                                    Set<String> next = getExcludedSafe(activity, exType);
                                    if (next.contains(s.key)) {
                                        next.remove(s.key);
                                    } else {
                                        next.add(s.key);
                                    }
                                    SpiderSources.setExcluded(activity, exType, next);
                                    refresh[0].run();
                                }
                            });
                            LinearLayout.LayoutParams tglp = new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
                            tglp.leftMargin = dp(activity, 8);
                            item.addView(toggle, tglp);
                        }
                        item.setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                if (isLineRow && s.line != null) {
                                    // fix59：点线路 = 立即切换，只点一下：存线路，后台读新线路的
                                    // 配置，取它的第一个源（优先和当前同 key 的站），关弹窗调
                                    // listener 进首页；不用先进二级再选源。弹窗不关，只等读完。
                                    final SpiderLine.Line picked = s.line;
                                    SpiderLine.saveLine(activity, picked);
                                    SpiderLog.log("native sheet source pick line " + picked.toPref());
                                    listBox.removeAllViews();
                                    TextView loading = new TextView(activity);
                                    loading.setText("正在读取线路…");
                                    loading.setTextSize(12);
                                    loading.setTextColor(t.textSub);
                                    loading.setGravity(Gravity.CENTER);
                                    loading.setPadding(0, dp(activity, 30), 0, dp(activity, 30));
                                    listBox.addView(loading);
                                    new Thread(new Runnable() {
                                        @Override
                                        public void run() {
                                            try {
                                                SpiderConfig cfg = SpiderLine.loadConfig(activity, picked);
                                                final List<SpiderSources.Source> hosts =
                                                        buildHostSources(cfg.getSites());
                                                SpiderSources.Source target = null;
                                                if (hosts != null) {
                                                    for (int i = 0; i < hosts.size(); i++) {
                                                        SpiderSources.Source h = hosts.get(i);
                                                        if (h != null && h.key != null && h.key.equals(currentKey)) {
                                                            target = h;
                                                            break;
                                                        }
                                                    }
                                                    if (target == null && !hosts.isEmpty()) target = hosts.get(0);
                                                }
                                                final SpiderSources.Source pickTarget = target;
                                                activity.runOnUiThread(new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        if (pickTarget == null) {
                                                            Toast.makeText(activity, "该线路没有可用源",
                                                                    Toast.LENGTH_SHORT).show();
                                                            refresh[0].run();
                                                            return;
                                                        }
                                                        try {
                                                            d.dismiss();
                                                            listener.onSourcePicked(pickTarget);
                                                        } catch (Throwable e) {
                                                            SpiderLog.log("native sheet source pick line fail " + e);
                                                            Toast.makeText(activity, "切换失败："
                                                                    + (e.getMessage() == null ? e.toString() : e.getMessage()),
                                                                    Toast.LENGTH_LONG).show();
                                                        }
                                                    }
                                                });
                                            } catch (final Throwable e) {
                                                SpiderLog.log("native sheet source pick line fail " + e);
                                                activity.runOnUiThread(new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        Toast.makeText(activity, "线路加载失败："
                                                                + (e.getMessage() == null ? e.toString() : e.getMessage()),
                                                                Toast.LENGTH_LONG).show();
                                                        refresh[0].run();
                                                    }
                                                });
                                            }
                                        }
                                    }).start();
                                    return;
                                }
                                // 点源：关弹窗、调 listener；包一层 try/catch，出错只弹提示、绝不闪退。
                                SpiderLog.log("native sheet source pick tap type=" + s.type + " key=" + s.key);
                                try {
                                    d.dismiss();
                                    listener.onSourcePicked(s);
                                } catch (Throwable e) {
                                    SpiderLog.log("native sheet source pick fail " + e);
                                    Toast.makeText(activity, "切换失败："
                                            + (e.getMessage() == null ? e.toString() : e.getMessage()),
                                            Toast.LENGTH_LONG).show();
                                }
                            }
                        });
                        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                        ilp.bottomMargin = dp(activity, 7);
                        // 第 11 期 fix8：记下当前源那行，给打开 / 切 tab 时的滚动定位用。
                        if (isCurrent) currentItem[0] = item;
                        listBox.addView(item, ilp);
                    }
                }
                SpiderLog.log("native sheet source picker tab=" + activeTab[0]
                        + " sub=" + subTab[0] + " count=" + filtered.size());
            }
        };
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                kw[0] = s == null ? "" : s.toString();
                refresh[0].run();
            }
        });
        refresh[0].run();
        d.setContentView(card, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0x00000000));
            WindowManager.LayoutParams lp = w.getAttributes();
            int sw = activity.getResources().getDisplayMetrics().widthPixels;
            int sh = activity.getResources().getDisplayMetrics().heightPixels;
            lp.width = Math.min((int) (sw * 0.92), dp(activity, 420));
            lp.height = (int) (sh * 0.78);
            lp.gravity = Gravity.CENTER;
            w.setAttributes(lp);
        }
        SpiderLog.log("native sheet source picker show current=" + currentType + "/" + currentKey);
        // 第 11 期 fix8：打开后滚到当前源那行（Py 源多时不用自己翻）。
        listScroll.post(scrollToCurrent);
        return d;
    }

    private static List<SpiderSources.Source> groupSites(List<SpiderSources.Group> groups, String type) {
        if (groups == null || type == null) return null;
        for (int i = 0; i < groups.size(); i++) {
            SpiderSources.Group g = groups.get(i);
            if (g != null && type.equals(g.type)) return g.sites;
        }
        return null;
    }

    /** fix59：线路 tab 的行：lines.json 里的线路；内置线路永远第一行
     *（lines.json 里写了内置就用它的名字，没写就补默认的；不会出现两条内置）。
     * cj.json 不是线路配置，跳过（兜底）。 */
    private static List<SpiderSources.Source> buildLineSources(List<SpiderLine.Line> lines) {
        List<SpiderSources.Source> out = new ArrayList<SpiderSources.Source>();
        SpiderSources.Source builtinRow = null;
        if (lines != null) {
            for (int i = 0; i < lines.size(); i++) {
                SpiderLine.Line l = lines.get(i);
                if (l == null) continue;
                if ("cj.json".equalsIgnoreCase(l.name)) continue;
                SpiderSources.Source row = new SpiderSources.Source(
                        SpiderSources.TYPE_LINE, l.toPref(), l.name, null, l);
                if (l.isBuiltin()) builtinRow = row;
                else out.add(row);
            }
        }
        if (builtinRow == null) {
            SpiderLine.Line builtin = SpiderLine.Line.builtin();
            builtinRow = new SpiderSources.Source(SpiderSources.TYPE_LINE,
                    builtin.toPref(), builtin.name, null, builtin);
        }
        out.add(0, builtinRow);
        return out;
    }

    /** 一条线路配置里的站点 → 宿主源（点线路切换时取第一个源用）。 */
    private static List<SpiderSources.Source> buildHostSources(List<Site> sites) {
        List<SpiderSources.Source> out = new ArrayList<SpiderSources.Source>();
        if (sites == null) return out;
        for (int i = 0; i < sites.size(); i++) {
            Site s = sites.get(i);
            if (s == null || s.getKey() == null) continue;
            String name = s.getName() == null ? s.getKey() : s.getName();
            out.add(new SpiderSources.Source(SpiderSources.TYPE_HOST, s.getKey(), name, s, null));
        }
        return out;
    }

    /** getExcluded 的空安全版：后端返回 null 时当成空集。 */
    private static Set<String> getExcludedSafe(Activity activity, String type) {
        try {
            Set<String> s = SpiderSources.getExcluded(activity, type);
            if (s != null) return new HashSet<String>(s);
        } catch (Throwable ignored) {
        }
        return new HashSet<String>();
    }

    // ---------------------------------------------------------------------------------------------
    // 选线路抽屉（第 6 期 fix2）：点菜单「影视」先选线路再进首页，像 TVBox 点播那样。
    // ---------------------------------------------------------------------------------------------

    public static void showLineSheet(final Activity activity, final SpiderTheme t,
            final List<SpiderLine.Line> lines, final SpiderLine.Line current,
            final LineSheetListener listener) {
        final Dialog d = makeBottomDialog(activity, t);
        ScrollView sv = new ScrollView(activity);
        LinearLayout body = makeSheetBody(activity, t);
        body.addView(makeSectionTitle(activity, t, "选择线路"));
        // 内置线路永远在第一行
        addLineRow(activity, t, d, SpiderLine.Line.builtin(), current, listener, body);
        if (lines != null) {
            for (int i = 0; i < lines.size(); i++) {
                SpiderLine.Line l = lines.get(i);
                // fix59：lines.json 里写了内置就不再重复加（内置已在第一行）。
                if (l != null && l.isBuiltin()) continue;
                addLineRow(activity, t, d, lines.get(i), current, listener, body);
            }
        }
        if (lines == null || lines.isEmpty()) {
            TextView hint = new TextView(activity);
            hint.setText("手机上没找到线路文件（/storage/emulated/0/lz/lines.json），"
                    + "或没有“所有文件访问”权限；也可以下面输入配置链接。");
            hint.setTextSize(12);
            hint.setTextColor(t.textSub);
            hint.setPadding(0, dp(activity, 2), 0, dp(activity, 10));
            body.addView(hint);
        }
        TextView urlRow = makeOptionRow(activity, t, "输入配置链接…", false);
        urlRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
                showUrlInputDialog(activity, t, listener);
            }
        });
        body.addView(urlRow);
        sv.addView(body);
        finishSheet(activity, d, sv);
        SpiderLog.log("native sheet line show count=" + (lines == null ? 0 : lines.size()));
    }

    /** 选线路里的一行：线路名，当前选中的那条右打 ✓。 */
    private static void addLineRow(final Activity activity, final SpiderTheme t,
            final Dialog d, final SpiderLine.Line line, final SpiderLine.Line current,
            final LineSheetListener listener, LinearLayout body) {
        boolean selected = current != null && line.toPref().equals(current.toPref());
        TextView row = makeOptionRow(activity, t, line.name, selected);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
                listener.onLineSelected(line);
            }
        });
        body.addView(row);
    }

    /** 输入配置链接的小窗口：一个输入框 + 取消/确定。 */
    public static void showUrlInputDialog(final Activity activity, final SpiderTheme t,
            final LineSheetListener listener) {
        final Dialog d = new Dialog(activity);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackground(SpiderTheme.card(activity, t, 14));
        body.setPadding(dp(activity, 18), dp(activity, 16), dp(activity, 18), dp(activity, 18));
        TextView title = new TextView(activity);
        title.setText("输入配置链接");
        title.setTextSize(16);
        title.setTextColor(t.text);
        title.setPadding(0, 0, 0, dp(activity, 12));
        body.addView(title);
        final EditText input = new EditText(activity);
        input.setHint("https://…/xxx.json");
        input.setTextSize(14);
        input.setTextColor(t.text);
        input.setHintTextColor(t.textSub);
        input.setSingleLine(true);
        input.setBackground(SpiderTheme.roundedStroke(activity, t.pillBg, t.border, 10));
        input.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
        body.addView(input);
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(activity, 14);
        row.setLayoutParams(rlp);
        Button cancel = new Button(activity);
        cancel.setText("取消");
        cancel.setTextColor(t.text);
        cancel.setBackground(SpiderTheme.btnNormal(activity, t));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
            }
        });
        row.addView(cancel);
        Button ok = new Button(activity);
        ok.setText("确定");
        ok.setTextColor(t.accentText);
        ok.setBackground(SpiderTheme.btnPrimary(activity, t));
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        okLp.leftMargin = dp(activity, 10);
        ok.setLayoutParams(okLp);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String url = input.getText().toString().trim();
                if (url.length() == 0) {
                    Toast.makeText(activity, "先填链接", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    Toast.makeText(activity, "链接要以 http:// 或 https:// 开头", Toast.LENGTH_SHORT).show();
                    return;
                }
                d.dismiss();
                listener.onLineSelected(new SpiderLine.Line(SpiderLine.KIND_URL, url, url));
            }
        });
        row.addView(ok);
        body.addView(row);
        d.setContentView(body);
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0x00000000));
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.9);
            w.setAttributes(lp);
        }
        SpiderLog.log("native sheet line url input show");
    }

    private static LinearLayout newFlowRow(Activity activity) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    // ---------------------------------------------------------------------------------------------
    // 选集抽屉
    // ---------------------------------------------------------------------------------------------

    public static void showEpisodesSheet(final Activity activity, final SpiderTheme t,
            final List<SpiderHelper.Episode> eps, final int currentIndex,
            final EpisodeListener listener) {
        final Dialog d = makeBottomDialog(activity, t);
        ScrollView sv = new ScrollView(activity);
        LinearLayout body = makeSheetBody(activity, t);
        int n = eps == null ? 0 : eps.size();
        body.addView(makeSectionTitle(activity, t, "选集 (" + n + ")"));
        LinearLayout flow = new LinearLayout(activity);
        flow.setOrientation(LinearLayout.VERTICAL);
        body.addView(flow);
        final View[] currentChip = new View[1];
        if (eps != null) {
            int maxW = activity.getResources().getDisplayMetrics().widthPixels - dp(activity, 64);
            LinearLayout row = newFlowRow(activity);
            int rowW = 0;
            for (int i = 0; i < eps.size(); i++) {
                final int idx = i;
                final SpiderHelper.Episode ep = eps.get(i);
                final TextView chip = new TextView(activity);
                chip.setText(ep.name);
                chip.setTextSize(13);
                chip.setSingleLine(true);
                chip.setPadding(dp(activity, 13), dp(activity, 7), dp(activity, 13), dp(activity, 7));
                boolean on = idx == currentIndex;
                if (on) currentChip[0] = chip;
                chip.setBackground(on ? SpiderTheme.chipOn(activity, t) : SpiderTheme.chipOff(activity, t));
                chip.setTextColor(on ? t.accentText : t.textSub);
                chip.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        d.dismiss();
                        listener.onEpisodeSelected(idx);
                    }
                });
                chip.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                int w = chip.getMeasuredWidth();
                if (w > maxW) w = maxW;
                if (rowW > 0 && rowW + dp(activity, 8) + w > maxW) {
                    flow.addView(row);
                    row = newFlowRow(activity);
                    rowW = 0;
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (rowW > 0) lp.leftMargin = dp(activity, 8);
                lp.bottomMargin = dp(activity, 8);
                row.addView(chip, lp);
                rowW += (rowW > 0 ? dp(activity, 8) : 0) + w;
            }
            if (row.getChildCount() > 0) flow.addView(row);
        }
        sv.addView(body);
        finishSheet(activity, d, sv);
        // 第 6 期 fix5：打开时自动滚到当前集（集数多时不用自己往下翻）。
        // currentIndex 是 -1（详情页打开时）就不滚。
        if (currentChip[0] != null) {
            final View target = currentChip[0];
            sv.post(new Runnable() {
                @Override
                public void run() {
                    scrollIntoView(sv, target);
                }
            });
        }
        SpiderLog.log("native sheet episodes show count=" + n);
    }

    /** 把目标 view 滚到 ScrollView 可见区域里（抽屉打开时自动定位到当前项）。
     * 目标嵌在好几层 LinearLayout 里，getTop() 是相对父容器的，
     * 沿着父链一路加到 ScrollView 才是它在内容区里的绝对位置。 */
    private static void scrollIntoView(ScrollView sv, View target) {
        if (sv == null || target == null) return;
        int y = 0;
        View v = target;
        while (v != null && v != sv) {
            y += v.getTop();
            Object parent = v.getParent();
            v = parent instanceof View ? (View) parent : null;
        }
        if (v == null) return;
        int svH = sv.getHeight();
        int curY = sv.getScrollY();
        if (y < curY) {
            sv.scrollTo(0, y);
        } else if (y + target.getHeight() > curY + svH) {
            sv.scrollTo(0, y + target.getHeight() - svH);
        }
    }
}
