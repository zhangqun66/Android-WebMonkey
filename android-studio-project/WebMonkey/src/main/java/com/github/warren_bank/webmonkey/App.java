package com.github.warren_bank.webmonkey;

import com.github.catvod.Runtime;
import com.github.warren_bank.webmonkey.extras.TLSSocketFactory;
import com.github.warren_bank.webmonkey.spider.CrashHandler;
import com.github.warren_bank.webmonkey.spider.SpiderJsServer;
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

    // 第 6 期 fix6：再单独拉起 jar 的 JsServer（8083 端口），JS 聚合源的
    // categoryContent 走这个服务拿数据，没起它分类全是空。只起 JsServer 一个，
    // 不调 jar 的 Init.init（那会把 4 个服务 + 生命周期 + 音乐管理一起拉起来）。
    // JsServer.start 自己起后台线程绑端口，主线程调没事。
    SpiderJsServer.start(this);

    // 第 1 期：spider 运行时初始化（只一次，后台线程做验证，见 SpiderRuntime）
    Runtime.init(this);
    SpiderRuntime.init(this);

  }
}
