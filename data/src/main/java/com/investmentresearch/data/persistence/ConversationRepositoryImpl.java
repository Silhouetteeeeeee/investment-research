package com.investmentresearch.data.persistence;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.investmentresearch.core.auth.ActingUser;
import com.investmentresearch.core.domain.Conversation;
import com.investmentresearch.core.domain.StoredMessage;
import com.investmentresearch.core.port.ConversationRepository;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ConversationRepositoryImpl implements ConversationRepository {
    private static final Logger LOG = LoggerFactory.getLogger(ConversationRepositoryImpl.class);
    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS");

    private final ConversationMapper conversationMapper;
    private final MessageMapper messageMapper;
    private final ObjectMapper objectMapper;

    public ConversationRepositoryImpl(
            ConversationMapper conversationMapper,
            MessageMapper messageMapper,
            ObjectMapper objectMapper) {
        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    public long create(String title, String primaryCode, String primaryName) {
        String now = now();
        ConversationEntity row = new ConversationEntity();
        row.setTitle(title);
        row.setPrimaryCode(primaryCode);
        row.setPrimaryName(primaryName);
        row.setCompanies(writeJson(List.of(primaryCode == null ? "" : primaryCode)));
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        row.setUserId(ActingUser.requireId());
        conversationMapper.insert(row);
        return row.getId();
    }

    @Override
    public Optional<Conversation> find(long id) {
        return Optional.ofNullable(conversationMapper.findRow(id, ActingUser.requireId()))
                .map(this::toConversation);
    }

    @Override
    public List<Conversation> recent(String query, int limit) {
        String normalized = query == null ? "" : query.trim();
        return conversationMapper.recent(normalized, limit, ActingUser.requireId()).stream()
                .map(this::toConversation)
                .toList();
    }

    @Override
    public List<StoredMessage> messages(long id) {
        if (find(id).isEmpty()) {
            return List.of();
        }
        return messageMapper.listByConversation(id).stream()
                .map(this::toStoredMessage)
                .filter(Objects::nonNull)
                .toList();
    }

    /** Mirrors the Python store: an unreadable payload is skipped, not fatal for the whole read. */
    private StoredMessage toStoredMessage(MessageEntity row) {
        try {
            Map<String, Object> payload = readMap(row.getPayloadJson());
            return payload == null ? null : new StoredMessage(row.getRole(), payload);
        } catch (RuntimeException e) {
            // 单条坏 payload 仍按 Python 的做法跳过，但留下定位线索。
            LOG.warn(
                    "跳过无法解析的消息：conversation={} seq={} role={}",
                    row.getConversationId(),
                    row.getSeq(),
                    row.getRole(),
                    e);
            return null;
        }
    }

    @Override
    @Transactional
    public int append(long conversationId, String role, Map<String, Object> payload) {
        if (find(conversationId).isEmpty()) {
            throw new IllegalStateException("对话不存在");
        }
        String now = now();
        MessageEntity row = new MessageEntity();
        row.setConversationId(conversationId);
        row.setRole(role);
        row.setPayloadJson(writeJson(payload));
        row.setCreatedAt(now);
        int seq = messageMapper.insertNextSeq(row);
        conversationMapper.update(
                null,
                Wrappers.<ConversationEntity>update()
                        .eq("id", conversationId)
                        .eq("user_id", ActingUser.requireId())
                        .set("updated_at", now));
        return seq;
    }

    @Override
    public void updateUsage(long conversationId, Map<String, Object> usage) {
        if (find(conversationId).isEmpty()) {
            return;
        }
        conversationMapper.update(
                null,
                Wrappers.<ConversationEntity>update()
                        .eq("id", conversationId)
                        .eq("user_id", ActingUser.requireId())
                        .set("usage_json", usage == null ? null : writeJson(usage)));
    }

    @Override
    @Transactional
    public void delete(long id) {
        if (find(id).isEmpty()) {
            return;
        }
        messageMapper.deleteByConversation(id);
        conversationMapper.delete(
                Wrappers.<ConversationEntity>query().eq("id", id).eq("user_id", ActingUser.requireId()));
    }

    private Conversation toConversation(ConversationEntity row) {
        return new Conversation(
                row.getId(),
                row.getTitle(),
                row.getPrimaryCode(),
                row.getPrimaryName(),
                readList(row.getCompanies()),
                row.getCreatedAt(),
                row.getUpdatedAt(),
                row.getMessageCount() == null ? 0 : row.getMessageCount(),
                row.getUsageJson() == null ? Map.of() : readMap(row.getUsageJson()));
    }

    private List<String> readList(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid companies JSON: " + json, e);
        }
    }

    private Map<String, Object> readMap(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid payload JSON: " + json, e);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize to JSON", e);
        }
    }

    private static String now() {
        return LocalDateTime.now().format(TIMESTAMP);
    }
}
