package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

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
        int sw = activity.getResources().getDisplayMetrics().widthPixels;
        int maxH = activity.getResources().getDisplayMetrics().heightPixels * 7 / 10;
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

    private static TextView makeSectionTitle(Activity activity, SpiderTheme t, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(15);
        tv.setTextColor(t.text);
        tv.setPadding(0, dp(activity, 6), 0, dp(activity, 10));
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
        LinearLayout body = makeSheetBody(activity, t);

        body.addView(makeSectionTitle(activity, t, "📐 排版模式"));
        String[] layouts = new String[] {
                SpiderTheme.LAYOUT_POSTER, SpiderTheme.LAYOUT_COMPACT, SpiderTheme.LAYOUT_FEED,
                SpiderTheme.LAYOUT_LIST_IMG, SpiderTheme.LAYOUT_LIST_TEXT };
        for (int i = 0; i < layouts.length; i++) {
            final String layout = layouts[i];
            TextView row = makeOptionRow(activity, t,
                    SpiderTheme.layoutLabel(layout), layout.equals(currentLayout));
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    listener.onLayoutSelected(layout);
                }
            });
            body.addView(row);
        }

        body.addView(makeSectionTitle(activity, t, "✨ 全光谱流光主题"));
        for (int i = 0; i < SpiderTheme.ALL.length; i++) {
            final SpiderTheme item = SpiderTheme.ALL[i];
            boolean selected = item.key.equals(t.key);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(selected
                    ? SpiderTheme.roundedStroke(activity, t.pillBg, t.accent, 10)
                    : SpiderTheme.rounded(activity, t.pillBg, 10));
            row.setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(activity, 8);
            row.setLayoutParams(lp);
            // 色点：accent 色的圆点
            View dot = new View(activity);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(activity, 18), dp(activity, 18));
            dlp.rightMargin = dp(activity, 12);
            dot.setLayoutParams(dlp);
            dot.setBackground(SpiderTheme.rounded(activity, item.accent, 9));
            row.addView(dot);
            TextView name = new TextView(activity);
            name.setText(item.label + (selected ? "  ✓" : ""));
            name.setTextSize(14);
            name.setTextColor(selected ? t.accent : t.text);
            row.addView(name);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    listener.onThemeSelected(item.key);
                }
            });
            body.addView(row);
        }

        sv.addView(body);
        finishSheet(activity, d, sv);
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
        LinearLayout body = makeSheetBody(activity, t);
        int n = cats == null ? 0 : cats.size();
        body.addView(makeSectionTitle(activity, t, "☰ 全部分类 (" + n + ")"));
        // 分类按行排布自动换行（和详情选集同一套排法）
        LinearLayout flow = new LinearLayout(activity);
        flow.setOrientation(LinearLayout.VERTICAL);
        body.addView(flow);
        if (cats != null) {
            int maxW = activity.getResources().getDisplayMetrics().widthPixels - dp(activity, 64);
            LinearLayout row = newFlowRow(activity);
            int rowW = 0;
            for (int i = 0; i < cats.size(); i++) {
                final SpiderHelper.Category c = cats.get(i);
                final TextView chip = new TextView(activity);
                chip.setText(c.typeName);
                chip.setTextSize(13);
                chip.setSingleLine(true);
                chip.setPadding(dp(activity, 13), dp(activity, 7), dp(activity, 13), dp(activity, 7));
                boolean on = c.typeId.equals(currentTid);
                chip.setBackground(on ? SpiderTheme.chipOn(activity, t) : SpiderTheme.chipOff(activity, t));
                chip.setTextColor(on ? t.accentText : t.textSub);
                chip.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        d.dismiss();
                        listener.onCategorySelected(c);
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
        SpiderLog.log("native sheet categories show count=" + n);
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
        SpiderLog.log("native sheet episodes show count=" + n);
    }
}
