package com.github.warren_bank.webmonkey.reading;

import android.content.Context;
import android.content.SharedPreferences;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * ReadStore：轻量阅读模块的本地存取，全部放在 SharedPreferences "reading" 里，
 * 不建数据库、不引 Room，和 Spider 的 SharedPreferences 做法一致。
 *   sources   JSONArray 字符串，元素是 ReadSource.toJson()
 *   shelf     JSONArray 字符串，元素是 ReadBook.toJson()
 *   progress  JSONObject 字符串，key 是 bookUrl，value 是 {chapter, scrollY}
 */
public class ReadStore {
    private static final String PREFS = "reading";
    private static final String KEY_SOURCES = "sources";
    private static final String KEY_SHELF = "shelf";
    private static final String KEY_PROGRESS = "progress";
    private static final String KEY_FONT = "fontSizeSp";

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static List<ReadSource> loadSources(Context ctx) {
        List<ReadSource> out = new ArrayList<ReadSource>();
        try {
            JSONArray a = new JSONArray(prefs(ctx).getString(KEY_SOURCES, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) out.add(ReadSource.fromJson(o));
            }
            SpiderLog.log("native reading store loadSources count=" + out.size());
        } catch (Throwable t) {
            SpiderLog.log("native reading store loadSources fail err=" + t);
        }
        return out;
    }

    public static void saveSources(Context ctx, List<ReadSource> list) {
        try {
            JSONArray a = new JSONArray();
            for (int i = 0; i < list.size(); i++) a.put(list.get(i).toJson());
            prefs(ctx).edit().putString(KEY_SOURCES, a.toString()).apply();
            SpiderLog.log("native reading store saveSources count=" + list.size());
        } catch (Throwable t) {
            SpiderLog.log("native reading store saveSources fail err=" + t);
        }
    }

    public static void addSources(Context ctx, List<ReadSource> added) {
        List<ReadSource> cur = loadSources(ctx);
        for (int i = 0; i < added.size(); i++) {
            ReadSource s = added.get(i);
            boolean exists = false;
            for (int j = 0; j < cur.size(); j++) {
                if (cur.get(j).url.equals(s.url)) {
                    cur.set(j, s);
                    exists = true;
                    break;
                }
            }
            if (!exists) cur.add(s);
        }
        saveSources(ctx, cur);
    }

    public static List<ReadBook> loadShelf(Context ctx) {
        List<ReadBook> out = new ArrayList<ReadBook>();
        try {
            JSONArray a = new JSONArray(prefs(ctx).getString(KEY_SHELF, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) out.add(ReadBook.fromJson(o));
            }
            SpiderLog.log("native reading store loadShelf count=" + out.size());
        } catch (Throwable t) {
            SpiderLog.log("native reading store loadShelf fail err=" + t);
        }
        return out;
    }

    public static void saveShelf(Context ctx, List<ReadBook> list) {
        try {
            JSONArray a = new JSONArray();
            for (int i = 0; i < list.size(); i++) a.put(list.get(i).toJson());
            prefs(ctx).edit().putString(KEY_SHELF, a.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    public static boolean isOnShelf(Context ctx, String bookUrl) {
        List<ReadBook> shelf = loadShelf(ctx);
        for (int i = 0; i < shelf.size(); i++) {
            if (shelf.get(i).bookUrl.equals(bookUrl)) return true;
        }
        return false;
    }

    public static void addToShelf(Context ctx, ReadBook book) {
        List<ReadBook> shelf = loadShelf(ctx);
        for (int i = 0; i < shelf.size(); i++) {
            if (shelf.get(i).bookUrl.equals(book.bookUrl)) {
                shelf.set(i, book);
                saveShelf(ctx, shelf);
                return;
            }
        }
        shelf.add(0, book);
        saveShelf(ctx, shelf);
    }

    public static void removeFromShelf(Context ctx, String bookUrl) {
        List<ReadBook> shelf = loadShelf(ctx);
        for (int i = shelf.size() - 1; i >= 0; i--) {
            if (shelf.get(i).bookUrl.equals(bookUrl)) shelf.remove(i);
        }
        saveShelf(ctx, shelf);
    }

    public static int loadProgressChapter(Context ctx, String bookUrl) {
        try {
            JSONObject p = new JSONObject(prefs(ctx).getString(KEY_PROGRESS, "{}"));
            JSONObject one = p.optJSONObject(bookUrl);
            if (one != null) return one.optInt("chapter", 0);
        } catch (Throwable ignored) {
        }
        return 0;
    }

    public static void saveProgress(Context ctx, String bookUrl, int chapter) {
        try {
            JSONObject p = new JSONObject(prefs(ctx).getString(KEY_PROGRESS, "{}"));
            JSONObject one = new JSONObject();
            one.put("chapter", chapter);
            p.put(bookUrl, one);
            prefs(ctx).edit().putString(KEY_PROGRESS, p.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    public static float loadFontSizeSp(Context ctx) {
        return prefs(ctx).getFloat(KEY_FONT, 18f);
    }

    public static void saveFontSizeSp(Context ctx, float sp) {
        prefs(ctx).edit().putFloat(KEY_FONT, sp).apply();
    }
}
