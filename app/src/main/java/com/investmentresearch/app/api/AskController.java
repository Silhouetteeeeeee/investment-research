package com.investmentresearch.app.api;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.investmentresearch.app.config.AssistantConfig;
import com.investmentresearch.app.security.CallerIds;
import com.investmentresearch.core.agent.AssistantEngine;
import com.investmentresearch.core.service.AskErrorCodes;
import com.investmentresearch.core.service.AskService;
import com.investmentresearch.core.service.CallContext;
import com.investmentresearch.core.service.ClientDisconnected;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
public class AskController {
    private static final Logger LOG = LoggerFactory.getLogger(AskController.class);
    private static final long TIMEOUT_MS = 10 * 60 * 1000L;

    private final Executor executor;
    private final AskService service;
    private final AssistantEngine engine;
    private final ObjectMapper json;

    AskController(
            @Qualifier("askExecutor") Executor executor,
            AskService service,
            AssistantEngine engine,
            ObjectMapper json) {
        this.executor = executor;
        this.service = service;
        this.engine = engine;
        this.json = json;
    }

    @PostMapping(value = "/api/ask", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter ask(@RequestBody AskRequest request, HttpServletResponse response) {
        String question =
                request == null || request.question() == null ? "" : request.question().strip();
        if (question.isEmpty()) {
            // Must be a plain 400, not a stream that errors right after opening.
            throw new EmptyQuestionException();
        }

        response.setCharacterEncoding("UTF-8");
        response.setHeader("Cache-Control", "no-cache");
        // Without this nginx buffers the whole stream and nothing reaches the page until done.
        response.setHeader("X-Accel-Buffering", "no");

        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        Long conversationId = conversationId(request.conversationId());
        // 虚拟线程不继承安全上下文，限额键必须在跳过去之前从当前 principal 取走。
        CallContext call = new CallContext(CallerIds.current());
        AtomicBoolean timedOut = new AtomicBoolean();
        FutureTask<Void> task =
                new FutureTask<>(
                        () -> {
                            stream(emitter, conversationId, question, call);
                            return null;
                        });
        // 超时后页面已经收不到结果，中断工作线程，别让它继续占用虚拟线程和上游。
        // 超时不是断线：回答线程会落一条 error，而不是把用户消息撤掉。
        emitter.onTimeout(
                () -> {
                    timedOut.set(true);
                    abort(task, emitter);
                });
        emitter.onError(error -> disconnect(task, emitter, call, timedOut));
        emitter.onCompletion(() -> disconnect(task, emitter, call, timedOut));
        executor.execute(task);
        return emitter;
    }

    /** 超时回调：先中断工作线程（Reactor 会顺带取消上游订阅），再结束事件流。 */
    static void abort(FutureTask<?> task, SseEmitter emitter) {
        task.cancel(true);
        try {
            emitter.complete();
        } catch (RuntimeException ignored) {
            // 容器已经结束过这次异步请求
        }
    }

    /**
     * 客户端断开（或容器在我们收尾前结束了异步请求）。只取消一次：完成回调会跟着
     * {@link #abort} 再进来，不能把正常结束或超时误当成断线。
     */
    static void disconnect(
            FutureTask<?> task, SseEmitter emitter, CallContext call, AtomicBoolean timedOut) {
        if (call.finished() || timedOut.get() || !call.markClientGone()) {
            return;
        }
        abort(task, emitter);
    }

    private void stream(SseEmitter emitter, Long conversationId, String question, CallContext call) {
        SseWriter writer = new SseWriter(emitter, json, call);
        try {
            if (engine instanceof AssistantConfig.UnavailableEngine unavailable) {
                // 照 assistant/api.py:220-225：启动失败也回 error 事件，而不是让流空转到超时。
                // reason 只含环境变量名，不含密钥值，而且只写日志。
                LOG.warn(
                        "助手不可用 code={} reason={}",
                        AskErrorCodes.ASSISTANT_UNAVAILABLE,
                        unavailable.reason());
                writer.send(unavailableError());
                return;
            }
            service.ask(conversationId, question, writer, call);
        } catch (ClientDisconnected ignored) {
            // 断线已经在 AskService 里停掉引擎并收回未配对的用户消息
        } catch (Throwable failure) {
            // 逃出服务的异常不能让客户端空等到 10 分钟超时。页面只看稳定错误码，原文留在日志。
            LOG.warn("助手不可用 code={}", AskErrorCodes.ASSISTANT_UNAVAILABLE, failure);
            writer.send(unavailableError());
        } finally {
            // 先标完成，容器的 onCompletion 才不会把正常收尾当成客户端断开。
            call.markFinished();
            writer.complete();
        }
    }

    private static Map<String, Object> unavailableError() {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "error");
        event.put("code", AskErrorCodes.ASSISTANT_UNAVAILABLE);
        event.put("text", AskErrorCodes.ASSISTANT_UNAVAILABLE_TEXT);
        return event;
    }

    /** Python {@code int(raw_cid) if raw_cid else None}: bad ids fall back to a new conversation. */
    private static Long conversationId(Object raw) {
        if (raw instanceof Number number) {
            return number.longValue();
        }
        if (raw instanceof String text) {
            try {
                return Long.parseLong(text.strip());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    @ExceptionHandler(EmptyQuestionException.class)
    ResponseEntity<Map<String, String>> emptyQuestion() {
        return ResponseEntity.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", "empty question"));
    }

    record AskRequest(
            @JsonProperty("conversation_id") Object conversationId, String question) {}

    private static final class EmptyQuestionException extends RuntimeException {}
}
