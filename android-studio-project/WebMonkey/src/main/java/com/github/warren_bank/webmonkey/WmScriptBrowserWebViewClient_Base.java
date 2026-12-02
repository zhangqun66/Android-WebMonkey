package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.R;
import com.github.warren_bank.webmonkey.settings.SettingsUtils;
import com.github.warren_bank.webmonkey.settings.WebViewSettingsMgr;
import com.github.warren_bank.webmonkey.spider.SpiderCookieBridge;

import at.pardus.android.webview.gm.run.WebViewClientGm;
import at.pardus.android.webview.gm.run.WebViewGm;
import at.pardus.android.webview.gm.store.ScriptStore;
import at.pardus.android.webview.gm.store.ui.ScriptBrowser;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.http.SslError;
import android.os.Build;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class WmScriptBrowserWebViewClient_Base extends ScriptBrowser.ScriptBrowserWebViewClientGm implements SharedPreferences.OnSharedPreferenceChangeListener {
  protected Context context;

  public WmScriptBrowserWebViewClient_Base(Context context, WebViewGm webView) throws Exception {
    this(
      context,
      (ScriptBrowser.ScriptBrowserWebViewClientGm) webView.getWebViewClient()
    );
  }

  public WmScriptBrowserWebViewClient_Base(Context context, ScriptBrowser.ScriptBrowserWebViewClientGm webViewClient) {
    this(
      context,
      webViewClient.getScriptStore(),
      webViewClient.getJsBridgeName(),
      webViewClient.getSecret(),
      webViewClient.getScriptBrowser()
    );
  }

  public WmScriptBrowserWebViewClient_Base(Context context, ScriptStore scriptStore, String jsBridgeName, String secret, ScriptBrowser scriptBrowser) {
    super(scriptStore, jsBridgeName, secret, scriptBrowser);

    this.context = context;

    updateRunAtDocumentEndImplementation();
    SettingsUtils.getPrefs(context).registerOnSharedPreferenceChangeListener(this);
  }

  private void updateRunAtDocumentEndImplementation() {
    SettingsUtils.DocumentEndImplementation runAtDocumentEndImplementation = SettingsUtils.getRunAtDocumentEndImplementation(context);

    emulateOnPageFinished = (runAtDocumentEndImplementation == SettingsUtils.DocumentEndImplementation.document_domcontentloaded);
  }

  // fix42 去指纹：页面开始加载和加载完都注一次反 webdriver JS
  //（WebViewSettingsMgr.ANTI_WEBDRIVER_JS，取自用户 Aizy 的做法）。
  // super.onPageFinished 是父类的脚本注入，必须先调、不能省；
  // 注入本身包了 try/catch，失败也不影响页面。
  @Override
  public void onPageStarted(WebView view, String url, Bitmap favicon) {
    super.onPageStarted(view, url, favicon);
    injectAntiWebdriver(view);
  }

  @Override
  public void onPageFinished(WebView view, String url) {
    super.onPageFinished(view, url);
    injectAntiWebdriver(view);
  }

  private void injectAntiWebdriver(WebView view) {
    try {
      if (view == null) return;
      view.evaluateJavascript(WebViewSettingsMgr.ANTI_WEBDRIVER_JS, null);
    } catch (Throwable ignored) {
    }
  }

  // fix42 去指纹：去掉 X-Requested-With 请求头（WebView 发请求时自带
  // 的 App 包名，是机器人检测的另一个记号）。
  //
  // WebView 没有开关能关掉这个头，唯一办法是在 shouldInterceptRequest
  // 里自己把请求重发一遍（不带这个头），再把响应还给 WebView。
  // 为了不破坏正常加载，只接手这一种请求，其余全部放回（返回 null）：
  // ① 主文档（isForMainFrame）——验证页、Cloudflare 挑战页都是主文档，
  //    子资源（图片/CSS/JS）不接手；② GET——POST 表单提交不动；
  // ③ http/https——about:/data: 不动。接手后任何一步出错都返回 null，
  //    等于没拦截，页面照常加载。
  // 注意：父类（WebViewClientGm / ScriptBrowserWebViewClientGm）没有
  // 重写 shouldInterceptRequest，这里是唯一的一处，不会打断脚本注入
  //（脚本注入在 onPageFinished 里，不走这里）。
  private static final String HEADER_X_REQUESTED_WITH = "X-Requested-With";

  @Override
  public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
    try {
      if (request == null) return null;
      if (!request.isForMainFrame()) return null;
      if (!"GET".equalsIgnoreCase(request.getMethod())) return null;
      android.net.Uri uri = request.getUrl();
      if (uri == null) return null;
      String scheme = uri.getScheme();
      if (scheme == null
              || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) return null;
      return fetchWithoutXRequestedWith(request);
    } catch (Throwable ignored) {
      return null;
    }
  }

  /**
   * 重发一次主文档 GET 请求（不带 X-Requested-With），把响应还给 WebView。
   * 成功返回 WebResourceResponse；任何失败返回 null（= 不拦截）。
   * 成功时不断开连接——流的读取权交给 WebView，读完它会关流。
   */
  private WebResourceResponse fetchWithoutXRequestedWith(WebResourceRequest request) {
    HttpURLConnection conn = null;
    try {
      String urlStr = request.getUrl().toString();
      URL url = new URL(urlStr);
      conn = (HttpURLConnection) url.openConnection();
      conn.setInstanceFollowRedirects(true);
      conn.setRequestMethod("GET");
      conn.setConnectTimeout(15000);
      conn.setReadTimeout(30000);
      // 原请求头全抄过来，只摘掉 X-Requested-With；Accept-Encoding
      // 强制 identity——HttpURLConnection 不自动解 gzip，拿 gzip 回来
      // 会把乱码当页面还给 WebView。
      Map<String, String> headers = request.getRequestHeaders();
      if (headers != null) {
        for (Map.Entry<String, String> e : headers.entrySet()) {
          if (e.getKey() == null) continue;
          if (HEADER_X_REQUESTED_WITH.equalsIgnoreCase(e.getKey())) continue;
          if ("Accept-Encoding".equalsIgnoreCase(e.getKey())) continue;
          conn.setRequestProperty(e.getKey(), e.getValue());
        }
      }
      conn.setRequestProperty("Accept-Encoding", "identity");
      // Cookie 从 CookieManager 拿（WebView 的请求头里不含 Cookie，
      // 它由 CookieManager 管；不带上会把登录态丢了）。
      String cookie = SpiderCookieBridge.getCookieHeader(urlStr);
      if (cookie != null && cookie.length() > 0) {
        conn.setRequestProperty("Cookie", cookie);
      }
      int code = conn.getResponseCode();
      // 非 2xx 就不接手，让 WebView 自己去拿（错误页等都原样）。
      if (code < 200 || code >= 300) {
        try { conn.disconnect(); } catch (Throwable ignored) {}
        return null;
      }
      // Set-Cookie 写回 CookieManager，双向同步。
      try {
        SpiderCookieBridge.applySetCookieHeaders(urlStr, conn.getHeaderFields());
      } catch (Throwable ignored) {
      }
      // Content-Type 拆成 mimeType + 编码；拿不到就按 html/utf-8 猜。
      String contentType = conn.getContentType();
      String mimeType = "text/html";
      String encoding = "utf-8";
      if (contentType != null && contentType.length() > 0) {
        String[] parts = contentType.split(";");
        if (parts.length > 0 && parts[0].trim().length() > 0) {
          mimeType = parts[0].trim();
        }
        for (int i = 1; i < parts.length; i++) {
          String p = parts[i].trim();
          if (p.toLowerCase().startsWith("charset=")) {
            String cs = p.substring(8).trim();
            if (cs.length() > 0) encoding = cs;
          }
        }
      }
      // 响应头透传（去掉逐跳头和 Content-Type/Content-Length，
      // 这两个由 mimeType/encoding/流本身表达）。
      Map<String, String> respHeaders = new HashMap<String, String>();
      Map<String, List<String>> fields = conn.getHeaderFields();
      if (fields != null) {
        for (Map.Entry<String, List<String>> e : fields.entrySet()) {
          String k = e.getKey();
          if (k == null) continue;
          String lk = k.toLowerCase();
          if (lk.equals("content-type") || lk.equals("content-length")
                  || lk.equals("transfer-encoding") || lk.equals("connection")
                  || lk.equals("keep-alive") || lk.equals("te")
                  || lk.equals("trailer") || lk.equals("proxy-connection")
                  || lk.equals("upgrade")) continue;
          List<String> vals = e.getValue();
          if (vals == null || vals.isEmpty()) continue;
          StringBuilder sb = new StringBuilder();
          for (int i = 0; i < vals.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(vals.get(i));
          }
          respHeaders.put(k, sb.toString());
        }
      }
      InputStream in = conn.getInputStream();
      // 注意：4 参数的 WebResourceResponse 构造器不存在，要用 6 参数版
      //（mimeType、encoding、状态码、原因短语、响应头、流）。
      return new WebResourceResponse(mimeType, encoding, 200, "OK", respHeaders, in);
    } catch (Throwable e) {
      if (conn != null) {
        try { conn.disconnect(); } catch (Throwable ignored) {}
      }
      return null;
    }
  }

  @Override
  public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
    if (context.getString(R.string.pref_run_at_document_end_implementation_key).equals(key)) {
      updateRunAtDocumentEndImplementation();
    }
  }

  @Override
  public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
    String behavior = SettingsUtils.getBadSslPageloadBehavior(context);

    if (behavior.equals(context.getString(R.string.pref_pageloadbehavior_array_value_ask)))
      askBadSslPageloadBehavior(handler, error);
    else if (behavior.equals(context.getString(R.string.pref_pageloadbehavior_array_value_proceed)))
      handler.proceed();
    else if (behavior.equals(context.getString(R.string.pref_pageloadbehavior_array_value_cancel)))
      handler.cancel();
    else
      handler.cancel();
  }

  private void askBadSslPageloadBehavior(SslErrorHandler handler, SslError error) {
    AlertDialog.Builder builder = new AlertDialog.Builder(context);

    StringBuilder sb = new StringBuilder();

    int error_code = error.getPrimaryError();
    switch(error_code) {
      case SslError.SSL_DATE_INVALID:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_date_invalid));
        break;
      case SslError.SSL_EXPIRED:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_expired));
        break;
      case SslError.SSL_IDMISMATCH:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_idmismatch));
        break;
      case SslError.SSL_INVALID:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_invalid));
        break;
      case SslError.SSL_NOTYETVALID:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_notyetvalid));
        break;
      case SslError.SSL_UNTRUSTED:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_untrusted));
        break;
    }

    if (Build.VERSION.SDK_INT >= 14) {
      String url = error.getUrl();

      if ((url != null) && !url.isEmpty()) {
        if (sb.length() > 0) {
          sb.append("\n\n");
        }

        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_label_url));
        sb.append("\n");
        sb.append(url);
      }
    }

    if (sb.length() > 0) {
      builder.setMessage(sb.toString());
    }

    builder
      .setTitle(
        R.string.alertdialog_badssl_pageloadbehavior_title
      )
      .setPositiveButton(
        R.string.alertdialog_badssl_pageloadbehavior_label_button_positive,
        new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            handler.proceed();
          }
        }
      )
      .setNegativeButton(
        R.string.alertdialog_badssl_pageloadbehavior_label_button_negative,
        new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            handler.cancel();
          }
        }
      )
      .show();
  }
}
