package com.investmentresearch.data.config;

import com.investmentresearch.data.upstream.RestClientUpstreamClient;
import com.investmentresearch.data.upstream.UpstreamClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class UpstreamConfig {
    @Bean
    public UpstreamClient upstreamClient(
            @Value("${app.upstream.allow-loopback:false}") boolean allowLoopback) {
        // 端到端测试把上游指到本机 WireMock。生产默认不放行回环，避免新闻页把请求转到本机服务。
        return allowLoopback
                ? RestClientUpstreamClient.allowingLoopback()
                : new RestClientUpstreamClient();
    }
}
