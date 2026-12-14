package com.investmentresearch.data.adapter.market;

import static org.assertj.core.api.Assertions.assertThat;

import com.investmentresearch.data.upstream.UpstreamClient;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CctvNewsSourceTest {
    @Test
    void follows_only_cctv_http_links() {
        String index =
                "<html><body><ul>"
                        + "<li>整期节目</li>"
                        + "<li><a href=\"https://evil.example/phish\">钓鱼</a></li>"
                        + "<li><a href=\"javascript:alert(1)\">脚本</a></li>"
                        + "<li><a href=\"https://tv.cctv.com/2026/10/30/VIDE.shtml\">联播</a></li>"
                        + "</ul></body></html>";
        String article =
                "<html><body><h3>标题</h3><div class=\"cnt_bd\">央视网消息(新闻联播)：正文。</div></body></html>";
        RecordingClient client =
                new RecordingClient(
                        url -> url.contains("/day/") ? index : article);

        List<Map<String, Object>> rows = new CctvNewsSource(client).rows("20261030");

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("title", "标题");
        assertThat(client.urls)
                .contains("https://tv.cctv.com/2026/10/30/VIDE.shtml")
                .doesNotContain("https://evil.example/phish")
                .noneMatch(url -> url.startsWith("javascript:"));
        assertThat(CctvNewsSource.cctvArticle("file:///tmp/x")).isFalse();
    }

    private static final class RecordingClient implements UpstreamClient {
        private final java.util.function.Function<String, String> pages;
        private final List<String> urls = new ArrayList<>();

        private RecordingClient(java.util.function.Function<String, String> pages) {
            this.pages = pages;
        }

        @Override
        public String get(String url, Map<String, String> headers) {
            urls.add(url);
            return pages.apply(url);
        }

        @Override
        public String get(String url, Charset charset, Map<String, String> headers) {
            return get(url, headers);
        }
    }
}
