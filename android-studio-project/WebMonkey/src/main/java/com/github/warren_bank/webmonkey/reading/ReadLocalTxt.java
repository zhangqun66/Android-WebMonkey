package com.github.warren_bank.webmonkey.reading;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ReadLocalTxt：本地 TXT 分章。先按标题切（第X章/回/节/篇/卷/集/话、卷X、Chapter X、
 * 序章/楔子/番外、数字序号等），找不到标题或某章太长时按字数自动切，保证目录里
 * 不只有孤零零的一章。正文存在 getFilesDir()/reading/&lt;时间戳&gt;.txt，章节只记起止偏移，
 * 读的时候按偏移现取，不把全文塞进 SharedPreferences。
 */
public class ReadLocalTxt {
    // 标题行：行首是章节标题，且整行不太长（正文行再长也不认，避免误切）。
    // 覆盖：第一章/第1章/第001章、第X回/节/篇/卷/集/话、卷一、Chapter 1、
    // 序章/楔子/引子/前言/后记/番外/尾声、【第一章】、1、xxx / 001. xxx
    private static final Pattern TITLE = Pattern.compile(
            "(?m)^[ \\t\\u3000]*(?:【|〖|「|『|\\[|\\()?\\s*(第[0-9一二三四五六七八九十百千零两〇]+[章回节篇卷集话部]|第[0-9一二三四五六七八九十百千零两〇]+章|卷[0-9一二三四五六七八九十百千零两〇]+|Chapter\\s+\\d+|CHAPTER\\s+\\d+|序章|楔子|引子|前言|后记|番外(?:篇|话|章|\\s+\\S+)?|尾声|\\d+[、\\.．:：]\\s*[^\\n]{1,30})[^\\n]{0,40}$");
    private static final int AUTO_CHAPTER_CHARS = 5000;
    private static final int MAX_CHAPTER_CHARS = 30000;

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
        book.chapters = splitChapters(fileName, text);
        com.github.warren_bank.webmonkey.spider.SpiderLog.log("native reading txt import book=" + book.name + " chars=" + text.length() + " chapters=" + book.chapters.size());
        return book;
    }

    /** 已在书架里的旧书重新分章：不用删了重导，直接读存着的文件按新规则重切目录。 */
    public static java.util.List<ReadBook.ReadChapter> resplit(Context ctx, ReadBook book) throws Exception {
        if (book == null || book.bookUrl == null || !book.bookUrl.startsWith("local:")) return null;
        String fileName = book.bookUrl.substring("local:".length());
        int hash = fileName.indexOf('#');
        if (hash >= 0) fileName = fileName.substring(0, hash);
        File f = new File(new File(ctx.getFilesDir(), "reading"), fileName);
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            String text = new String(out.toByteArray(), "UTF-8");
            java.util.List<ReadBook.ReadChapter> chapters = splitChapters(fileName, text);
            com.github.warren_bank.webmonkey.spider.SpiderLog.log("native reading txt resplit book=" + book.name + " chars=" + text.length() + " chapters=" + chapters.size());
            return chapters;
        } finally {
            in.close();
        }
    }

    /** 按标题切，找不到标题或某章太长时按字数自动切。只算章节，不写文件。 */
    public static java.util.List<ReadBook.ReadChapter> splitChapters(String fileName, String text) {
        java.util.List<ReadBook.ReadChapter> out = new java.util.ArrayList<ReadBook.ReadChapter>();
        Matcher m = TITLE.matcher(text);
        java.util.List<int[]> segs = new java.util.ArrayList<int[]>();
        java.util.List<String> names = new java.util.ArrayList<String>();
        int lastStart = 0;
        String lastTitle = "正文";
        int count = 0;
        while (m.find()) {
            int start = m.start();
            String title = m.group(0).trim();
            // 标题行太长基本是正文，跳过（正则已限长，这里再卡一道）
            if (title.length() > 60) continue;
            if (count == 0 && start > 0) {
                segs.add(new int[]{0, start});
                names.add("引子");
            } else if (count > 0) {
                segs.add(new int[]{lastStart, start});
                names.add(lastTitle.trim());
            }
            lastStart = start;
            lastTitle = title;
            count++;
        }
        if (count > 0) {
            segs.add(new int[]{lastStart, text.length()});
            names.add(lastTitle.trim());
        }
        if (segs.isEmpty()) {
            // 一行标题都没找到：整本按字数自动分章，目录不再只有一章
            segs = autoSplit(text, 0, text.length());
            names = new java.util.ArrayList<String>();
            for (int i = 0; i < segs.size(); i++) names.add("第" + (i + 1) + "章");
            com.github.warren_bank.webmonkey.spider.SpiderLog.log("native reading txt auto chapters chapters=" + segs.size());
        } else {
            // 标题找到了，但某章超长（比如只有两三个标题）：把超长章再按字数切开
            java.util.List<int[]> expanded = new java.util.ArrayList<int[]>();
            java.util.List<String> expandedNames = new java.util.ArrayList<String>();
            for (int i = 0; i < segs.size(); i++) {
                int[] seg = segs.get(i);
                if (seg[1] - seg[0] > MAX_CHAPTER_CHARS) {
                    java.util.List<int[]> parts = autoSplit(text, seg[0], seg[1]);
                    for (int j = 0; j < parts.size(); j++) {
                        expanded.add(parts.get(j));
                        expandedNames.add(j == 0 ? names.get(i) : names.get(i) + "（" + (j + 1) + "）");
                    }
                } else {
                    expanded.add(seg);
                    expandedNames.add(names.get(i));
                }
            }
            segs = expanded;
            names = expandedNames;
        }
        for (int i = 0; i < segs.size(); i++) {
            ReadBook.ReadChapter c = new ReadBook.ReadChapter();
            c.name = names.get(i);
            c.url = "local:" + fileName + "#" + segs.get(i)[0] + "-" + segs.get(i)[1];
            out.add(c);
        }
        return out;
    }

    /** 在 [from, to) 里按大约 AUTO_CHAPTER_CHARS 字一切，尽量切在换行处不断句。 */
    private static java.util.List<int[]> autoSplit(String text, int from, int to) {
        java.util.List<int[]> out = new java.util.ArrayList<int[]>();
        int start = from;
        while (to - start > AUTO_CHAPTER_CHARS) {
            int cut = start + AUTO_CHAPTER_CHARS;
            int nl = text.indexOf('\n', cut);
            // 换行在合理范围内就切在换行处，否则硬切
            if (nl > 0 && nl < cut + 2000 && nl < to) cut = nl + 1;
            if (cut <= start) cut = start + AUTO_CHAPTER_CHARS;
            if (cut >= to) break;
            out.add(new int[]{start, cut});
            start = cut;
        }
        if (start < to) out.add(new int[]{start, to});
        if (out.isEmpty()) out.add(new int[]{from, to});
        return out;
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
