package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.file_input.CaptureImageFileHelper;
import com.github.warren_bank.webmonkey.file_input.InputFileHelper;
import com.github.warren_bank.webmonkey.settings.SettingsActivity;
import com.github.warren_bank.webmonkey.spider.SpiderLine;
import com.github.warren_bank.webmonkey.spider.SpiderLog;
import com.github.warren_bank.webmonkey.spider.SpiderSheet;
import com.github.warren_bank.webmonkey.spider.SpiderTheme;

import com.github.warren_bank.webmonkey.aiwrite.AiSourceWriter;
import com.github.warren_bank.webmonkey.settings.WebViewSettingsMgr;
import com.github.warren_bank.webmonkey.util.BackupRestoreHelper;
import com.github.warren_bank.webmonkey.util.SaveFileHelper;

import java.util.List;

import at.pardus.android.webview.gm.demo.WebViewGmImpl;
import at.pardus.android.webview.gm.run.WebViewClientGm;
import at.pardus.android.webview.gm.run.WebViewGm;

import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Rational;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.Window;
import android.webkit.CookieManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public class BrowserActivity_Base extends WebViewGmImpl implements IBrowser {

  // 顶部标签栏（setContentView 里建的），进小窗时要藏起来只留网页。
  private LinearLayout tabBarView;

  // AI 写源（fix43）：菜单“AI 写源”打开，底部浮出写源面板；懒建，
  // 第一次点菜单时才建（那时 scriptBrowser 已有）。
  private AiSourceWriter aiSourceWriter;

  @Override
  public void onCreate(Bundle savedInstanceState) {
    // 不要标题栏：上面那行 "WebMonkey" 是 Activity 的 label，
    // 藏掉它，顶部标签栏（浏览/影视/阅读）才是第一行，跟影视一样。
    // 必须在 super.onCreate（父类可能调 setContentView）之前调。
    requestWindowFeature(Window.FEATURE_NO_TITLE);
    super.onCreate(savedInstanceState);

    // ⋮ 菜单按钮改成 PopupMenu（见 setupMenuButton 的注释）。
    setupMenuButton();

    WebViewGm webViewGm = scriptBrowser.getWebView();
    customizeWebView(webViewGm);

    WebViewClientGm webViewClient = webViewGm.getWebViewClient();
    String secret = webViewClient.getSecret();
    WmJsApi jsApi = new WmJsApi(secret, /* Activity */ this, /* WebViewGm */ webViewGm, /* IBrowser */ this);

    WmScriptJsCode.initStaticResources(/* Context */ this);
    WmScriptJsCode scriptJsCode = new WmScriptJsCode(jsApi);
    webViewGm.addJavascriptInterface(jsApi.getJsInterface(), WmJsApi.GlobalJsApiNamespace);
    webViewClient.setScriptJsCode(scriptJsCode);

    initWebView(webViewGm);

    processIntent(getIntent());

    WmScriptUpdateMgr.run_check_interval(this, scriptStore);
  }

  @Override
  public void onNewIntent (Intent in) {
    super.onNewIntent(in);
    processIntent(in);
  }

  @Override
  public void setContentView(View view) {
    // 只有浏览器主视图才加顶部标签栏（浏览/影视/阅读）：脚本列表、脚本编辑器
    // 那两个子页面不加。scriptBrowser 是父类 ScriptManagerActivity 的字段。
    if (scriptBrowser != null && view == scriptBrowser.getBrowser()) {
      SpiderTheme theme = SpiderTheme.load(this);
      LinearLayout wrapper = new LinearLayout(this);
      wrapper.setOrientation(LinearLayout.VERTICAL);
      tabBarView = MainTabs.buildTabBar(this, MainTabs.TAB_BROWSE,
              theme.topBg, theme.text, theme.textSub, theme.accent, theme.border);
      wrapper.addView(tabBarView);
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
              LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
      view.setLayoutParams(lp);
      wrapper.addView(view);
      // 工具栏按当前主题着色，跟标签栏一个色系，不突兀。
      applyBrowserToolbarTheme(theme);
      super.setContentView(wrapper);
    } else {
      super.setContentView(view);
    }
  }

  // 浏览器工具栏（地址栏那一行）按 SpiderTheme 着色：工具栏底=顶栏底、
  // 地址 pill=输入框底、字=主字、提示=次字、分割线=边框色、刷新=次字。
  // 工具栏的视图从 ScriptBrowser 拿（库里才能用 R.id，App 侧的 R 里
  // 没有库布局的 id，直接写 R.id.browserToolbar 会编不过）。
  // 着色失败（视图拿不到之类）也不能把浏览器弄崩，包一层 try。
  private void applyBrowserToolbarTheme(SpiderTheme theme) {
    try {
      if (scriptBrowser == null) return;
      View toolbar = scriptBrowser.getToolbar();
      if (toolbar != null) toolbar.setBackgroundColor(theme.topBg);
      View pill = scriptBrowser.getAddressPill();
      if (pill != null) pill.setBackground(SpiderTheme.rounded(this, theme.inputBg, 20));
      EditText addressField = scriptBrowser.getAddressField();
      if (addressField != null) {
        addressField.setTextColor(theme.text);
        addressField.setHintTextColor(theme.textSub);
      }
      View divider = scriptBrowser.getToolbarDivider();
      if (divider != null) divider.setBackgroundColor(theme.border);
      TextView btnReload = (TextView) scriptBrowser.getReloadButton();
      if (btnReload != null) btnReload.setTextColor(theme.textSub);
      TextView btnMenu = (TextView) scriptBrowser.getMenuButton();
      if (btnMenu != null) btnMenu.setTextColor(theme.textSub);
    } catch (Throwable ignored) {}
  }

  @Override
  public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode,
          Configuration newConfig) {
    super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
    // 进小窗只留网页（视频）：标签栏和工具栏都藏，网页铺满小窗；出小窗恢复。
    int vis = isInPictureInPictureMode ? View.GONE : View.VISIBLE;
    if (tabBarView != null) tabBarView.setVisibility(vis);
    if (scriptBrowser != null) {
      View toolbar = scriptBrowser.getToolbar();
      if (toolbar != null) toolbar.setVisibility(vis);
      View divider = scriptBrowser.getToolbarDivider();
      if (divider != null) divider.setVisibility(vis);
    }
  }

  @Override
  public boolean onCreateOptionsMenu(Menu menu) {
    super.onCreateOptionsMenu(menu);

    // only enable backup and restore when SAF is available
    if (Build.VERSION.SDK_INT < 19) {
      MenuItem menu_database_backup  = menu.findItem(R.id.menu_database_backup);
      MenuItem menu_database_restore = menu.findItem(R.id.menu_database_restore);

      menu_database_backup.setVisible(false);
      menu_database_restore.setVisible(false);
    }

    return true;
  }

  @Override
  public boolean onOptionsItemSelected(MenuItem item) {
    if (item.getItemId() == R.id.menu_bookmark_add) {
      // 收藏当前页：标题取网页标题，没有就用网址。
      String url = currentUrl();
      if (url == null || url.length() == 0) {
        Toast.makeText(this, "当前页没有网址", Toast.LENGTH_SHORT).show();
      } else if (BrowserBookmarks.add(this, currentTitle(), url)) {
        Toast.makeText(this, "已收藏", Toast.LENGTH_SHORT).show();
      } else {
        Toast.makeText(this, "已经收藏过了", Toast.LENGTH_SHORT).show();
      }
      return true;
    } else if (item.getItemId() == R.id.menu_bookmarks) {
      Intent in = new Intent(BrowserActivity_Base.this, BrowserBookmarkActivity.class);
      startActivity(in);
      return true;
    } else if (item.getItemId() == R.id.menu_extract_cookie) {
      showCookieDialog();
      return true;
    } else if (item.getItemId() == R.id.menu_copy_url) {
      String url = currentUrl();
      if (url == null || url.length() == 0) {
        Toast.makeText(this, "当前页没有网址", Toast.LENGTH_SHORT).show();
      } else {
        copyText(url);
        Toast.makeText(this, "网址已复制", Toast.LENGTH_SHORT).show();
      }
      return true;
    } else if (item.getItemId() == R.id.menu_share) {
      String url = currentUrl();
      if (url == null || url.length() == 0) {
        Toast.makeText(this, "当前页没有网址", Toast.LENGTH_SHORT).show();
      } else {
        Intent in = new Intent(Intent.ACTION_SEND);
        in.setType("text/plain");
        in.putExtra(Intent.EXTRA_TEXT, url);
        startActivity(Intent.createChooser(in, "分享网址"));
      }
      return true;
    } else if (item.getItemId() == R.id.menu_open_in_browser) {
      // fix42：在系统浏览器中打开——顽固的人机验证退路。真 Chrome 里过
      // 验证一般能成；但注意 Cookie 留在 Chrome 里、回不到本 App，
      // 只能看，不能接着在 App 里用（要 Cookie 回流得走嗅探器的验证弹窗）。
      String url = currentUrl();
      if (url == null || url.length() == 0) {
        Toast.makeText(this, "当前页没有网址", Toast.LENGTH_SHORT).show();
      } else {
        try {
          Intent in = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
          startActivity(in);
        } catch (ActivityNotFoundException e) {
          Toast.makeText(this, "没有可用的浏览器", Toast.LENGTH_SHORT).show();
        } catch (Throwable e) {
          Toast.makeText(this, "打不开系统浏览器", Toast.LENGTH_SHORT).show();
        }
      }
      return true;
    } else if (item.getItemId() == R.id.menu_update_scripts) {
      WmScriptUpdateMgr.run_check_now(BrowserActivity_Base.this, scriptStore);
      return true;
    } else if (item.getItemId() == R.id.menu_remove_cookies) {
      WebViewSettingsMgr.removeAllCookies();
      return true;
    } else if (item.getItemId() == R.id.menu_settings) {
      Intent in = new Intent(BrowserActivity_Base.this, SettingsActivity.class);
      startActivity(in);
      return true;
    } else if (item.getItemId() == R.id.menu_database_backup) {
      BackupRestoreHelper.chooseBackupFile(BrowserActivity_Base.this, getDbFilename());
      return true;
    } else if (item.getItemId() == R.id.menu_database_restore) {
      BackupRestoreHelper.chooseRestoreFile(BrowserActivity_Base.this, getDbFilename());
      return true;
    } else if (item.getItemId() == R.id.menu_test_pattern) {
      Intent in = new Intent(BrowserActivity_Base.this, TestPatternActivity.class);
      startActivity(in);
      return true;
    } else if (item.getItemId() == R.id.menu_pip) {
      // 小窗播放：把浏览器缩成小窗，视频继续播（像 Chrome 的画中画）。
      // 16:9 是常见视频比例；进小窗后标签栏和工具栏会藏起来只留网页。
      try {
        PictureInPictureParams params = new PictureInPictureParams.Builder()
                .setAspectRatio(new Rational(16, 9)).build();
        enterPictureInPictureMode(params);
      } catch (Throwable e) {
        try { enterPictureInPictureMode(); } catch (Throwable ignored) {}
      }
      return true;
    } else if (item.getItemId() == R.id.menu_ai_writer) {
      // AI 写源（fix43）：底部浮出写源面板，当前页就是分析页。
      toggleAiWriter();
      return true;
    } else if (item.getItemId() == R.id.menu_select_line) {
      // 选择线路（fix60）：线路从影视源弹窗挪到浏览器菜单里了，点这里
      // 选一条线路（lines.json 里的线路 + 内置线路），选好再进影视，
      // 影视里就是这条线路的全部源。
      showLinePicker();
      return true;
    } else if (item.getItemId() == R.id.menu_exit) {
      exit();
      return true;
    } else {
      return super.onOptionsItemSelected(item);
    }
  }

  /** AI 写源面板开关（fix43）。 */
  private void toggleAiWriter() {
    try {
      if (aiSourceWriter == null) {
        if (scriptBrowser == null || scriptBrowser.getWebView() == null) {
          Toast.makeText(this, "浏览器还没准备好", Toast.LENGTH_SHORT).show();
          return;
        }
        aiSourceWriter = new AiSourceWriter(this, scriptBrowser.getWebView());
      }
      aiSourceWriter.togglePanel();
    } catch (Throwable e) {
      Toast.makeText(this, "AI 写源打开失败", Toast.LENGTH_SHORT).show();
    }
  }

  /**
   * 选择线路（fix60）：浏览器 ⋮ 菜单里的入口。列表就是 lines.json 里的
   * 线路 + 内置线路（复用 SpiderLine.scanLocalLines，不另起一套读取；
   * 打开前先清一次缓存，改了 lines.json 不用重启就能看到新线路）。
   * 点一条线路 = 立即选定（见 applyPickedLine），只点一下；选好再进
   * 影视，影视里就是这条线路的全部源。
   */
  private void showLinePicker() {
    try {
      SpiderLine.refreshLocalLines();
      final List<SpiderLine.Line> lines = SpiderLine.scanLocalLines();
      final SpiderLine.Line current = SpiderLine.getSavedLine(this);
      SpiderSheet.showLineSheet(this, SpiderTheme.load(this), lines, current,
              new SpiderSheet.LineSheetListener() {
                @Override
                public void onLineSelected(SpiderLine.Line line) {
                  applyPickedLine(line);
                }
              });
    } catch (Throwable e) {
      Toast.makeText(this, "线路列表打不开", Toast.LENGTH_SHORT).show();
    }
  }

  /**
   * 选定一条线路：后台线程里存下来并应用配置（读配置、换共用 SiteApi）。
   * 点的已经是当前线路就只提示、不重做。应用失败（lines.json 没了、
   * 配置读不出）时把保存的线路改回原来那条，留在原线路继续用，不卡死。
   */
  private void applyPickedLine(final SpiderLine.Line picked) {
    if (picked == null) return;
    final SpiderLine.Line oldLine = SpiderLine.getSavedLine(this);
    if (picked.toPref().equals(oldLine.toPref())) {
      Toast.makeText(this, "已经是" + picked.name, Toast.LENGTH_SHORT).show();
      return;
    }
    new Thread(new Runnable() {
      @Override
      public void run() {
        SpiderLine.saveLine(BrowserActivity_Base.this, picked);
        final boolean ok = SpiderLine.applyLine(BrowserActivity_Base.this);
        runOnUiThread(new Runnable() {
          @Override
          public void run() {
            if (ok) {
              SpiderLog.log("native line browser switch ok: " + picked.toPref());
              Toast.makeText(BrowserActivity_Base.this,
                      "已切到" + picked.name, Toast.LENGTH_SHORT).show();
            } else {
              // 失败：保存的线路改回原来那条（applyLine 本来就没动共用
              // SiteApi，再调一次只是让它的缓存和保存的线路对上）。
              SpiderLine.saveLine(BrowserActivity_Base.this, oldLine);
              SpiderLine.applyLine(BrowserActivity_Base.this);
              SpiderLog.log("native line browser switch fail: " + picked.toPref()
                      + ", stay on " + oldLine.toPref());
              Toast.makeText(BrowserActivity_Base.this,
                      "线路加载失败，已留在" + oldLine.name, Toast.LENGTH_LONG).show();
            }
          }
        });
      }
    }).start();
  }

  // ---- 浏览器基础功能（收藏 / Cookie / 复制 / 分享）----

  private String currentUrl() {
    try {
      if (scriptBrowser != null && scriptBrowser.getWebView() != null) {
        return scriptBrowser.getWebView().getUrl();
      }
    } catch (Throwable ignored) {}
    return null;
  }

  private String currentTitle() {
    try {
      if (scriptBrowser != null && scriptBrowser.getWebView() != null) {
        String t = scriptBrowser.getWebView().getTitle();
        if (t != null && t.length() > 0) return t;
      }
    } catch (Throwable ignored) {}
    return null;
  }

  private void copyText(String s) {
    try {
      ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
      if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("text", s));
    } catch (Throwable ignored) {}
  }

  /** 提取 Cookie：把当前站的 Cookie 显示出来，点“复制”拷走。 */
  private void showCookieDialog() {
    String url = currentUrl();
    if (url == null || url.length() == 0) {
      Toast.makeText(this, "当前页没有网址", Toast.LENGTH_SHORT).show();
      return;
    }
    String cookie = null;
    try { cookie = CookieManager.getInstance().getCookie(url); } catch (Throwable ignored) {}
    if (cookie == null || cookie.length() == 0) {
      Toast.makeText(this, "当前站没有 Cookie", Toast.LENGTH_SHORT).show();
      return;
    }
    final String text = cookie;
    TextView tv = new TextView(this);
    tv.setText(text);
    tv.setTextSize(14);
    tv.setTextIsSelectable(true);
    int p = (int) (16 * getResources().getDisplayMetrics().density + 0.5f);
    tv.setPadding(p, p, p, p);
    ScrollView sv = new ScrollView(this);
    sv.addView(tv);
    new AlertDialog.Builder(this)
            .setTitle("当前站 Cookie")
            .setView(sv)
            .setPositiveButton("复制", new DialogInterface.OnClickListener() {
              @Override
              public void onClick(DialogInterface dialog, int which) {
                copyText(text);
                Toast.makeText(BrowserActivity_Base.this, "Cookie 已复制", Toast.LENGTH_SHORT).show();
              }
            })
            .setNegativeButton("关闭", null)
            .show();
  }

  /**
   * ⋮ 菜单按钮：不要用 openOptionsMenu()——藏了标题栏之后它第二次点
   * 经常弹不出来（疑似被 WebView 盖住）。改成 PopupMenu 直接挂在 ⋮
   * 按钮上，每次点都新建一个，稳。
   * 在 onCreate 里 super.onCreate 之后调（那时 scriptBrowser 已有）。
   */
  private void setupMenuButton() {
    try {
      if (scriptBrowser == null) return;
      View btnMenu = scriptBrowser.getMenuButton();
      if (btnMenu == null) return;
      btnMenu.setOnClickListener(new View.OnClickListener() {
        @Override
        public void onClick(View v) {
          android.widget.PopupMenu popup = new android.widget.PopupMenu(BrowserActivity_Base.this, v);
          popup.getMenuInflater().inflate(R.menu.impl_menu, popup.getMenu());
          popup.setOnMenuItemClickListener(new android.widget.PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
              return onOptionsItemSelected(item);
            }
          });
          popup.show();
        }
      });
    } catch (Throwable ignored) {}
  }

  @Override
  public void onActivityResult(int requestCode, int resultCode, Intent data) {
    boolean handled;

    handled = BackupRestoreHelper.onActivityResult(BrowserActivity_Base.this, scriptStore, requestCode, resultCode, data);
    if (handled) return;

    handled = InputFileHelper.onActivityResult(requestCode, resultCode, data);
    if (handled) return;

    handled = CaptureImageFileHelper.onActivityResult(BrowserActivity_Base.this, requestCode, resultCode, data);
    if (handled) return;

    handled = SaveFileHelper.onActivityResult(BrowserActivity_Base.this, requestCode, resultCode, data);
    if (handled) return;
  }

  private String getDbFilename() {
    return getString(R.string.app_name) + ".db";
  }

  protected void customizeWebView(WebViewGm webViewGm) {
    try {
      WebViewClientGm webViewClient = (WebViewClientGm) new WmScriptBrowserWebViewClient_Base(BrowserActivity_Base.this, webViewGm);

      webViewGm.setWebViewClient(webViewClient);
    }
    catch(Exception e) {}
  }

  protected void exit() {
    if (Build.VERSION.SDK_INT >= 21)
      finishAndRemoveTask();
    else
      finish();
  }

  private void processIntent(Intent in) {
    String url = in.getDataString();

    if ((url != null) && (url.length() > 0))
      scriptBrowser.loadUrl(url);
  }

  // ---------------------------------------------------------------------------------------------
  // WebView:
  // ---------------------------------------------------------------------------------------------

  private void initWebView(WebViewGm webView) {
    WmDownloadListener downloadListener = new WmDownloadListener(/* Activity */ this, /* WebView */ webView);
    webView.setDownloadListener(downloadListener);

    WmWebChromeClient webChromeClient = new WmWebChromeClient(/* Activity */ this);
    webView.setWebChromeClient(webChromeClient);

    WebViewSettingsMgr.initStaticResources(/* Context */ this, /* WebView */ webView);
    WebViewSettingsMgr.initWebView();
  }

  // ---------------------------------------------------------------------------------------------
  // IBrowser:
  // ---------------------------------------------------------------------------------------------

  public String getCurrentUrl() {
    return scriptBrowser.getCurrentUrl();
  }

  public void setCurrentUrl(String url) {
    scriptBrowser.changeAddressField(url);
  }

}
