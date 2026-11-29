package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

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

    public interface LineSheetListener {
        void onLineSelected(SpiderLine.Line line);
    }

    /** 三栏格的格宽：内容区宽（屏宽 - 抽屉左右留白 32dp）减掉 2 个 8dp 间距，再除以 3。 */
    private static int gridCellWidth(Activity activity) {
        int sw = activity.getResources().getDisplayMetrics().widthPixels;
        return (sw - dp(activity, 32) - dp(activity, 16)) / 3;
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
        // 第 6 期 fix2：主题改成 3 栏固定格（色点 + 小字名字），11 款排 4 行。
        int cellW = gridCellWidth(activity);
        int gap = dp(activity, 8);
        LinearLayout themeGrid = new LinearLayout(activity);
        themeGrid.setOrientation(LinearLayout.VERTICAL);
        body.addView(themeGrid);
        LinearLayout themeRow = null;
        for (int i = 0; i < SpiderTheme.ALL.length; i++) {
            if (i % 3 == 0) {
                themeRow = newGridRow(activity);
                themeGrid.addView(themeRow);
            }
            final SpiderTheme item = SpiderTheme.ALL[i];
            boolean selected = item.key.equals(t.key);
            LinearLayout cell = new LinearLayout(activity);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setBackground(selected
                    ? SpiderTheme.roundedStroke(activity, t.pillBg, t.accent, 10)
                    : SpiderTheme.rounded(activity, t.pillBg, 10));
            cell.setPadding(dp(activity, 4), dp(activity, 10), dp(activity, 4), dp(activity, 10));
            // 色点：accent 色的圆点
            View dot = new View(activity);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(activity, 18), dp(activity, 18));
            dot.setLayoutParams(dlp);
            dot.setBackground(SpiderTheme.rounded(activity, item.accent, 9));
            cell.addView(dot);
            TextView name = new TextView(activity);
            name.setText(item.label + (selected ? " ✓" : ""));
            name.setTextSize(12);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setGravity(Gravity.CENTER);
            name.setTextColor(selected ? t.accent : t.text);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.topMargin = dp(activity, 6);
            cell.addView(name, nlp);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    listener.onThemeSelected(item.key);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    cellW, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i % 3 != 2) lp.rightMargin = gap;
            lp.bottomMargin = gap;
            themeRow.addView(cell, lp);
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
        // 第 6 期 fix2：分类改成 3 栏固定格，每格等宽、一行 3 个，文字单行超长截断。
        int cellW = gridCellWidth(activity);
        int gap = dp(activity, 8);
        LinearLayout grid = new LinearLayout(activity);
        grid.setOrientation(LinearLayout.VERTICAL);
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
                chip.setPadding(dp(activity, 4), dp(activity, 8), dp(activity, 4), dp(activity, 8));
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
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        cellW, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i % 3 != 2) lp.rightMargin = gap;
                lp.bottomMargin = gap;
                row.addView(chip, lp);
            }
        }
        sv.addView(body);
        finishSheet(activity, d, sv);
        SpiderLog.log("native sheet categories show count=" + n);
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
                addLineRow(activity, t, d, lines.get(i), current, listener, body);
            }
        }
        if (lines == null || lines.isEmpty()) {
            TextView hint = new TextView(activity);
            hint.setText("手机上没找到线路文件（/lz/ 或 Download 里的 *.json），"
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
