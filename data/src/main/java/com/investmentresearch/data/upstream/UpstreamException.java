package com.investmentresearch.data.upstream;

/**
 * 上游请求失败。只携带状态码与 URL：请求头与令牌绝不进入异常信息，避免日志泄露。
 */
public class UpstreamException extends RuntimeException {
    private final int status;
    private final String url;

    public UpstreamException(int status, String url) {
        this(status, url, null, null);
    }

    public UpstreamException(int status, String url, Throwable cause) {
        this(status, url, cause, null);
    }

    /** 主机不在允许列表，或协议不是 http/https。 */
    public static UpstreamException rejected(String url) {
        return new UpstreamException(0, url, null, "不允许的上游主机");
    }

    /** 响应体超过上限，避免一条新闻或跳转把内存打满。 */
    public static UpstreamException tooLarge(String url) {
        return new UpstreamException(0, url, null, "响应超过上限");
    }

    private UpstreamException(int status, String url, Throwable cause, String reason) {
        super(describe(status, url, reason), cause);
        this.status = status;
        this.url = url;
    }

    /** HTTP 状态码；网络层失败（无响应）为 0。 */
    public int status() {
        return status;
    }

    public String url() {
        return url;
    }

    private static String describe(int status, String url, String reason) {
        // 查询串里可能有令牌，消息只保留到路径
        String safeUrl = url == null ? "" : url.split("\\?", 2)[0];
        if (reason != null) {
            return reason + "：" + safeUrl;
        }
        return status > 0
                ? "上游请求失败：HTTP " + status + " " + safeUrl
                : "上游请求失败：" + safeUrl;
    }
}
