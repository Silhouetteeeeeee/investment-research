package com.investmentresearch.app.trading;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.investmentresearch.app.api.SseWriter;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 交易页的 SSE 广播；没有订阅者时事件直接丢弃，不影响落库。 */
public final class TradingBroadcaster {
    private static final long TIMEOUT_MS = 30 * 60 * 1000L;

    private final ObjectMapper json;
    private final CopyOnWriteArrayList<Subscription> writers = new CopyOnWriteArrayList<>();

    private record Subscription(long userId, SseWriter writer) {}

    public TradingBroadcaster(ObjectMapper json) {
        this.json = json;
    }

    public SseEmitter subscribe(long userId) {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        SseWriter writer = new SseWriter(emitter, json);
        Subscription subscription = new Subscription(userId, writer);
        writers.add(subscription);
        // 立刻发一帧，把响应头刷出去；否则客户端要等到下一次心跳才算连上
        writer.send(Map.of("type", "heartbeat"));
        emitter.onCompletion(() -> writers.remove(subscription));
        emitter.onTimeout(
                () -> {
                    writers.remove(subscription);
                    emitter.complete();
                });
        emitter.onError(error -> writers.remove(subscription));
        return emitter;
    }

    /** 心跳没有个人数据，发给所有连接。 */
    public void publish(Map<String, Object> event) {
        for (Subscription subscription : writers) {
            subscription.writer().send(event);
        }
    }

    /** 阶段、成交和思考只发给这个用户自己的页面。 */
    public void publish(long userId, Map<String, Object> event) {
        for (Subscription subscription : writers) {
            if (subscription.userId() == userId) {
                subscription.writer().send(event);
            }
        }
    }

    /** 心跳防止中间代理把空闲连接掐掉。 */
    @Scheduled(fixedDelay = 20_000)
    public void heartbeat() {
        publish(Map.of("type", "heartbeat"));
    }
}
