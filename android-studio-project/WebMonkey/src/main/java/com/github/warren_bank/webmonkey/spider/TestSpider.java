package com.github.warren_bank.webmonkey.spider;

import com.github.catvod.bean.Class;
import com.github.catvod.bean.Filter;
import com.github.catvod.bean.Result;
import com.github.catvod.crawler.Spider;

import android.content.Context;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 内置测试站：sojar jar 不在手机上时用的兜底，让第 1 期的验证链路
 * （读配置 → 实例化 spider → homeContent → 解析 class 数组 → 打日志）
 * 不依赖 jar 也能跑通。
 *
 * homeContent 返回的栏目照抄 sojar 里 CntvSpider 的前 5 个静态栏目，
 * 只是来源换成宿主内置；等 jar 就位后，验证走 jar 里的真 CntvSpider。
 *
 * 注意：它在宿主包 com.github.warren_bank.webmonkey.spider 下，不碰
 * com.github.catvod.spider.*（包名红线），不会和 jar 里的类冲突。
 */
public class TestSpider extends Spider {

    private static final String[][] COLUMNS = {
            {"今日说法", "TOPC1451464665008914"},
            {"新闻联播", "TOPC1451528971114112"},
            {"百家讲坛", "TOPC1451557052519584"},
            {"焦点访谈", "TOPC1451558976694518"},
            {"开讲啦", "TOPC1451464884159276"},
    };

    @Override
    public void init(Context context, String extend) throws Exception {
        // 不需要特殊初始化
    }

    @Override
    public String homeContent(boolean filter) throws Exception {
        List<Class> classes = new ArrayList<Class>();
        for (String[] column : COLUMNS) {
            classes.add(new Class(column[1], column[0]));
        }
        LinkedHashMap<String, List<Filter>> filters = new LinkedHashMap<String, List<Filter>>();
        return Result.get().classes(classes).filters(filters).string();
    }
}
