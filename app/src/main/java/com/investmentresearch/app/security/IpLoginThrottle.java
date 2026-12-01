package com.investmentresearch.app.security;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * 单机内存里的来源地址退避。账号锁定挡的是同一个名字被反复试，这里挡的是换名字喷洒。
 * 反向代理开启转发头之后，remoteAddr 才是浏览器地址；应用端口不能对公网开放，否则地址可以被伪造。
 */
@Component
public class IpLoginThrottle {
    static final int LIMIT = 20;
    static final Duration WINDOW = Duration.ofMinutes(15);

    private final ConcurrentHashMap<String, Deque<Long>> failures = new ConcurrentHashMap<>();

    public Optional<Duration> blocked(String ip, Instant now) {
        Deque<Long> stamps = failures.get(ip);
        if (stamps == null) {
            return Optional.empty();
        }
        synchronized (stamps) {
            prune(stamps, now);
            if (stamps.size() < LIMIT) {
                return Optional.empty();
            }
            long oldest = stamps.peekFirst();
            long retryAt = oldest + WINDOW.toMillis();
            return Optional.of(Duration.ofMillis(Math.max(1000L, retryAt - now.toEpochMilli())));
        }
    }

    public void recordFailure(String ip, Instant now) {
        Deque<Long> stamps = failures.computeIfAbsent(ip, key -> new ArrayDeque<>());
        synchronized (stamps) {
            prune(stamps, now);
            stamps.addLast(now.toEpochMilli());
        }
    }

    private static void prune(Deque<Long> stamps, Instant now) {
        long cutoff = now.toEpochMilli() - WINDOW.toMillis();
        while (!stamps.isEmpty() && stamps.peekFirst() < cutoff) {
            stamps.removeFirst();
        }
    }
}
