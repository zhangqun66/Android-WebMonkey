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

    // 第 1 期：spider 运行时初始化（只一次，后台线程做验证，见 SpiderRuntime）
    Runtime.init(this);
    // 第 11 期 fix25-dialog：对话框桥接跟踪前台 Activity（只注册一次，
    // 供 SpiderDialogBridge.show() 弹 AlertDialog 用）。
    SpiderDialogBridge.install(this);
    // fix51：音乐歌词桥。宿主侧拉起 MusicBridgeServer（127.0.0.1:8084），
    // 外部 py 服务发 {"action":"openMusicPlayer","params":{...}} 就能打开
    // 带歌词的音乐播放器（MusicUiManager，歌词由 py 服务在 params 里带 lrcContent）。
    // 纯宿主代码，不依赖 jar，也不调 jar 的 Init.init（它会连 PyServer、
    // JarApiServer 等一起拉起来，见 SpiderJsServer 的注释）；只起这一个服务。
    MusicBridgeServer.init(new MusicUiManager(this));
    MusicBridgeServer.start();
    SpiderRuntime.init(this);

  }
}
