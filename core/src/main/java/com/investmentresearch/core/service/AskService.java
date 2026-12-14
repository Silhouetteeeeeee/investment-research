package com.investmentresearch.core.service;

import com.investmentresearch.core.agent.AskResult;
import com.investmentresearch.core.agent.AssistantEngine;
import com.investmentresearch.core.agent.EngineFailure;
import com.investmentresearch.core.agent.StreamListener;
import com.investmentresearch.core.agent.ToolEvent;
import com.investmentresearch.core.compliance.PublicNotice;
import com.investmentresearch.core.domain.Conversation;
import com.investmentresearch.core.datasource.Attribution;
import com.investmentresearch.core.datasource.DataSourceCatalog;
import com.investmentresearch.core.domain.Source;
import com.investmentresearch.core.domain.TraceStep;
import com.investmentresearch.core.port.ConversationRepository;
import com.investmentresearch.core.port.RunStore;
import com.investmentresearch.core.quota.QuotaExceeded;
import com.investmentresearch.core.quota.UsageGovernor;
import com.investmentresearch.core.run.RunRecord;
import com.investmentresearch.core.run.RunSummary;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Port of {@code assistant/api.py:stream_answer}: route, persist, stream, save the run. */
public final class AskService {
    private static final Logger LOG = LoggerFactory.getLogger(AskService.class);

    static final String UNKNOWN_COMPANY_WARNING = "没认出你问的是哪家公司，请在问题里带上公司名或六位代码。";

    private static final long METER_INTERVAL_MS = 400;
    private static final int TITLE_LIMIT = 30;
    private static final int PAGE_ISSUE_LIMIT = 2;

    private final ConversationRepository repository;
    private final AssistantEngine engine;
    private final QuestionRouter router;
    private final ContextMeter meter;
    private final RunStore runStore;
    private final Clock clock;
    /**
     * 同一个会话不能并行跑两轮。引擎是进程里共享的一个 HarnessAgent，会话状态、引用注册表文件和消息
     * seq 都按会话写；交错会把后一次提问插进前一次的上下文里。锁按会话留着不删：删的瞬间另一个线程可能
     * 刚拿到同一把锁的引用，再放进新锁就会又并行。
     */
    private final ConcurrentHashMap<Long, ReentrantLock> conversationLocks = new ConcurrentHashMap<>();
    private final UsageGovernor governor;

    public AskService(
            ConversationRepository repository,
            AssistantEngine engine,
            QuestionRouter router,
            ContextMeter meter,
            RunStore runStore) {
        this(repository, engine, router, meter, runStore, Clock.systemUTC());
    }

    public AskService(
            ConversationRepository repository,
            AssistantEngine engine,
            QuestionRouter router,
            ContextMeter meter,
            RunStore runStore,
            Clock clock) {
        this(repository, engine, router, meter, runStore, clock, UsageGovernor.unlimited());
    }

    public AskService(
            ConversationRepository repository,
            AssistantEngine engine,
            QuestionRouter router,
            ContextMeter meter,
            RunStore runStore,
            Clock clock,
            UsageGovernor governor) {
        this.repository = repository;
        this.engine = engine;
        this.router = router;
        this.meter = meter;
        this.runStore = runStore;
        this.clock = clock;
        this.governor = governor == null ? UsageGovernor.unlimited() : governor;
    }

    public void ask(Long conversationId, String question, EventSink sink) {
        ask(conversationId, question, sink, CallContext.anonymous());
    }

    public void ask(Long conversationId, String question, EventSink sink, CallContext call) {
        CallContext context = call == null ? CallContext.anonymous() : call;
        Sink out = new Sink(sink, context);
        UsageGovernor.Admission admission = null;
        try {
            admission = governor.admit(context.callerId(), question);
            runAsk(conversationId, question, out, context);
        } catch (QuotaExceeded denied) {
            // 进引擎之前就拒绝：不建会话，也不留用户消息。文案原样给页面。
            refuse(out, denied.getMessage());
        } finally {
            if (admission != null) {
                admission.close();
            }
        }
    }

    private void refuse(Sink out, String message) {
        try {
            out.send(event("type", "error", "text", message));
            out.complete();
        } catch (ClientDisconnected ignored) {
            // 拒绝句还没送出去连接就断了，没有需要收回的会话
        }
    }

    private void runAsk(Long conversationId, String question, Sink out, CallContext call) {
        Turn turn = new Turn();
        try {
            dispatch(conversationId, question, out, call, turn);
        } catch (ClientDisconnected cancelled) {
            // 中断标记会让随后的删消息走 NIO 时失败，先清掉。
            Thread.interrupted();
            rollback(turn);
        }
    }

    private void dispatch(
            Long conversationId, String question, Sink out, CallContext call, Turn turn) {
        Long current = conversationId != null && conversationId > 0 ? conversationId : null;
        Conversation meta = current == null ? null : repository.find(current).orElse(null);
        String currentCode = meta == null ? null : meta.primaryCode();
        String currentName = meta == null ? "" : nameOf(meta);

        Route route = router.route(currentCode, currentName, question);
        String notice = "";
        if (route.reset()) {
            current = null;
            if (currentCode != null && !currentCode.isEmpty()) {
                notice = "已切换到 " + route.name() + "（" + route.code() + "），开始新对话。";
            }
        }
        // 概念问题的 code 是 GENERAL，会继续往下走模型。这里只拦住仍然没认出对象的闲聊。
        if (route.code() == null || route.code().isEmpty()) {
            out.send(event("type", "warning", "text", UNKNOWN_COMPANY_WARNING));
            out.complete();
            return;
        }
        if (current == null) {
            current =
                    repository.create(
                            buildTitle(route.name(), question), route.code(), route.name());
            turn.created = true;
        }
        long cid = current;
        ReentrantLock lock = conversationLocks.computeIfAbsent(cid, id -> new ReentrantLock(true));
        try {
            lock.lockInterruptibly();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            LOG.warn("同一会话已有提问在进行，本次等待被中断：conversation={}", cid);
            out.complete();
            return;
        }
        try {
            turn.cid = cid;
            askLocked(out, route, notice, question, call, turn);
        } catch (ClientDisconnected cancelled) {
            Thread.interrupted();
            rollback(turn);
        } finally {
            lock.unlock();
        }
    }

    private void askLocked(Sink out, Route route, String notice, String question, CallContext call, Turn turn) {
        out.send(
                event(
                        "type", "state",
                        "conversation_id", turn.cid,
                        "code", route.code(),
                        "name", route.name(),
                        "notice", notice));
        // 初始占用不含刚提交的问题：Python 的 meter 读 agent 历史，新增用户消息尚未进入
        sendMeter(out, turn.cid, 0);
        turn.userSeq = repository.append(turn.cid, "user", event("text", question));

        Draft draft = new Draft();
        long[] lastMeter = {clock.millis() - METER_INTERVAL_MS};
        long cid = turn.cid;
        StreamListener listener =
                new StreamListener() {
                    @Override
                    public void text(String delta) {
                        String value = delta == null ? "" : delta;
                        draft.text.append(value);
                        out.send(event("type", "text", "delta", value));
                        long now = clock.millis();
                        if (now - lastMeter[0] >= METER_INTERVAL_MS) {
                            lastMeter[0] = now;
                            sendMeter(out, cid, ContextMeter.estimateTokens(draft.text.toString()));
                        }
                    }

                    @Override
                    public void discard() {
                        draft.text.setLength(0);
                        out.send(event("type", "discard"));
                        sendMeter(out, cid, 0);
                    }

                    @Override
                    public void tool(ToolEvent tool) {
                        out.send(
                                event(
                                        "type", "tool",
                                        "name", tool.name(),
                                        "company", tool.company(),
                                        "ok", tool.ok(),
                                        "cached", tool.cached(),
                                        "duration_ms", tool.durationMs()));
                        sendMeter(out, cid, 0);
                    }
                };

        AskResult answer;
        RunCancellation.bind(call::clientGone);
        try {
            answer = engine.ask(cid, route.code(), route.name(), question, listener);
        } catch (ClientDisconnected cancelled) {
            throw cancelled;
        } catch (QuotaExceeded quota) {
            // 预算文案不再加「研究失败：」前缀，页面要直接读得懂为什么停了。
            turn.storedReply = persistFailure(out, cid, quota.getMessage(), quota.run());
            return;
        } catch (RuntimeException error) {
            LOG.warn(
                    "研究失败 conversation={} code={}",
                    cid,
                    AskErrorCodes.RESEARCH_FAILED,
                    error);
            String text = AskErrorCodes.RESEARCH_FAILED_TEXT;
            // 引擎失败也带着已经跑完的那次运行记录（agent.py:563,720-723），
            // 页面靠 message.run.id 才打得开这条失败消息的时间线。原文只留在日志和运行记录里。
            Map<String, Object> run =
                    writeRun(error instanceof EngineFailure failure ? failure.run() : null);
            repository.append(
                    cid,
                    "error",
                    event("text", text, "code", AskErrorCodes.RESEARCH_FAILED, "run", run));
            turn.storedReply = true;
            out.send(
                    event(
                            "type", "error",
                            "code", AskErrorCodes.RESEARCH_FAILED,
                            "text", text,
                            "conversation_id", cid,
                            "run", run));
            out.complete();
            return;
        } finally {
            RunCancellation.clear();
        }

        List<Map<String, Object>> sources = new ArrayList<>();
        for (Source source : answer.sources() == null ? List.<Source>of() : answer.sources()) {
            sources.add(sourceMap(source));
        }
        List<Map<String, Object>> trace = new ArrayList<>();
        for (TraceStep step : answer.trace() == null ? List.<TraceStep>of() : answer.trace()) {
            trace.add(traceMap(step));
        }
        List<String> issues = pageIssues(answer.issues());
        Map<String, Object> run = writeRun(answer.run());

        // 声明由服务端追加，不看模型有没有自己写。流式页面在 done 之前就能看到同一句。
        String fullText = PublicNotice.append(answer.text(), PublicNotice.RESEARCH);
        String suffix =
                PublicNotice.streamSuffix(draft.text.toString(), fullText, PublicNotice.RESEARCH);
        if (!suffix.isEmpty()) {
            out.send(event("type", "text", "delta", suffix));
        }

        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        message.put("text", fullText);
        message.put("sources", sources);
        message.put("trace", trace);
        message.put("issues", issues);
        message.put("run", run);

        Map<String, Object> persisted = new LinkedHashMap<>(message);
        persisted.put("raw", answer.raw() == null ? List.of() : answer.raw());
        repository.append(cid, "assistant", persisted);
        turn.storedReply = true;

        Map<String, Object> usage = meter.usage(cid, 0);
        repository.updateUsage(cid, usage);
        out.send(
                event(
                        "type", "done",
                        "conversation_id", cid,
                        "title", buildTitle(route.name(), question),
                        "message", message,
                        "usage", usage));
        out.complete();
    }

    /** @return 失败回复已经写入会话，断线时不能再把用户消息撤掉。 */
    private boolean persistFailure(Sink out, long cid, String text, RunRecord recorded) {
        Map<String, Object> run = writeRun(recorded);
        repository.append(cid, "error", event("text", text, "run", run));
        try {
            out.send(
                    event(
                            "type", "error",
                            "text", text,
                            "conversation_id", cid,
                            "run", run));
            out.complete();
        } catch (ClientDisconnected ignored) {
            // 回复已经落库，断线只是页面收不到这一帧
        }
        return true;
    }

    /** 客户端走了还没配上回复：撤掉刚写入的用户消息，避免会话里留下一问无答。 */
    private void rollback(Turn turn) {
        if (turn.storedReply || turn.cid < 0) {
            return;
        }
        try {
            if (turn.created) {
                repository.delete(turn.cid);
                engine.deleteSession(turn.cid);
                return;
            }
            if (turn.userSeq > 0) {
                repository.deleteMessage(turn.cid, turn.userSeq);
            }
        } catch (RuntimeException ignored) {
            // 撤回失败不能再把断线变成一条「助手不可用」
        }
    }

    private Map<String, Object> writeRun(RunRecord run) {
        if (run == null || run.payload() == null) {
            return null;
        }
        try {
            RunSummary summary = runStore.write(run.payload());
            if (summary == null) {
                return null;
            }
            return event("id", summary.id(), "file_bytes", summary.fileBytes());
        } catch (RuntimeException error) {
            // 原文写失败只影响详情页，回答照常返回（assistant/api.py:96-105）
            return null;
        }
    }

    private void sendMeter(Sink out, long conversationId, int draftTokens) {
        Map<String, Object> usage;
        try {
            usage = meter.usage(conversationId, draftTokens);
        } catch (RuntimeException error) {
            // 所有调用点都吞掉 meter 失败；Python 只包了节流那一处（api.py:139-144），此处更保守
            return;
        }
        out.send(event("type", "meter", "usage", usage));
    }

    /** Python slices {@code [:2]} first, then drops empty strings ({@code api.py:197-200}). */
    private static List<String> pageIssues(List<String> issues) {
        List<String> page = new ArrayList<>();
        if (issues == null) {
            return page;
        }
        int limit = Math.min(PAGE_ISSUE_LIMIT, issues.size());
        for (int i = 0; i < limit; i++) {
            String issue = issues.get(i);
            if (issue != null && !issue.isEmpty()) {
                page.add(issue);
            }
        }
        return page;
    }

    private static Map<String, Object> sourceMap(Source source) {
        Attribution attribution = DataSourceCatalog.attribution(source.id());
        return event(
                "id", source.id(),
                "label", source.label(),
                "detail", source.detail(),
                "as_of", source.asOf(),
                "fetched_at", source.fetchedAt(),
                "url", source.url() == null ? "" : source.url(),
                "provider", attribution.provider(),
                "delay", attribution.delay());
    }

    private static Map<String, Object> traceMap(TraceStep step) {
        return event(
                "round", step.round(),
                "name", step.name(),
                "arguments", step.arguments() == null ? Map.of() : step.arguments(),
                "ok", step.ok(),
                "company", step.company(),
                "as_of", step.asOf(),
                "error", step.error(),
                "sources", step.sources() == null ? List.of() : step.sources(),
                "cached", step.cached(),
                "duration_ms", step.durationMs());
    }

    private static String nameOf(Conversation conversation) {
        String name = conversation.primaryName();
        if (name == null || name.isEmpty()) {
            return conversation.primaryCode();
        }
        return name;
    }

    /** {@code assistant/store.py:build_title}. */
    static String buildTitle(String name, String question) {
        String text = question == null ? "" : question.strip();
        if (text.codePointCount(0, text.length()) > TITLE_LIMIT) {
            text = text.substring(0, text.offsetByCodePoints(0, TITLE_LIMIT)) + "…";
        }
        String value = name == null ? "" : name.strip();
        return value.isEmpty() ? text : value + " · " + text;
    }

    private static Map<String, Object> event(Object... pairs) {
        Map<String, Object> event = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            event.put((String) pairs[i], pairs[i + 1]);
        }
        return event;
    }

    /**
     * 发送失败或底层报告客户端已离开时抛 {@link ClientDisconnected}，让引擎停下来。
     * 已经断过之后的发送继续抛，避免半截流还在往下跑。
     */
    private static final class Sink {
        private final EventSink delegate;
        private final CallContext call;
        private boolean dead;

        Sink(EventSink delegate, CallContext call) {
            this.delegate = delegate;
            this.call = call;
        }

        void send(Map<String, Object> event) {
            if (dead || call.clientGone() || delegate.clientGone()) {
                dead = true;
                call.markClientGone();
                throw new ClientDisconnected();
            }
            try {
                delegate.send(event);
            } catch (ClientDisconnected cancelled) {
                dead = true;
                call.markClientGone();
                throw cancelled;
            } catch (RuntimeException error) {
                dead = true;
                call.markClientGone();
                throw new ClientDisconnected();
            }
            if (call.clientGone() || delegate.clientGone()) {
                dead = true;
                call.markClientGone();
                throw new ClientDisconnected();
            }
        }

        void complete() {
            if (dead) {
                return;
            }
            try {
                delegate.complete();
            } catch (RuntimeException error) {
                dead = true;
                call.markClientGone();
            }
        }
    }

    /** 这一问建了什么、写到哪，断线时据此决定撤哪一条。 */
    private static final class Turn {
        private boolean created;
        private long cid = -1L;
        private int userSeq;
        private boolean storedReply;
    }

    private static final class Draft {
        private final StringBuilder text = new StringBuilder();
    }
}
