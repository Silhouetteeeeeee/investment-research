package com.investmentresearch.app.config;

import com.investmentresearch.core.agent.AgentFactory;
import com.investmentresearch.core.agent.AgentProperties;
import com.investmentresearch.core.agent.AssistantEngine;
import com.investmentresearch.core.port.CompanyDirectory;
import com.investmentresearch.core.port.QuotePort;
import com.investmentresearch.core.port.SingleInstanceLock;
import com.investmentresearch.core.port.TradingRepository;
import com.investmentresearch.core.quota.UsageGovernor;
import com.investmentresearch.core.tool.GetTradingStateTool;
import com.investmentresearch.core.tool.SaveTradePlanTool;
import com.investmentresearch.core.tool.SaveTradingExperienceTool;
import com.investmentresearch.core.tool.SaveTradingJournalTool;
import com.investmentresearch.core.tool.ToolRegistry;
import com.investmentresearch.core.tool.ToolSchemas;
import com.investmentresearch.core.trading.MarketSession;
import com.investmentresearch.core.trading.QuoteCache;
import com.investmentresearch.core.trading.TradingContext;
import com.investmentresearch.core.trading.TradingDayGate;
import com.investmentresearch.core.trading.TradingExecutor;
import com.investmentresearch.core.trading.TradingExperience;
import com.investmentresearch.core.trading.TradingService;
import com.investmentresearch.core.trading.TradingView;
import com.investmentresearch.app.trading.TradingBroadcaster;
import com.investmentresearch.app.trading.TradingScheduler;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** 交易 Agent 的装配。 */
@Configuration
@EnableConfigurationProperties(TradingProperties.class)
public class TradingConfig {
    private static final String MISSING_KEY = "请先设置环境变量 DEEPSEEK_API_KEY";

    @Bean
    public TradingContext tradingContext() {
        return new TradingContext();
    }

    @Bean
    public QuoteCache quoteCache() {
        return new QuoteCache();
    }

    @Bean
    public Clock tradingClock() {
        // 交易时段固定在 A 股时区；容器默认 UTC，用 defaultZone 会让盘中判断整体错位
        return Clock.system(MarketSession.ZONE);
    }

    @Bean
    public TradingDayGate tradingDayGate(QuotePort quotes) {
        return new TradingDayGate(quotes, tradingClock());
    }

    @Bean
    public TradingExperience tradingExperience(AgentProperties properties) {
        return new TradingExperience(properties.dataDir().resolve("trading"), tradingClock());
    }

    @Bean
    public TradingView tradingView(
            TradingRepository repository,
            TradingDayGate gate,
            QuoteCache quotes,
            TradingExperience experience) {
        return new TradingView(repository, gate, quotes, tradingClock(), experience);
    }

    @Bean
    public TradingBroadcaster tradingBroadcaster(ObjectMapper json) {
        return new TradingBroadcaster(json);
    }

    @Bean
    public TradingExecutor tradingExecutor(
            TradingRepository repository, QuotePort quotes, QuoteCache cache) {
        return new TradingExecutor(repository, quotes, cache, tradingClock());
    }

    @Bean
    public TradingScheduler tradingScheduler(
            TradingService service,
            TradingExecutor executor,
            TradingDayGate gate,
            TradingRepository repository,
            TradingBroadcaster broadcaster,
            TradingProperties props,
            SingleInstanceLock instanceLock) {
        return new TradingScheduler(
                service,
                executor,
                gate,
                repository,
                broadcaster,
                props,
                tradingClock(),
                instanceLock);
    }

    /** 与聊天 registry 同类型，但不参与无限定符的按类型注入。 */
    @Bean(defaultCandidate = false)
    public ToolRegistry tradingToolRegistry(
            @Qualifier("toolRegistry") ToolRegistry toolRegistry,
            ToolSchemas schemas,
            TradingRepository repository,
            CompanyDirectory directory,
            QuotePort quotes,
            TradingContext context,
            TradingExperience experience) {
        return toolRegistry.plus(
                List.of(
                        new GetTradingStateTool(repository, quotes, context, schemas),
                        new SaveTradePlanTool(context, repository, directory, quotes, schemas),
                        new SaveTradingJournalTool(repository, context, schemas),
                        new SaveTradingExperienceTool(experience, context, schemas)));
    }

    /**
     * 交易引擎与聊天引擎同类型；不是默认候选，避免聊天链路的按类型注入出现歧义，
     * 需要它的 bean 用 {@code @Qualifier("tradingEngine")} 按名取。
     */
    @Bean(defaultCandidate = false)
    public AssistantEngine tradingEngine(
            @Qualifier("tradingToolRegistry") ToolRegistry tools,
            UsageGovernor governor,
            Environment environment) {
        String apiKey = environment.getProperty("DEEPSEEK_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            return new AssistantConfig.UnavailableEngine(MISSING_KEY);
        }
        return AgentFactory.create(tools, tradingProperties(environment), apiKey, governor);
    }

    @Bean
    public TradingService tradingService(
            TradingRepository repository,
            @Qualifier("tradingEngine") AssistantEngine engine,
            TradingContext context,
            QuoteCache quotes,
            Clock clock,
            TradingExperience experience) {
        return new TradingService(repository, engine, context, quotes, clock, experience);
    }

    private static AgentProperties tradingProperties(Environment environment) {
        return new AgentProperties(
                null,
                Path.of(environment.getProperty("APP_SKILLS_DIR", "skills")),
                Path.of(environment.getProperty("APP_DATA_DIR", "./var")),
                14,
                "/prompts/trading.md",
                true,
                // 设计：交易引擎压缩阈值 120k，聊天仍是 80k
                120_000);
    }
}
