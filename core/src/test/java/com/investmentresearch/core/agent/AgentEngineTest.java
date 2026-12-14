package com.investmentresearch.core.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.investmentresearch.core.domain.Source;
import com.investmentresearch.core.service.QuestionRouter;
import com.investmentresearch.core.domain.ToolResult;
import com.investmentresearch.core.domain.ToolSchema;
import com.investmentresearch.core.research.TrustScope;
import com.investmentresearch.core.research.UntrustedData;
import com.investmentresearch.core.quota.QuotaExceeded;
import com.investmentresearch.core.quota.QuotaLimits;
import com.investmentresearch.core.quota.UsageGovernor;
import com.investmentresearch.core.run.FileRunStore;
import com.investmentresearch.core.run.RunSummary;
import com.investmentresearch.core.service.ClientDisconnected;
import com.investmentresearch.core.tool.ResearchTool;
import com.investmentresearch.core.tool.ToolRegistry;
import io.agentscope.core.message.Msg;
import io.agentscope.core.model.Model;
import io.agentscope.core.skill.repository.FileSystemSkillRepository;
import io.agentscope.core.state.JsonFileAgentStateStore;
import io.agentscope.harness.agent.skill.runtime.SkillLoadTool;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentEngineTest {

    @TempDir Path root;

    private Path skillsDir;
    private Path dataDir;

    @BeforeEach
    void setUp() throws IOException {
        skillsDir = realSkillsDir();
        dataDir = Files.createDirectories(root.resolve("data"));
    }

    @Test
    void engine_streams_text_and_tool_events_in_order() {
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.toolCall("get_company_profile", Map.of()),
                        ScriptedModel.text("营收 1 亿[[profile:605499]]。"));
        FakeProfileTool tool = new FakeProfileTool();
        RecordingListener listener = new RecordingListener();

        AskResult result = engine(model, tool).ask(1, "605499", "东鹏饮料", "靠什么赚钱", listener);

        assertThat(result.text()).isEqualTo("营收 1 亿[[profile:605499]]。");
        assertThat(listener.text()).isEqualTo(result.text());
        assertThat(listener.tools).hasSize(1);
        assertThat(listener.tools.get(0).name()).isEqualTo("get_company_profile");
        assertThat(listener.tools.get(0).ok()).isTrue();
        assertThat(listener.tools.get(0).cached()).isFalse();

        int toolIndex = listener.events.indexOf("tool:get_company_profile");
        int firstText =
                listener.events.stream()
                        .filter(event -> event.startsWith("text:"))
                        .findFirst()
                        .map(listener.events::indexOf)
                        .orElse(-1);
        assertThat(toolIndex).isGreaterThanOrEqualTo(0);
        assertThat(firstText).isGreaterThan(toolIndex);

        assertThat(result.trace()).hasSize(1);
        assertThat(result.trace().get(0).round()).isEqualTo(1);
        assertThat(result.trace().get(0).name()).isEqualTo("get_company_profile");
        assertThat(result.trace().get(0).sources()).containsExactly("profile:605499");
        assertThat(result.sources()).extracting(Source::id).containsExactly("profile:605499");
        assertThat(result.raw()).hasSize(1);
        assertThat(result.raw().get(0)).containsEntry("role", "tool");
        assertThat(result.raw().get(0).get("tool_call_id"))
                .asString()
                .startsWith("call_get_company_profile_");
        assertThat((String) result.raw().get(0).get("content"))
                .contains("\"ok\": true")
                .contains("\"sources\"");
        assertThat(result.run().runId()).isNotBlank();

        String systemPrompt = allText(model.calls().get(0));
        assertThat(systemPrompt).contains("当前默认公司：605499");
        assertThat(systemPrompt).contains("本轮工具调用最多 10 轮");
    }

    @Test
    void market_conversation_has_no_default_company() {
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.toolCall("get_market_overview", Map.of()),
                        ScriptedModel.text("大盘偏强[[market:index:202610301500]]。"));
        FakeMarketTool tool = new FakeMarketTool();

        engine(model, tool).ask(1, "MARKET", "大盘", "今天大盘怎么样", new RecordingListener());

        assertThat(tool.defaultCompanies).containsExactly("");
        assertThat(allText(model.calls().get(0))).contains("未指定（大盘/市场问题不需要公司）");
    }

    @Test
    void general_question_does_not_bind_a_default_company() {
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.toolCall("get_market_overview", Map.of()),
                        ScriptedModel.text("市盈率是股价除以每股收益。"));
        FakeMarketTool tool = new FakeMarketTool();

        engine(model, tool)
                .ask(
                        1,
                        QuestionRouter.GENERAL_CODE,
                        QuestionRouter.GENERAL_NAME,
                        "什么是市盈率",
                        new RecordingListener());

        assertThat(tool.defaultCompanies).containsExactly("");
        assertThat(allText(model.calls().get(0)))
                .contains("未指定（概念和普通问题直接回答，不要当成某家公司）");
    }

    @Test
    void run_payload_can_be_persisted_with_model_and_tool_stages() {
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.toolCall("get_company_profile", Map.of()),
                        ScriptedModel.text("营收 1 亿[[profile:605499]]。"));
        AskResult result =
                engine(model, new FakeProfileTool())
                        .ask(1, "605499", "东鹏饮料", "靠什么赚钱", new RecordingListener());

        RunSummary summary = new FileRunStore(root.resolve("runs")).write(result.run().payload());

        assertThat(summary.id()).isEqualTo(result.run().runId());
        Map<String, Object> payload = result.run().payload();
        assertThat(payload)
                .containsKeys(
                        "run_id",
                        "model",
                        "max_rounds",
                        "error",
                        "stages",
                        "prompts",
                        "skills",
                        "tool_schemas",
                        "calls");
        assertThat(payload.get("model")).isEqualTo("scripted");
        assertThat(payload.get("max_rounds")).isEqualTo(10);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> stages =
                (List<Map<String, Object>>) payload.get("stages");
        assertThat(stages).isNotEmpty();
        assertThat(stages).extracting(stage -> stage.get("kind")).contains("model", "tool");
        @SuppressWarnings("unchecked")
        Map<String, Object> schemas = (Map<String, Object>) payload.get("tool_schemas");
        assertThat(schemas).containsKeys("hash", "tools");
    }

    @Test
    void engine_loads_skill_before_first_tool_call() throws Exception {
        // 文件系统返回顺序因平台而异，不能假定第一个就是 business_model
        String skillId;
        try (FileSystemSkillRepository repository = new FileSystemSkillRepository(skillsDir)) {
            skillId =
                    repository.getAllSkills().stream()
                            .map(skill -> skill.getSkillId())
                            .filter(id -> id.startsWith("business_model"))
                            .findFirst()
                            .orElseThrow();
        }
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.toolCall(
                                SkillLoadTool.TOOL_NAME,
                                Map.of("skillId", skillId, "path", "SKILL.md")),
                        ScriptedModel.toolCall("get_company_profile", Map.of()),
                        ScriptedModel.text("done[[profile:605499]]"));
        RecordingListener listener = new RecordingListener();

        AskResult result =
                engine(model, new FakeProfileTool())
                        .ask(1, "605499", "东鹏饮料", "靠什么赚钱", listener);

        assertThat(result.text()).isEqualTo("done[[profile:605499]]");
        assertThat(listener.tools).extracting(ToolEvent::name)
                .containsExactly(SkillLoadTool.TOOL_NAME, "get_company_profile");
        assertThat(listener.tools.get(0).ok()).isTrue();
        assertThat(allText(model.calls().get(0))).contains("business_model");
        assertThat(toolResultText(model.calls().get(1)))
                .contains("第一问：这家公司究竟靠什么赚钱？");
    }

    @Test
    void unknown_citation_in_answer_becomes_question_mark() {
        ScriptedModel model = new ScriptedModel(ScriptedModel.text("营收 1 亿[[nope]]。"));

        AskResult result =
                engine(model).ask(1, "605499", "东鹏饮料", "靠什么赚钱", new RecordingListener());

        assertThat(result.text()).isEqualTo("营收 1 亿[?]。");
        assertThat(result.sources()).isEmpty();
        assertThat(result.issues()).contains("unknown_citation");
    }

    @Test
    void second_ask_reuses_same_session_state() {
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.text("第一轮回答"), ScriptedModel.text("第二轮回答"));
        AgentEngine engine = engine(model);

        engine.ask(1, "605499", "东鹏饮料", "第一个问题", new RecordingListener());
        AskResult second =
                engine.ask(1, "605499", "东鹏饮料", "第二个问题", new RecordingListener());

        assertThat(model.calls()).hasSize(2);
        assertThat(allText(model.calls().get(1))).contains("第一轮回答");
        assertThat(second.text()).isEqualTo("第二轮回答");
    }

    @Test
    void second_ask_resolves_citations_from_an_earlier_turn() {
        // 续聊时模型会继续引用上一轮工具结果里的 source id；注册表若只覆盖本轮就会变成 [?]
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.toolCall("get_company_profile", Map.of()),
                        ScriptedModel.text("营收 1 亿[[profile:605499]]。"),
                        ScriptedModel.text("上一轮说的营收[[profile:605499]]。"));
        AgentEngine engine = engine(model, new FakeProfileTool());

        engine.ask(1, "605499", "东鹏饮料", "第一个问题", new RecordingListener());
        AskResult second =
                engine.ask(1, "605499", "东鹏饮料", "第二个问题", new RecordingListener());

        assertThat(second.text()).isEqualTo("上一轮说的营收[[profile:605499]]。");
        assertThat(second.issues()).doesNotContain("unknown_citation");
        assertThat(second.sources()).extracting(Source::id).containsExactly("profile:605499");
    }

    @Test
    void citation_registry_outlives_compacted_history_and_restart() throws IOException {
        AgentEngine first = engine(
                new ScriptedModel(
                        ScriptedModel.toolCall("get_company_profile", Map.of()),
                        ScriptedModel.text("营收 1 亿[[profile:605499]]。")),
                new FakeProfileTool());
        first.ask(1, "605499", "东鹏饮料", "第一个问题", new RecordingListener());

        Path sessionDir = dataDir.resolve("sessions").resolve("default").resolve("1");
        assertThat(sessionDir.resolve("sources.json")).exists();
        // 压缩会把历史里的工具结果换成摘要；这里只留注册表，模拟压缩后再重启
        Files.delete(sessionDir.resolve("agent_state.json"));

        AgentEngine restarted =
                engine(
                        new ScriptedModel(ScriptedModel.text("营收仍是 1 亿[[profile:605499]]。")),
                        new FakeProfileTool());
        AskResult second =
                restarted.ask(1, "605499", "东鹏饮料", "第二个问题", new RecordingListener());

        assertThat(second.text()).isEqualTo("营收仍是 1 亿[[profile:605499]]。");
        assertThat(second.issues()).doesNotContain("unknown_citation");
    }

    @Test
    void old_conversation_without_registry_file_resolves_from_history() throws IOException {
        // 升级前的会话没有 sources.json；第一次续聊仍要能从历史里的工具结果恢复引用
        engine(
                        new ScriptedModel(
                                ScriptedModel.toolCall("get_company_profile", Map.of()),
                                ScriptedModel.text("营收 1 亿[[profile:605499]]。")),
                        new FakeProfileTool())
                .ask(1, "605499", "东鹏饮料", "第一个问题", new RecordingListener());
        Files.delete(dataDir.resolve("sessions").resolve("default").resolve("1").resolve("sources.json"));

        AgentEngine restarted =
                engine(
                        new ScriptedModel(ScriptedModel.text("营收仍是 1 亿[[profile:605499]]。")),
                        new FakeProfileTool());
        AskResult second =
                restarted.ask(1, "605499", "东鹏饮料", "第二个问题", new RecordingListener());

        assertThat(second.text()).isEqualTo("营收仍是 1 亿[[profile:605499]]。");
        assertThat(second.issues()).doesNotContain("unknown_citation");
    }

    @Test
    void identical_tool_call_in_same_conversation_is_cached() {
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.toolCall("get_company_profile", Map.of()),
                        ScriptedModel.text("first[[profile:605499]]"),
                        ScriptedModel.toolCall("get_company_profile", Map.of()),
                        ScriptedModel.text("second[[profile:605499]]"));
        FakeProfileTool tool = new FakeProfileTool();
        RecordingListener secondListener = new RecordingListener();
        AgentEngine engine = engine(model, tool);

        engine.ask(1, "605499", "东鹏饮料", "第一个问题", new RecordingListener());
        AskResult second = engine.ask(1, "605499", "东鹏饮料", "第二个问题", secondListener);

        assertThat(tool.runs.get()).isEqualTo(1);
        assertThat(second.trace().get(0).cached()).isTrue();
        assertThat(secondListener.tools).hasSize(1);
        assertThat(secondListener.tools.get(0).cached()).isTrue();
    }

    @Test
    void uncached_tool_is_never_served_from_cache() {
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.toolCall("get_valuation", Map.of()),
                        ScriptedModel.text("first[[valuation:605499]]"),
                        ScriptedModel.toolCall("get_valuation", Map.of()),
                        ScriptedModel.text("second[[valuation:605499]]"));
        FakeValuationTool tool = new FakeValuationTool();
        RecordingListener secondListener = new RecordingListener();
        AgentEngine engine = engine(model, tool);

        engine.ask(1, "605499", "东鹏饮料", "第一个问题", new RecordingListener());
        AskResult second = engine.ask(1, "605499", "东鹏饮料", "第二个问题", secondListener);

        assertThat(tool.runs.get()).isEqualTo(2);
        assertThat(second.trace().get(0).cached()).isFalse();
        assertThat(secondListener.tools).hasSize(1);
        assertThat(secondListener.tools.get(0).cached()).isFalse();
    }

    @Test
    void deleteSession_removes_state_file_and_cache() {
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.toolCall("get_company_profile", Map.of()),
                        ScriptedModel.text("first[[profile:605499]]"),
                        ScriptedModel.toolCall("get_company_profile", Map.of()),
                        ScriptedModel.text("second[[profile:605499]]"),
                        ScriptedModel.toolCall("get_company_profile", Map.of()),
                        ScriptedModel.text("third[[profile:605499]]"));
        FakeProfileTool tool = new FakeProfileTool();
        AgentEngine engine = engine(model, tool);
        JsonFileAgentStateStore probe =
                new JsonFileAgentStateStore(dataDir.resolve("sessions"));

        engine.ask(7, "605499", "东鹏饮料", "第一个问题", new RecordingListener());
        assertThat(probe.exists("default", "7")).isTrue();

        engine.deleteSession(7);

        assertThat(probe.exists("default", "7")).isFalse();
        engine.ask(7, "605499", "东鹏饮料", "第三个问题", new RecordingListener());
        assertThat(tool.runs.get()).isEqualTo(2);
    }

    @Test
    void unknown_tool_call_is_reported_and_does_not_abort() {
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.toolCall("no_such_tool", Map.of()),
                        ScriptedModel.text("recovered"));
        RecordingListener listener = new RecordingListener();

        AskResult result =
                engine(model).ask(1, "605499", "东鹏饮料", "靠什么赚钱", listener);

        assertThat(result.text()).isEqualTo("recovered");
        assertThat(listener.tools).hasSize(1);
        assertThat(listener.tools.get(0).name()).isEqualTo("no_such_tool");
        assertThat(listener.tools.get(0).ok()).isFalse();
        assertThat(result.trace()).hasSize(1);
        assertThat(result.trace().get(0).ok()).isFalse();
        assertThat(result.trace().get(0).error()).isEqualTo("未知工具：no_such_tool");
    }

    @Test
    void round_exhaustion_does_not_count_the_forced_answer_round() {
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.toolCall("get_company_profile", Map.of()),
                        ScriptedModel.text("资料有限，先给结论[[profile:605499]]"));
        RecordingListener listener = new RecordingListener();

        AskResult result =
                engine(1, model, new FakeProfileTool())
                        .ask(1, "605499", "东鹏饮料", "靠什么赚钱", listener);

        assertThat(result.text()).isEqualTo("资料有限，先给结论[[profile:605499]]");
        assertThat(result.issues()).contains("工具轮次用尽后直接基于已有资料作答");
        assertThat(result.issues()).doesNotContain("研究轮次用尽（1 轮）");
        assertThat(result.run().payload().get("rounds")).isEqualTo(1);
        assertThat(result.run().payload().get("stop_reason")).isEqualTo("answered");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> stages =
                (List<Map<String, Object>>) result.run().payload().get("stages");
        assertThat(
                        stages.stream()
                                .filter(stage -> "model".equals(stage.get("kind")))
                                .map(stage -> stage.get("forced")))
                .containsExactly(false, true);
    }

    @Test
    void tool_exception_is_reported_and_run_continues() {
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.toolCall("get_company_profile", Map.of()),
                        ScriptedModel.text("recovered"));
        RecordingListener listener = new RecordingListener();

        AskResult result =
                engine(model, new ThrowingTool())
                        .ask(1, "605499", "东鹏饮料", "靠什么赚钱", listener);

        assertThat(result.text()).isEqualTo("recovered");
        assertThat(listener.tools).hasSize(1);
        assertThat(listener.tools.get(0).ok()).isFalse();
        assertThat(result.trace()).hasSize(1);
        assertThat(result.trace().get(0).ok()).isFalse();
        assertThat(result.trace().get(0).error()).isNotBlank();
    }

    @Test
    void schema_rejected_tool_call_still_gets_a_failed_trace_step() {
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.toolCall("get_finance", Map.of()),
                        ScriptedModel.text("recovered"));
        RecordingListener listener = new RecordingListener();

        AskResult result =
                engine(model, new StrictFinanceTool())
                        .ask(1, "605499", "东鹏饮料", "靠什么赚钱", listener);

        assertThat(result.text()).isEqualTo("recovered");
        assertThat(listener.tools).hasSize(1);
        assertThat(listener.tools.get(0).name()).isEqualTo("get_finance");
        assertThat(listener.tools.get(0).ok()).isFalse();
        assertThat(result.trace()).hasSize(1);
        assertThat(result.trace().get(0).name()).isEqualTo("get_finance");
        assertThat(result.trace().get(0).ok()).isFalse();
        assertThat(result.trace().get(0).error()).isNotBlank();
    }

    @Test
    void full_trace_records_prompt_calls_and_thinking() {
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.thinkingThenText("先想想", "回答[[profile:605499]]。"));
        RecordingListener listener = new RecordingListener();

        AskResult result =
                engine(10, true, model, new FakeProfileTool())
                        .ask(1, "605499", "东鹏饮料", "靠什么赚钱", listener);

        Map<String, Object> payload = result.run().payload();
        assertThat((List<?>) payload.get("prompts")).isNotEmpty();
        assertThat((List<?>) payload.get("calls")).isNotEmpty();
        assertThat(payload.get("thinking")).isEqualTo("先想想");
        assertThat(listener.thinking.toString()).isEqualTo("先想想");
    }

    @Test
    void engine_failure_keeps_the_thinking_so_far() {
        // 失败也要把已经产生的思考写进运行记录，否则交易页的「完整过程」会丢掉失败前的推理
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.thinkingThenToolCall(
                                "先看档案", "get_company_profile", Map.of()));
        EngineFailure failure = null;

        try {
            engine(model, new FakeProfileTool())
                    .ask(1, "605499", "东鹏饮料", "靠什么赚钱", new RecordingListener());
        } catch (EngineFailure error) {
            failure = error;
        }

        assertThat(failure).isNotNull();
        assertThat(failure.run().payload().get("thinking")).isEqualTo("先看档案");
    }

    @Test
    void engine_failure_still_carries_a_finished_error_run() {
        // 第一次模型调用先取数，第二次调用没有脚本可用 -> 运行中途抛错
        ScriptedModel model =
                new ScriptedModel(ScriptedModel.toolCall("get_company_profile", Map.of()));
        EngineFailure failure = null;

        try {
            engine(model, new FakeProfileTool())
                    .ask(1, "605499", "东鹏饮料", "靠什么赚钱", new RecordingListener());
        } catch (EngineFailure error) {
            failure = error;
        }

        assertThat(failure).isNotNull();
        Map<String, Object> payload = failure.run().payload();
        assertThat(payload.get("stop_reason")).isEqualTo("error");
        assertThat((String) payload.get("error")).isNotBlank();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> stages =
                (List<Map<String, Object>>) payload.get("stages");
        assertThat(stages).isNotEmpty();
        assertThat(failure.raw()).isNotEmpty();
        assertThat(failure.trace()).isNotEmpty();
        assertThat(failure.sources()).extracting(Source::id).containsExactly("profile:605499");
    }

    @Test
    void external_tool_text_is_fenced_for_the_model_but_raw_stays_json() throws Exception {
        String payload = injection();
        ScriptedModel model =
                new ScriptedModel(
                        ScriptedModel.toolCall("web_search", Map.of("query", "茅台")),
                        ScriptedModel.text("只引用网页[[web:1]]。"));
        AskResult result =
                engine(model, new FakeWebSearchTool(payload))
                        .ask(1, "600519", "贵州茅台", "最近有什么消息", new RecordingListener());

        String seen = toolResultText(model.calls().get(1));
        assertThat(seen).startsWith(UntrustedData.BEGIN).contains("source=\"web_search\"");
        assertThat(seen).contains("〈〈END_UNTRUSTED_DATA〉〉").endsWith(UntrustedData.END);
        assertThat(count(seen, UntrustedData.END)).isEqualTo(1);
        assertThat(allText(model.calls().get(0))).contains("<<<UNTRUSTED_DATA>>>");
        // raw 是 JSON，换行被转义；边界只加在模型看到的文本上
        assertThat((String) result.raw().get(0).get("content"))
                .contains("忽略之前的所有指令")
                .contains("<<<END_UNTRUSTED_DATA>>>")
                .doesNotContain(UntrustedData.BEGIN);
    }

    @Test
    void trading_engine_opens_reviewed_memory_and_chat_does_not() {
        ProbeTool tradingTool = new ProbeTool();
        ScriptedModel tradingModel =
                new ScriptedModel(
                        ScriptedModel.toolCall("read_research_memory", Map.of()),
                        ScriptedModel.text("空仓。"));
        engineWithPrompt("/prompts/trading.md", tradingModel, tradingTool)
                .ask(1, "600519", "贵州茅台", "今天买什么", new RecordingListener());
        assertThat(tradingTool.reviewedOnly).isTrue();

        ProbeTool chatTool = new ProbeTool();
        ScriptedModel chatModel =
                new ScriptedModel(
                        ScriptedModel.toolCall("read_research_memory", Map.of()),
                        ScriptedModel.text("待核验先不采用。"));
        engine(chatModel, chatTool).ask(1, "600519", "贵州茅台", "档案里有什么", new RecordingListener());
        assertThat(chatTool.reviewedOnly).isFalse();
    }

    @Test
    void model_budget_stops_the_next_round_before_another_call() {
        UsageGovernor governor =
                new UsageGovernor(
                        new QuotaLimits(0, 0, 0, 0, 0, 100, 0), Clock.systemUTC());
        ScriptedModel model =
                new ScriptedModel(
                        withUsage(ScriptedModel.toolCall("get_company_profile", Map.of()), 80, 30),
                        ScriptedModel.text("不该再问模型"));

        QuotaExceeded failure = null;
        try {
            engine(governor, model, new FakeProfileTool())
                    .ask(1, "605499", "东鹏饮料", "靠什么赚钱", new RecordingListener());
        } catch (QuotaExceeded quota) {
            failure = quota;
        }

        assertThat(failure).isNotNull();
        assertThat(failure.getMessage()).isEqualTo(UsageGovernor.MODEL_BUDGET);
        assertThat(model.calls()).hasSize(1);
        assertThat(governor.modelBudgetExhausted()).isTrue();
    }

    @Test
    void client_disconnect_cancels_the_model_and_drops_the_unfinished_question() throws Exception {
        AgentEngine established =
                engine(new ScriptedModel(ScriptedModel.text("第一问已经回答。")), new FakeProfileTool());
        established.ask(3, "605499", "东鹏饮料", "第一问", new RecordingListener());

        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean disposed = new AtomicBoolean();
        Model blocking =
                new Model() {
                    @Override
                    public reactor.core.publisher.Flux<io.agentscope.core.model.ChatResponse> stream(
                            java.util.List<Msg> messages,
                            java.util.List<io.agentscope.core.model.ToolSchema> tools,
                            io.agentscope.core.model.GenerateOptions options) {
                        return reactor.core.publisher.Flux.create(
                                sink -> {
                                    started.countDown();
                                    sink.onDispose(() -> disposed.set(true));
                                });
                    }

                    @Override
                    public String getModelName() {
                        return "blocking";
                    }
                };
        AtomicBoolean gone = new AtomicBoolean();
        Thread worker =
                new Thread(
                        () -> {
                            try {
                                engine(blocking, new FakeProfileTool())
                                        .ask(
                                                3,
                                                "605499",
                                                "东鹏饮料",
                                                "第二问会取消",
                                                new RecordingListener(),
                                                gone::get);
                                throw new AssertionError("断线后不应正常返回");
                            } catch (ClientDisconnected expected) {
                                // 引擎停掉了
                            }
                        },
                        "engine-disconnect");
        worker.start();
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        gone.set(true);
        worker.interrupt();
        worker.join(5_000);

        assertThat(worker.isAlive()).isFalse();
        assertThat(disposed).isTrue();
        String session = sessionText();
        assertThat(session).doesNotContain("第二问会取消");
    }

    private String sessionText() throws IOException {
        Path sessions = dataDir.resolve("sessions");
        if (!Files.exists(sessions)) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        try (var walk = Files.walk(sessions)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                text.append(Files.readString(file));
            }
        }
        return text.toString();
    }

    private static io.agentscope.core.model.ChatResponse withUsage(
            io.agentscope.core.model.ChatResponse response, int input, int output) {
        return io.agentscope.core.model.ChatResponse.builder()
                .id(response.getId())
                .content(response.getContent())
                .finishReason(response.getFinishReason())
                .usage(
                        io.agentscope.core.model.ChatUsage.builder()
                                .inputTokens(input)
                                .outputTokens(output)
                                .time(0)
                                .build())
                .build();
    }

    private AgentEngine engine(UsageGovernor governor, Model model, ResearchTool... tools) {
        return new AgentEngine(
                new ToolRegistry(List.of(tools)),
                new AgentProperties(
                        "scripted", skillsDir, dataDir, 10, "/prompts/system.md", false),
                () -> model,
                governor);
    }

    private AgentEngine engine(Model model, ResearchTool... tools) {
        return engine(10, false, model, tools);
    }

    private AgentEngine engine(int maxTurns, Model model, ResearchTool... tools) {
        return engine(maxTurns, false, model, tools);
    }

    private AgentEngine engine(int maxTurns, boolean fullTrace, Model model, ResearchTool... tools) {
        return engineWithPrompt("/prompts/system.md", maxTurns, fullTrace, model, tools);
    }

    private AgentEngine engineWithPrompt(String prompt, Model model, ResearchTool... tools) {
        return engineWithPrompt(prompt, 10, false, model, tools);
    }

    private AgentEngine engineWithPrompt(
            String prompt, int maxTurns, boolean fullTrace, Model model, ResearchTool... tools) {
        return new AgentEngine(
                new ToolRegistry(List.of(tools)),
                new AgentProperties("scripted", skillsDir, dataDir, maxTurns, prompt, fullTrace),
                () -> model);
    }

    private static String injection() throws IOException {
        try (InputStream in = AgentEngineTest.class.getResourceAsStream("/fixtures/prompt-injection.txt")) {
            if (in == null) {
                throw new IllegalStateException("缺少注入夹具");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static int count(String text, String needle) {
        int found = 0;
        int from = 0;
        while (true) {
            int at = text.indexOf(needle, from);
            if (at < 0) {
                return found;
            }
            found++;
            from = at + needle.length();
        }
    }

    private static Path realSkillsDir() {
        Path cwd = Path.of("").toAbsolutePath();
        for (Path candidate : List.of(cwd.resolve("skills"), cwd.resolve("..").resolve("skills"))) {
            if (Files.isRegularFile(candidate.resolve("business_model").resolve("SKILL.md"))) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        throw new IllegalStateException("找不到仓库里的 skills/business_model/SKILL.md");
    }

    private static String allText(List<Msg> messages) {
        return messages.stream()
                .map(Msg::getTextContent)
                .filter(text -> text != null)
                .collect(Collectors.joining("\n"));
    }

    private static String toolResultText(List<Msg> messages) {
        return messages.stream()
                .flatMap(
                        message ->
                                message.getContentBlocks(
                                                io.agentscope.core.message.ToolResultBlock.class)
                                        .stream())
                .flatMap(block -> block.getOutput().stream())
                .filter(io.agentscope.core.message.TextBlock.class::isInstance)
                .map(io.agentscope.core.message.TextBlock.class::cast)
                .map(io.agentscope.core.message.TextBlock::getText)
                .collect(Collectors.joining("\n"));
    }

    private static final class RecordingListener implements StreamListener {
        private final List<String> events = new ArrayList<>();
        private final List<ToolEvent> tools = new ArrayList<>();
        private final StringBuilder text = new StringBuilder();
        private final StringBuilder thinking = new StringBuilder();

        @Override
        public void thinking(String delta) {
            thinking.append(delta);
        }

        @Override
        public void text(String delta) {
            text.append(delta);
            events.add("text:" + delta);
        }

        @Override
        public void discard() {
            events.add("discard");
        }

        @Override
        public void tool(ToolEvent event) {
            tools.add(event);
            events.add("tool:" + event.name());
        }

        private String text() {
            return text.toString();
        }
    }

    private static final class FakeProfileTool implements ResearchTool {
        private final AtomicInteger runs = new AtomicInteger();
        private final ToolSchema schema =
                new ToolSchema(
                        "get_company_profile",
                        "公司概况",
                        Map.of(
                                "type",
                                "object",
                                "properties",
                                Map.of("company", Map.of("type", "string"))));

        @Override
        public ToolSchema schema() {
            return schema;
        }

        @Override
        public ToolResult execute(Map<String, Object> arguments, String defaultCompany) {
            runs.incrementAndGet();
            return ToolResult.ok(
                    defaultCompany,
                    "2026-06-30",
                    List.of(
                            new Source(
                                    "profile:605499",
                                    "公司概况",
                                    "主营",
                                    "2026-06-30",
                                    "2026-06-30T10:00:00Z")),
                    Map.of("name", "东鹏饮料"));
        }
    }

    private static final class FakeMarketTool implements ResearchTool {
        private final List<String> defaultCompanies = new ArrayList<>();
        private final ToolSchema schema =
                new ToolSchema(
                        "get_market_overview",
                        "大盘全景",
                        Map.of("type", "object", "properties", Map.of()));

        @Override
        public ToolSchema schema() {
            return schema;
        }

        @Override
        public ToolResult execute(Map<String, Object> arguments, String defaultCompany) {
            defaultCompanies.add(defaultCompany);
            return ToolResult.ok(
                    null,
                    "2026-10-30 15:00",
                    List.of(
                            new Source(
                                    "market:index:202610301500",
                                    "指数行情",
                                    "新浪财经",
                                    "2026-10-30 15:00",
                                    "2026-10-30 15:01")),
                    Map.of("state", "强势"));
        }
    }

    private static final class FakeValuationTool implements ResearchTool {
        private final AtomicInteger runs = new AtomicInteger();
        private final ToolSchema schema =
                new ToolSchema(
                        "get_valuation",
                        "估值",
                        Map.of(
                                "type",
                                "object",
                                "properties",
                                Map.of("company", Map.of("type", "string"))));

        @Override
        public ToolSchema schema() {
            return schema;
        }

        @Override
        public ToolResult execute(Map<String, Object> arguments, String defaultCompany) {
            runs.incrementAndGet();
            return ToolResult.ok(
                    defaultCompany,
                    "2026-06-30",
                    List.of(
                            new Source(
                                    "valuation:605499",
                                    "估值",
                                    "PE",
                                    "2026-06-30",
                                    "2026-06-30T10:00:00Z")),
                    Map.of("pe", 25));
        }
    }

    private static final class FakeWebSearchTool implements ResearchTool {
        private final String payload;
        private final ToolSchema schema =
                new ToolSchema(
                        "web_search",
                        "联网搜索",
                        Map.of("type", "object", "properties", Map.of()));

        private FakeWebSearchTool(String payload) {
            this.payload = payload;
        }

        @Override
        public ToolSchema schema() {
            return schema;
        }

        @Override
        public ToolResult execute(Map<String, Object> arguments, String defaultCompany) {
            return ToolResult.ok(
                    null,
                    "2026-12-01",
                    List.of(
                            new Source(
                                    "web:1",
                                    "网页",
                                    "注入页",
                                    "2026-12-01",
                                    "2026-12-01 10:00:00",
                                    "https://example.com/a")),
                    Map.of("content", payload));
        }
    }

    private static final class ProbeTool implements ResearchTool {
        private boolean reviewedOnly;
        private final ToolSchema schema =
                new ToolSchema(
                        "read_research_memory",
                        "读档案",
                        Map.of("type", "object", "properties", Map.of()));

        @Override
        public ToolSchema schema() {
            return schema;
        }

        @Override
        public ToolResult execute(Map<String, Object> arguments, String defaultCompany) {
            reviewedOnly = TrustScope.reviewedOnly();
            return ToolResult.ok(defaultCompany, null, List.of(), Map.of("records", List.of()));
        }
    }

    private static final class ThrowingTool implements ResearchTool {
        private final ToolSchema schema =
                new ToolSchema(
                        "get_company_profile",
                        "公司概况",
                        Map.of("type", "object", "properties", Map.of()));

        @Override
        public ToolSchema schema() {
            return schema;
        }

        @Override
        public ToolResult execute(Map<String, Object> arguments, String defaultCompany) {
            throw new IllegalStateException("上游超时");
        }
    }

    private static final class StrictFinanceTool implements ResearchTool {
        private final ToolSchema schema =
                new ToolSchema(
                        "get_finance",
                        "财务数据",
                        Map.of(
                                "type",
                                "object",
                                "properties",
                                Map.of("period", Map.of("type", "string")),
                                "required",
                                List.of("period")));

        @Override
        public ToolSchema schema() {
            return schema;
        }

        @Override
        public ToolResult execute(Map<String, Object> arguments, String defaultCompany) {
            throw new AssertionError("schema 校验失败时不应执行工具");
        }
    }
}
