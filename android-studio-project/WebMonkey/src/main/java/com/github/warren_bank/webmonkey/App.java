package com.github.warren_bank.webmonkey;

import com.github.catvod.Runtime;
import com.github.warren_bank.webmonkey.extras.TLSSocketFactory;
import com.github.warren_bank.webmonkey.spider.CrashHandler;
import com.github.warren_bank.webmonkey.spider.MusicBridgeServer;
import com.github.warren_bank.webmonkey.spider.MusicUiManager;
import com.github.warren_bank.webmonkey.spider.SpiderDialogBridge;
import com.github.warren_bank.webmonkey.spider.SpiderPython;
import com.github.warren_bank.webmonkey.spider.SpiderRuntime;

import at.pardus.android.webview.gm.util.CacheFileHelper;

import android.app.Application;
import android.database.CursorWindow;
import android.os.Build;

import java.lang.reflect.Field;
import javax.net.ssl.HttpsURLConnection;

public class App extends Application {
  @Override
  public void onCreate() {
    super.onCreate();

    if (
      (Build.VERSION.SDK_INT >= 16) &&
      (Build.VERSION.SDK_INT <  20)
    ) {
      try {
        TLSSocketFactory socketFactory = new TLSSocketFactory();

        HttpsURLConnection.setDefaultSSLSocketFactory(socketFactory);
      }
      catch(Exception e) {}
    }

    try {
      Field field = CursorWindow.class.getDeclaredField("sCursorWindowSize");
      field.setAccessible(true);
      field.set(null, 250 * 1024 * 1024); //250MB
    }
    catch(Exception e) {}

    CacheFileHelper.deleteAll(this);

    // 先装崩溃记录器：jar 里抛 Error 也能把堆栈留进 Download/crash.txt
    CrashHandler.install(this);

    // 第 6 期 fix4：先在主线程把 Chaquopy Python 运行时启动起来，再起 spider 验证。
    // jar 里的 PyExternalSpider.ensureRuntime 开头就是 Python.isStarted() 检查，
    // 已启动就跳过它那段坏掉的反射（它找不存在的 com.chaquo.python.PythonPlatform 类）；
    // 没预启动的话，PY 源 init 直接报 "初始化失败: ClassNotFoundException: com.chaquo.python.PythonPlatform"。
    // 顺序不能换：SpiderPython.start 必须在 SpiderRuntime.init 之前。
    SpiderPython.start(this);

    // 第 6 期 fix7：JsServer 不再在这里起——App.onCreate 时 jar 还没加载，
    // 宿主 Class.forName 也永远看不到 jar 里的类（fix6 日志就是这么失败的）。
    // 改成 SiteApi.getSpider 里 jarLoader.load() 成功之后立刻起
    // （走 jar 自己的 DexClassLoader，见 SpiderJsServer）。
    // fix63：上面那条只针对 jar 里的 JsServer。固化进 App 的 WmJsServer /
    // WmServerManager（18080/18088/8083）不需要任何 jar，可以直接在这里起，
    // 后台线程、只起一次（WmServerManager 里 SERVICE_BOOTED 守卫）。
    // 注意：如果 git diff 显示 App.java 只有下面这 ~10 行新增就正常；
    // 如果还有别的改动，不要提交（这个文件上次改动是 fix25/fix51，别带上旧基线差）。
    final Application appSelf = this;
    new Thread(new Runnable() {
      @Override
      public void run() {
        try {
          com.github.warren_bank.webmonkey.spider.WmServerManager.start(appSelf);
        } catch (Throwable e) {
          android.util.Log.w("App", "WmServerManager start failed", e);
        }
      }
    }, "wm-servers").start();

    // 第 1 期：spider 运行时初始化（只一次，后台线程做验证，见 SpiderRuntime）
    Runtime.init(this);
    // 第 11 期 fix25-dialog：对话框桥接跟踪前台 Activity（只注册一次，
    // 供 SpiderDialogBridge.show() 弹 AlertDialog 用）。
    SpiderDialogBridge.install(this);
    // fix73：MusicBridgeServer.init/start 从来没人调过——fix51 只在
    // MusicBridgeServer 注释里写了“App.onCreate 里调 init()”，App.java
    // 里实际没有这行，sMusicUiManager 一直是 null，8084 的桥也没起来。
    // 所以 ⚙→进入音乐播放器永远报“MusicUiManager not initialized”
    // （2026-12-04 08:41:53 日志）。构造只存 Context、不弹框，
    // open() 用前台 Activity，放 install 之后是安全的。
    MusicBridgeServer.init(new MusicUiManager(this));
    MusicBridgeServer.start();
    SpiderRuntime.init(this);

  }
}
