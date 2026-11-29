package com.github.catvod;

/**
 * Proxy（宿主侧最小占位，第 6 期 fix6）。
 *
 * 存在的唯一原因：FongMi 的 py 包 base/spider.py 第一行就是
 *     from com.github.catvod import Proxy
 * 没有这个类，py 脚本 import base 时在 import 这一行就失败，
 * 表现为 "ModuleNotFoundError: No module named 'base'"。
 *
 * 注意不要和 jar 里的 com.github.catvod.spider.Proxy 混淆：
 * jar 的 PyExternalSpider.detectProxyUrl 反射找的是 spider 包下的那个
 * （jar 自带，宿主不能放 com.github.catvod.spider.*，包名红线）。
 * 这里是宿主 catvod 包下的同名类，只给 py 的 import 用。
 *
 * 两个 getUrl 返回的都是 jar 的 PyExternalSpider.detectProxyUrl 兜底值
 * http://127.0.0.1:9978/proxy（JsExternalSpider.proxyBaseUrl 也是这个值）。
 * WebMonkey 里目前没有任何服务监听 9978——py 脚本调 proxyUrl() 拿到的
 * 地址现在是通的、但请求过去没人接。9978 代理服务是以后单独做的事，
 * 不是这轮的范围；py 脚本平时走直连，不走这个代理，不影响正常播。
 */
public class Proxy {

    public static String getUrl(boolean local) {
        return "http://127.0.0.1:9978/proxy";
    }

    public static String getUrl() {
        return getUrl(true);
    }
}
