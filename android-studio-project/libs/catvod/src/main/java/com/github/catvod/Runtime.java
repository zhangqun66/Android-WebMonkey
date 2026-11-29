package com.github.catvod;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.lang.ref.WeakReference;

/**
 * 宿主侧持有的 Application / Activity 引用。
 *
 * 注意：不要和 jar 里的 {@code com.github.catvod.spider.Init} 混淆。
 * 那个类是 jar 自带的入口（会拉起它自己的本地服务），宿主不能再放一份
 * {@code com.github.catvod.spider.*}（包名红线）。这里的 Runtime 只存
 * Application 引用，供 {@code com.github.catvod.utils.Util} 等宿主类取
 * Context / Activity / 主线程用，由 WebMonkey 的 Application 在启动时
 * 调一次 {@link #init(Application)}。
 */
public class Runtime {

    private static Application app;
    private static WeakReference<Activity> activityRef;
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static void init(Application application) {
        app = application;
    }

    public static Application app() {
        return app;
    }

    public static Context context() {
        return app;
    }

    public static Activity getActivity() {
        return activityRef == null ? null : activityRef.get();
    }

    /** 第 6 期 fix6：FongMi 的 base/spider.py 里 getActivity() 调的是 Runtime.activity()。 */
    public static Activity activity() {
        return getActivity();
    }

    public static void setActivity(Activity activity) {
        activityRef = activity == null ? null : new WeakReference<>(activity);
    }

    public static void run(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else mainHandler.post(r);
    }
}
