package com.investmentresearch.core.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.investmentresearch.core.citation.CitationCheck;
import com.investmentresearch.core.citation.CitationValidator;
import com.investmentresearch.core.domain.Source;
import com.investmentresearch.core.domain.ToolResult;
import com.investmentresearch.core.domain.ToolSchema;
import com.investmentresearch.core.domain.TraceStep;
import com.investmentresearch.core.quota.QuotaExceeded;
import com.investmentresearch.core.quota.UsageGovernor;
import com.investmentresearch.core.run.RunRecorder;
import com.investmentresearch.core.run.RunRecord;
import com.investmentresearch.core.research.TrustScope;
import com.investmentresearch.core.research.UntrustedData;
import com.investmentresearch.core.service.ClientDisconnected;
import com.investmentresearch.core.service.QuestionRouter;
import com.investmentresearch.core.service.RunCancellation;
import com.investmentresearch.core.tool.ToolRegistry;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentEventType;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ExceedMaxItersEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.ModelCallStartEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.skill.repository.FileSystemSkillRepository;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.JsonFileAgentStateStore;
import io.agentscope.core.state.State;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.tracing.OtelTracingMiddleware;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import io.agentscope.harness.agent.skill.runtime.SkillLoadTool;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** AgentScope harness assembly plus the per-run cache/citation/trace bookkeeping. */
public final class AgentEngine implements AssistantEngine {

    private static final String USER_ID = "default";
    private static final String COMPANY_KEY = "defaultCompany";
    private static final String SCOPE_KEY = "questionScope";
    /** 会话级引用注册表在会话目录里的文件名；只在本类的 get/save 中使用。 */
    private static final String SOURCES_KEY = "sources";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ObjectMapper CANONICAL_JSON =
            new ObjectMapper().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    /** Python {@code UNCACHED_TOOLS}：时效性或一次性的数据不能跨问题复用。 */
    private static final Set<String> UNCACHED_TOOLS =
            Set.of(
                    "load_skill",
                    "resolve_company",
                    "get_valuation",
                    "get_announcements",
                    "get_earnings_forecasts",
                    "get_market_overview",
                    "get_news_events",
                    "get_sector_rotation",
                    "screen_candidates",
                    "build_strategy_plan",
                    "save_daily_judgment",
                    "review_research_reports",
                    "list_research_memory",
                    "read_research_memory",
                    "append_research_record",
                    "update_research_record",
                    "record_conclusion_change",
                    "web_search");

    private final ToolRegistry tools;
    private final AgentProperties properties;
    private final UsageGovernor governor;
    private final ToolCallCache cache = new ToolCallCache();
    private final CitationValidator citations = new CitationValidator();
    private final JsonFileAgentStateStore stateStore;
    private final Set<String> toolNames;
    private final Map<String, Object> toolSchemas;
    private final String systemPrompt;
    private final boolean reviewedMemoryOnly;
    private final HarnessAgent agent;

    public AgentEngine(
            ToolRegistry tools, AgentProperties properties, Supplier<Model> modelSupplier) {
        this(tools, properties, modelSupplier, UsageGovernor.unlimited());
    }

    public AgentEngine(
            ToolRegistry tools,
            AgentProperties properties,
            Supplier<Model> modelSupplier,
            UsageGovernor governor) {
        this.tools = tools;
        this.properties = properties;
        this.governor = governor == null ? UsageGovernor.unlimited() : governor;
        this.systemPrompt = loadPrompt(properties.promptResource());
        // 交易提示词对应的引擎只读已复核档案；聊天引擎仍能看到待核验记录
        this.reviewedMemoryOnly = properties.promptResource().endsWith("trading.md");
        this.stateStore = new JsonFileAgentStateStore(properties.dataDir().resolve("sessions"));
        this.toolNames =
                tools.schemas().stream()
                        .map(ToolSchema::name)
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
        this.toolSchemas = toolSchemasPayload();
        this.agent = buildAgent(modelSupplier.get());
    }

    @Override
    public AskResult ask(
            long conversationId,
            String code,
            String name,
            String question,
            StreamListener listener) {
        return ask(conversationId, code, name, question, listener, RunCancellation::cancelled);
    }

    /** 测试可以直接传入断线标记；正式路径走 {@link RunCancellation}。 */
    AskResult ask(
            long conversationId,
            String code,
            String name,
            String question,
            StreamListener listener,
            BooleanSupplier clientGone) {
        BooleanSupplier gone = clientGone == null ? () -> false : clientGone;
        // 断线时把会话目录还原成提问前的样子，避免模型上下文里留下页面上看不到的用户消息。
        SessionSnapshot snapshot = captureSession(conversationId);
        try {
            return askLive(conversationId, code, name, question, listener, gone, snapshot);
        } finally {
            snapshot.deleteCopy();
        }
    }

    private AskResult askLive(
            long conversationId,
            String code,
            String name,
            String question,
            StreamListener listener,
            BooleanSupplier clientGone,
            SessionSnapshot snapshot) {
        RunRecorder recorder =
                new RunRecorder(
                        // Python 用本地时间（datetime.now()），UTC 会让时间线差 8 小时
                        Clock.systemDefaultZone(),
                        properties.model(),
                        properties.maxTurns(),
                        toolSchemas);
        recorder.start(conversationId, question);
        // 大盘和通用问答都不绑公司，否则工具会把 MARKET / GENERAL 当成公司名去解析
        String defaultCompany = QuestionRouter.bindsCompany(code) ? code : "";
        RunState state = new RunState(conversationId, defaultCompany, listener, recorder, clientGone);
        // 续聊可引用上一轮的来源；压缩会把历史里的工具结果换成摘要，所以另存一份注册表
        Map<String, Source> registry = knownSources(conversationId);
        RuntimeContext context =
                RuntimeContext.builder()
                        .userId(USER_ID)
                        .sessionId(Long.toString(conversationId))
                        .put(COMPANY_KEY, defaultCompany)
                        .put(SCOPE_KEY, code == null ? "" : code)
                        .put(RunState.class, state)
                        .build();

        List<String> issues = new ArrayList<>();
        try {
            AtomicReference<Msg> finalMessage = new AtomicReference<>();
            AtomicReference<String> streamed = new AtomicReference<>("");
            Map<String, Long> toolStartedAt = new ConcurrentHashMap<>();

            Msg userMessage =
                    Msg.builder().role(MsgRole.USER).name("user").textContent(question).build();

            agent.streamEvents(userMessage, context)
                    .doOnNext(
                            event -> {
                                if (state.cancelled()) {
                                    throw new ClientDisconnected();
                                }
                                handleEvent(
                                        event,
                                        state,
                                        listener,
                                        finalMessage,
                                        streamed,
                                        toolStartedAt,
                                        issues);
                            })
                    .blockLast();

            Msg result = finalMessage.get();
            String text = result == null ? "" : textOf(result);
            if (text.isEmpty() && !streamed.get().isEmpty()) {
                // 模型没给最终消息时，至少保住已经推给页面的正文
                text = streamed.get();
            }

            String stopReason =
                    result == null || text.isBlank() ? "rounds_exhausted" : "answered";
            if (state.exceeded.get()) {
                if (!text.isBlank()) {
                    issues.add("工具轮次用尽后直接基于已有资料作答");
                } else {
                    issues.add("研究轮次用尽（" + state.maxIters.get() + " 轮）");
                    stopReason = "rounds_exhausted";
                }
            }

            registry.putAll(state.sources);
            CitationCheck check = citations.validate(text, registry);
            issues.addAll(check.issues());
            recorder.recordThinking(state.thinking.toString());
            recorder.finish(stopReason, null);
            saveKnownSources(conversationId, registry);
            return new AskResult(
                    check.text(),
                    check.citations(),
                    List.copyOf(state.trace),
                    List.copyOf(issues),
                    recordedRun(recorder, issues),
                    List.copyOf(state.raw));
        } catch (RuntimeException error) {
            // SSE 超时会中断工作线程，Reactor 停止后会恢复中断标记；先清掉，
            // 否则后面的运行记录落盘（NIO）会被 ClosedByInterruptException 打断。
            Thread.interrupted();
            if (cancelled(clientGone, error)) {
                restoreSession(conversationId, snapshot);
                throw new ClientDisconnected();
            }
            QuotaExceeded quota = findCause(error, QuotaExceeded.class);
            if (quota != null) {
                recorder.recordThinking(state.thinking.toString());
                recorder.finish("budget", quota.getMessage());
                registry.putAll(state.sources);
                saveKnownSources(conversationId, registry);
                throw new QuotaExceeded(
                        quota.getMessage(),
                        recordedRun(recorder, issues),
                        quota);
            }
            if (error instanceof EngineFailure failure) {
                throw failure;
            }
            String message = error.getMessage();
            if (message == null || message.isBlank()) {
                message = error.getClass().getSimpleName();
            }
            // 运行记录先收尾再抛，前端失败消息也能展开时间线（agent.py:720-723）
            // 失败前的思考也要留下，否则交易页的「完整过程」会缺一段推理
            recorder.recordThinking(state.thinking.toString());
            recorder.finish("error", message);
            // 失败前取到的来源也留下，下一轮引用它们不该变成 [?]
            registry.putAll(state.sources);
            saveKnownSources(conversationId, registry);
            // 页面只显示稳定的「研究失败」。这里的原文进运行记录，AskService 再把它写进日志。
            throw new EngineFailure(
                    message,
                    recordedRun(recorder, issues),
                    error,
                    List.copyOf(state.raw),
                    List.copyOf(state.sources.values()),
                    List.copyOf(state.trace));
        }
    }

    private static RunRecord recordedRun(RunRecorder recorder, List<String> issues) {
        Map<String, Object> payload = recorder.payload();
        @SuppressWarnings("unchecked")
        List<Object> runIssues = (List<Object>) payload.get("issues");
        runIssues.addAll(issues);
        return new RunRecord((String) payload.get("run_id"), payload);
    }

    private static boolean cancelled(BooleanSupplier clientGone, Throwable error) {
        if (clientGone != null && clientGone.getAsBoolean()) {
            return true;
        }
        return findCause(error, ClientDisconnected.class) != null;
    }

    private static <T extends Throwable> T findCause(Throwable error, Class<T> type) {
        ArrayDeque<Throwable> queue = new ArrayDeque<>();
        queue.add(error);
        java.util.Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        while (!queue.isEmpty()) {
            Throwable current = queue.removeFirst();
            if (current == null || !seen.add(current)) {
                continue;
            }
            if (type.isInstance(current)) {
                return type.cast(current);
            }
            if (current.getCause() != null) {
                queue.add(current.getCause());
            }
            for (Throwable suppressed : current.getSuppressed()) {
                if (suppressed != null) {
                    queue.add(suppressed);
                }
            }
        }
        return null;
    }

    private Path sessionDir(long conversationId) {
        // userId「default」和数字会话 id 都落在安全文件名里，目录就是这两段。
        return stateStore.getRootDirectory().resolve(USER_ID).resolve(Long.toString(conversationId));
    }

    private SessionSnapshot captureSession(long conversationId) {
        Path dir = sessionDir(conversationId);
        try {
            if (!Files.exists(dir)) {
                return SessionSnapshot.absent(dir);
            }
            Path copy = Files.createTempDirectory("ir-session-");
            copyTree(dir, copy);
            return SessionSnapshot.present(dir, copy);
        } catch (IOException error) {
            return SessionSnapshot.unrestorable();
        }
    }

    private void restoreSession(long conversationId, SessionSnapshot snapshot) {
        if (snapshot == null || !snapshot.restorable()) {
            return;
        }
        try {
            deleteTree(snapshot.dir);
            if (snapshot.copy != null) {
                copyTree(snapshot.copy, snapshot.dir);
            }
        } catch (IOException ignored) {
            // 还原失败最多让下一轮多看到半句被取消的问题，不能挡住用户消息的撤回
        }
        try {
            agent.clearStateCache(USER_ID, Long.toString(conversationId));
        } catch (RuntimeException ignored) {
            // 缓存清不掉时，下一轮可能还拿着取消前的内存状态
        }
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (var walk = Files.walk(from)) {
            for (Path source : walk.toList()) {
                Path target = to.resolve(from.relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    if (target.getParent() != null) {
                        Files.createDirectories(target.getParent());
                    }
                    Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    /**
     * 已知来源 = 历史里的工具结果 + 上次落盘的注册表。压缩会把历史里的工具结果换成摘要，
     * 注册表负责补上被压掉的来源 id，续聊引用上一轮来源时才不会变成 {@code [?]}。
     *
     * <p>shortcut: 历史扫描依赖 {@code ToolResultBlock} 里 {@code toMessageJson} 的 JSON
     * 结构；框架若改掉这个存储格式，只剩 {@code sources.json} 兜底。
     */
    private Map<String, Source> knownSources(long conversationId) {
        Map<String, Source> known = new LinkedHashMap<>();
        String sessionId = Long.toString(conversationId);
        try {
            stateStore
                    .get(USER_ID, sessionId, "agent_state", AgentState.class)
                    .ifPresent(
                            state -> {
                                for (Msg message : state.getContext()) {
                                    for (ToolResultBlock block :
                                            message.getContentBlocks(ToolResultBlock.class)) {
                                        addPayloadSources(known, block);
                                    }
                                }
                            });
        } catch (RuntimeException ignored) {
            // 历史读不出来只会少解析几个旧引用，不能影响本轮回答
        }
        try {
            stateStore
                    .get(USER_ID, sessionId, SOURCES_KEY, SourcesFile.class)
                    .ifPresent(
                            file -> {
                                for (Source source : file.sources()) {
                                    known.put(source.id(), source);
                                }
                            });
        } catch (RuntimeException ignored) {
            // 注册表损坏就当没有
        }
        return known;
    }

    private void saveKnownSources(long conversationId, Map<String, Source> known) {
        try {
            stateStore.save(
                    USER_ID,
                    Long.toString(conversationId),
                    SOURCES_KEY,
                    new SourcesFile(List.copyOf(known.values())));
        } catch (RuntimeException ignored) {
            // 注册表只是引用的解析垫片，落盘失败不能打断回答
        }
    }

    private static void addPayloadSources(Map<String, Source> known, ToolResultBlock block) {
        List<ContentBlock> output = block.getOutput() == null ? List.of() : block.getOutput();
        for (ContentBlock part : output) {
            if (!(part instanceof TextBlock text) || text.getText() == null) {
                continue;
            }
            try {
                for (JsonNode item : JSON.readTree(text.getText()).path("sources")) {
                    String id = item.path("id").asText("");
                    if (!id.isBlank()) {
                        known.put(
                                id,
                                new Source(
                                        id,
                                        item.path("label").asText(""),
                                        item.path("detail").asText(""),
                                        item.path("as_of").asText(""),
                                        item.path("fetched_at").asText(""),
                                        item.path("url").asText("")));
                    }
                }
            } catch (IOException ignored) {
                // 工具结果不是 JSON 的服务端消息直接跳过
            }
        }
    }

    /** 会话级来源清单的落盘载体；State 只是 JsonFileAgentStateStore 的标记接口。 */
    private record SourcesFile(List<Source> sources) implements State {}

    @Override
    public void deleteSession(long conversationId) {
        String sessionId = Long.toString(conversationId);
        agent.clearStateCache(USER_ID, sessionId);
        stateStore.delete(USER_ID, sessionId);
        cache.clear(conversationId);
    }

    private void handleEvent(
            AgentEvent event,
            RunState state,
            StreamListener listener,
            AtomicReference<Msg> finalMessage,
            AtomicReference<String> streamed,
            Map<String, Long> toolStartedAt,
            List<String> issues) {
        AgentEventType type = event.getType();
        switch (type) {
            case MODEL_CALL_START -> {
                ModelCallStartEvent call = (ModelCallStartEvent) event;
                boolean forced = state.forcedNext.getAndSet(false);
                if (!forced) {
                    state.round.incrementAndGet();
                }
                // 强制作答那一轮 Python 记 max_rounds+1 且不计入轮数（agent.py:742）
                int round = state.round.get() + (forced ? 1 : 0);
                state.modelCalls.put(
                        call.getReplyId(), new ModelCall(round, forced, System.nanoTime()));
            }
            case MODEL_CALL_END -> {
                ModelCallEndEvent end = (ModelCallEndEvent) event;
                ModelCall call = state.modelCalls.remove(end.getReplyId());
                if (call != null) {
                    ChatUsage usage = end.getUsage();
                    state.recorder.modelStage(
                            call.round(),
                            elapsed(call.startedNanos()),
                            null,
                            usage == null ? null : usage.getInputTokens(),
                            usage == null ? null : usage.getOutputTokens(),
                            null,
                            usage == null ? "estimate" : "api",
                            call.forced());
                    // 正在进行的这一轮允许把每日额度打穿，下一轮 onReasoning 才拒绝。
                    if (usage != null) {
                        governor.recordModelTokens(
                                Math.max(0, usage.getInputTokens())
                                        + Math.max(0, usage.getOutputTokens()));
                    }
                }
            }
            case THINKING_BLOCK_DELTA -> {
                ThinkingBlockDeltaEvent delta = (ThinkingBlockDeltaEvent) event;
                String thinking = delta.getDelta();
                if (thinking != null && !thinking.isEmpty()) {
                    state.thinking.append(thinking);
                    listener.thinking(thinking);
                }
            }
            case TEXT_BLOCK_DELTA -> {
                TextBlockDeltaEvent delta = (TextBlockDeltaEvent) event;
                String text = delta.getDelta();
                if (text != null && !text.isEmpty()) {
                    streamed.set(streamed.get() + text);
                    listener.text(text);
                }
            }
            case TOOL_CALL_START -> {
                ToolCallStartEvent call = (ToolCallStartEvent) event;
                listener.discard();
                toolStartedAt.put(
                        toolKey(call.getToolCallId(), call.getToolCallName()), System.nanoTime());
            }
            case TOOL_RESULT_END -> {
                ToolResultEndEvent result = (ToolResultEndEvent) event;
                String name = result.getToolCallName();
                String key = toolKey(result.getToolCallId(), name);
                boolean ok = result.getState() == ToolResultState.SUCCESS;
                long durationMs = elapsed(toolStartedAt.remove(key));
                if (name != null && toolNames.contains(name)) {
                    // 参数校验失败时 ToolRegistry 不会执行，补一条失败记录留在时间线上
                    if (!state.recordedToolCalls.remove(key)) {
                        String error = ok ? null : "工具调用失败：参数校验未通过或工具未执行";
                        state.addTrace(
                                name,
                                Map.of(),
                                ok,
                                null,
                                null,
                                error,
                                List.of(),
                                false,
                                durationMs);
                        state.recorder.toolStage(
                                Math.max(1, state.round.get()),
                                name,
                                Map.of(),
                                durationMs,
                                ok,
                                false,
                                error,
                                null,
                                null,
                                List.of(),
                                0);
                        listener.tool(new ToolEvent(name, null, ok, false, durationMs));
                    }
                } else if (name != null) {
                    // skill 加载和未知工具不经过 ToolRegistry，事件里也只有成败没有参数
                    String error =
                            ok || SkillLoadTool.TOOL_NAME.equals(name) ? null : "未知工具：" + name;
                    state.addTrace(
                            name,
                            Map.of(),
                            ok,
                            null,
                            null,
                            error,
                            List.of(),
                            false,
                            durationMs);
                    state.recorder.toolStage(
                            Math.max(1, state.round.get()),
                            name,
                            Map.of(),
                            durationMs,
                            ok,
                            false,
                            error,
                            null,
                            null,
                            List.of(),
                            0);
                    listener.tool(new ToolEvent(name, null, ok, false, durationMs));
                }
            }
            case AGENT_RESULT -> finalMessage.set(((AgentResultEvent) event).getResult());
            case EXCEED_MAX_ITERS -> {
                ExceedMaxItersEvent exceeded = (ExceedMaxItersEvent) event;
                state.exceeded.set(true);
                state.maxIters.set(exceeded.getMaxIters());
                // 下一轮模型调用是 AgentScope 的强制作答，不算研究轮次
                state.forcedNext.set(true);
            }
            default -> {
                // AGENT_START/END、文本块边界等事件不需要转给页面
            }
        }
    }

    private HarnessAgent buildAgent(Model model) {
        Toolkit toolkit = new Toolkit();
        for (ToolSchema schema : tools.schemas()) {
            toolkit.registerAgentTool(new CachedTool(schema));
        }

        HarnessAgent.Builder builder =
                HarnessAgent.builder()
                        .name("research-assistant")
                        .description("股票基本面研究助手")
                        .sysPrompt(systemPrompt)
                        .model(model)
                        .toolkit(toolkit)
                        .maxIters(properties.maxTurns())
                        .generateOptions(GenerateOptions.builder().temperature(0.3).build())
                        .skillRepository(new FileSystemSkillRepository(properties.skillsDir()))
                        .workspace(properties.dataDir().resolve("workspace"))
                        .stateStore(stateStore)
                        .compaction(
                                CompactionConfig.builder()
                                        .triggerTokens(properties.compactionTokens())
                                        .build())
                        .disableToolResultEviction()
                        .disableFilesystemTools()
                        .disableShellTool()
                        .disableWebTools()
                        .disableMemoryTools()
                        .disableMemoryHooks()
                        .disableTranscript()
                        .disableWorkspaceContext()
                        .disableAtPathExpansion()
                        .disableSubagents()
                        .disableDefaultWorkspaceSkills()
                        .disableDynamicSkills()
                        .disableToolsConfig()
                        .enableAgentTracingLog(false)
                        .middleware(new BudgetMiddleware())
                        .middleware(new CompanyPromptMiddleware(properties.maxTurns()))
                        // 没有注册 OTel SDK 时 tracer 是 noop，这里常驻不需要开关。
                        .middleware(new OtelTracingMiddleware());
        if (properties.fullTrace()) {
            builder.middleware(new TraceMiddleware());
        }
        HarnessAgent built = builder.build();

        // harness 还会挂异步工具；本节只暴露 registry 工具和 skill 加载
        Set<String> keep = new HashSet<>(toolNames);
        keep.add(SkillLoadTool.TOOL_NAME);
        for (String name : Set.copyOf(built.getToolkit().getToolNames())) {
            if (!keep.contains(name)) {
                built.getToolkit().removeTool(name);
            }
        }
        return built;
    }

    private static String textOf(Msg message) {
        String text = message.getTextContent();
        return text == null ? "" : text;
    }

    private static long elapsed(Long startedAt) {
        return startedAt == null
                ? 0
                : Math.max(0, Duration.ofNanos(System.nanoTime() - startedAt).toMillis());
    }

    private static String toolKey(String toolCallId, String name) {
        return toolCallId == null || toolCallId.isEmpty() ? String.valueOf(name) : toolCallId;
    }

    /** Python {@code _new_run()} 的 tool_schemas：整份 schema 加一个稳定哈希。 */
    private Map<String, Object> toolSchemasPayload() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (ToolSchema schema : tools.schemas()) {
            Map<String, Object> function = new LinkedHashMap<>();
            function.put("name", schema.name());
            function.put("description", schema.description());
            function.put("parameters", schema.parameters() == null ? Map.of() : schema.parameters());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", "function");
            item.put("function", function);
            list.add(item);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("hash", textHash(toCanonicalJson(list)));
        payload.put("tools", list);
        return payload;
    }

    private static String toCanonicalJson(Object value) {
        try {
            return CANONICAL_JSON.writeValueAsString(value);
        } catch (IOException error) {
            throw new IllegalStateException("工具 schema 序列化失败", error);
        }
    }

    private static String textHash(String text) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 12);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", error);
        }
    }

    private static String loadPrompt(String resource) {
        try (InputStream stream = AgentEngine.class.getResourceAsStream(resource)) {
            if (stream == null) {
                throw new IllegalStateException("找不到 " + resource);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new IllegalStateException("读取 " + resource + " 失败", error);
        }
    }

    private final class CachedTool implements AgentTool {
        private final ToolSchema schema;

        private CachedTool(ToolSchema schema) {
            this.schema = schema;
        }

        @Override
        public String getName() {
            return schema.name();
        }

        @Override
        public String getDescription() {
            return schema.description();
        }

        @Override
        public Map<String, Object> getParameters() {
            return schema.parameters() == null ? Map.of() : schema.parameters();
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            return Mono.fromCallable(() -> execute(param));
        }

        private ToolResultBlock execute(ToolCallParam param) {
            Map<String, Object> arguments =
                    param.getInput() == null ? Map.of() : param.getInput();
            RuntimeContext context = param.getRuntimeContext();
            RunState state = context == null ? null : context.get(RunState.class);
            if (state == null) {
                throw new IllegalStateException("缺少运行上下文");
            }

            String company = state.companyOf(arguments);
            long startedNanos = System.nanoTime();
            boolean cacheable = !UNCACHED_TOOLS.contains(getName());
            Optional<ToolResult> hit =
                    cacheable
                            ? cache.get(state.conversationId, getName(), arguments, company)
                            : Optional.empty();

            ToolResult result;
            // 读档案的工具要知道自己是不是交易引擎；标记只活在这次调用的线程上
            TrustScope.open(reviewedMemoryOnly);
            try {
                if (hit.isPresent()) {
                    result = hit.get().asCached();
                } else {
                    result = tools.run(getName(), arguments, state.defaultCompany);
                    if (cacheable && result.ok()) {
                        cache.put(state.conversationId, getName(), arguments, company, result);
                        String normalized = result.company() == null ? "" : result.company();
                        if (!normalized.equals(company)) {
                            cache.put(
                                    state.conversationId,
                                    getName(),
                                    arguments,
                                    normalized,
                                    result);
                        }
                    }
                }
            } finally {
                TrustScope.close();
            }

            long durationMs =
                    Math.max(0, Duration.ofNanos(System.nanoTime() - startedNanos).toMillis());
            String callId = param.getToolUseBlock().getId();
            state.recordedToolCalls.add(toolKey(callId, getName()));
            state.record(callId, getName(), arguments, result, durationMs);
            // 搜索额度用尽：这一轮工具已经没打上游，下一轮模型调用由 BudgetMiddleware 停掉。
            if (UsageGovernor.WEB_SEARCH_BUDGET.equals(result.error())) {
                state.searchStopped.set(true);
            }
            return ToolResultBlock.of(
                            callId,
                            getName(),
                            TextBlock.builder()
                                    .text(UntrustedData.fence(getName(), result.toModelJson()))
                                    .build())
                    // 默认状态是 RUNNING，必须显式收尾，否则 ReAct 循环会等下去
                    .withState(ToolResultState.SUCCESS);
        }
    }

    private record ModelCall(int round, boolean forced, long startedNanos) {}

    private static final class RunState {
        private final long conversationId;
        private final String defaultCompany;
        private final StreamListener listener;
        private final RunRecorder recorder;
        private final AtomicInteger round = new AtomicInteger();
        private final AtomicBoolean forcedNext = new AtomicBoolean();
        private final AtomicBoolean exceeded = new AtomicBoolean();
        private final AtomicInteger maxIters = new AtomicInteger();
        private final Map<String, ModelCall> modelCalls = new ConcurrentHashMap<>();
        private final Set<String> recordedToolCalls = ConcurrentHashMap.newKeySet();
        private final Map<String, Source> sources = Collections.synchronizedMap(new LinkedHashMap<>());
        private final List<TraceStep> trace = new CopyOnWriteArrayList<>();
        private final List<Map<String, Object>> raw = new CopyOnWriteArrayList<>();
        private final StringBuilder thinking = new StringBuilder();
        private final AtomicInteger lastMessageCount = new AtomicInteger();
        private final BooleanSupplier clientGone;
        private final AtomicBoolean searchStopped = new AtomicBoolean();

        private RunState(
                long conversationId,
                String defaultCompany,
                StreamListener listener,
                RunRecorder recorder,
                BooleanSupplier clientGone) {
            this.conversationId = conversationId;
            this.defaultCompany = defaultCompany == null ? "" : defaultCompany;
            this.listener = listener;
            this.recorder = recorder;
            this.clientGone = clientGone == null ? () -> false : clientGone;
        }

        private boolean cancelled() {
            return clientGone.getAsBoolean();
        }

        private String companyOf(Map<String, Object> arguments) {
            Object explicit = arguments.get("company");
            if (explicit != null && !String.valueOf(explicit).isBlank()) {
                return String.valueOf(explicit);
            }
            return defaultCompany;
        }

        private void record(
                String callId,
                String name,
                Map<String, Object> arguments,
                ToolResult result,
                long durationMs) {
            for (Source source : result.sources()) {
                sources.putIfAbsent(source.id(), source);
            }
            List<String> sourceIds = result.sources().stream().map(Source::id).toList();
            addTrace(
                    name,
                    arguments,
                    result.ok(),
                    result.company(),
                    result.asOf(),
                    result.error(),
                    sourceIds,
                    result.cached(),
                    durationMs);
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("role", "tool");
            message.put("tool_call_id", callId == null ? "" : callId);
            // 并行工具调用时 trace 与 raw 的追加顺序不保证一致；带上名字才能可靠关联
            message.put("name", name);
            message.put("content", result.toMessageJson());
            raw.add(message);
            recorder.toolStage(
                    Math.max(1, round.get()),
                    name,
                    new LinkedHashMap<>(arguments),
                    durationMs,
                    result.ok(),
                    result.cached(),
                    result.error(),
                    result.company(),
                    result.asOf(),
                    sourceIds,
                    dataChars(result));
            listener.tool(
                    new ToolEvent(
                            name,
                            result.company(),
                            result.ok(),
                            result.cached(),
                            durationMs));
        }

        private void addTrace(
                String name,
                Map<String, Object> arguments,
                boolean ok,
                String company,
                String asOf,
                String error,
                List<String> sourceIds,
                boolean cached,
                long durationMs) {
            trace.add(
                    new TraceStep(
                            Math.max(1, round.get()),
                            name,
                            new LinkedHashMap<>(arguments),
                            ok,
                            company,
                            asOf,
                            error,
                            sourceIds,
                            cached,
                            durationMs));
        }

        private static int dataChars(ToolResult result) {
            if (result.data() == null) {
                return 0;
            }
            try {
                return JSON.writeValueAsString(result.data()).length();
            } catch (IOException error) {
                return 0;
            }
        }
    }

    /**
     * 完整追踪：最终系统提示 + 每轮新增的消息。只在 {@code fullTrace} 时挂载，
     * 聊天链路不需要多存几十 KB 的上下文快照。
     */
    private static final class TraceMiddleware implements MiddlewareBase {
        @Override
        public int order() {
            // 低于 CompanyPromptMiddleware(100)：拿到的是已经拼好默认公司的最终提示
            return 50;
        }

        @Override
        public Mono<String> onSystemPrompt(
                Agent agent, RuntimeContext context, String systemPrompt) {
            RunState state = context == null ? null : context.get(RunState.class);
            if (state != null) {
                state.recorder.recordPrompt(systemPrompt);
            }
            return Mono.just(systemPrompt);
        }

        @Override
        public Flux<AgentEvent> onReasoning(
                Agent agent,
                RuntimeContext context,
                ReasoningInput input,
                Function<ReasoningInput, Flux<AgentEvent>> next) {
            RunState state = context == null ? null : context.get(RunState.class);
            if (state != null) {
                List<Msg> messages = input.messages() == null ? List.of() : input.messages();
                List<Map<String, Object>> added = new ArrayList<>();
                for (int i = state.lastMessageCount.get(); i < messages.size(); i++) {
                    added.add(messageMap(messages.get(i)));
                }
                state.lastMessageCount.set(messages.size());
                state.recorder.recordCall(state.round.get() + 1, added);
            }
            return next.apply(input);
        }

        private static Map<String, Object> messageMap(Msg message) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("role", message.getRole() == null ? "" : message.getRole().name());
            List<Map<String, Object>> blocks = new ArrayList<>();
            for (ContentBlock block : message.getContent()) {
                blocks.add(blockMap(block));
            }
            item.put("content", blocks);
            return item;
        }

        private static Map<String, Object> blockMap(ContentBlock block) {
            Map<String, Object> item = new LinkedHashMap<>();
            if (block instanceof TextBlock text) {
                item.put("type", "text");
                item.put("text", text.getText());
            } else if (block instanceof ThinkingBlock thinking) {
                item.put("type", "thinking");
                item.put("text", thinking.getThinking());
            } else if (block instanceof ToolUseBlock use) {
                item.put("type", "tool_use");
                item.put("id", use.getId());
                item.put("name", use.getName());
                item.put("input", use.getInput() == null ? Map.of() : use.getInput());
            } else if (block instanceof ToolResultBlock result) {
                StringBuilder text = new StringBuilder();
                for (ContentBlock out : result.getOutput()) {
                    if (out instanceof TextBlock part) {
                        text.append(part.getText());
                    }
                }
                item.put("type", "tool_result");
                item.put("tool_call_id", result.getId());
                item.put("name", result.getName());
                item.put("text", text.toString());
            } else {
                item.put("type", block.getClass().getSimpleName());
            }
            return item;
        }
    }

    /**
     * 模型调用前的硬闸门。不放行 {@code next} 就不会产生这一轮的费用：额度打穿或客户端已断开时直接失败。
     */
    private final class BudgetMiddleware implements MiddlewareBase {
        @Override
        public int order() {
            // 排在公司提示之后、真正的模型调用之前。不调用 next 就不会打到模型。
            return 0;
        }

        @Override
        public Flux<AgentEvent> onReasoning(
                Agent agent,
                RuntimeContext context,
                ReasoningInput input,
                Function<ReasoningInput, Flux<AgentEvent>> next) {
            RunState state = context == null ? null : context.get(RunState.class);
            if (state != null && state.cancelled()) {
                return Flux.error(new ClientDisconnected());
            }
            if (state != null && state.searchStopped.get()) {
                return Flux.error(new QuotaExceeded(UsageGovernor.WEB_SEARCH_BUDGET));
            }
            if (governor.modelBudgetExhausted()) {
                return Flux.error(new QuotaExceeded(UsageGovernor.MODEL_BUDGET));
            }
            return next.apply(input);
        }
    }

    private static final class SessionSnapshot {
        private final Path dir;
        private final Path copy;
        private final boolean restorable;

        private SessionSnapshot(Path dir, Path copy, boolean restorable) {
            this.dir = dir;
            this.copy = copy;
            this.restorable = restorable;
        }

        private static SessionSnapshot absent(Path dir) {
            return new SessionSnapshot(dir, null, true);
        }

        private static SessionSnapshot present(Path dir, Path copy) {
            return new SessionSnapshot(dir, copy, true);
        }

        private static SessionSnapshot unrestorable() {
            return new SessionSnapshot(null, null, false);
        }

        private boolean restorable() {
            return restorable;
        }

        private void deleteCopy() {
            if (copy == null) {
                return;
            }
            try {
                deleteTree(copy);
            } catch (IOException ignored) {
                // 临时副本留在系统临时目录，不影响回答
            }
        }
    }

    private static final class CompanyPromptMiddleware implements MiddlewareBase {
        private final int maxTurns;

        private CompanyPromptMiddleware(int maxTurns) {
            this.maxTurns = maxTurns;
        }

        @Override
        public int order() {
            // 排在 harness 的 skill 目录后面，让默认公司成为系统提示的最后一段
            return 100;
        }

        @Override
        public Mono<String> onSystemPrompt(
                Agent agent, RuntimeContext context, String systemPrompt) {
            String company = context == null ? null : context.get(COMPANY_KEY, String.class);
            String scope = context == null ? null : context.get(SCOPE_KEY, String.class);
            String label;
            if (company != null && !company.isBlank()) {
                label = company;
            } else if (QuestionRouter.GENERAL_CODE.equals(scope)) {
                label = "未指定（概念和普通问题直接回答，不要当成某家公司）";
            } else {
                label = "未指定（大盘/市场问题不需要公司）";
            }
            String text = systemPrompt + "\n\n当前默认公司：" + label;
            text +=
                    "\n\n本轮工具调用最多 "
                            + maxTurns
                            + " 轮。临近上限时先保留一轮作答；"
                            + "研究档案的记录一次批量写入，不要为了补字段反复重试。";
            return Mono.just(text);
        }
    }
}
