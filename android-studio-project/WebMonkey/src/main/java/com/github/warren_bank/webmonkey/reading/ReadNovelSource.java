package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.content.Context;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import java.util.ArrayList;
import java.util.List;

/** NovelUiManager 的书源适配器：把已有的 ReadEngine / ReadStore / ReadLocalTxt
 *  接到 INovelSource 上。NovelUiManager 自己会把回调贴回主线程，所以这里直接在
 *  后台线程里抓目录/正文再回调，不用再包一层 Handler。
 *
 *  注意：阅读器有自己的收藏/历史/设置文件（novel_collect_legado_integrated.json
 *  等），和书架页的 ReadStore 是两套；星标收藏只写它自己的文件，不会同步到书架。 */
public class ReadNovelSource implements INovelSource {

    private final Context context;
    private final ReadBook book;
    private final ReadSource src;
    private List<ReadBook.ReadChapter> chapters = new ArrayList<ReadBook.ReadChapter>();

    public ReadNovelSource(Context context, ReadBook book, ReadSource src) {
        this.context = context;
        this.book = book;
        this.src = src;
    }

    /** 按书的来源地址找回书源；本地书或找不到时返回 null（本地书不需要书源）。 */
    public static ReadSource findSource(Context ctx, ReadBook book) {
        if (book == null || book.local) return null;
        try {
            List<ReadSource> all = ReadStore.loadSources(ctx);
            for (int i = 0; i < all.size(); i++) {
                ReadSource s = all.get(i);
                if (book.sourceUrl != null && book.sourceUrl.length() > 0 && book.sourceUrl.equals(s.url)) return s;
            }
            for (int i = 0; i < all.size(); i++) {
                ReadSource s = all.get(i);
                if (book.sourceName != null && book.sourceName.length() > 0 && book.sourceName.equals(s.name)) return s;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 在指定 Activity 里打开新版阅读器：关掉阅读器后只关阅读器，不再模拟返回键
     *  把详情页/书架页也一起退掉（原文件默认会多退一级）。 */
    public static void openReader(Activity act, ReadBook book, int chapter) {
        NovelUiManager.setGlobalBackHandler(new NovelUiManager.BackHandler() {
            @Override
            public boolean onBack() {
                return true;
            }
        });
        ReadSource src = findSource(act, book);
        NovelUiManager reader = new NovelUiManager(act, new ReadNovelSource(act, book, src), "legado_integrated");
        reader.openAt(book.bookUrl, book.name, book.coverUrl == null ? "" : book.coverUrl, chapter);
    }

    @Override
    public void getChapterList(String bookId, final Callback<List<Chapter>> cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    List<ReadBook.ReadChapter> list = loadChapters();
                    chapters = list;
                    List<Chapter> out = new ArrayList<Chapter>();
                    for (int i = 0; i < list.size(); i++) {
                        ReadBook.ReadChapter c = list.get(i);
                        out.add(new Chapter(c.url, c.name));
                    }
                    cb.onSuccess(out);
                } catch (Throwable t) {
                    SpiderLog.log("native reading novel toc fail book=" + book.name + " err=" + t);
                    cb.onError("拉取目录失败：" + t.getMessage());
                }
            }
        }).start();
    }

    @Override
    public String getBookAuthor() {
        return book != null && book.author != null ? book.author : "";
    }

    @Override
    public String getBookIntro() {
        return book != null && book.intro != null ? book.intro : "";
    }

    @Override
    public void refreshChapterList(String bookId, final Callback<List<Chapter>> cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    List<ReadBook.ReadChapter> list = loadChaptersFresh();
                    chapters = list;
                    book.chapters = list;
                    List<Chapter> out = new ArrayList<Chapter>();
                    for (int i = 0; i < list.size(); i++) {
                        ReadBook.ReadChapter c = list.get(i);
                        out.add(new Chapter(c.url, c.name));
                    }
                    cb.onSuccess(out);
                } catch (Throwable t) {
                    SpiderLog.log("native reading novel toc refresh fail book=" + book.name + " err=" + t);
                    cb.onError("刷新目录失败：" + t.getMessage());
                }
            }
        }).start();
    }

    /** 不走缓存重抓目录：本地书重新分章，网络书清掉目录缓存再重抓并保存。 */
    private List<ReadBook.ReadChapter> loadChaptersFresh() throws Exception {
        if (book.local) {
            return ReadLocalTxt.resplit(context, book);
        }
        if (src == null) throw new Exception("找不到书源");
        ReadStore.deleteChapters(context, book.bookUrl);
        List<ReadBook.ReadChapter> list = ReadEngine.toc(src, book);
        ReadStore.saveChapters(context, book, list);
        return list;
    }

    private List<ReadBook.ReadChapter> loadChapters() throws Exception {
        if (book.local) {
            if (book.chapters != null && !book.chapters.isEmpty()) return book.chapters;
            return ReadLocalTxt.resplit(context, book);
        }
        if (book.chapters != null && !book.chapters.isEmpty()) return book.chapters;
        List<ReadBook.ReadChapter> cached = ReadStore.loadChapters(context, book);
        if (cached != null && !cached.isEmpty()) return cached;
        if (src == null) throw new Exception("找不到书源");
        List<ReadBook.ReadChapter> list = ReadEngine.toc(src, book);
        ReadStore.saveChapters(context, book, list);
        return list;
    }

    @Override
    public void getChapterContent(String bookId, final String chapterId, final Callback<String> cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ReadBook.ReadChapter ch = null;
                    for (int i = 0; i < chapters.size(); i++) {
                        ReadBook.ReadChapter c = chapters.get(i);
                        if (chapterId != null && chapterId.equals(c.url)) {
                            ch = c;
                            break;
                        }
                    }
                    if (ch == null) {
                        ch = new ReadBook.ReadChapter();
                        ch.url = chapterId == null ? "" : chapterId;
                        ch.name = "";
                    }
                    String text;
                    if (book.local) {
                        text = ReadLocalTxt.readChapter(context, ch);
                    } else {
                        if (src == null) throw new Exception("找不到书源");
                        text = ReadEngine.content(src, ch);
                    }
                    cb.onSuccess(text == null ? "" : text);
                } catch (Throwable t) {
                    SpiderLog.log("native reading novel content fail book=" + book.name + " err=" + t);
                    cb.onError("拉取正文失败：" + t.getMessage());
                }
            }
        }).start();
    }
}
