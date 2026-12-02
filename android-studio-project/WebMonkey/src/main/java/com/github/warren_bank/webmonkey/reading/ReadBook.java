package com.github.warren_bank.webmonkey.reading;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * ReadBook / ReadChapter：轻量阅读模块的书和章节模型，Serializable 方便
 * 在 Activity 之间用 Intent 传。章节内容不随书一起传，读的时候现取。
 *
 * fix48 第二阶段第一批补的字段（GAPS.md §4 A2/A3/A20/A30/A4/A24/A26/A27）：
 *   ReadBook：kind / lastChapter / updateTime / wordCount / downloadUrls
 *     / totalChapterNum / latestChapterTitle / lastCheckCount / lastCheckTime
 *     （downloadUrls 是文件型源 type==3 用；其余由详情/目录流程回写）
 *   ReadBook.tocHtml / infoHtml：运行时缓存，不进 toJson（持久化会撑大存储），
 *     详情页即目录页 / 搜索直通详情页时复用响应体，避免重复请求。
 *   ReadChapter：isVolume / isVip / isPay / updateTime / wordCount / tag / index
 *     （isVolume 的卷标题行保留；updateTime 在 Legado 里拆字数进 wordCount、
 *     余文进 tag，这里先存原始值，拆分逻辑由目录流程批次做）
 * 章节参与序列化：ReadBook.toJson() 的 chapters 数组，以及
 * ReadStore.saveChapters() 的章节文件，所以新字段一并进了
 * ReadChapter.toJson()/fromJson()。老数据缺这些字段时给默认值，不抛错。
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

    // ---- fix48 第一批新增字段 ----
    public String kind = "";
    public String lastChapter = "";
    public String updateTime = "";
    public String wordCount = "";
    /** 文件型源（bookSourceType==3）的下载地址，普通源为空。 */
    public String downloadUrls = "";
    public int totalChapterNum = 0;
    public String latestChapterTitle = "";
    public int lastCheckCount = 0;
    public long lastCheckTime = 0;
    /**
     * 运行时缓存，不持久化（transient 语义）：tocHtml 是目录页响应体
     * （详情页即目录页时 detail() 存下，toc() 优先用它解析，不重抓）；
     * infoHtml 是详情页响应体（搜索直通详情页时带上，detail() 优先用它解析）。
     * toJson() 刻意不写这两个字段；fromJson() 读到也接受（兼容别处写出的旧数据）。
     */
    public transient String tocHtml;
    public transient String infoHtml;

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
            o.put("kind", kind);
            o.put("lastChapter", lastChapter);
            o.put("updateTime", updateTime);
            o.put("wordCount", wordCount);
            o.put("downloadUrls", downloadUrls);
            o.put("totalChapterNum", totalChapterNum);
            o.put("latestChapterTitle", latestChapterTitle);
            o.put("lastCheckCount", lastCheckCount);
            o.put("lastCheckTime", lastCheckTime);
            // tocHtml / infoHtml 刻意不写：运行时缓存，不持久化。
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
        b.kind = o.optString("kind", "");
        b.lastChapter = o.optString("lastChapter", "");
        b.updateTime = o.optString("updateTime", "");
        b.wordCount = o.optString("wordCount", "");
        b.downloadUrls = o.optString("downloadUrls", "");
        b.totalChapterNum = o.optInt("totalChapterNum", 0);
        b.latestChapterTitle = o.optString("latestChapterTitle", "");
        b.lastCheckCount = o.optInt("lastCheckCount", 0);
        b.lastCheckTime = o.optLong("lastCheckTime", 0);
        // tocHtml / infoHtml 不由 toJson 写出；这里只为兼容别处可能写出的旧数据。
        if (o.has("tocHtml")) b.tocHtml = o.optString("tocHtml", null);
        if (o.has("infoHtml")) b.infoHtml = o.optString("infoHtml", null);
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

        // ---- fix48 第一批新增字段 ----
        /** 是否卷标题行（无正文链接时 url 由“标题 + index”合成，见 GAPS.md §4 A26）。 */
        public boolean isVolume = false;
        public boolean isVip = false;
        public boolean isPay = false;
        /** 章节更新时间原始值（Legado 里拆字数进 wordCount、余文进 tag，拆分由目录流程批次做）。 */
        public String updateTime = "";
        public String wordCount = "";
        /** 更新时间或其他章节附加信息（Legado 的 tag 语义）。 */
        public String tag = "";
        /** 章节序号（归一化后的顺序，倒序规则处理后按最终顺序编）。 */
        public int index = 0;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("name", name);
                o.put("url", url);
                o.put("isVolume", isVolume);
                o.put("isVip", isVip);
                o.put("isPay", isPay);
                o.put("updateTime", updateTime);
                o.put("wordCount", wordCount);
                o.put("tag", tag);
                o.put("index", index);
            } catch (Throwable ignored) {
            }
            return o;
        }

        public static ReadChapter fromJson(JSONObject o) {
            ReadChapter c = new ReadChapter();
            if (o == null) return c;
            c.name = o.optString("name", "");
            c.url = o.optString("url", "");
            c.isVolume = o.optBoolean("isVolume", false);
            c.isVip = o.optBoolean("isVip", false);
            c.isPay = o.optBoolean("isPay", false);
            c.updateTime = o.optString("updateTime", "");
            c.wordCount = o.optString("wordCount", "");
            c.tag = o.optString("tag", "");
            c.index = o.optInt("index", 0);
            return c;
        }
    }
}
