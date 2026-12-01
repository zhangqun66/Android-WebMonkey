package com.github.warren_bank.webmonkey.reading;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * ReadBook / ReadChapter：轻量阅读模块的书和章节模型，Serializable 方便
 * 在 Activity 之间用 Intent 传。章节内容不随书一起传，读的时候现取。
 */
public class ReadBook implements Serializable {
    public String name = "";
    public String author = "";
    public String intro = "";
    public String bookUrl = "";
    public String coverUrl = "";
    public String sourceUrl = "";
    public String sourceName = "";
    public String tocUrl = "";
    /** local 表示本地 TXT 书，bookUrl 存的是本地文件名（getFilesDir/reading 下）。 */
    public boolean local = false;
    public List<ReadChapter> chapters = new ArrayList<ReadChapter>();

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("author", author);
            o.put("intro", intro);
            o.put("bookUrl", bookUrl);
            o.put("coverUrl", coverUrl);
            o.put("sourceUrl", sourceUrl);
            o.put("sourceName", sourceName);
            o.put("tocUrl", tocUrl);
            o.put("local", local);
            JSONArray a = new JSONArray();
            for (int i = 0; i < chapters.size(); i++) a.put(chapters.get(i).toJson());
            o.put("chapters", a);
        } catch (Throwable ignored) {
        }
        return o;
    }

    public static ReadBook fromJson(JSONObject o) {
        ReadBook b = new ReadBook();
        if (o == null) return b;
        b.name = o.optString("name", "");
        b.author = o.optString("author", "");
        b.intro = o.optString("intro", "");
        b.bookUrl = o.optString("bookUrl", "");
        b.coverUrl = o.optString("coverUrl", "");
        b.sourceUrl = o.optString("sourceUrl", "");
        b.sourceName = o.optString("sourceName", "");
        b.tocUrl = o.optString("tocUrl", "");
        b.local = o.optBoolean("local", false);
        JSONArray a = o.optJSONArray("chapters");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject c = a.optJSONObject(i);
                if (c != null) b.chapters.add(ReadChapter.fromJson(c));
            }
        }
        return b;
    }

    public static class ReadChapter implements Serializable {
        public String name = "";
        public String url = "";

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("name", name);
                o.put("url", url);
            } catch (Throwable ignored) {
            }
            return o;
        }

        public static ReadChapter fromJson(JSONObject o) {
            ReadChapter c = new ReadChapter();
            if (o == null) return c;
            c.name = o.optString("name", "");
            c.url = o.optString("url", "");
            return c;
        }
    }
}
