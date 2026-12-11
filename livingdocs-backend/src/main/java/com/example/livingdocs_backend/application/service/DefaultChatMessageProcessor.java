package com.example.livingdocs_backend.application.service;

import com.example.livingdocs_backend.application.dto.ChatProcessResult;
import com.example.livingdocs_backend.application.dto.QueuedChatTask;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.util.*;

@Slf4j
@Service
public class DefaultChatMessageProcessor implements ChatMessageProcessor {

    private static final int MAX_MESSAGE_LENGTH = 16000;
    private static final int MAX_HISTORY_TURNS = 10;

    private final GeneralChatAssistantService generalChatAssistantService;
    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public DefaultChatMessageProcessor(
            GeneralChatAssistantService generalChatAssistantService,
            @Autowired(required = false) JdbcTemplate jdbcTemplate) {
        this.generalChatAssistantService = generalChatAssistantService;
        this.jdbcTemplate = jdbcTemplate;
    }

    public DefaultChatMessageProcessor(GeneralChatAssistantService generalChatAssistantService) {
        this(generalChatAssistantService, null);
    }

    @Override
    public ChatProcessResult process(QueuedChatTask task) {
        if (task == null || task.message() == null || task.message().trim().isEmpty()) {
            throw new IllegalArgumentException("Nội dung tin nhắn không được để trống");
        }
        String trimmed = task.message().trim();
        if (trimmed.length() > MAX_MESSAGE_LENGTH) {
            throw new IllegalArgumentException("Nội dung tin nhắn vượt quá giới hạn " + MAX_MESSAGE_LENGTH + " ký tự");
        }

        Map<String, Object> payload = new HashMap<>();
        payload.put("message", trimmed);
        if (task.repositoryId() != null) {
            payload.put("repositoryId", task.repositoryId());
        }
        if (task.docId() != null) {
            payload.put("docId", task.docId());
        }

        List<Map<String, String>> history = loadRecentHistory(jdbcTemplate, task.conversationId(), task.userMessageId());
        if (!history.isEmpty()) {
            payload.put("history", history);
        }

        Map<String, Object> response = generalChatAssistantService.answerGeneralChat(
                payload,
                trimmed,
                task.workspaceId(),
                task.repositoryId(),
                task.docId(),
                true,
                true
        );

        String reply = response != null && response.get("reply") != null
                ? String.valueOf(response.get("reply"))
                : "";
        String provider = response != null && response.get("provider") != null
                ? String.valueOf(response.get("provider"))
                : "fallback";
        String model = response != null && response.get("model") != null
                ? String.valueOf(response.get("model"))
                : "LivingDocs Assistant";

        return new ChatProcessResult(reply, "GENERAL", null, provider, model, true);
    }

    public static List<Map<String, String>> loadRecentHistory(
            JdbcTemplate jdbcTemplate, Long conversationId, Long excludeMessageId) {
        if (jdbcTemplate == null || conversationId == null) {
            return List.of();
        }
        try {
            RowMapper<Map<String, String>> rowMapper = (rs, rowNum) -> Map.of(
                    "role", rs.getString("role") != null
                            ? rs.getString("role").trim().toLowerCase(Locale.ROOT)
                            : "user",
                    "content", rs.getString("content") != null ? rs.getString("content") : ""
            );
            List<Map<String, String>> rows;
            if (excludeMessageId != null) {
                String sql = """
                    SELECT role, content
                    FROM chat_messages
                    WHERE conversation_id = ?
                      AND status = 'COMPLETED'
                      AND message_id <> ?
                    ORDER BY created_at DESC, message_id DESC
                    LIMIT ?
                """;
                rows = jdbcTemplate.query(sql, rowMapper, conversationId, excludeMessageId, MAX_HISTORY_TURNS);
            } else {
                String sql = """
                    SELECT role, content
                    FROM chat_messages
                    WHERE conversation_id = ?
                      AND status = 'COMPLETED'
                    ORDER BY created_at DESC, message_id DESC
                    LIMIT ?
                """;
                rows = jdbcTemplate.query(sql, rowMapper, conversationId, MAX_HISTORY_TURNS);
            }
            List<Map<String, String>> chronological = new ArrayList<>(rows);
            Collections.reverse(chronological);
            return chronological;
        } catch (Exception ex) {
            log.debug("[DefaultChatMessageProcessor] Không thể tải lịch sử chat gần nhất cho conversation #{}: {}",
                    conversationId, ex.getMessage());
            return List.of();
        }
    }
}
