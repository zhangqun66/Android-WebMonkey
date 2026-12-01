package com.github.warren_bank.webmonkey.reading;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ReadLocalTxt：本地 TXT 分章。按“第X章/回/节”标题切，找不到标题就整本当一章。
 * 正文存在 getFilesDir()/reading/&lt;时间戳&gt;.txt，章节只记起止偏移，
 * 读的时候按偏移现取，不把全文塞进 SharedPreferences。
 */
public class ReadLocalTxt {
    private static final Pattern TITLE = Pattern.compile(
            "(?m)^(\\s*(第[0-9一二三四五六七八九十百千零两]+[章回节篇卷]|Chapter\\s+\\d+|第\\d+章).*)$");

    public static ReadBook importText(Context ctx, String name, String text) throws Exception {
        if (text == null || text.trim().length() == 0) return null;
        File dir = new File(ctx.getFilesDir(), "reading");
        if (!dir.exists()) dir.mkdirs();
        String fileName = System.currentTimeMillis() + ".txt";
        File f = new File(dir, fileName);
        FileOutputStream os = new FileOutputStream(f);
        os.write(text.getBytes("UTF-8"));
        os.close();
        ReadBook book = new ReadBook();
        book.name = name == null || name.length() == 0 ? "本地小说" : name;
        book.bookUrl = "local:" + fileName;
        book.local = true;
        book.sourceName = "本地";
        Matcher m = TITLE.matcher(text);
        int lastStart = 0;
        String lastTitle = "正文";
        int count = 0;
        while (m.find()) {
            int start = m.start();
            if (count == 0 && start > 0) {
                // 标题前的引子单独成章
                ReadBook.ReadChapter c = new ReadBook.ReadChapter();
                c.name = "引子";
                c.url = "local:" + fileName + "#" + 0 + "-" + start;
                book.chapters.add(c);
            } else if (count > 0) {
                ReadBook.ReadChapter c = new ReadBook.ReadChapter();
                c.name = lastTitle.trim();
                c.url = "local:" + fileName + "#" + lastStart + "-" + start;
                book.chapters.add(c);
            }
            lastStart = start;
            lastTitle = m.group(1);
            count++;
        }
        if (count > 0) {
            ReadBook.ReadChapter c = new ReadBook.ReadChapter();
            c.name = lastTitle.trim();
            c.url = "local:" + fileName + "#" + lastStart + "-" + text.length();
            book.chapters.add(c);
        } else {
            ReadBook.ReadChapter c = new ReadBook.ReadChapter();
            c.name = "正文";
            c.url = "local:" + fileName + "#0-" + text.length();
            book.chapters.add(c);
        }
        return book;
    }

    /** 按章节 url 里 "#start-end" 取出该章正文。start/end 是字符偏移，
     *  用流式跳过 start 个字符再读本章，不再整本读进内存（大 TXT 换章
     *  会卡/爆内存）。 */
    public static String readChapter(Context ctx, ReadBook.ReadChapter chapter) throws Exception {
        String url = chapter.url;
        int hash = url.indexOf('#');
        String fileName = url.substring("local:".length(), hash < 0 ? url.length() : hash);
        File f = new File(new File(ctx.getFilesDir(), "reading"), fileName);
        java.io.InputStreamReader reader = new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8");
        try {
            if (hash < 0) {
                StringBuilder sb = new StringBuilder();
                char[] buf = new char[8192];
                int n;
                while ((n = reader.read(buf)) != -1) sb.append(buf, 0, n);
                return sb.toString();
            }
            String[] parts = url.substring(hash + 1).split("-");
            int start = Integer.parseInt(parts[0]);
            int end = Integer.parseInt(parts[1]);
            if (start < 0) start = 0;
            if (start >= end) return "";
            char[] skipBuf = new char[8192];
            int skipped = 0;
            while (skipped < start) {
                int want = Math.min(skipBuf.length, start - skipped);
                int n = reader.read(skipBuf, 0, want);
                if (n < 0) return "";
                skipped += n;
            }
            int wantChars = end - start;
            char[] buf = new char[wantChars];
            int read = 0;
            while (read < wantChars) {
                int n = reader.read(buf, read, wantChars - read);
                if (n < 0) break;
                read += n;
            }
            return new String(buf, 0, read).trim();
        } finally {
            reader.close();
        }
    }
}
