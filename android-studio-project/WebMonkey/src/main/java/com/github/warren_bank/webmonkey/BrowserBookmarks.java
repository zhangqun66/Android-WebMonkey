package com.github.warren_bank.webmonkey;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 浏览器收藏（书签）：存在 SharedPreferences "browser_bookmarks" 里，
 * 一条就是 {title, url, time}。不用数据库，够用。
 * 菜单“收藏当前页”往里加，“收藏管理”打开 BrowserBookmarkActivity。
 */
public final class BrowserBookmarks {
    private BrowserBookmarks() {}

    private static final String PREFS = "browser_bookmarks";
    private static final String KEY_LIST = "list";

    public static final class Bookmark {
        public final String title;
        public final String url;
        public final long time;
        public Bookmark(String title, String url, long time) {
            this.title = title;
            this.url = url;
            this.time = time;
        }
    }

    public static List<Bookmark> load(Context ctx) {
        List<Bookmark> out = new ArrayList<Bookmark>();
        try {
            String s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LIST, null);
            if (s == null || s.length() == 0) return out;
            JSONArray a = new JSONArray(s);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                String url = o.optString("url", "");
                if (url.length() == 0) continue;
                out.add(new Bookmark(o.optString("title", url), url, o.optLong("time", 0)));
            }
        } catch (Throwable ignored) {}
        return out;
    }

    public static void save(Context ctx, List<Bookmark> list) {
        try {
            JSONArray a = new JSONArray();
            for (Bookmark b : list) {
                JSONObject o = new JSONObject();
                o.put("title", b.title);
                o.put("url", b.url);
                o.put("time", b.time);
                a.put(o);
            }
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_LIST, a.toString()).apply();
        } catch (Throwable ignored) {}
    }

    /** 已收藏过返回 false（不重复加）。 */
    public static boolean add(Context ctx, String title, String url) {
        if (url == null || url.length() == 0) return false;
        List<Bookmark> list = load(ctx);
        for (Bookmark b : list) if (b.url.equals(url)) return false;
        if (title == null || title.length() == 0) title = url;
        list.add(0, new Bookmark(title, url, System.currentTimeMillis()));
        save(ctx, list);
        return true;
    }

    public static void remove(Context ctx, String url) {
        if (url == null) return;
        List<Bookmark> list = load(ctx);
        boolean changed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).url.equals(url)) { list.remove(i); changed = true; }
        }
        if (changed) save(ctx, list);
    }

    public static boolean exists(Context ctx, String url) {
        if (url == null) return false;
        for (Bookmark b : load(ctx)) if (b.url.equals(url)) return true;
        return false;
    }

    /** 按原网址找到并替换（标题和网址都能改）。 */
    public static void update(Context ctx, String oldUrl, String newTitle, String newUrl) {
        if (oldUrl == null) return;
        if (newUrl == null || newUrl.length() == 0) return;
        if (newTitle == null || newTitle.length() == 0) newTitle = newUrl;
        List<Bookmark> list = load(ctx);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).url.equals(oldUrl)) {
                list.set(i, new Bookmark(newTitle, newUrl, list.get(i).time));
                break;
            }
        }
        save(ctx, list);
    }
}
