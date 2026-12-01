package com.github.warren_bank.webmonkey.reading;

import android.content.Context;
import android.content.Intent;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * ReadBookHolder：页面之间传书的内存缓存。
 *
 * 原来是把整个 ReadBook（带全部章节）用 Intent 的 Serializable 传，
 * 本地 TXT 一本书几百上千章，序列化后很容易超过 Binder 1MB 上限，
 * 点一下就 TransactionTooLarge 闪退。现在 Intent 里只传 bookUrl
 * （字符串），书本身放这里，目标页按 bookUrl 取；缓存没了（比如
 * 进程被杀后恢复）就按 bookUrl 去书架里找，再找不到才读 Intent
 * 里那份小的备份（在线书章节为空，不会超限）。
 */
public class ReadBookHolder {
    private static final Map<String, ReadBook> CACHE = new HashMap<String, ReadBook>();

    public static void put(ReadBook book) {
        if (book == null || book.bookUrl == null) return;
        synchronized (CACHE) {
            CACHE.put(book.bookUrl, book);
        }
        SpiderLog.log("native reading holder put book=" + book.name + " chapters=" + (book.chapters == null ? 0 : book.chapters.size()));
    }

    public static ReadBook get(String bookUrl) {
        if (bookUrl == null) return null;
        synchronized (CACHE) {
            return CACHE.get(bookUrl);
        }
    }

    /** 发 Intent：只传 bookUrl + 章节下标，不传整本书。 */
    public static void putIntent(Intent in, ReadBook book, int chapter) {
        put(book);
        if (book != null) in.putExtra("bookUrl", book.bookUrl);
        in.putExtra("chapter", chapter);
    }

    /** 收 Intent：先取缓存，缓存没了就去书架找，最后才读 Intent 备份。 */
    public static ReadBook fromIntent(Context ctx, Intent in) {
        if (in == null) return null;
        String bookUrl = in.getStringExtra("bookUrl");
        if (bookUrl != null && bookUrl.length() > 0) {
            ReadBook b = get(bookUrl);
            if (b != null) return b;
            try {
                List<ReadBook> shelf = ReadStore.loadShelf(ctx);
                for (int i = 0; i < shelf.size(); i++) {
                    if (bookUrl.equals(shelf.get(i).bookUrl)) return shelf.get(i);
                }
            } catch (Throwable t) {
                SpiderLog.log("native reading holder shelf lookup fail bookUrl=" + bookUrl + " err=" + t);
            }
        }
        // 兼容旧版 Intent：整本书直接塞在 "book" 里（在线书章节为空才安全）
        try {
            Object o = in.getSerializableExtra("book");
            if (o instanceof ReadBook) return (ReadBook) o;
        } catch (Throwable t) {
            SpiderLog.log("native reading holder intent book fail err=" + t);
        }
        return null;
    }
}
