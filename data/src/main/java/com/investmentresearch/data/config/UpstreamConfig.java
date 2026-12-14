package com.investmentresearch.data.config;

import com.investmentresearch.data.upstream.DataSourcePolicy;
import com.investmentresearch.data.upstream.RestClientUpstreamClient;
import com.investmentresearch.data.upstream.UpstreamClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class UpstreamConfig {
    @Bean
    public UpstreamClient upstreamClient(
            @Value("${app.upstream.allow-loopback:false}") boolean allowLoopback,
            @Value("${app.sources.disabled:}") String disabled,
            @Value("${app.sources.min-interval-ms:300}") long minIntervalMs) {
        long interval = Math.max(0, minIntervalMs);
        return new RestClientUpstreamClient(DataSourcePolicy.parse(disabled), Duration.ofMillis(interval), allowLoopback);
    }
}
