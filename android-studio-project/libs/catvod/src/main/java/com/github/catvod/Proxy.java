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
 *
 * 第 11 期 fix25-9978：SpiderProxyServer 起了真正的本地代理服务后，
 * 会调 set(port) 把实际绑上的端口写进来（原版就是这么做的：
 * Server.start 扫 9978..9998，绑上哪个就 Proxy.set(哪个）；
 * catvod Proxy.java 本来就有 set/getPort，这里只是补上宿主这份的）。
 * 服务还没起之前默认 9978，和以前的行为一致。
 */
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;

public class Proxy {

    private static int port = 9978;

    public static void set(int port) {
        Proxy.port = port;
    }

    public static int getPort() {
        return port;
    }

    public static String getUrl(boolean local) {
        return "http://" + (local ? "127.0.0.1" : getLanIp()) + ":" + port + "/proxy";
    }

    public static String getUrl() {
        return getUrl(true);
    }

    /** 原版 Util.getIp() 的最小版：第一块非回环 IPv4 网卡地址，拿不到就回 127.0.0.1。 */
    private static String getLanIp() {
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "127.0.0.1";
    }
}
