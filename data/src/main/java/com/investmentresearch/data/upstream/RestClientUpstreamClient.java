package com.investmentresearch.data.upstream;

import com.investmentresearch.core.datasource.DataSourceCatalog;
import com.investmentresearch.core.datasource.DataSourceSpec;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.locks.LockSupport;
import java.util.zip.GZIPInputStream;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.StreamUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * RestClient + JDK HttpClient 实现：直连、60s 超时、最多两次尝试（IOException 与 5xx 重试，4xx 不重试），
 * 全局最多 4 个并发请求。信号量只包住单次尝试，退避前已释放，重试路径不会自锁。
 */
public class RestClientUpstreamClient implements UpstreamClient {
    static final int MAX_ATTEMPTS = 2;
    static final int MAX_CONCURRENT = 4;
    static final Duration TIMEOUT = Duration.ofSeconds(60);
    static final long RETRY_DELAY_MS = 500;
    static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
                    + " (KHTML, like Gecko) Chrome/126.0 Safari/537.36";

    private static final Semaphore PERMITS = new Semaphore(MAX_CONCURRENT);

    private final RestClient restClient;
    private final DataSourcePolicy policy;
    private final Duration minInterval;
    private final ConcurrentHashMap<String, Long> nextByHost = new ConcurrentHashMap<>();

    /** 测试与录制回放使用：不关源、不等待。生产 Bean 才带上策略和间隔。 */
    public RestClientUpstreamClient() {
        this(DataSourcePolicy.allowAll(), Duration.ZERO);
    }

    public RestClientUpstreamClient(DataSourcePolicy policy, Duration minInterval) {
        this.policy = policy == null ? DataSourcePolicy.allowAll() : policy;
        this.minInterval = minInterval == null || minInterval.isNegative() ? Duration.ZERO : minInterval;
        HttpClient httpClient =
                HttpClient.newBuilder()
                        .connectTimeout(TIMEOUT)
                        // 不走系统代理：本机 http.proxyHost 会拦掉东财接口
                        .proxy(ProxySelector.of(null))
                        .followRedirects(HttpClient.Redirect.NORMAL)
                        .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(TIMEOUT);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public String get(String url, Map<String, String> headers) {
        return get(url, StandardCharsets.UTF_8, headers);
    }

    @Override
    public String get(String url, Charset charset, Map<String, String> headers) {
        return send("GET", url, headers, null, charset);
    }

    @Override
    public String post(String url, Map<String, String> headers, String body) {
        return send("POST", url, headers, body, StandardCharsets.UTF_8);
    }

    private String send(
            String method, String url, Map<String, String> headers, String body, Charset charset) {
        guard(url);
        pace(url);
        for (int attempt = 1; ; attempt++) {
            RawResponse response;
            try {
                response = attempt(method, url, headers, body);
            } catch (RestClientException e) {
                if (attempt < MAX_ATTEMPTS) {
                    sleepBeforeRetry(url);
                    continue;
                }
                throw new UpstreamException(0, url, e);
            }
            if (response.status() >= 200 && response.status() < 300) {
                return new String(response.body(), charset);
            }
            if (response.status() < 500 || attempt >= MAX_ATTEMPTS) {
                throw new UpstreamException(response.status(), url);
            }
            sleepBeforeRetry(url);
        }
    }

    /** 单次尝试；信号量在返回或抛错前释放。 */
    private RawResponse attempt(
            String method, String url, Map<String, String> headers, String body) {
        try {
            PERMITS.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UpstreamException(0, url, e);
        }
        try {
            Map<String, String> safeHeaders = headers == null ? Map.of() : headers;
            URI uri;
            try {
                uri = URI.create(url);
            } catch (IllegalArgumentException e) {
                throw new UpstreamException(0, url, e);
            }
            RestClient.RequestBodySpec request =
                    restClient
                            .method(HttpMethod.valueOf(method))
                            // URI 重载不再二次编码；字符串重载会把 %28 变成 %2528
                            .uri(uri)
                            .headers(
                                    h -> {
                                        h.set("User-Agent", USER_AGENT);
                                        safeHeaders.forEach(h::set);
                                    });
            if (body != null) {
                request.body(body);
            }
            return request.exchange(
                    (sent, response) -> {
                        byte[] raw =
                                response.getBody() == null
                                        ? new byte[0]
                                        : StreamUtils.copyToByteArray(response.getBody());
                        // 东财等接口会无视请求头直接 gzip，不抬头就按 UTF-8 解出乱码（CTRL-CHAR 31）
                        return new RawResponse(
                                response.getStatusCode().value(),
                                gunzipIfNeeded(
                                        raw, response.getHeaders().getFirst("Content-Encoding")));
                    });
        } finally {
            PERMITS.release();
        }
    }

    private static byte[] gunzipIfNeeded(byte[] body, String contentEncoding) throws IOException {
        if (body.length == 0
                || contentEncoding == null
                || !contentEncoding.toLowerCase(Locale.ROOT).contains("gzip")) {
            return body;
        }
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(body))) {
            return in.readAllBytes();
        }
    }

    private void guard(String url) {
        DataSourceCatalog.matchUrl(url)
                .filter(spec -> policy.blocks(spec.id()))
                .ifPresent(
                        spec -> {
                            throw new SourceDisabledException(spec.id());
                        });
    }

    /**
     * 同一主机两次请求至少隔开配置的间隔；注册表里写了更大间隔的源（如乐咕）再抬高。
     * 间隔为 0 时直接返回，录制回放不会被拖慢。
     */
    private void pace(String url) {
        if (minInterval.isZero()) {
            return;
        }
        Duration wait = minInterval;
        Optional<DataSourceSpec> spec = DataSourceCatalog.matchUrl(url);
        if (spec.isPresent() && spec.get().minIntervalMs() > wait.toMillis()) {
            wait = Duration.ofMillis(spec.get().minIntervalMs());
        }
        String host = hostOf(url);
        long intervalNs = wait.toNanos();
        while (true) {
            long now = System.nanoTime();
            Long scheduled = nextByHost.get(host);
            if (scheduled == null) {
                if (nextByHost.putIfAbsent(host, now + intervalNs) == null) {
                    return;
                }
                continue;
            }
            if (now >= scheduled && nextByHost.replace(host, scheduled, now + intervalNs)) {
                return;
            }
            if (now < scheduled) {
                LockSupport.parkNanos(scheduled - now);
                if (Thread.interrupted()) {
                    throw new UpstreamException(0, url, new InterruptedException("请求间隔被中断"));
                }
            }
        }
    }

    private static String hostOf(String url) {
        try {
            String host = URI.create(url).getHost();
            if (host != null && !host.isBlank()) {
                return host.toLowerCase(Locale.ROOT);
            }
        } catch (IllegalArgumentException ignored) {
            // 非法 URL 仍按整串排队，真正的请求稍后会失败
        }
        return url == null ? "" : url;
    }

    private static void sleepBeforeRetry(String url) {
        try {
            Thread.sleep(RETRY_DELAY_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UpstreamException(0, url, e);
        }
    }

    private record RawResponse(int status, byte[] body) {}
}
