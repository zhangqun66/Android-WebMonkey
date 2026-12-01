package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.view.WindowInsets;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

/**
 * ReadUi：阅读页面的通用 UI 小工具，Java 8、无 lambda、无 AndroidX。
 *
 * 避开系统状态栏：App 的 targetSdk 是 35，Android 15 起强制 edge-to-edge，
 * 状态栏会盖在内容上面。阅读页之前只留了 12dp 顶边距，标题/按钮会被
 * 状态栏（时间、电量那一行，通常 24~28dp，刘海屏更高）盖住。
 *
 * 做法：先按系统资源里的 status_bar_height 预留一截顶边距（兜底，
 * 大部分手机都准）；再挂一个 WindowInsets 监听，系统真正报上来的
 * 状态栏高度到了就按那个高度重新算一遍，不会叠加两次。
 * 底部导航栏也一样：按 navigation_bar_height 预留底边距，再挂 WindowInsets
 * 监听按系统真正报的底部高度重算。原来只留了顶部，底部的菜单/最后一行正文
 * 会被三键导航栏或手势条盖住。
 */
public class ReadUi {
    public static int statusBarHeight(Context ctx) {
        try {
            int id = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) return ctx.getResources().getDimensionPixelSize(id);
        } catch (Throwable t) {
            SpiderLog.log("native reading statusbar height fail err=" + t);
        }
        // 拿不到就按 24dp 估
        return Math.round(24 * ctx.getResources().getDisplayMetrics().density);
    }

    public static int navigationBarHeight(Context ctx) {
        try {
            int id = ctx.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            if (id > 0) return ctx.getResources().getDimensionPixelSize(id);
        } catch (Throwable t) {
            SpiderLog.log("native reading navbar height fail err=" + t);
        }
        // 拿不到就按 48dp 估
        return Math.round(48 * ctx.getResources().getDisplayMetrics().density);
    }

    /** 在 setContentView(root) 之前调：给 root 顶部留出状态栏高度、底部留出导航栏高度。 */
    public static void avoidStatusBar(Activity activity, final View root) {
        final int baseTop = root.getPaddingTop();
        final int baseLeft = root.getPaddingLeft();
        final int baseRight = root.getPaddingRight();
        final int baseBottom = root.getPaddingBottom();
        final int sb = statusBarHeight(activity);
        final int nb = navigationBarHeight(activity);
        SpiderLog.log("native reading statusbar height=" + sb + " navbar=" + nb + " baseTop=" + baseTop);
        root.setPadding(baseLeft, baseTop + sb, baseRight, baseBottom + nb);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top = insets.getSystemWindowInsetTop();
                int bottom = insets.getSystemWindowInsetBottom();
                if (top > 0 || bottom > 0) {
                    v.setPadding(baseLeft, baseTop + (top > 0 ? top : sb),
                            baseRight, baseBottom + (bottom > 0 ? bottom : nb));
                }
                return insets;
            }
        });
    }
}
