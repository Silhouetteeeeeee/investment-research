package com.investmentresearch.app.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.investmentresearch.core.agent.AssistantEngine;
import com.investmentresearch.core.domain.Conversation;
import com.investmentresearch.core.domain.StoredMessage;
import com.investmentresearch.core.domain.trade.JournalEntry;
import com.investmentresearch.core.domain.trade.Position;
import com.investmentresearch.core.domain.trade.TradeAccount;
import com.investmentresearch.core.domain.trade.TradingPhase;
import com.investmentresearch.core.port.ConversationRepository;
import com.investmentresearch.core.port.PersonalDataPort;
import com.investmentresearch.core.port.ResearchMemoryPort;
import com.investmentresearch.core.port.RunStore;
import com.investmentresearch.core.port.TradingRepository;
import com.investmentresearch.core.trading.TradingExperience;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PrivacyServiceTest {
    private final ConversationRepository conversations = mock(ConversationRepository.class);
    private final ResearchMemoryPort memory = mock(ResearchMemoryPort.class);
    private final TradingRepository trading = mock(TradingRepository.class);
    private final TradingExperience experience = mock(TradingExperience.class);
    private final PersonalDataPort personalData = mock(PersonalDataPort.class);
    private final RunStore runs = mock(RunStore.class);
    private final AssistantEngine engine = mock(AssistantEngine.class);
    private final PrivacyService service =
            new PrivacyService(conversations, memory, trading, experience, personalData, runs, engine);

    @Test
    void export_includes_chats_research_and_trading_notes() {
        when(conversations.recent("", 2000))
                .thenReturn(
                        List.of(
                                new Conversation(
                                        7L, "茅台", "600519", "贵州茅台", List.of("600519"), "t0", "t1", 1, Map.of())));
        when(conversations.messages(7L))
                .thenReturn(
                        List.of(
                                new StoredMessage(
                                        "user",
                                        Map.of("text", "靠什么赚钱", "sources", List.of(Map.of("id", "s1"))))));
        when(memory.companies("")).thenReturn(List.of(Map.of("code", "600519")));
        when(memory.detail("600519", "", null)).thenReturn(Map.of("company", Map.of("code", "600519")));
        when(trading.account()).thenReturn(new TradeAccount(100L, 40L));
        when(trading.positions()).thenReturn(List.of(new Position("600519", "贵州茅台", 100, 20L)));
        when(trading.recentJournals(500))
                .thenReturn(List.of(new JournalEntry(1L, "2026-12-01", TradingPhase.CLOSE, "没做", null)));
        when(experience.read()).thenReturn("止损后当天不回补");
        when(personalData.dailyReports(200)).thenReturn(List.of(Map.of("trade_date", "2026-12-01")));

        Map<String, Object> body = service.export();

        assertThat(body.get("note").toString()).doesNotContain("DEEPSEEK");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> exported = (List<Map<String, Object>>) body.get("conversations");
        assertThat(exported).hasSize(1);
        assertThat(exported.get(0)).containsEntry("title", "茅台");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> messages = (List<Map<String, Object>>) exported.get(0).get("messages");
        assertThat(messages.get(0)).containsEntry("text", "靠什么赚钱");
        assertThat(body.get("research")).isNotNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> tradingView = (Map<String, Object>) body.get("trading");
        assertThat(tradingView).containsEntry("experience", "止损后当天不回补");
        assertThat((List<?>) body.get("daily_reports")).hasSize(1);
    }

    @Test
    void delete_all_removes_conversations_runs_sessions_and_authored_rows() {
        when(conversations.recent("", 200))
                .thenReturn(
                        List.of(
                                new Conversation(
                                        3L, "标题", "", "", List.of(), "t0", "t1", 1, Map.of())))
                .thenReturn(List.of());
        when(conversations.messages(3L))
                .thenReturn(
                        List.of(new StoredMessage("assistant", Map.of("text", "答", "run", Map.of("id", "run-1")))));
        when(personalData.eraseAuthoredRecords()).thenReturn(4);

        Map<String, Object> body = service.deleteAll();

        assertThat(body).containsEntry("ok", true).containsEntry("conversations", 1).containsEntry("rows", 4);
        verify(conversations).delete(3L);
        verify(runs).deleteAll(List.of("run-1"));
        verify(engine).deleteSession(3L);
        verify(experience).clear();
        verify(personalData).eraseAuthoredRecords();
    }
}
