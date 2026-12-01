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

    /** 按章节 url 里 "#start-end" 取出该章正文。 */
    public static String readChapter(Context ctx, ReadBook.ReadChapter chapter) throws Exception {
        String url = chapter.url;
        int hash = url.indexOf('#');
        String fileName = url.substring("local:".length(), hash < 0 ? url.length() : hash);
        File f = new File(new File(ctx.getFilesDir(), "reading"), fileName);
        byte[] data = new byte[(int) f.length()];
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        int read = 0;
        while (read < data.length) {
            int n = in.read(data, read, data.length - read);
            if (n < 0) break;
            read += n;
        }
        in.close();
        String text = new String(data, "UTF-8");
        if (hash < 0) return text;
        String[] parts = url.substring(hash + 1).split("-");
        int start = Integer.parseInt(parts[0]);
        int end = Integer.parseInt(parts[1]);
        if (start < 0) start = 0;
        if (end > text.length()) end = text.length();
        if (start >= end) return "";
        return text.substring(start, end).trim();
    }
}
