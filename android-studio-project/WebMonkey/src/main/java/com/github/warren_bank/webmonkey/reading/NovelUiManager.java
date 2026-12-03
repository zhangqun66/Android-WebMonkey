package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.AlignmentSpan;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.view.ActionMode;
import android.view.GestureDetector;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;

import com.github.warren_bank.webmonkey.spider.SpiderLog;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.HashMap;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public class NovelUiManager {

    private Context mContext;
    private INovelSource mSource;
    private Handler mHandler = new Handler(Looper.getMainLooper());

    // --- UI 变量 ---
    private FrameLayout wrapper;
    // 原生阅读区：ScrollView + TextView，替代 WebView（内容本来就是纯文本）
    private ScrollView readerScroll;
    private TextView readerText;
    private SpannableStringBuilder readerSpannable;
    private List<int[]> segmentRanges = new ArrayList<>();
    private Object currentHighlightSpan;
    private PopupWindow translatePopup;
    private int lastSelStart = -1;
    private int lastSelEnd = -1;
    private Runnable autoScrollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isPageAutoScroll || readerScroll == null) return;
            readerScroll.smoothScrollBy(0, 1);
            int interval = 100 - (scrollSpeed * 8);
            if (interval < 10) interval = 10;
            mHandler.postDelayed(this, interval);
        }
    };
    /** 点按用系统手势识别（GestureDetector），替代原来手写的 15px/400ms 判定：
     *  手写的那套在可选词的 TextView 上不可靠——点按经常被当成选词/滚动，菜单出不来。
     *  识别器只观察不消费事件（监听返回 false），滚动、长按选词都不受影响。 */
    private GestureDetector tapDetector;

    /** 目录上部：书名 / 作者·章数 / 简介（简介默认 4 行，点一下展开）。 */
    private TextView bookTitleView;
    private TextView bookMetaView;
    private TextView bookIntroView;
    private boolean introExpanded = false;
    private LinearLayout topBar;
    private FrameLayout sideMenu;
    private FrameLayout bottomMenu;
    private LinearLayout ttsPanel;

    // === 关键新增：承载阅读器的全屏 Dialog，避免被其他 Dialog（如 ExperimentUiSpider 专属 UI）覆盖 ===
    private Dialog mReaderDialog = null;

    private SeekBar chapterSeekBar;
    private TextView titleView;
    private TextView ttsStatusView;
    private ImageView panelPlayPauseIcon;
    private ImageView collectBtn;
    private ListView chapterListView;
    private ProgressBar loadingBar;
    private TextView tvSpeedValue;
    private TextView tvVoiceValue;
    private EditText searchBox;
    private TextView progressInfoView;

    // --- 状态控制 ---
    private boolean isReaderActive = false;
    private PowerManager.WakeLock wakeLock;
    private TextToSpeech tts;
    private boolean ttsInitialized = false;
    private boolean ttsInitializing = false;
    private boolean isAutoReading = false;
    private boolean isPageAutoScroll = false;

    private boolean isBilingual = false;
    private List<String> translatedSegments = new ArrayList<>();

    private float touchDownX, touchDownY;
    private long touchDownTime;

    // --- 设置项 ---
    private boolean isAutoLoadNextChapter = true;
    private int scrollSpeed = 5;
    private float ttsSpeed = 1.0f;
    private String ttsVoice = "";
    private int fontSize = 24;
    private float lineSpacing = 1.5f;
    private int bgColor = 0xFFF4ECD8;
    private int textColor = Color.BLACK;
    private boolean isNightMode = false;
    private boolean autoResume = true;
    private String bgImagePath = "";

    // --- 业务数据 ---
    private String currentBookId = "";
    private String currentBookTitle = "";
    private String currentBookCover = "";

    private List<INovelSource.Chapter> chapterList = new ArrayList<>();
    private List<INovelSource.Chapter> displayedChapterList = new ArrayList<>();
    private ArrayAdapter<INovelSource.Chapter> chapterAdapter;
    private int currentChapterIndex = 0;

    // --- 进度追踪 ---
    private int currentScrollY = 0;
    private int pendingScrollY = 0;

    private List<String> currentSegments = new ArrayList<>();
    private int currentSegmentIndex = 0;

    // TTS 跟读：翻页后从屏幕中间那段开始读。滚动停稳 400ms 后同步一次，
    // 正在播就停掉当前句、从新段起读；没在播只改下标，等点播放时从那读。
    private Runnable ttsSyncRunnable = null;

    // 预读下一章：切章时秒出。只缓存一章，章变了就失效。
    private int prefetchedChapterIndex = -1;
    private String prefetchedContent = null;

    // 防乱翻页（点按翻页连跳多章）：
    // 换章进行中：换章请求发出后、新章渲染完之前，nextChapter/prevChapter 不再响应，
    //   否则一次点按里滑到底监听 + 点按处理各调一次 nextChapter，连跳两章。
    private boolean isChapterLoading = false;
    // 滑到底自动换章：每章只触发一次。smoothScrollBy 动画期间 onScrollChange
    //   会连续回调很多次，没有这个守卫会把 nextChapter() 连发多次、连跳多章。
    private int autoNextFiredForChapter = -1;
    // 章加载序号：换章是异步拉内容，旧章的回调晚到时不渲染（否则显示的章和
    //   currentChapterIndex 对不上，内容错章）。
    private int chapterLoadSeq = 0;

    // 动态存储文件名变量，避免本地与网络配置冲突
    private String settingsFileName;
    private String historyFileName;
    private String collectFileName;

    private JSONObject historyMap = new JSONObject();
    private JSONArray collectList = new JSONArray();

    // 关键修正：供 GoBridgeHelper 成功进行模糊反射识别的变量名，必须包含 "key" 字段
    private String mStorageKey;

    // WebMonkey 适配：原文件用 TVBox 的 Init.getActivity() 拿当前 Activity，
    // 本项目没有这个类；调用方传进来的 Context 本身就是 Activity，直接取。
    private Activity getActivity() {
        if (mContext instanceof Activity) return (Activity) mContext;
        return null;
    }

    // WebMonkey 适配：指定从第几章打开（详情页点某章、书架继续阅读时用）；
    // 不调它时按阅读器自己的历史记录续读（autoResume）或从第 0 章开始。
    private int startChapterIndex = -1;

    public void openAt(String bookId, String bookTitle, String bookCover, int chapterIndex) {
        startChapterIndex = chapterIndex;
        open(bookId, bookTitle, bookCover);
    }

    // ============================================================
    // ★ 返回键回调（方向 B）：ExperimentUiSpider 在 UI 场景下注册，
    //   关闭阅读器后优先让 UI 回退一级，而不是走宿主默认处理。
    // ============================================================
    public interface BackHandler {
        boolean onBack();
    }

    private static volatile BackHandler sGlobalBackHandler = null;

    /** UI 打开时注册，UI 销毁时清空（传 null）。 */
    public static void setGlobalBackHandler(BackHandler handler) {
        sGlobalBackHandler = handler;
    }

    public static BackHandler getGlobalBackHandler() {
        return sGlobalBackHandler;
    }

    // 防重复通知：一次阅读器会话只回调一次
    private volatile boolean backNotified = false;

    public NovelUiManager(Context context, INovelSource source, String sourceKey) {
        this.mContext = context;
        this.mSource = source;
        this.collectFileName = "novel_collect_" + sourceKey + ".json";
        this.historyFileName = "novel_history_" + sourceKey + ".json";
        this.settingsFileName = "novel_reader_settings_" + sourceKey + ".json";

        // 关键赋值：确保在实例化时，将对应的沙盒 Key 写入供反射读取
        this.mStorageKey = sourceKey;

        loadSettings();
        loadData();
    }

    /**
     * 静态辅助方法：直接通过 Context 和参数解析，安全返回不同沙盒书架下的书籍数据（主页调用）
     */
    public static String getBookshelfList(Context context, String params) {
        String sourceKey = "lego"; // 默认网络书源
        try {
            if (params != null && !params.trim().isEmpty()) {
                JSONObject json = new JSONObject(params);
                sourceKey = json.optString("source", "lego");
            }
        } catch (Exception e) {
            Log.e("NovelUiManager", "书架参数解析异常: ", e);
        }

        // 映射对应的书籍收藏配置文件名
        String fileName;
        if ("lego".equals(sourceKey) || "legado_integrated".equals(sourceKey)) {
            fileName = "novel_collect_legado_integrated.json";
        } else {
            fileName = "novel_collect_local_files.json";
        }

        File f = new File(context.getFilesDir(), fileName);
        if (f.exists()) {
            try {
                BufferedReader br = new BufferedReader(new FileReader(f));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
                br.close();
                return sb.toString();
            } catch (Exception e) {
                Log.e("NovelUiManager", "书架配置读取失败: ", e);
            }
        }
        return "[]";
    }

    private void loadData() {
        try {
            File fHist = new File(mContext.getFilesDir(), historyFileName);
            if (fHist.exists()) {
                BufferedReader br = new BufferedReader(new FileReader(fHist));
                String line = br.readLine();
                if (line != null) historyMap = new JSONObject(line);
                br.close();
            }
            File fColl = new File(mContext.getFilesDir(), collectFileName);
            if (fColl.exists()) {
                BufferedReader br = new BufferedReader(new FileReader(fColl));
                String line = br.readLine();
                if (line != null) collectList = new JSONArray(line);
                br.close();
            }
        } catch (Exception e) {}
    }

    private void saveHistory() {
        try {
            JSONObject state = new JSONObject();
            state.put("chapter", currentChapterIndex);
            state.put("scrollY", currentScrollY);
            historyMap.put(currentBookId, state);

            FileWriter fw = new FileWriter(new File(mContext.getFilesDir(), historyFileName));
            fw.write(historyMap.toString());
            fw.close();
        } catch (Exception e) {}
    }

    private void updateCollectionProgress(String chapterTitle) {
        try {
            boolean isModified = false;
            for (int i = 0; i < collectList.length(); i++) {
                JSONObject b = collectList.getJSONObject(i);
                if (b.optString("bookId").equals(currentBookId)) {
                    b.put("lastChapter", chapterTitle);
                    b.put("updateTime", System.currentTimeMillis());
                    if (!currentBookCover.isEmpty()) b.put("bookCover", currentBookCover);
                    isModified = true;
                    break;
                }
            }
            if (isModified) {
                FileWriter fw = new FileWriter(new File(mContext.getFilesDir(), collectFileName));
                fw.write(collectList.toString());
                fw.close();
            }
        } catch (Exception e) {}
    }

    private void toggleCollect(Activity act) {
        try {
            boolean isCollected = false;
            int removeIndex = -1;
            for (int i = 0; i < collectList.length(); i++) {
                JSONObject b = collectList.getJSONObject(i);
                if (b.optString("bookId").equals(currentBookId)) {
                    isCollected = true;
                    removeIndex = i;
                    break;
                }
            }

            if (isCollected) {
                JSONArray newList = new JSONArray();
                for (int i = 0; i < collectList.length(); i++) {
                    if (i != removeIndex) newList.put(collectList.get(i));
                }
                collectList = newList;
                Toast.makeText(act, "已从书架移出", Toast.LENGTH_SHORT).show();
            } else {
                JSONObject b = new JSONObject();
                b.put("bookId", currentBookId);
                b.put("bookTitle", currentBookTitle);
                b.put("bookCover", currentBookCover);
                b.put("updateTime", System.currentTimeMillis());
                String title = (chapterList.size() > currentChapterIndex) ? chapterList.get(currentChapterIndex).title : "未开始";
                b.put("lastChapter", title);
                collectList.put(b);
                Toast.makeText(act, "已加入书架", Toast.LENGTH_SHORT).show();
            }

            FileWriter fw = new FileWriter(new File(mContext.getFilesDir(), collectFileName));
            fw.write(collectList.toString());
            fw.close();
            updateCollectBtnState();
        } catch (Exception e) {}
    }

    private void updateCollectBtnState() {
        if (collectBtn == null) return;
        boolean isCollected = false;
        for (int i = 0; i < collectList.length(); i++) {
            JSONObject b = collectList.optJSONObject(i);
            if (b != null && b.optString("bookId").equals(currentBookId)) {
                isCollected = true;
                break;
            }
        }
        collectBtn.setImageResource(isCollected ? android.R.drawable.star_big_on : android.R.drawable.star_big_off);
    }

    public void open(String bookId, String bookTitle, String bookCover) {
        if (isReaderActive || wrapper != null) {
            closeReader();
        }

        this.currentBookId = bookId;
        this.currentBookTitle = bookTitle;
        this.currentBookCover = bookCover;
        this.chapterList.clear();
        this.displayedChapterList.clear();
        this.backNotified = false; // ★ 新一轮会话，重置回退标志

        // 核心修改：将 mHandler.post 改为 postDelayed，延迟 320 毫秒注入
        // 完美避开 TVBox 文件夹转场 Fragment/Activity 时的布局冲刷冲突
        mHandler.postDelayed(() -> {
            if (isReaderActive) return;
            try {
                Activity act = getActivity();
                if (act == null) {
                    Toast.makeText(mContext, "无法获取界面上下文", Toast.LENGTH_SHORT).show();
                    return;
                }

                try {
                    PowerManager pm = (PowerManager) act.getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NovelReader:TTS");
                    }
                } catch (Exception ignored) {}

                isReaderActive = true;

                if (wrapper != null && wrapper.getParent() != null) {
                    ((ViewGroup) wrapper.getParent()).removeView(wrapper);
                }

                wrapper = new FrameLayout(act);
                updateBackground();

                wrapper.setClickable(true);
                wrapper.setFocusable(true);
                wrapper.setFocusableInTouchMode(true);
                wrapper.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));

                createTopBar(act);
                createReaderView(act);
                createSideMenu(act);
                createBottomMenu(act);
                createTTSPanel(act);
                createLoadingBar(act);
                updateCollectBtnState();

                wrapper.addView(readerScroll);
                wrapper.addView(topBar);
                wrapper.addView(sideMenu);
                wrapper.addView(bottomMenu);
                wrapper.addView(ttsPanel);
                wrapper.addView(loadingBar);

                // ============================================================
                // 关键修复：把 wrapper 挂到一个独立的全屏 Dialog 上
                // 因为宿主 TVBox 或 ExperimentUiSpider 的全屏 Dialog 会盖住 Activity 的 contentView，
                // 用 Dialog 承载阅读器才能保证它永远处于最顶层。
                // ============================================================
                if (mReaderDialog != null) {
                    try { if (mReaderDialog.isShowing()) mReaderDialog.dismiss(); } catch (Throwable ignored) {}
                    mReaderDialog = null;
                }

                mReaderDialog = new Dialog(act, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {
                    @Override
                    public void onBackPressed() {
                        closeReader();
                    }
                };

                Window win = mReaderDialog.getWindow();
                if (win != null) {
                    win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                    win.setLayout(-1, -1);
                    win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    // 原生版要避开系统状态栏：取消全屏隐藏状态栏，状态栏正常显示，
                    // 内容顶部再按状态栏高度垫一块（和其它 5 个阅读页一样的做法）。
                    win.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
                }
                // 顶部留出状态栏高度，避免标题/顶栏被时间电量那一行盖住
                ReadUi.avoidStatusBar(act, wrapper);

                mReaderDialog.setCancelable(false);
                mReaderDialog.setCanceledOnTouchOutside(false);

                // ★ 关键修复 1：setCancelable(false) 会让返回键绕过 Dialog 的 onBackPressed，
                //   直接传给宿主 Activity，导致 closeReader() 永远不会被调用。
                //   必须手动用 setOnKeyListener 拦截返回键，才能触发 closeReader()
                //   及其末尾的 BackHandler 回调。
                mReaderDialog.setOnKeyListener((dialog, keyCode, event) -> {
                    if (event.getAction() == KeyEvent.ACTION_UP && keyCode == KeyEvent.KEYCODE_BACK) {
                        closeReader();
                        return true;
                    }
                    return false;
                });

                mReaderDialog.setContentView(
                        wrapper,
                        new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT));
                mReaderDialog.show();

                wrapper.requestFocus();

                initTTS(act);
                fetchChapterList();
                // 注意：这里不要调 applyAutoScroll()。原来 WebView 版的自动滚屏
                // 只在设置里拖动滑杆时才启动，进来并不自动滚；loadSettings 默认
                // scrollSpeed=5，一进来就启动等于每次打开都在自动滚。自动滚屏只由设置滑杆控制。
            } catch (Exception e) {
                isReaderActive = false;
            }
        }, 320); // <--- 黄金延迟 320 毫秒，保证在所有手机上 100% 稳定拉起
    }

    private void fetchChapterList() {
        showLoading(true);
        mSource.getChapterList(currentBookId, new INovelSource.Callback<List<INovelSource.Chapter>>() {
            @Override
            public void onSuccess(List<INovelSource.Chapter> data) {
                mHandler.post(() -> {
                    showLoading(false);
                    if (data == null || data.isEmpty()) {
                        closeReader();
                        return;
                    }
                    chapterList.clear();
                    chapterList.addAll(data);

                    displayedChapterList.clear();
                    displayedChapterList.addAll(chapterList);

                    if (titleView != null) titleView.setText(currentBookTitle);
                    if (chapterSeekBar != null) chapterSeekBar.setMax(chapterList.size() - 1);

                    updateProgressInfoText(currentChapterIndex);
                    updateSideMenu();

                    int targetIndex = 0;
                    if (startChapterIndex >= 0 && startChapterIndex < chapterList.size()) {
                        targetIndex = startChapterIndex;
                        // 从书架“继续阅读”/点章节进来：如果是上次读到的那章，
                        // 恢复章里上次读到的位置；点的是新章就从头读。
                        // 以前这里直接 pendingScrollY = 0，章内位置全丢了，
                        // 所以重开永远回章首（用户说的“没有记录看到哪里”）。
                        pendingScrollY = 0;
                        if (historyMap.has(currentBookId)) {
                            Object hObj = historyMap.opt(currentBookId);
                            if (hObj instanceof JSONObject) {
                                JSONObject h = (JSONObject) hObj;
                                if (h.optInt("chapter", -1) == startChapterIndex) {
                                    pendingScrollY = h.optInt("scrollY", 0);
                                }
                            }
                        }
                    } else if (autoResume && historyMap.has(currentBookId)) {
                        Object obj = historyMap.opt(currentBookId);
                        if (obj instanceof JSONObject) {
                            targetIndex = ((JSONObject) obj).optInt("chapter", 0);
                            pendingScrollY = ((JSONObject) obj).optInt("scrollY", 0);
                        } else if (obj instanceof Integer) {
                            targetIndex = (Integer) obj;
                        }
                        if (targetIndex >= chapterList.size()) {
                            targetIndex = 0;
                            pendingScrollY = 0;
                        }
                    } else {
                        pendingScrollY = 0;
                    }
                    startChapterIndex = -1;
                    loadChapter(targetIndex);
                });
            }

            @Override
            public void onError(String msg) {
                mHandler.post(() -> {
                    showLoading(false);
                    Toast.makeText(mContext, msg, Toast.LENGTH_SHORT).show();
                    closeReader();
                });
            }
        });
    }

    private void loadChapter(int index) {
        if (index < 0 || index >= chapterList.size()) return;
        currentChapterIndex = index;
        autoNextFiredForChapter = -1; // 新章：滑到底自动换章可再触发一次
        isChapterLoading = true;
        final int seq = ++chapterLoadSeq;
        currentScrollY = pendingScrollY;
        saveHistory();
        // 同步到书架：以前新阅读器从来不调 ReadStore.saveProgress，
        // 书架“已读到第 N 章”一直是旧值，“继续阅读”也进错章。
        // currentBookId 就是 book.bookUrl（ReadNovelSource.openReader 传的），
        // 和 ReadStore 用的 key 一致。
        try { ReadStore.saveProgress(mContext, currentBookId, index); } catch (Throwable ignored) {}

        INovelSource.Chapter chapter = chapterList.get(index);
        updateCollectionProgress(chapter.title);

        if (chapterSeekBar != null) chapterSeekBar.setProgress(index);
        updateProgressInfoText(index);

        showLoading(true);
        dismissTranslatePopup();
        if (readerText != null) readerText.setText("");

        // 预读命中：直接用缓存，秒出，不走网络。
        if (prefetchedChapterIndex == index && prefetchedContent != null) {
            final String cached = prefetchedContent;
            prefetchedChapterIndex = -1;
            prefetchedContent = null;
            renderChapterContent(chapter, cached);
            return;
        }
        // 换到别的章了，旧的预读作废。
        prefetchedChapterIndex = -1;
        prefetchedContent = null;

        mSource.getChapterContent(currentBookId, chapter.id, new INovelSource.Callback<String>() {
            @Override
            public void onSuccess(String content) {
                mHandler.post(() -> {
                    if (seq != chapterLoadSeq) return; // 已被更新的换章取代，旧回调不渲染
                    renderChapterContent(chapter, content);
                });
            }

            @Override
            public void onError(String msg) {
                mHandler.post(() -> {
                    if (seq != chapterLoadSeq) return;
                    isChapterLoading = false;
                    showLoading(false);
                });
            }
        });
    }

    /** 章内容渲染（缓存命中和网络拉到都走这里）：分段、渲染、预读下一章。 */
    private void renderChapterContent(final INovelSource.Chapter chapter, String content) {
        processSegments(content);

        if (isBilingual) {
            translateCurrentSegments(() -> {
                renderText(chapter.title);
                showLoading(false);
                isChapterLoading = false;
                if (isAutoReading) mHandler.postDelayed(() -> startTTS(), 500);
                prefetchNextChapter();
            });
        } else {
            renderText(chapter.title);
            showLoading(false);
            isChapterLoading = false;
            if (isAutoReading) mHandler.postDelayed(() -> startTTS(), 500);
            prefetchNextChapter();
        }
    }

    private void toggleBilingual() {
        isBilingual = !isBilingual;
        pendingScrollY = currentScrollY; // 切换时保留滚动位置
        if (isBilingual) {
            if (translatedSegments.size() == currentSegments.size()) {
                renderText(chapterList.get(currentChapterIndex).title);
            } else {
                translateCurrentSegments(() -> {
                    pendingScrollY = currentScrollY; // 确保翻译完成后再次校准
                    renderText(chapterList.get(currentChapterIndex).title);
                });
            }
        } else {
            renderText(chapterList.get(currentChapterIndex).title);
        }
    }

    // ==========================================
    //      划词翻译引擎 (谷歌极速隐藏版)
    // ==========================================
    private void translateSingleWord(String text, float x, float y) {
        new Thread(() -> {
            try {
                // 智能识别：包含中文则翻译为英文，纯外文则翻译为简体中文
                String targetLang = text.matches(".*[\\u4e00-\\u9fa5]+.*") ? "en" : "zh-CN";
                String result = "";

                // 改用 clients5.google.com 划词翻译隐藏接口，防封杀极其稳定
                URL url = new URL("https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=" + targetLang + "&q=" + URLEncoder.encode(text, "UTF-8"));
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
                conn.setConnectTimeout(5000);

                if (conn.getResponseCode() == 200) {
                    BufferedReader in = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = in.readLine()) != null) sb.append(line);
                    in.close();

                    // 解析 clients5 返回的 JSON: [["译文","en"]] 或 [["译文","原文",null,null,1]]
                    JSONArray jsonArray = new JSONArray(sb.toString());
                    if (jsonArray.length() > 0) {
                        Object firstElement = jsonArray.get(0);
                        if (firstElement instanceof JSONArray) {
                            JSONArray sentences = (JSONArray) firstElement;
                            StringBuilder resBuilder = new StringBuilder();
                            for (int i = 0; i < sentences.length(); i++) {
                                // 兼容不同层级结构
                                if (sentences.get(i) instanceof JSONArray) {
                                    resBuilder.append(sentences.getJSONArray(i).getString(0));
                                } else if (sentences.get(i) instanceof String) {
                                    resBuilder.append(sentences.getString(i));
                                }
                            }
                            result = resBuilder.toString();
                        } else if (firstElement instanceof String) {
                            result = (String) firstElement;
                        }
                    }
                }

                if (!result.isEmpty()) {
                    // result 在上面被重新赋值过，不是 effectively final，lambda 里不能直接用，
                    // 得先拷一份 final 的出来（原来这里是给 JS 做转义的 safeOriginal/safeResult，
                    // 原生气泡不需要转义，直接删了）。
                    final String finalOrig = text;
                    final String finalTrans = result;
                    mHandler.post(() -> showTranslatePopup(finalOrig, finalTrans));
                }
            } catch (Exception e) {
                mHandler.post(() -> Toast.makeText(mContext, "划词翻译失败，请检查网络", Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    /**
     * 批量翻译当前页段落 (谷歌极速隐藏版，100% 物理对齐)
     */
    private void translateCurrentSegments(Runnable onTranslateFinished) {
        showLoading(true);
        new Thread(() -> {
            try {
                translatedSegments.clear();

                int chunkSize = 20;
                for (int i = 0; i < currentSegments.size(); i += chunkSize) {
                    int end = Math.min(i + chunkSize, currentSegments.size());
                    List<String> chunk = currentSegments.subList(i, end);

                    // 谷歌翻译支持将多段文本用换行符拼接后一次性翻译，且译文也会保留换行结构
                    StringBuilder sbText = new StringBuilder();
                    for(int j = 0; j < chunk.size(); j++) {
                        sbText.append(chunk.get(j));
                        if(j < chunk.size() - 1) sbText.append("\n");
                    }

                    // 改用 clients5.google.com 划词翻译隐藏接口
                    URL url = new URL("https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=en&dt=t&q=" + URLEncoder.encode(sbText.toString(), "UTF-8"));
                    HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("GET");
                    conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
                    conn.setConnectTimeout(5000);

                    if (conn.getResponseCode() == 200) {
                        BufferedReader in = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = in.readLine()) != null) sb.append(line);
                        in.close();

                        JSONArray jsonArray = new JSONArray(sb.toString());
                        StringBuilder transBuilder = new StringBuilder();

                        if (jsonArray.length() > 0) {
                            Object firstElement = jsonArray.get(0);
                            if (firstElement instanceof JSONArray) {
                                JSONArray sentences = (JSONArray) firstElement;
                                for (int k = 0; k < sentences.length(); k++) {
                                    if (sentences.get(k) instanceof JSONArray) {
                                        transBuilder.append(sentences.getJSONArray(k).getString(0));
                                    } else if (sentences.get(k) instanceof String) {
                                        transBuilder.append(sentences.getString(k));
                                    }
                                }
                            } else if (firstElement instanceof String) {
                                transBuilder.append((String) firstElement);
                            }
                        }

                        // 按原始预设的换行符切割，精准还原回 UI 渲染数组
                        String[] translatedLines = transBuilder.toString().split("\n");
                        for (int j = 0; j < chunk.size(); j++) {
                            if (j < translatedLines.length) {
                                translatedSegments.add(translatedLines[j].trim());
                            } else {
                                // 兜底保护
                                translatedSegments.add("[翻译丢失]");
                            }
                        }
                    } else {
                        for(int j = 0; j < chunk.size(); j++) {
                            translatedSegments.add("[请求异常]");
                        }
                    }
                }

                mHandler.post(() -> {
                    showLoading(false);
                    if (onTranslateFinished != null) onTranslateFinished.run();
                });
            } catch (Exception e) {
                mHandler.post(() -> {
                    showLoading(false);
                    Toast.makeText(mContext, "谷歌翻译接口连接失败", Toast.LENGTH_SHORT).show();
                    isBilingual = false;
                    if (onTranslateFinished != null) onTranslateFinished.run();
                });
            }
        }).start();
    }


    /** 原生渲染：标题居中灰色，正文首行缩进 2 字、两端对齐；双语时译文灰色小字跟在每段下面。
     *  同时记下每段在文本里的 [start, end)，供朗读高亮用。 */
    private void renderText(String title) {
        if (readerText == null) return;
        readerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize);
        readerText.setLineSpacing(0, lineSpacing);
        readerText.setTextColor(textColor);
        SpannableStringBuilder sb = new SpannableStringBuilder();
        segmentRanges.clear();
        currentHighlightSpan = null;
        int titleStart = sb.length();
        sb.append(title).append("\n\n");
        sb.setSpan(new AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER), titleStart, titleStart + title.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new ForegroundColorSpan(0xFF888888), titleStart, titleStart + title.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new AbsoluteSizeSpan(Math.round(fontSize * 1.1f), true), titleStart, titleStart + title.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        for (int i = 0; i < currentSegments.size(); i++) {
            int segStart = sb.length();
            sb.append((char) 0x3000).append((char) 0x3000).append(currentSegments.get(i));
            int segEnd = sb.length();
            segmentRanges.add(new int[]{segStart, segEnd});
            if (isBilingual && translatedSegments.size() == currentSegments.size()) {
                int trStart = sb.length();
                sb.append("\n").append(translatedSegments.get(i));
                int trEnd = sb.length();
                sb.setSpan(new ForegroundColorSpan(0xFF888888), trStart, trEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new AbsoluteSizeSpan(Math.round(fontSize * 0.85f), true), trStart, trEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            sb.append("\n\n");
        }
        readerSpannable = sb;
        readerText.setText(sb);
        if (readerScroll != null) {
            if (pendingScrollY > 0) {
                final int y = pendingScrollY;
                readerScroll.post(new Runnable() {
                    @Override
                    public void run() {
                        readerScroll.scrollTo(0, y);
                    }
                });
            } else {
                readerScroll.post(new Runnable() {
                    @Override
                    public void run() {
                        readerScroll.scrollTo(0, 0);
                    }
                });
            }
        }
        pendingScrollY = 0;
    }

    /** 划词翻译结果气泡（原生 PopupWindow，替代原来 WebView 里那个 tooltip div）：
     *  显示译文，下面是“复制原文 / 复制译文”，尽量贴在选词下面。 */
    private void showTranslatePopup(final String orig, final String trans) {
        Activity act = getActivity();
        if (act == null || readerText == null) return;
        dismissTranslatePopup();
        LinearLayout layout = new LinearLayout(act);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(0xF21E1E1E);
        int pad = dpToPx(act, 12);
        layout.setPadding(pad, pad, pad, pad);
        TextView tv = new TextView(act);
        tv.setText(trans);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(16);
        layout.addView(tv);
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        TextView copyOrig = new TextView(act);
        copyOrig.setText("复制原文");
        copyOrig.setTextColor(0xFF4CAF50);
        copyOrig.setPadding(0, dpToPx(act, 8), dpToPx(act, 20), 0);
        copyOrig.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyToClipboard(orig);
                dismissTranslatePopup();
            }
        });
        TextView copyTrans = new TextView(act);
        copyTrans.setText("复制译文");
        copyTrans.setTextColor(0xFF2196F3);
        copyTrans.setPadding(0, dpToPx(act, 8), 0, 0);
        copyTrans.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyToClipboard(trans);
                dismissTranslatePopup();
            }
        });
        row.addView(copyOrig);
        row.addView(copyTrans);
        layout.addView(row);
        translatePopup = new PopupWindow(layout, dpToPx(act, 300), ViewGroup.LayoutParams.WRAP_CONTENT, true);
        translatePopup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        int[] loc = new int[2];
        readerText.getLocationOnScreen(loc);
        int y = loc[1] + readerText.getHeight() / 3;
        try {
            Layout layoutText = readerText.getLayout();
            if (layoutText != null && lastSelStart >= 0) {
                int line = layoutText.getLineForOffset(lastSelStart);
                y = loc[1] + layoutText.getLineBottom(line) + dpToPx(act, 10);
            }
        } catch (Throwable ignored) {
        }
        translatePopup.showAtLocation(readerText, Gravity.NO_GRAVITY, loc[0] + dpToPx(act, 40), y);
    }

    private void dismissTranslatePopup() {
        if (translatePopup != null) {
            try {
                translatePopup.dismiss();
            } catch (Throwable ignored) {
            }
            translatePopup = null;
        }
    }

    private void copyToClipboard(String text) {
        try {
            android.content.ClipboardManager clipboard = (android.content.ClipboardManager) mContext.getSystemService(Context.CLIPBOARD_SERVICE);
            android.content.ClipData clip = android.content.ClipData.newPlainText("novel_text", text);
            if (clipboard != null) {
                clipboard.setPrimaryClip(clip);
                Toast.makeText(mContext, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
        }
    }

    /** 自动滚屏（原生循环，替代原来 JS 的 setAutoScroll 定时器）。 */
    private void applyAutoScroll() {
        mHandler.removeCallbacks(autoScrollRunnable);
        if (isPageAutoScroll && readerScroll != null) mHandler.postDelayed(autoScrollRunnable, 100);
    }

    private void clearHighlight() {
        if (readerSpannable != null && currentHighlightSpan != null) {
            readerSpannable.removeSpan(currentHighlightSpan);
            currentHighlightSpan = null;
        }
    }
    private void processSegments(String text) {
        currentSegments.clear();
        translatedSegments.clear();

        String[] lines = text.split("\n");
        for (String line : lines) {
            line = line.replaceAll("^[\\s\\u3000]+|[\\s\\u3000]+$", "");
            if (!line.isEmpty()) {
                currentSegments.add(line);
            }
        }
        currentSegmentIndex = 0;
    }

    private void prevChapter() {
        if (isChapterLoading) return; // 换章进行中，忽略重复触发
        if (currentChapterIndex > 0) {
            pendingScrollY = 0;
            loadChapter(currentChapterIndex - 1);
        }
    }

    private void nextChapter() {
        if (isChapterLoading) return; // 换章进行中，忽略重复触发
        if (currentChapterIndex < chapterList.size() - 1) {
            pendingScrollY = 0;
            loadChapter(currentChapterIndex + 1);
        }
    }

    /** 原生阅读区：ScrollView + 可选词的 TextView，替代 WebView。
     *  选词翻译走系统选词菜单（加一个“翻译”项）；点按分区和原来一样：
     *  中间呼出/隐藏菜单，上部/左部上一页，下部/右部下一页。 */
    private void createReaderView(Activity act) {
        readerScroll = new ScrollView(act);
        readerScroll.setFillViewport(true);
        readerScroll.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        readerText = new TextView(act);
        readerText.setLayoutParams(new ScrollView.LayoutParams(-1, -1));
        int padH = dpToPx(act, 20);
        readerText.setPadding(padH, dpToPx(act, 15), padH, dpToPx(act, 200));
        readerText.setTextIsSelectable(true);
        readerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize);
        readerText.setLineSpacing(0, lineSpacing);
        readerText.setTextColor(textColor);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            readerText.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD);
        }
        readerText.setCustomSelectionActionModeCallback(new ActionMode.Callback() {
            @Override
            public boolean onCreateActionMode(ActionMode mode, android.view.Menu menu) {
                menu.clear(); // 只留我们自己的两项，不让系统菜单掺进来
                menu.add(0, 1, 0, "翻译");
                menu.add(0, 2, 0, "复制");
                return true;
            }

            @Override
            public boolean onPrepareActionMode(ActionMode mode, android.view.Menu menu) {
                return false;
            }

            @Override
            public boolean onActionItemClicked(ActionMode mode, android.view.MenuItem item) {
                if (item.getItemId() == 1) {
                    int s = readerText.getSelectionStart();
                    int e = readerText.getSelectionEnd();
                    if (s >= 0 && e > s) {
                        lastSelStart = s;
                        lastSelEnd = e;
                        String text = readerText.getText().subSequence(s, e).toString().trim();
                        if (text.length() > 0 && text.length() < 150) translateSingleWord(text, 0, 0);
                    }
                    mode.finish();
                    return true;
                }
                if (item.getItemId() == 2) {
                    int s = readerText.getSelectionStart();
                    int e = readerText.getSelectionEnd();
                    if (s >= 0 && e > s) {
                        copyToClipboard(readerText.getText().subSequence(s, e).toString());
                    }
                    mode.finish();
                    return true;
                }
                return false;
            }

            @Override
            public void onDestroyActionMode(ActionMode mode) {
            }
        });
        tapDetector = new GestureDetector(act, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                handleTap(e);
                return true;
            }
        });
        View.OnTouchListener tapTouch = new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (tapDetector != null) tapDetector.onTouchEvent(event);
                return false; // 只观察不消费：滚动、长按选词都照常
            }
        };
        readerText.setOnTouchListener(tapTouch);
        readerScroll.setOnTouchListener(tapTouch);
        readerScroll.addView(readerText);
        // 滚动同步进度；滑到底（且确实滚过）自动下一章
        readerScroll.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int scrollX, int scrollY, int oldScrollX, int oldScrollY) {
                currentScrollY = scrollY;
                // 朗读中用户翻页：停稳 400ms 后从停下的那页中间段起读。
                // 朗读自己的跟读滚动（highlightCurrentSegment）也会触发这里，
                // 但那时中间段就是当前段，下标不变，不会重起。
                if (isAutoReading && scrollY != oldScrollY) scheduleTTSSync();
                // 防乱翻页：smoothScrollBy 动画期间这里会连续回调很多次，
                // 且换章时文本先清空、子视图变矮，旧 scrollY 会让“到底”条件
                // 一直成立。四个守卫缺一不可：
                //   往下滚才触发（换章清空文本时 scrollY 是往回收的）、
                //   本章只触发一次、换章进行中不触发、尊重自动下一章开关。
                if (isAutoLoadNextChapter && scrollY > 100 && scrollY > oldScrollY
                        && !isAutoReading && !isChapterLoading
                        && autoNextFiredForChapter != currentChapterIndex
                        && loadingBar != null && !loadingBar.isShown()) {
                    View child = readerScroll.getChildAt(0);
                    if (child != null && scrollY + readerScroll.getHeight() >= child.getHeight() - 50) {
                        autoNextFiredForChapter = currentChapterIndex;
                        mHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                nextChapter();
                            }
                        });
                    }
                }
            }
        });
    }

    private void clearTextSelection() {
        try {
            if (readerSpannable != null) android.text.Selection.removeSelection(readerSpannable);
        } catch (Throwable ignored) {
        }
    }

    /** 点按分区（和原来 WebView 版一样）：中间呼出/隐藏菜单，上部/左部上一页，
     *  下部/右部下一页。用屏幕绝对坐标算位置，两个视图共用。 */
    private void handleTap(MotionEvent e) {
        if (readerScroll == null) return;
        clearTextSelection(); // 点按清掉选词，和原来 WebView 版一样
        int[] loc = new int[2];
        readerScroll.getLocationOnScreen(loc);
        float px = (e.getRawX() - loc[0]) / (float) readerScroll.getWidth();
        float py = (e.getRawY() - loc[1]) / (float) readerScroll.getHeight();
        if (px > 0.3f && px < 0.7f && py > 0.3f && py < 0.7f) {
            toggleMenus();
        } else if (py <= 0.3f || px <= 0.3f) {
            if (readerScroll.canScrollVertically(-1)) {
                readerScroll.smoothScrollBy(0, -(readerScroll.getHeight() - 50));
            } else {
                prevChapter();
            }
        } else if (py >= 0.7f || px >= 0.7f) {
            if (readerScroll.canScrollVertically(1)) {
                readerScroll.smoothScrollBy(0, readerScroll.getHeight() - 50);
            } else {
                nextChapter();
            }
        }
    }

    // ==========================================
    //      TTS 朗读系统 (跟随系统设置)
    // ==========================================
    private void initTTS(Activity act) {
        if (ttsInitialized) return;
        if (ttsInitializing) return;
        if (act == null) return;
        ttsInitializing = true;

        // 引擎必须传系统默认的名字：读系统设置里的默认引擎名（tts_default_synth），
        // 直接传给构造器。只靠“不传引擎名让系统挑”不行——Android 11 之后包可见性
        // 限制会让框架看不到非谷歌的引擎（比如搜狗），直接退回谷歌引擎。
        // Manifest 里也要加 <queries> 声明 TTS_SERVICE，否则连这个名字都绑不上。
        // （原来 fix21 去掉引擎名，是因为硬传名字时系统换了引擎还弹提示——那时
        // 缺的就是 Manifest 里这个声明，现在补上了。）
        String engineName = null;
        try {
            engineName = android.provider.Settings.Secure.getString(act.getContentResolver(), "tts_default_synth");
        } catch (Throwable ignored) {
        }
        android.speech.tts.TextToSpeech.OnInitListener ttsListener = status -> {
            ttsInitializing = false;
            if (status == TextToSpeech.SUCCESS) {
                // 语音选择顺序：① 用户在朗读面板里手动选过的语音；② 系统默认语音（中文时）；
                // ③ 按中文去要一个中文语音。系统默认语音不一定是中文（手机系统语言是英文时
                // 默认语音就是英文），这时 getDefaultVoice() 拿不到用户在系统里设的中文语音，
                // 只能在朗读面板里手动选一个。
                boolean voiceOk = false;
                try {
                    if (ttsVoice != null && ttsVoice.length() > 0) {
                        java.util.Set<android.speech.tts.Voice> voices = tts.getVoices();
                        if (voices != null) {
                            for (android.speech.tts.Voice v : voices) {
                                if (ttsVoice.equals(v.getName())) { tts.setVoice(v); voiceOk = true; break; }
                            }
                        }
                    }
                    if (!voiceOk) {
                        android.speech.tts.Voice defVoice = tts.getDefaultVoice();
                        if (defVoice != null && defVoice.getLocale() != null
                                && "zh".equals(defVoice.getLocale().getLanguage())) {
                            tts.setVoice(defVoice);
                            voiceOk = true;
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (!voiceOk) {
                    int langResult = tts.setLanguage(Locale.CHINA);
                    if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                        ttsInitialized = false;
                        mHandler.post(() -> {
                            Toast.makeText(act, "当前生效的语音引擎不支持中文朗读！", Toast.LENGTH_SHORT).show();
                            if (panelPlayPauseIcon != null) panelPlayPauseIcon.setImageResource(android.R.drawable.ic_media_play);
                        });
                        return;
                    }
                }

                tts.setSpeechRate(ttsSpeed);
                ttsInitialized = true;
                mHandler.post(() -> updateTTSVoiceText());
                // 诊断：把实际用的引擎、系统默认引擎、中文语音清单、语速都记到日志里，
                // 下次发日志能看到底是哪个引擎、哪个语音在读
                try {
                    StringBuilder vb = new StringBuilder();
                    java.util.Set<android.speech.tts.Voice> voices = tts.getVoices();
                    if (voices != null) {
                        for (android.speech.tts.Voice v : voices) {
                            if (v.getLocale() != null && "zh".equals(v.getLocale().getLanguage())) {
                                if (vb.length() > 0) vb.append(",");
                                vb.append(v.getName());
                            }
                        }
                    }
                    android.speech.tts.Voice cur = tts.getVoice();
                    String defSynth = android.provider.Settings.Secure.getString(act.getContentResolver(), "tts_default_synth");
                    SpiderLog.log("native reading tts engine=" + tts.getDefaultEngine()
                            + " defSynth=" + defSynth
                            + " voice=" + (cur == null ? "null" : cur.getName())
                            + " lang=" + (cur == null || cur.getLocale() == null ? "null" : cur.getLocale().toString())
                            + " speed=" + ttsSpeed + " zhVoices=" + vb.toString());
                } catch (Throwable ignored) {
                }
            } else {
                ttsInitialized = false;
                mHandler.post(() -> Toast.makeText(act, "TTS 初始化失败", Toast.LENGTH_SHORT).show());
            }
        };
        try {
            if (engineName != null && engineName.length() > 0) {
                tts = new TextToSpeech(act, ttsListener, engineName);
            } else {
                tts = new TextToSpeech(act, ttsListener);
            }
        } catch (Throwable e) {
            ttsInitializing = false;
            e.printStackTrace();
        }
    }
    private void startTTS() {
        if (!ttsInitialized) { initTTS(getActivity()); return; }
        if (tts != null) tts.setSpeechRate(ttsSpeed);
        if (currentSegments.isEmpty()) return;

        try {
            if (wakeLock != null && !wakeLock.isHeld()) {
                wakeLock.acquire(4 * 60 * 60 * 1000L);
            }
        } catch (Exception e) {}
        isAutoReading = true;
        hideMenus(); updateTTSUI();
        // 点播放就从当前屏幕中间那段起读，而不是从上次停的那句接着读。
        syncTTSPositionToScreen();
        readNextSegment();
    }

    /**
     * TTS 跟读：找到屏幕中间那段，把 currentSegmentIndex 指过去。
     * 返回 true 表示下标变了（需要重起朗读），false 表示本来就在那段。
     * 用 Layout 把屏幕中点的 Y 换算成字符偏移，再在 segmentRanges 里找
     * 包含这个偏移的段。找不到（还没排版好）返回 false。
     */
    private boolean syncTTSPositionToScreen() {
        if (readerText == null || readerScroll == null) return false;
        if (currentSegments.isEmpty() || segmentRanges.isEmpty()) return false;
        try {
            Layout layout = readerText.getLayout();
            if (layout == null) return false;
            int midY = readerScroll.getScrollY() + readerScroll.getHeight() / 2;
            int line = layout.getLineForVertical(midY);
            int offset = layout.getLineStart(line);
            int idx = -1;
            for (int i = 0; i < segmentRanges.size() && i < currentSegments.size(); i++) {
                int[] r = segmentRanges.get(i);
                if (r != null && offset >= r[0] && offset < r[1]) { idx = i; break; }
            }
            if (idx < 0) return false;
            if (idx == currentSegmentIndex) return false;
            currentSegmentIndex = idx;
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 滚动停稳后同步一次 TTS 位置（防抖 400ms）：用户翻页停下，
     *  朗读就从停下的那页中间段起读。下标没变就不重起。 */
    private void scheduleTTSSync() {
        if (mHandler == null) return;
        if (ttsSyncRunnable != null) mHandler.removeCallbacks(ttsSyncRunnable);
        ttsSyncRunnable = new Runnable() {
            @Override
            public void run() {
                if (!isAutoReading || tts == null) return;
                if (syncTTSPositionToScreen()) {
                    try { tts.stop(); } catch (Throwable ignored) {}
                    readNextSegment();
                }
            }
        };
        mHandler.postDelayed(ttsSyncRunnable, 400);
    }

    /** 预读下一章：本章渲染完后在后台拉下一章，缓存起来；
     *  切到下一章时直接用缓存，秒出。只预读一章，失败了也不影响正常读。 */
    private void prefetchNextChapter() {
        if (mSource == null || currentBookId == null) return;
        int next = currentChapterIndex + 1;
        if (next < 0 || next >= chapterList.size()) return;
        if (prefetchedChapterIndex == next && prefetchedContent != null) return;
        final int wantIndex = next;
        final String wantId = chapterList.get(next).id;
        mSource.getChapterContent(currentBookId, wantId, new INovelSource.Callback<String>() {
            @Override
            public void onSuccess(String content) {
                // 期间用户要是跳到别章了，这份缓存就作废。
                if (wantIndex == currentChapterIndex + 1 && content != null && content.length() > 0) {
                    prefetchedChapterIndex = wantIndex;
                    prefetchedContent = content;
                }
            }
            @Override
            public void onError(String msg) {}
        });
    }

    private void readNextSegment() {
        if (!isAutoReading || tts == null) return;
        if (currentSegmentIndex >= currentSegments.size()) {
            if (isAutoLoadNextChapter && currentChapterIndex < chapterList.size() - 1) {
                if (tts != null) tts.stop();
                mHandler.post(() -> nextChapter());
                return;
            } else { stopTTS(); return; }
        }
        HashMap<String, String> params = new HashMap<>();
        params.put(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "id");
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String s) { mHandler.post(() -> highlightCurrentSegment()); }
            @Override public void onDone(String s) { currentSegmentIndex++; readNextSegment(); }
            @Override public void onError(String s) { currentSegmentIndex++; readNextSegment(); }
        });
        tts.speak(currentSegments.get(currentSegmentIndex), TextToSpeech.QUEUE_FLUSH, params);
    }

    private void highlightCurrentSegment() {
        if (readerText == null || readerSpannable == null || !isAutoReading) return;
        clearHighlight();
        if (currentSegmentIndex < 0 || currentSegmentIndex >= segmentRanges.size()) return;
        int[] r = segmentRanges.get(currentSegmentIndex);
        currentHighlightSpan = new BackgroundColorSpan(0x33D32F2F);
        readerSpannable.setSpan(currentHighlightSpan, r[0], r[1], Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        // 提速：以前这里每句都调一次 readerText.setText(readerSpannable)，
        // 整章重排版一次，听几千章的书越听越卡、甚至崩掉重起。
        // readerSpannable 就是 TextView 正在显示的那份文本，改 span
        // 它自己会重画，只 invalidate 就够了，不用重排版。
        readerText.invalidate();
        // 把当前句滚到屏幕中间
        final int start = r[0];
        readerText.post(new Runnable() {
            @Override
            public void run() {
                Layout layout = readerText.getLayout();
                if (layout == null || readerScroll == null) return;
                int line = layout.getLineForOffset(start);
                int top = layout.getLineTop(line);
                int y = top - readerScroll.getHeight() / 2;
                if (y < 0) y = 0;
                readerScroll.smoothScrollTo(0, y);
            }
        });
    }

    private void stopTTS() {
        isAutoReading = false;
        if (tts != null) tts.stop();
        try { if (wakeLock != null && wakeLock.isHeld()) { wakeLock.release(); } } catch (Exception e) {}
        updateTTSUI();
    }

    /** 彻底关掉 TTS 引擎：原来只 stop 不 shutdown，每打开一次书就多一个引擎实例，
     *  旧的还在后台占着，几次下来就互相冲突。 */
    private void shutdownTTS() {
        stopTTS();
        if (tts != null) {
            try { tts.shutdown(); } catch (Throwable ignored) {}
            tts = null;
        }
        ttsInitialized = false;
        ttsInitializing = false;
    }

    private void toggleTTS() { if (isAutoReading) stopTTS(); else startTTS(); }

    private void updateTTSUI() {
        mHandler.post(() -> {
            if (panelPlayPauseIcon != null) panelPlayPauseIcon.setImageResource(isAutoReading ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play);
        });
    }

    public void closeReader() {
        // 防止重复调用造成清两次 & 回退两次
        if (!isReaderActive && wrapper == null && mReaderDialog == null) return;

        saveHistory();
        // 预读缓存作废，下本书/下次打开重新预读。
        prefetchedChapterIndex = -1;
        prefetchedContent = null;
        if (mHandler != null && ttsSyncRunnable != null) mHandler.removeCallbacks(ttsSyncRunnable);
        if (mHandler != null) mHandler.removeCallbacksAndMessages(null);
        shutdownTTS();

        dismissTranslatePopup();
        if (readerText != null) {
            try { readerText.setText(""); } catch (Throwable ignored) {}
            readerText = null;
        }
        if (readerScroll != null) {
            try {
                if (readerScroll.getParent() != null) ((ViewGroup) readerScroll.getParent()).removeView(readerScroll);
                readerScroll.removeAllViews();
            } catch (Throwable ignored) {}
            readerScroll = null;
        }
        readerSpannable = null;
        segmentRanges.clear();
        currentHighlightSpan = null;

        if (wrapper != null) {
            ViewGroup parent = (ViewGroup) wrapper.getParent();
            if (parent != null) {
                parent.removeView(wrapper);
                parent.requestLayout();
                parent.invalidate();
            }
            wrapper.removeAllViews();
            wrapper = null;
        }

        // === 关键修复：关闭承载阅读器的全屏 Dialog ===
        if (mReaderDialog != null) {
            try {
                if (mReaderDialog.isShowing()) mReaderDialog.dismiss();
            } catch (Throwable ignored) {}
            mReaderDialog = null;
        }

        isReaderActive = false;
        chapterList.clear();
        displayedChapterList.clear();
        System.gc();

        // ============================================================
        // ★ 方向 B：关闭阅读器后，优先把回退交给 ExperimentUiSpider 的 UI，
        //   让 UI WebView 执行 handleAndroidBack() 回退一级。
        //   没有注册 handler 时（纯 Java / TVBox 原生宿主场景），
        //   模拟一次返回键给宿主 Activity，让宿主回退到上一页。
        // ============================================================
        if (!backNotified) {
            backNotified = true;
            final BackHandler handler = sGlobalBackHandler;
            if (handler != null) {
                // UI 平台场景：优先让 UI 回退
                mHandler.postDelayed(() -> {
                    try { handler.onBack(); } catch (Throwable ignored) {}
                }, 200);
            } else {
                // ★ 纯 Java / 原生宿主场景：模拟返回键给宿主
                mHandler.postDelayed(() -> {
                    try {
                        Activity act = getActivity();
                        if (act != null) {
                            KeyEvent down = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK);
                            KeyEvent up   = new KeyEvent(KeyEvent.ACTION_UP,   KeyEvent.KEYCODE_BACK);
                            act.dispatchKeyEvent(down);
                            act.dispatchKeyEvent(up);
                        }
                    } catch (Throwable ignored) {}
                }, 200);
            }
        }
    }

    // ==========================================
    //      UI 组件构建
    // ==========================================
    private void createTopBar(Activity act) {
        topBar = new LinearLayout(act);
        topBar.setBackgroundColor(0xFFF7F5F0);
        topBar.setElevation(dpToPx(act, 10));
        topBar.setPadding(0, dpToPx(act, 60), 0, dpToPx(act, 15));
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        topBar.setLayoutParams(lp);
        topBar.setVisibility(View.GONE);

        ImageView backBtn = createIconView(act, android.R.drawable.ic_menu_revert, 30);
        backBtn.setColorFilter(Color.DKGRAY);
        backBtn.setPadding(10, 10, 10, 10);
        backBtn.setOnClickListener(v -> closeReader());

        titleView = new TextView(act);
        titleView.setText("正在加载...");
        titleView.setTextColor(Color.BLACK);
        titleView.setTextSize(18);
        titleView.getPaint().setFakeBoldText(true);
        titleView.setGravity(Gravity.CENTER);
        titleView.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));

        collectBtn = createIconView(act, android.R.drawable.star_big_off, 28);
        collectBtn.setPadding(10, 0, 10, 0);
        collectBtn.setColorFilter(0xFFFFA000);
        collectBtn.setOnClickListener(v -> toggleCollect(act));

        ttsStatusView = new TextView(act);
        ttsStatusView.setText("朗读中");
        ttsStatusView.setTextColor(0xFF007AFF);
        ttsStatusView.setTextSize(12);
        ttsStatusView.setPadding(0, 0, dpToPx(act, 10), 0);
        ttsStatusView.setVisibility(View.GONE);

        topBar.addView(backBtn);
        topBar.addView(titleView);
        topBar.addView(collectBtn);
        topBar.addView(ttsStatusView);
    }

    private void createSideMenu(Activity act) {
        sideMenu = new FrameLayout(act);
        sideMenu.setBackgroundColor(0x99000000);
        sideMenu.setVisibility(View.GONE);
        sideMenu.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        sideMenu.setOnClickListener(v -> {
            hideInputMethod(act);
            hideSideMenu();
        });

        LinearLayout content = new LinearLayout(act);
        int width = (int)(act.getResources().getDisplayMetrics().widthPixels * 0.85);
        content.setLayoutParams(new FrameLayout.LayoutParams(width, -1, Gravity.LEFT));
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(0xFFF0E6D2);
        content.setOnClickListener(v -> hideInputMethod(act));
        content.setPadding(0, dpToPx(act, 35), 0, 0);

        LinearLayout headRow = new LinearLayout(act);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        headRow.setPadding(dpToPx(act, 20), dpToPx(act, 10), dpToPx(act, 20), dpToPx(act, 10));

        TextView head = new TextView(act);
        head.setText("章节目录");
        head.setTextColor(Color.BLACK);
        head.setTextSize(20);
        head.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams headLp = new LinearLayout.LayoutParams(0, -2);
        headLp.weight = 1;
        head.setLayoutParams(headLp);

        TextView refreshBtn = new TextView(act);
        refreshBtn.setText("刷新");
        refreshBtn.setTextColor(0xFF1E88E5);
        refreshBtn.setTextSize(15);
        refreshBtn.setPadding(dpToPx(act, 12), dpToPx(act, 6), dpToPx(act, 12), dpToPx(act, 6));
        refreshBtn.setOnClickListener(v -> refreshChapterList());

        headRow.addView(head);
        headRow.addView(refreshBtn);

        // 目录上部：书名 / 作者·章数 / 简介。简介默认只显示 4 行，点一下展开全文，
        // 再点收起来；没有简介的书（本地 TXT、没简介规则的源）整个不显示，不留空位。
        bookTitleView = new TextView(act);
        bookTitleView.setText(currentBookTitle == null ? "" : currentBookTitle);
        bookTitleView.setTextColor(Color.BLACK);
        bookTitleView.setTextSize(17);
        bookTitleView.getPaint().setFakeBoldText(true);
        bookTitleView.setPadding(dpToPx(act, 20), 0, dpToPx(act, 20), dpToPx(act, 4));
        bookTitleView.setVisibility(currentBookTitle != null && currentBookTitle.length() > 0 ? View.VISIBLE : View.GONE);

        bookMetaView = new TextView(act);
        bookMetaView.setTextColor(Color.GRAY);
        bookMetaView.setTextSize(13);
        bookMetaView.setPadding(dpToPx(act, 20), 0, dpToPx(act, 20), dpToPx(act, 6));
        bookMetaView.setVisibility(View.GONE);

        bookIntroView = new TextView(act);
        String intro = "";
        try {
            if (mSource != null) intro = mSource.getBookIntro();
        } catch (Throwable ignored) {
        }
        bookIntroView.setText(intro == null ? "" : intro);
        bookIntroView.setTextColor(0xFF555555);
        bookIntroView.setTextSize(14);
        bookIntroView.setMaxLines(4);
        bookIntroView.setEllipsize(TextUtils.TruncateAt.END);
        bookIntroView.setPadding(dpToPx(act, 20), 0, dpToPx(act, 20), dpToPx(act, 10));
        bookIntroView.setVisibility(intro != null && intro.length() > 0 ? View.VISIBLE : View.GONE);
        bookIntroView.setOnClickListener(v -> {
            introExpanded = !introExpanded;
            bookIntroView.setMaxLines(introExpanded ? Integer.MAX_VALUE : 4);
            bookIntroView.setEllipsize(introExpanded ? null : TextUtils.TruncateAt.END);
        });

        searchBox = new EditText(act);
        searchBox.setHint("搜索章节...");
        searchBox.setHintTextColor(Color.GRAY);
        searchBox.setTextColor(Color.BLACK);
        searchBox.setBackground(getRoundedBg(0xFFE0D0B0, 5));
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(-1, dpToPx(act, 40));
        searchLp.setMargins(dpToPx(act, 15), 0, dpToPx(act, 15), dpToPx(act, 10));
        searchBox.setLayoutParams(searchLp);
        searchBox.setPadding(dpToPx(act, 10), 0, dpToPx(act, 10), 0);
        searchBox.setSingleLine(true);
        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                filterChapterList(s.toString());
            }
        });

        chapterListView = new ListView(act);
        chapterListView.setDividerHeight(0);
        chapterListView.setSelector(new ColorDrawable(Color.TRANSPARENT));
        chapterListView.setOnItemClickListener((p, v, pos, id) -> {
            hideInputMethod(act);
            if (pos < displayedChapterList.size()) {
                INovelSource.Chapter selected = displayedChapterList.get(pos);
                int realIndex = chapterList.indexOf(selected);
                if (realIndex != -1) {
                    pendingScrollY = 0;
                    loadChapter(realIndex);
                    hideSideMenu();
                }
            }
        });
        content.addView(headRow);
        content.addView(bookTitleView);
        content.addView(bookMetaView);
        content.addView(bookIntroView);
        content.addView(searchBox);
        content.addView(chapterListView);
        sideMenu.addView(content);
    }

    private void filterChapterList(String query) {
        displayedChapterList.clear();
        if (query == null || query.trim().isEmpty()) {
            displayedChapterList.addAll(chapterList);
        } else {
            for (INovelSource.Chapter c : chapterList) {
                if (c.title != null && c.title.contains(query)) {
                    displayedChapterList.add(c);
                }
            }
        }
        if (chapterAdapter != null) chapterAdapter.notifyDataSetChanged();
    }

    private void updateSideMenu() {
        if (chapterListView != null) {
            // 几千章的书：以前每次刷新目录都 new 一个 ArrayAdapter，
            // 反复建几千行的适配器又卡又占内存。现在只建一次，之后只
            // notifyDataSetChanged（数据还是同一份 displayedChapterList）。
            // 注意 ListView 每次打开阅读器都会重建（createSideMenu 里
            // new ListView），所以每次都要确认当前这个 ListView 挂上了
            // 适配器，没挂就挂上，光 notify 是不够的。
            if (chapterAdapter == null) {
                chapterAdapter = new ArrayAdapter<INovelSource.Chapter>(mContext, android.R.layout.simple_list_item_1, displayedChapterList) {
                    @Override
                    public View getView(int position, View convertView, ViewGroup parent) {
                        TextView tv = (TextView) super.getView(position, convertView, parent);
                        tv.setTextColor(Color.BLACK);
                        tv.setPadding(dpToPx(getContext(), 20), dpToPx(getContext(), 15), 0, dpToPx(getContext(), 15));
                        return tv;
                    }
                };
            }
            if (chapterListView.getAdapter() != chapterAdapter) {
                chapterListView.setAdapter(chapterAdapter);
            }
            chapterAdapter.notifyDataSetChanged();
        }
        updateBookMeta();
    }

    /** 目录上部的“作者 · 共 N 章”：章节数在目录拉到之后才有，每次目录刷新都重算。 */
    private void updateBookMeta() {
        if (bookMetaView == null) return;
        String author = "";
        try {
            if (mSource != null) author = mSource.getBookAuthor();
        } catch (Throwable ignored) {
        }
        String meta = "";
        if (author != null && author.length() > 0) meta = "作者：" + author;
        if (chapterList != null && !chapterList.isEmpty()) {
            if (meta.length() > 0) meta += "  ·  ";
            meta += "共 " + chapterList.size() + " 章";
        }
        bookMetaView.setText(meta);
        bookMetaView.setVisibility(meta.length() > 0 ? View.VISIBLE : View.GONE);
    }

    /** 目录上部的“刷新”：不走缓存重抓目录（本地书重新分章，网络书清缓存重抓），
     *  和详情页的“刷新目录”一个意思。抓回来尽量留在当前章，当前章找不到了回第 1 章。 */
    private void refreshChapterList() {
        if (mSource == null || currentBookId == null) return;
        showLoading(true);
        mSource.refreshChapterList(currentBookId, new INovelSource.Callback<List<INovelSource.Chapter>>() {
            @Override
            public void onSuccess(List<INovelSource.Chapter> data) {
                mHandler.post(() -> {
                    showLoading(false);
                    if (data == null || data.isEmpty()) {
                        Toast.makeText(mContext, "刷新目录失败：没有拿到章节", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String curId = null;
                    String curTitle = null;
                    if (currentChapterIndex >= 0 && currentChapterIndex < chapterList.size()) {
                        curId = chapterList.get(currentChapterIndex).id;
                        curTitle = chapterList.get(currentChapterIndex).title;
                    }
                    chapterList.clear();
                    chapterList.addAll(data);
                    displayedChapterList.clear();
                    displayedChapterList.addAll(data);
                    if (searchBox != null) searchBox.setText("");
                    updateSideMenu();
                    if (chapterSeekBar != null) chapterSeekBar.setMax(chapterList.size() - 1);
                    int target = 0;
                    if (curId != null && curId.length() > 0) {
                        for (int i = 0; i < chapterList.size(); i++) {
                            if (curId.equals(chapterList.get(i).id)) { target = i; break; }
                        }
                    }
                    if (target == 0 && curTitle != null && curTitle.length() > 0) {
                        for (int i = 0; i < chapterList.size(); i++) {
                            if (curTitle.equals(chapterList.get(i).title)) { target = i; break; }
                        }
                    }
                    if (target != currentChapterIndex) {
                        pendingScrollY = 0;
                        loadChapter(target);
                    } else {
                        updateProgressInfoText(currentChapterIndex);
                        if (chapterSeekBar != null) chapterSeekBar.setProgress(currentChapterIndex);
                    }
                    Toast.makeText(mContext, "目录已刷新，共 " + chapterList.size() + " 章", Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onError(String msg) {
                mHandler.post(() -> {
                    showLoading(false);
                    Toast.makeText(mContext, "刷新目录失败：" + msg, Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void createBottomMenu(Activity act) {
        bottomMenu = new FrameLayout(act);
        bottomMenu.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2);
        lp.gravity = Gravity.BOTTOM;
        bottomMenu.setLayoutParams(lp);
        bottomMenu.setOnClickListener(v -> {});

        LinearLayout panel = new LinearLayout(act);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xFFF7F5F0);
        panel.setElevation(dpToPx(act, 10));
        panel.setPadding(0, dpToPx(act, 15), 0, dpToPx(act, 40));

        // 第一行：导航
        LinearLayout navRow = new LinearLayout(act);
        navRow.setOrientation(LinearLayout.HORIZONTAL);
        navRow.setGravity(Gravity.CENTER_VERTICAL);
        navRow.setPadding(dpToPx(act, 15), 0, dpToPx(act, 15), 0);

        TextView btnPrev = new TextView(act);
        btnPrev.setText("上一章");
        btnPrev.setTextColor(Color.DKGRAY);
        btnPrev.setTextSize(14);
        btnPrev.setPadding(10, 20, 20, 20);
        btnPrev.setOnClickListener(v -> prevChapter());

        TextView btnNext = new TextView(act);
        btnNext.setText("下一章");
        btnNext.setTextColor(Color.DKGRAY);
        btnNext.setTextSize(14);
        btnNext.setPadding(20, 20, 10, 20);
        btnNext.setOnClickListener(v -> nextChapter());
        chapterSeekBar = new SeekBar(act);
        LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(0, -2, 1.0f);
        seekLp.gravity = Gravity.CENTER_VERTICAL;
        chapterSeekBar.setLayoutParams(seekLp);
        chapterSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStopTrackingTouch(SeekBar s) { pendingScrollY = 0; loadChapter(s.getProgress()); }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onProgressChanged(SeekBar s, int i, boolean fromUser) { if (fromUser) updateProgressInfoText(i); }
        });
        navRow.addView(btnPrev);
        navRow.addView(chapterSeekBar);
        navRow.addView(btnNext);

        // 第二行：进度
        progressInfoView = new TextView(act);
        progressInfoView.setTextColor(Color.GRAY);
        progressInfoView.setTextSize(12);
        progressInfoView.setGravity(Gravity.CENTER);
        progressInfoView.setPadding(0, dpToPx(act, 5), 0, dpToPx(act, 15));
        progressInfoView.setText("正在加载...");

        // 第三行：功能图标
        LinearLayout funcRow = new LinearLayout(act);
        funcRow.setOrientation(LinearLayout.HORIZONTAL);
        funcRow.setGravity(Gravity.CENTER);
        funcRow.setPadding(0, dpToPx(act, 5), 0, 0);

        funcRow.addView(createIconBtn(act, "目录", android.R.drawable.ic_menu_sort_by_size, v -> { hideMenus(); showSideMenu(); }));
        funcRow.addView(createIconBtn(act, "中英", android.R.drawable.ic_menu_sort_alphabetically, v -> { hideMenus(); toggleBilingual(); }));
        funcRow.addView(createIconBtn(act, "朗读", android.R.drawable.ic_lock_silent_mode_off, v -> { hideMenus(); showTTSPanel(); }));
        funcRow.addView(createIconBtn(act, "设置", android.R.drawable.ic_menu_preferences, v -> { hideMenus(); showSettingsDialog(act); }));

        panel.addView(navRow);
        panel.addView(progressInfoView);
        panel.addView(funcRow);
        bottomMenu.addView(panel);
    }

    private void updateProgressInfoText(int index) {
        if (progressInfoView != null && !chapterList.isEmpty()) {
            if (index >= chapterList.size()) index = chapterList.size() - 1;
            if (index < 0) index = 0;
            int total = chapterList.size();
            int percent = (int)(((float)(index + 1) / total) * 100);
            String title = chapterList.get(index).title;
            if (title != null && title.length() > 10) title = title.substring(0, 10) + "...";
            String info = String.format(Locale.CHINA, "%s · %d/%d · %d%%", title, index + 1, total, percent);
            progressInfoView.setText(info);
        }
    }

    private void createTTSPanel(Activity act) {
        ttsPanel = new LinearLayout(act);
        ttsPanel.setOrientation(LinearLayout.VERTICAL);
        ttsPanel.setBackgroundColor(0xFFD7CCC8);
        ttsPanel.setVisibility(View.GONE);
        ttsPanel.setLayoutParams(new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        ttsPanel.setPadding(dpToPx(act, 20), dpToPx(act, 20), dpToPx(act, 20), dpToPx(act, 50));

        panelPlayPauseIcon = createIconView(act, android.R.drawable.ic_media_pause, 60);
        panelPlayPauseIcon.setOnClickListener(v -> toggleTTS());

        tvSpeedValue = new TextView(act);
        tvSpeedValue.setTextColor(Color.BLACK);
        tvSpeedValue.setTextSize(16);
        tvSpeedValue.setGravity(Gravity.CENTER);
        tvSpeedValue.setPadding(0, 20, 0, 20);
        updateTTSSpeedText();
        tvSpeedValue.setOnClickListener(v -> {
            if (ttsSpeed >= 3.0f) ttsSpeed = 0.5f;
            else ttsSpeed += 0.25f;
            if (tts != null) tts.setSpeechRate(ttsSpeed);
            updateTTSSpeedText();
            saveSettings();
            Toast.makeText(act, "语速: " + String.format("%.2f", ttsSpeed), Toast.LENGTH_SHORT).show();
        });

        tvVoiceValue = new TextView(act);
        tvVoiceValue.setTextColor(Color.BLACK);
        tvVoiceValue.setTextSize(16);
        tvVoiceValue.setGravity(Gravity.CENTER);
        tvVoiceValue.setPadding(0, 20, 0, 20);
        updateTTSVoiceText();
        tvVoiceValue.setOnClickListener(v -> showVoicePicker(act));

        Button btnStop = new Button(act);
        btnStop.setText("停止朗读");
        btnStop.setOnClickListener(v -> stopTTS());

        ttsPanel.addView(panelPlayPauseIcon);
        ttsPanel.addView(tvSpeedValue);
        ttsPanel.addView(tvVoiceValue);
        ttsPanel.addView(btnStop);
    }

    private void updateTTSSpeedText() {
        if (tvSpeedValue != null) {
            tvSpeedValue.setText("当前语速: " + String.format(Locale.getDefault(), "%.1f", ttsSpeed) + "x (点击调节)");
        }
    }

    private void updateTTSVoiceText() {
        if (tvVoiceValue == null) return;
        String name = "";
        try {
            if (tts != null && tts.getVoice() != null) name = tts.getVoice().getName();
        } catch (Throwable ignored) {
        }
        if (name == null || name.length() == 0) name = (ttsVoice != null && ttsVoice.length() > 0) ? ttsVoice : "系统默认";
        tvVoiceValue.setText("朗读语音: " + name + " (点击切换)");
    }

    /** 朗读语音选择：列出引擎的中文语音，选中的记下来，下次打开还用它。
     *  系统默认语音不一定是中文（手机系统语言是英文时默认语音就是英文），
     *  这时在这里手动选一个中文语音。 */
    private void showVoicePicker(final Activity act) {
        if (tts == null) {
            initTTS(act);
            Toast.makeText(act, "正在初始化语音引擎，稍后再试", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            final java.util.List<android.speech.tts.Voice> zhVoices = new ArrayList<android.speech.tts.Voice>();
            java.util.Set<android.speech.tts.Voice> voices = tts.getVoices();
            if (voices != null) {
                for (android.speech.tts.Voice v : voices) {
                    if (v.getLocale() != null && "zh".equals(v.getLocale().getLanguage())) zhVoices.add(v);
                }
            }
            if (zhVoices.isEmpty()) {
                Toast.makeText(act, "这个语音引擎没有中文语音", Toast.LENGTH_SHORT).show();
                return;
            }
            final String[] names = new String[zhVoices.size()];
            int checked = -1;
            for (int i = 0; i < zhVoices.size(); i++) {
                names[i] = zhVoices.get(i).getName();
                if (ttsVoice != null && ttsVoice.equals(names[i])) checked = i;
            }
            new AlertDialog.Builder(act)
                    .setTitle("选择朗读语音")
                    .setSingleChoiceItems(names, checked, (d, which) -> {
                        ttsVoice = names[which];
                        try { tts.setVoice(zhVoices.get(which)); } catch (Throwable ignored) {}
                        saveSettings();
                        updateTTSVoiceText();
                        d.dismiss();
                        Toast.makeText(act, "已切换语音: " + ttsVoice, Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable e) {
            Toast.makeText(act, "列不出语音：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    // ==========================================
    //      设置界面与文件浏览
    // ==========================================
    private void showSettingsDialog(Activity act) {
        AlertDialog.Builder builder = new AlertDialog.Builder(act, android.R.style.Theme_Translucent_NoTitleBar);
        AlertDialog dialog = builder.create();

        LinearLayout panel = new LinearLayout(act);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(getTopRoundedBg(0xFFF8F8F8, 15));
        panel.setPadding(dpToPx(act, 20), dpToPx(act, 25), dpToPx(act, 20), dpToPx(act, 80));

        // 1. 字号
        LinearLayout rowFont = new LinearLayout(act);
        rowFont.setGravity(Gravity.CENTER_VERTICAL);
        rowFont.setPadding(0, 0, 0, dpToPx(act, 20));

        TextView labelFont = new TextView(act);
        labelFont.setText("字号"); labelFont.setTextColor(0xFF888888); labelFont.setTextSize(16);
        labelFont.setLayoutParams(new LinearLayout.LayoutParams(dpToPx(act, 65), -2));
        LinearLayout fontStepper = new LinearLayout(act);
        fontStepper.setLayoutParams(new LinearLayout.LayoutParams(0, dpToPx(act, 42), 1.0f));
        fontStepper.setBackground(getRoundedBg(0xFFE8E8E8, 10));
        fontStepper.setGravity(Gravity.CENTER);

        TextView btnSub = new TextView(act); btnSub.setText("A-");
        btnSub.setPadding(40, 0, 40, 0); btnSub.setTextColor(Color.BLACK);
        btnSub.setOnClickListener(v -> { if(fontSize > 12) fontSize -= 2; refreshSettingDialog(dialog, act); });
        TextView tvSize = new TextView(act); tvSize.setText(String.valueOf(fontSize)); tvSize.getPaint().setFakeBoldText(true);
        tvSize.setTextColor(Color.BLACK); tvSize.setTextSize(16);

        TextView btnAdd = new TextView(act); btnAdd.setText("A+"); btnAdd.setPadding(40, 0, 40, 0); btnAdd.setTextColor(Color.BLACK);
        btnAdd.setOnClickListener(v -> { if(fontSize < 64) fontSize += 2; refreshSettingDialog(dialog, act); });

        fontStepper.addView(btnSub); fontStepper.addView(tvSize); fontStepper.addView(btnAdd);
        rowFont.addView(labelFont); rowFont.addView(fontStepper);
        panel.addView(rowFont);

        // 2. 背景选择
        LinearLayout rowBg = new LinearLayout(act);
        rowBg.setGravity(Gravity.CENTER_VERTICAL);
        rowBg.setPadding(0, 0, 0, dpToPx(act, 20));

        TextView labelBg = new TextView(act);
        labelBg.setText("背景"); labelBg.setTextColor(0xFF888888); labelBg.setTextSize(16);
        labelBg.setLayoutParams(new LinearLayout.LayoutParams(dpToPx(act, 65), -2));
        HorizontalScrollView hsv = new HorizontalScrollView(act);
        hsv.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setOverScrollMode(View.OVER_SCROLL_NEVER);

        LinearLayout colorList = new LinearLayout(act);
        colorList.setOrientation(LinearLayout.HORIZONTAL);
        colorList.setGravity(Gravity.CENTER_VERTICAL);
        int[] bgs = {0xFFF4ECD8, 0xFFFFFFFF, 0xFFCDEFC6, 0xFF1A1A1A, 0xFFDCC6A6};
        for (int c : bgs) {
            FrameLayout frame = new FrameLayout(act);
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(dpToPx(act, 48), dpToPx(act, 48));
            flp.rightMargin = dpToPx(act, 10);
            frame.setLayoutParams(flp);

            View colorCircle = new View(act);
            boolean isSelected = bgImagePath.isEmpty() && (bgColor == c);
            if (isSelected) colorCircle.setBackground(getRoundedBorderBg(c, 12, 0xFF007AFF));
            else colorCircle.setBackground(getRoundedBg(c, 12));
            colorCircle.setOnClickListener(v -> {
                bgColor = c;
                bgImagePath = "";
                isNightMode = (c == 0xFF1A1A1A);
                textColor = isNightMode ? 0xFF888888 : Color.BLACK;
                refreshSettingDialog(dialog, act);
            });
            frame.addView(colorCircle);
            colorList.addView(frame);
        }
        hsv.addView(colorList);

        FrameLayout imgFrame = new FrameLayout(act);
        LinearLayout.LayoutParams iflp = new LinearLayout.LayoutParams(dpToPx(act, 48), dpToPx(act, 48));
        iflp.leftMargin = dpToPx(act, 5);
        imgFrame.setLayoutParams(iflp);

        View imgBtnBg = new View(act);
        if (!bgImagePath.isEmpty()) imgBtnBg.setBackground(getRoundedBorderBg(0xFFE0E0E0, 12, 0xFF007AFF));
        else imgBtnBg.setBackground(getRoundedBg(0xFFE0E0E0, 12));

        ImageView imgIcon = new ImageView(act);
        imgIcon.setImageResource(android.R.drawable.ic_menu_gallery);
        imgIcon.setColorFilter(Color.GRAY);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dpToPx(act, 24), dpToPx(act, 24));
        ilp.gravity = Gravity.CENTER;
        imgIcon.setLayoutParams(ilp);

        imgFrame.addView(imgBtnBg);
        imgFrame.addView(imgIcon);
        imgFrame.setOnClickListener(v -> {
            dialog.dismiss();
            File root = Environment.getExternalStorageDirectory();
            showFilePicker(act, root, dialog);
        });
        rowBg.addView(labelBg);
        rowBg.addView(hsv);
        rowBg.addView(imgFrame);
        panel.addView(rowBg);

        // 3. 自动滚屏
        LinearLayout rowScroll = new LinearLayout(act);
        rowScroll.setGravity(Gravity.CENTER_VERTICAL);
        TextView labelScroll = new TextView(act);
        labelScroll.setText("自动滚屏"); labelScroll.setTextColor(0xFF888888); labelScroll.setPadding(0,0,20,0);

        SeekBar sb = new SeekBar(act);
        sb.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        sb.setMax(10); sb.setProgress(scrollSpeed);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStopTrackingTouch(SeekBar s) { saveSettings(); }
            @Override public void onProgressChanged(SeekBar s, int i, boolean b) {
                scrollSpeed = i;
                isPageAutoScroll = (scrollSpeed > 0);
                applyAutoScroll();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
        });
        rowScroll.addView(labelScroll); rowScroll.addView(sb); panel.addView(rowScroll);

        LinearLayout rowAuto = new LinearLayout(act);
        rowAuto.setGravity(Gravity.CENTER_VERTICAL);
        TextView labelAuto = new TextView(act);
        labelAuto.setText("自动续读上次进度"); labelAuto.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        Switch sw = new Switch(act); sw.setChecked(autoResume);
        sw.setOnCheckedChangeListener((b, checked) -> { autoResume = checked; saveSettings(); });
        rowAuto.addView(labelAuto); rowAuto.addView(sw);
        panel.addView(rowAuto);

        dialog.show();
        dialog.setContentView(panel);
        setDialogWindow(dialog);
    }

    private void showFilePicker(Activity act, File dir, AlertDialog parentSettingsDialog) {
        if (!dir.exists() || !dir.isDirectory()) {
            Toast.makeText(act, "无法访问目录", Toast.LENGTH_SHORT).show();
            if(parentSettingsDialog != null) showSettingsDialog(act);
            return;
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(act);
        builder.setTitle(dir.getAbsolutePath());
        File[] files = dir.listFiles();
        List<File> fileList = new ArrayList<>();
        if (files != null) {
            Arrays.sort(files, (f1, f2) -> {
                if (f1.isDirectory() && !f2.isDirectory()) return -1;
                if (!f1.isDirectory() && f2.isDirectory()) return 1;
                return f1.getName().compareToIgnoreCase(f2.getName());
            });
            for (File f : files) {
                if (f.getName().startsWith(".")) continue;
                if (f.isDirectory()) {
                    fileList.add(f);
                } else {
                    String name = f.getName().toLowerCase();
                    if (name.endsWith(".jpg") || name.endsWith(".png") || name.endsWith(".jpeg") || name.endsWith(".webp")) {
                        fileList.add(f);
                    }
                }
            }
        }

        boolean isRoot = dir.getAbsolutePath().equals(Environment.getExternalStorageDirectory().getAbsolutePath());
        String[] items = new String[fileList.size() + (isRoot ? 0 : 1)];
        int offset = isRoot ? 0 : 1;
        if (!isRoot) items[0] = "📁  .. (返回上一级)";

        for (int i = 0; i < fileList.size(); i++) {
            File f = fileList.get(i);
            items[i + offset] = (f.isDirectory() ? "📁 " : "🖼️ ") + f.getName();
        }

        builder.setItems(items, (dialog, which) -> {
            if (!isRoot && which == 0) {
                showFilePicker(act, dir.getParentFile(), parentSettingsDialog);
                return;
            }
            File selected = fileList.get(which - offset);
            if (selected.isDirectory()) {
                showFilePicker(act, selected, parentSettingsDialog);
            } else {
                bgImagePath = selected.getAbsolutePath();
                saveSettings();
                updateBackground();
                showSettingsDialog(act);
            }
        });
        builder.setNegativeButton("取消", (dialog, which) -> {
            if(parentSettingsDialog != null) showSettingsDialog(act);
        });
        builder.show();
    }

    private void refreshSettingDialog(AlertDialog d, Activity a) {
        updateBackground();
        pendingScrollY = currentScrollY; // 保留滚动进度
        loadChapter(currentChapterIndex);
        saveSettings();
        d.dismiss();
        showSettingsDialog(a);
    }

    private void updateBackground() {
        if (wrapper == null) return;
        if (bgImagePath != null && !bgImagePath.isEmpty()) {
            File imgFile = new File(bgImagePath);
            if (imgFile.exists()) {
                Bitmap bitmap = BitmapFactory.decodeFile(bgImagePath);
                if (bitmap != null) {
                    wrapper.setBackground(new BitmapDrawable(mContext.getResources(), bitmap));
                    return;
                }
            }
        }
        wrapper.setBackgroundColor(bgColor);
    }

    private void setDialogWindow(AlertDialog dialog) {
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.getDecorView().setPadding(0, 0, 0, 0);
            WindowManager.LayoutParams wlp = window.getAttributes();
            wlp.width = WindowManager.LayoutParams.MATCH_PARENT;
            wlp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            wlp.gravity = Gravity.BOTTOM;
            wlp.dimAmount = 0.3f;
            window.setFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
            window.setAttributes(wlp);
        }
    }

    private void createLoadingBar(Activity act) {
        if (loadingBar != null) return;
        loadingBar = new ProgressBar(act);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(100, 100);
        lp.gravity = Gravity.CENTER; loadingBar.setLayoutParams(lp); loadingBar.setVisibility(View.GONE);
    }

    private void showLoading(boolean show) { if (loadingBar != null) loadingBar.setVisibility(show ? View.VISIBLE : View.GONE); }

    private View createIconBtn(Context ctx, String t, int i, View.OnClickListener l) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setGravity(Gravity.CENTER);
        ll.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1.0f));
        ll.setOnClickListener(l);

        ImageView iv = new ImageView(ctx);
        iv.setImageResource(i);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dpToPx(ctx, 24), dpToPx(ctx, 24)));
        iv.setColorFilter(Color.DKGRAY);
        TextView tv = new TextView(ctx);
        tv.setText(t);
        tv.setTextSize(12);
        tv.setTextColor(Color.DKGRAY);
        tv.setGravity(Gravity.CENTER);

        ll.addView(iv);
        ll.addView(tv);
        return ll;
    }

    private ImageView createIconView(Context ctx, int r, int s) { ImageView iv = new ImageView(ctx);
        iv.setImageResource(r); iv.setLayoutParams(new LinearLayout.LayoutParams(dpToPx(ctx,s), dpToPx(ctx,s))); return iv; }
    private int dpToPx(Context c, float dp) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, c.getResources().getDisplayMetrics()); }
    private String colorToHex(int c) { return String.format("#%06X", (0xFFFFFF & c)); }

    private void toggleMenus() { if (bottomMenu == null) return;
        if (bottomMenu.getVisibility() == View.VISIBLE) hideMenus(); else { bottomMenu.setVisibility(View.VISIBLE); topBar.setVisibility(View.VISIBLE); } }
    private void hideMenus() { if(bottomMenu!=null) bottomMenu.setVisibility(View.GONE);
        if(topBar!=null) topBar.setVisibility(View.GONE); if(ttsPanel!=null) ttsPanel.setVisibility(View.GONE); if(sideMenu!=null) sideMenu.setVisibility(View.GONE); }
    private void hideSideMenu() { sideMenu.setVisibility(View.GONE); }
    private void showSideMenu() { sideMenu.setVisibility(View.VISIBLE); }
    private void showTTSPanel() { if(!ttsInitialized) initTTS(getActivity()); ttsPanel.setVisibility(View.VISIBLE); updateTTSVoiceText();
        if(!isAutoReading) startTTS(); }

    private GradientDrawable getTopRoundedBg(int color, int radiusDp) { GradientDrawable gd = new GradientDrawable();
        gd.setColor(color); float r = dpToPx(mContext, radiusDp); gd.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0}); return gd; }
    private GradientDrawable getRoundedBg(int color, int radiusDp) { GradientDrawable gd = new GradientDrawable(); gd.setColor(color); gd.setCornerRadius(dpToPx(mContext, radiusDp));
        return gd; }
    private GradientDrawable getRoundedBorderBg(int color, int radiusDp, int borderColor) { GradientDrawable gd = new GradientDrawable();
        gd.setColor(color); gd.setCornerRadius(dpToPx(mContext, radiusDp)); gd.setStroke(dpToPx(mContext, 2.5f), borderColor); return gd; }
    private void hideInputMethod(Activity act) { try { View view = act.getCurrentFocus();
        if (view != null) { InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE); imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        } } catch (Exception e) {} }

    private void saveSettings() {
        try {
            JSONObject json = new JSONObject();
            json.put("fontSize", fontSize);
            json.put("bgColor", bgColor);
            json.put("bgImage", bgImagePath);
            json.put("ttsSpeed", (double)ttsSpeed);
            json.put("ttsVoice", ttsVoice);
            json.put("autoResume", autoResume);
            json.put("scrollSpeed", scrollSpeed);
            FileWriter fw = new FileWriter(new File(mContext.getFilesDir(), settingsFileName));
            fw.write(json.toString());
            fw.close();
        } catch (Exception e) {}
    }

    private void loadSettings() {
        try {
            File f = new File(mContext.getFilesDir(), settingsFileName);
            if (f.exists()) {
                BufferedReader br = new BufferedReader(new FileReader(f));
                JSONObject json = new JSONObject(br.readLine());
                br.close();
                fontSize = json.optInt("fontSize", 24);
                bgColor = json.optInt("bgColor", 0xFFF4ECD8);
                bgImagePath = json.optString("bgImage", "");
                ttsSpeed = (float)json.optDouble("ttsSpeed", 1.0);
                ttsVoice = json.optString("ttsVoice", "");
                autoResume = json.optBoolean("autoResume", true);
                scrollSpeed = json.optInt("scrollSpeed", 5);
                isPageAutoScroll = (scrollSpeed > 0);
                if(bgColor==0xFF1A1A1A){ isNightMode=true; textColor=0xFF888888;
                }
            }
        } catch (Exception e) {}
    }
}