package com.example.livingdocs_backend.application.service;

import com.example.livingdocs_backend.application.dto.ChatProcessResult;
import com.example.livingdocs_backend.application.dto.QueuedChatTask;
import com.example.livingdocs_backend.infrastructure.ai.GeminiDirectClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Primary queued chat processor routing between privacy-preserving Text-to-SQL
 * (with Java-only execution, conversation memory & natural-language synthesis)
 * and DefaultChatMessageProcessor (RAG).
 */
@Slf4j
@Service
@Primary
@RequiredArgsConstructor
public class TextToSqlChatMessageProcessor implements ChatMessageProcessor {

    private static final int MAX_MESSAGE_LENGTH = 4000;

    private final TextToSqlService textToSqlService;
    private final SqlSafetyValidator sqlSafetyValidator;
    private final SafeSqlExecutorService safeSqlExecutorService;
    private final DefaultChatMessageProcessor defaultChatMessageProcessor;

    @Autowired(required = false)
    private JdbcTemplate jdbcTemplate;

    @Autowired(required = false)
    private GeminiDirectClient geminiDirectClient;

    @Override
    public ChatProcessResult process(QueuedChatTask task) {
        if (task == null || task.message() == null || task.message().trim().isEmpty()) {
            throw new IllegalArgumentException("Nội dung tin nhắn không được để trống.");
        }
        String trimmed = task.message().trim();
        if (trimmed.length() > MAX_MESSAGE_LENGTH) {
            throw new IllegalArgumentException("Nội dung tin nhắn vượt quá giới hạn " + MAX_MESSAGE_LENGTH + " ký tự.");
        }

        List<Map<String, String>> history = jdbcTemplate != null
                ? DefaultChatMessageProcessor.loadRecentHistory(jdbcTemplate, task.conversationId(), task.userMessageId())
                : Collections.emptyList();

        TextToSqlService.TextToSqlDecision decision = history.isEmpty()
                ? textToSqlService.generateSqlOrRoute(trimmed, task.workspaceId(), task.repositoryId(), task.userId())
                : textToSqlService.generateSqlOrRoute(trimmed, task.workspaceId(), task.repositoryId(), task.userId(), history);

        if (!"SQL_QUERY".equalsIgnoreCase(decision.intent())) {
            return defaultChatMessageProcessor.process(task);
        }

        SqlSafetyValidator.ValidatedSql validated = sqlSafetyValidator.validate(decision.sql());
        boolean globalAdminScope = task.workspaceId() == null && isActiveGlobalAdmin(task.userId());
        List<Map<String, Object>> rows = globalAdminScope
                ? safeSqlExecutorService.executeReadOnlyGlobal(validated, task.userId(), task.repositoryId())
                : safeSqlExecutorService.executeReadOnly(validated, task.userId(), task.workspaceId(), task.repositoryId());

        String markdownReply = safeSqlExecutorService.formatResultAsMarkdown(rows);
        String finalReply = markdownReply;
        if (geminiDirectClient != null && geminiDirectClient.isAvailable(task.workspaceId())) {
            finalReply = geminiDirectClient
                    .formatSqlResultNaturally(trimmed, validated.sql(), markdownReply, history, task.workspaceId(), globalAdminScope)
                    .filter(StringUtils::hasText)
                    .orElse(markdownReply);
        }

        return new ChatProcessResult(
                finalReply,
                "TEXT_TO_SQL",
                validated.sql(),
                decision.provider(),
                decision.model(),
                true
        );
    }

    private boolean isActiveGlobalAdmin(Long userId) {
        if (jdbcTemplate == null || userId == null) {
            return false;
        }
        try {
            Integer count = jdbcTemplate.queryForObject(
                    """
                        SELECT COUNT(*)
                        FROM public.users u
                        LEFT JOIN public.roles r ON r.role_id = u.role_id
                        WHERE u.user_id = ?
                          AND UPPER(COALESCE(u.status, 'ACTIVE')) = 'ACTIVE'
                          AND UPPER(COALESCE(r.role_name, '')) IN ('ADMIN', 'ROLE_ADMIN')
                    """,
                    Integer.class,
                    userId
            );
            return count != null && count > 0;
        } catch (Exception ex) {
            log.debug("[TextToSqlChatMessageProcessor] Không thể xác minh ADMIN global scope cho user #{}: {}", userId, ex.getMessage());
            return false;
        }
    }
}
