package com.investmentresearch.data.upstream;

import com.investmentresearch.core.datasource.DataSourceCatalog;
import com.investmentresearch.core.datasource.DataSourceSpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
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
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * RestClient + JDK HttpClient 实现：直连、60s 超时、最多两次尝试（IOException 与 5xx 重试，4xx 不重试），
 * 全局最多 4 个并发请求。信号量只包住单次尝试，退避前已释放，重试路径不会自锁。
 *
 * <p>主机必须在 {@link UpstreamHosts} 里。不自动跟随跳转：每一跳都重新校验主机，避免允许的站点
 * 把请求转到任意地址。响应体（含 gzip 解压后）超过 {@link #MAX_BODY_BYTES} 即失败。
 */
public class RestClientUpstreamClient implements UpstreamClient {
    static final int MAX_ATTEMPTS = 2;
    static final int MAX_CONCURRENT = 4;
    static final int MAX_REDIRECTS = 3;
    /** 涨停池一页上万条，留到 16MB；再大就当异常响应丢掉。 */
    static final int MAX_BODY_BYTES = 16 * 1024 * 1024;
    static final Duration TIMEOUT = Duration.ofSeconds(60);
    static final long RETRY_DELAY_MS = 500;
    static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
                    + " (KHTML, like Gecko) Chrome/126.0 Safari/537.36";

    private static final Semaphore PERMITS = new Semaphore(MAX_CONCURRENT);

    private final RestClient restClient;
    private final boolean allowLoopback;
    private final DataSourcePolicy policy;
    private final Duration minInterval;
    private final ConcurrentHashMap<String, Long> nextByHost = new ConcurrentHashMap<>();

    /** 测试与录制回放使用：不关源、不等待。生产 Bean 才带上策略和间隔。 */
    public RestClientUpstreamClient() {
        this(false);
    }

    /** 测试把上游指到本机 WireMock 时用。生产装配走无参构造，不放行回环地址。 */
    public static RestClientUpstreamClient allowingLoopback() {
        return new RestClientUpstreamClient(true);
    }

    private RestClientUpstreamClient(boolean allowLoopback) {
        this(DataSourcePolicy.allowAll(), Duration.ZERO, allowLoopback);
    }

    public RestClientUpstreamClient(DataSourcePolicy policy, Duration minInterval) {
        this(policy, minInterval, false);
    }

    public RestClientUpstreamClient(DataSourcePolicy policy, Duration minInterval, boolean allowLoopback) {
        this.allowLoopback = allowLoopback;
        this.policy = policy == null ? DataSourcePolicy.allowAll() : policy;
        this.minInterval = minInterval == null || minInterval.isNegative() ? Duration.ZERO : minInterval;
        HttpClient httpClient =
                HttpClient.newBuilder()
                        .connectTimeout(TIMEOUT)
                        // 不走系统代理：本机 http.proxyHost 会拦掉东财接口
                        .proxy(ProxySelector.of(null))
                        // 跳转自己跟，每一跳都要重新过主机名单
                        .followRedirects(HttpClient.Redirect.NEVER)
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
        String currentMethod = method;
        String currentUrl = url;
        String currentBody = body;
        int redirects = 0;
        for (int attempt = 1; ; attempt++) {
            guard(currentUrl);
            pace(currentUrl);
            RawResponse response;
            try {
                response = attempt(currentMethod, currentUrl, headers, currentBody);
            } catch (UpstreamException error) {
                throw error;
            } catch (RestClientException error) {
                UpstreamException nested = findUpstream(error);
                if (nested != null) {
                    throw nested;
                }
                if (attempt < MAX_ATTEMPTS) {
                    sleepBeforeRetry(currentUrl);
                    continue;
                }
                throw new UpstreamException(0, currentUrl, error);
            }
            if (isRedirect(response.status())) {
                if (redirects >= MAX_REDIRECTS) {
                    throw new UpstreamException(response.status(), currentUrl);
                }
                URI next = nextUrl(currentUrl, response.location());
                ensureAllowed(next);
                // 301/302/303 按浏览器习惯改成 GET；307/308 保留方法和正文
                if (response.status() == 303
                        || ((response.status() == 301 || response.status() == 302)
                                && !"GET".equals(currentMethod)
                                && !"HEAD".equals(currentMethod))) {
                    currentMethod = "GET";
                    currentBody = null;
                }
                currentUrl = next.toString();
                redirects++;
                attempt = 0;
                continue;
            }
            if (response.status() >= 200 && response.status() < 300) {
                return new String(response.body(), charset);
            }
            if (response.status() < 500 || attempt >= MAX_ATTEMPTS) {
                throw new UpstreamException(response.status(), currentUrl);
            }
            sleepBeforeRetry(currentUrl);
        }
    }

    /** 单次尝试；信号量在返回或抛错前释放。 */
    private RawResponse attempt(
            String method, String url, Map<String, String> headers, String body) {
        URI uri = parse(url);
        ensureAllowed(uri);
        try {
            PERMITS.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UpstreamException(0, url, e);
        }
        try {
            Map<String, String> safeHeaders = headers == null ? Map.of() : headers;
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
                        byte[] raw = readAtMost(response.getBody(), url);
                        // 东财等接口会无视请求头直接 gzip，不抬头就按 UTF-8 解出乱码（CTRL-CHAR 31）
                        return new RawResponse(
                                response.getStatusCode().value(),
                                gunzipIfNeeded(
                                        raw, response.getHeaders().getFirst("Content-Encoding"), url),
                                response.getHeaders().getFirst("Location"));
                    });
        } finally {
            PERMITS.release();
        }
    }

    private void ensureAllowed(URI uri) {
        String rendered = uri == null ? "" : uri.toString();
        if (uri == null || uri.getScheme() == null || uri.getHost() == null || uri.getUserInfo() != null) {
            throw UpstreamException.rejected(rendered);
        }
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw UpstreamException.rejected(rendered);
        }
        String host = uri.getHost();
        if (allowLoopback && UpstreamHosts.loopback(host)) {
            return;
        }
        if (!UpstreamHosts.allowed(host)) {
            throw UpstreamException.rejected(rendered);
        }
    }

    private static URI parse(String url) {
        try {
            return URI.create(url);
        } catch (IllegalArgumentException error) {
            throw new UpstreamException(0, url, error);
        }
    }

    private static URI nextUrl(String current, String location) {
        if (location == null || location.isBlank()) {
            throw new UpstreamException(0, current);
        }
        try {
            return URI.create(current).resolve(location.strip());
        } catch (IllegalArgumentException error) {
            throw new UpstreamException(0, current, error);
        }
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static byte[] readAtMost(InputStream in, String url) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while ((read = in.read(buffer)) >= 0) {
            if (total > MAX_BODY_BYTES - read) {
                throw UpstreamException.tooLarge(url);
            }
            total += read;
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static byte[] gunzipIfNeeded(byte[] body, String contentEncoding, String url)
            throws IOException {
        if (body.length == 0
                || contentEncoding == null
                || !contentEncoding.toLowerCase(Locale.ROOT).contains("gzip")) {
            return body;
        }
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(body))) {
            return readAtMost(in, url);
        }
    }

    private static UpstreamException findUpstream(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof UpstreamException upstream) {
                return upstream;
            }
        }
        return null;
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

    private record RawResponse(int status, byte[] body, String location) {}
}
