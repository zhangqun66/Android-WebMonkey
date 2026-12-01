package com.github.warren_bank.webmonkey.reading;

import java.util.List;

/** 小说阅读器的书源接口（NovelUiManager 要的最小契约，原文件自带引用、但没给定义）。
 *  bookId / chapterId 都是书和章节的 url（本地书是 local:文件名#起-止）。 */
public interface INovelSource {

    class Chapter {
        public String id = "";
        public String title = "";

        public Chapter() {
        }

        public Chapter(String id, String title) {
            this.id = id == null ? "" : id;
            this.title = title == null ? "" : title;
        }

        /** 目录侧栏用 ArrayAdapter 显示章节：默认会调 toString()，
         *  没重写的话每行显示的是 INovelSource$Chapter@xxxx 而不是章节名。 */
        @Override
        public String toString() {
            return title == null ? "" : title;
        }
    }

    interface Callback<T> {
        void onSuccess(T data);

        void onError(String msg);
    }

    void getChapterList(String bookId, Callback<List<Chapter>> cb);

    void getChapterContent(String bookId, String chapterId, Callback<String> cb);

    /** 目录上部展示用：作者、简介（没有时返回空串）。 */
    String getBookAuthor();

    String getBookIntro();

    /** 强制重新拉目录（不走缓存）：本地书重新分章，网络书清掉目录缓存再重抓。 */
    void refreshChapterList(String bookId, Callback<List<Chapter>> cb);
}
