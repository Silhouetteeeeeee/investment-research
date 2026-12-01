package com.investmentresearch.data.upstream;

import java.util.List;
import java.util.Locale;

/** 出站取数只允许这些数据源域名。新闻页里的任意链接、以及跳转到别的主机，都不放行。 */
public final class UpstreamHosts {
    private static final List<String> SUFFIXES =
            List.of(
                    "eastmoney.com",
                    "sinajs.cn",
                    "sina.com.cn",
                    "sina.cn",
                    "gtimg.cn",
                    "10jqka.com.cn",
                    "baidubce.com",
                    "deepseek.com",
                    "cctv.com",
                    "cls.cn",
                    "legulegu.com");

    private UpstreamHosts() {}

    public static boolean allowed(String host) {
        if (host == null || host.isEmpty()) {
            return false;
        }
        String value = host.toLowerCase(Locale.ROOT);
        if (value.endsWith(".")) {
            value = value.substring(0, value.length() - 1);
        }
        for (String suffix : SUFFIXES) {
            if (value.equals(suffix) || value.endsWith("." + suffix)) {
                return true;
            }
        }
        return false;
    }

    public static boolean loopback(String host) {
        if (host == null) {
            return false;
        }
        String value = host.toLowerCase(Locale.ROOT);
        return value.equals("localhost") || value.equals("127.0.0.1") || value.equals("::1") || value.equals("[::1]");
    }
}
