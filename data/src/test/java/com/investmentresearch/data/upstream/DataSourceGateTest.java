package com.investmentresearch.data.upstream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class DataSourceGateTest {
    @RegisterExtension
    static final WireMockExtension WIREMOCK =
            WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    @Test
    void disabled_source_is_not_requested() {
        UpstreamClient client =
                new RestClientUpstreamClient(DataSourcePolicy.parse("sina-quote, cls-news"), Duration.ZERO);

        assertThatThrownBy(() -> client.get("https://hq.sinajs.cn/list=sh000001", Map.of()))
                .isInstanceOf(SourceDisabledException.class)
                .hasMessage("数据源已关闭：sina-quote");
        assertThatThrownBy(() -> client.get("https://www.cls.cn/v1/roll/get_roll_list?rn=20", Map.of()))
                .isInstanceOf(SourceDisabledException.class)
                .hasMessageContaining("cls-news");
        WIREMOCK.verify(0, getRequestedFor(urlPathEqualTo("/")));
    }

    @Test
    void unknown_or_display_only_id_fails_fast() {
        assertThatThrownBy(() -> DataSourcePolicy.parse("not-a-source"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not-a-source");
        assertThatThrownBy(() -> DataSourcePolicy.parse("internal-memory"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("internal-memory");
    }

    @Test
    void chinese_comma_is_accepted() {
        DataSourcePolicy policy = DataSourcePolicy.parse("eastmoney-kline，cctv-xinwen");

        assertThat(policy.blocks("eastmoney-kline")).isTrue();
        assertThat(policy.blocks("sina-quote")).isFalse();
    }

    @Test
    void configured_interval_spaces_requests_to_the_same_host() {
        WIREMOCK.stubFor(get(urlPathEqualTo("/pace")).willReturn(aResponse().withStatus(200).withBody("ok")));
        UpstreamClient client =
                new RestClientUpstreamClient(DataSourcePolicy.allowAll(), Duration.ofMillis(200), true);
        String url = WIREMOCK.baseUrl() + "/pace";

        long started = System.nanoTime();
        assertThat(client.get(url, Map.of())).isEqualTo("ok");
        assertThat(client.get(url, Map.of())).isEqualTo("ok");
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertThat(elapsedMs).isGreaterThanOrEqualTo(180);
        WIREMOCK.verify(2, getRequestedFor(urlPathEqualTo("/pace")));
    }
}
