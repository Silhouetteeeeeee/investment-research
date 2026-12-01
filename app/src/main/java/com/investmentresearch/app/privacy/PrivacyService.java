package com.investmentresearch.app.privacy;

import com.investmentresearch.core.agent.AssistantEngine;
import com.investmentresearch.core.domain.Conversation;
import com.investmentresearch.core.domain.StoredMessage;
import com.investmentresearch.core.domain.trade.JournalEntry;
import com.investmentresearch.core.domain.trade.Position;
import com.investmentresearch.core.domain.trade.TradeAccount;
import com.investmentresearch.core.port.ConversationRepository;
import com.investmentresearch.core.port.PersonalDataPort;
import com.investmentresearch.core.port.ResearchMemoryPort;
import com.investmentresearch.core.port.RunStore;
import com.investmentresearch.core.port.TradingRepository;
import com.investmentresearch.core.trading.TradingExperience;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** 把「我的数据」收成一份可读的导出，或按用户的确认整份清掉。行情缓存不在这份数据里。 */
@Service
public class PrivacyService {
    private static final int CONVERSATION_LIMIT = 2000;
    private static final int JOURNAL_LIMIT = 500;
    private static final int REPORT_LIMIT = 200;
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter EXPORTED_AT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss");

    private final ConversationRepository conversations;
    private final ResearchMemoryPort memory;
    private final TradingRepository trading;
    private final TradingExperience experience;
    private final PersonalDataPort personalData;
    private final RunStore runs;
    private final AssistantEngine engine;

    public PrivacyService(
            ConversationRepository conversations,
            ResearchMemoryPort memory,
            TradingRepository trading,
            TradingExperience experience,
            PersonalDataPort personalData,
            RunStore runs,
            AssistantEngine engine) {
        this.conversations = conversations;
        this.memory = memory;
        this.trading = trading;
        this.experience = experience;
        this.personalData = personalData;
        this.runs = runs;
        this.engine = engine;
    }

    public Map<String, Object> export() {
        List<Conversation> found = conversations.recent("", CONVERSATION_LIMIT);
        List<Map<String, Object>> conversationViews = new ArrayList<>();
        for (Conversation item : found) {
            conversationViews.add(conversationView(item));
        }
        List<Map<String, Object>> research = researchViews();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("exported_at", EXPORTED_AT.format(ZonedDateTime.now(SHANGHAI)));
        body.put(
                "note",
                "只包含你在本服务里留下的对话、研究档案和模拟盘记录。"
                        + "行情、财报等公开数据的缓存不在其中。模拟盘金额单位是分。");
        body.put("conversations_truncated", found.size() >= CONVERSATION_LIMIT);
        body.put("conversations", conversationViews);
        body.put("research_truncated", research.size() >= 100);
        body.put("research", research);
        body.put("trading", tradingView());
        body.put("daily_reports", personalData.dailyReports(REPORT_LIMIT));
        return body;
    }

    public Map<String, Object> deleteAll() {
        int removed = 0;
        for (int guard = 0; guard < 100; guard++) {
            List<Conversation> batch = conversations.recent("", 200);
            if (batch.isEmpty()) {
                break;
            }
            for (Conversation item : batch) {
                deleteConversation(item.id());
                removed++;
            }
        }
        experience.clear();
        int rows = personalData.eraseAuthoredRecords();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("conversations", removed);
        body.put("rows", rows);
        return body;
    }

    private Map<String, Object> conversationView(Conversation item) {
        List<Map<String, Object>> messages = new ArrayList<>();
        for (StoredMessage message : conversations.messages(item.id())) {
            messages.add(messageView(message));
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", item.id());
        view.put("title", item.title());
        view.put("code", item.primaryCode());
        view.put("name", item.primaryName());
        view.put("updated_at", item.updatedAt());
        view.put("messages", messages);
        return view;
    }

    private static Map<String, Object> messageView(StoredMessage message) {
        Map<String, Object> payload = message.payload();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("role", message.role());
        Object text = payload.get("text");
        view.put("text", text == null ? "" : text);
        if (payload.get("sources") instanceof List<?> sources) {
            view.put("sources", sources);
        }
        return view;
    }

    private List<Map<String, Object>> researchViews() {
        List<Map<String, Object>> views = new ArrayList<>();
        for (Map<String, Object> company : memory.companies("")) {
            Object code = company.get("code");
            if (code == null) {
                continue;
            }
            Map<String, Object> detail = memory.detail(String.valueOf(code), "", null);
            if (detail != null) {
                views.add(detail);
            }
        }
        return views;
    }

    private Map<String, Object> tradingView() {
        TradeAccount account = trading.account();
        Map<String, Object> accountView = new LinkedHashMap<>();
        accountView.put("initial_cents", account.initialCents());
        accountView.put("cash_cents", account.cashCents());
        List<Map<String, Object>> positions = new ArrayList<>();
        for (Position position : trading.positions()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", position.code());
            row.put("name", position.name());
            row.put("shares", position.shares());
            row.put("avg_cost_cents", position.avgCostCents());
            positions.add(row);
        }
        List<Map<String, Object>> journals = new ArrayList<>();
        for (JournalEntry entry : trading.recentJournals(JOURNAL_LIMIT)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("date", entry.tradeDate());
            row.put("phase", entry.phase().dbValue());
            row.put("text", entry.text());
            journals.add(row);
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("account", accountView);
        view.put("positions", positions);
        view.put("journals", journals);
        view.put("experience", experience.read());
        return view;
    }

    private void deleteConversation(long id) {
        List<String> runIds = new ArrayList<>();
        for (StoredMessage message : conversations.messages(id)) {
            Object run = message.payload().get("run");
            if (run instanceof Map<?, ?> record && record.get("id") != null) {
                String runId = String.valueOf(record.get("id"));
                if (!runId.isEmpty()) {
                    runIds.add(runId);
                }
            }
        }
        conversations.delete(id);
        runs.deleteAll(runIds);
        engine.deleteSession(id);
    }
}
