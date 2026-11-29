package com.example.livingdocs_backend.application.service;

import com.example.livingdocs_backend.application.dto.ChatProcessResult;
import com.example.livingdocs_backend.application.dto.QueuedChatTask;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * Primary queued chat processor routing between privacy-preserving Text-to-SQL
 * (with Java-only execution & Markdown formatting) and DefaultChatMessageProcessor (RAG).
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

    @Override
    public ChatProcessResult process(QueuedChatTask task) {
        if (task == null || task.message() == null || task.message().trim().isEmpty()) {
            throw new IllegalArgumentException("Nội dung tin nhắn không được để trống.");
        }
        String trimmed = task.message().trim();
        if (trimmed.length() > MAX_MESSAGE_LENGTH) {
            throw new IllegalArgumentException("Nội dung tin nhắn vượt quá giới hạn " + MAX_MESSAGE_LENGTH + " ký tự.");
        }

        TextToSqlService.TextToSqlDecision decision = textToSqlService.generateSqlOrRoute(
                trimmed,
                task.workspaceId(),
                task.repositoryId(),
                task.userId()
        );

        if (!"SQL_QUERY".equalsIgnoreCase(decision.intent())) {
            return defaultChatMessageProcessor.process(task);
        }

        SqlSafetyValidator.ValidatedSql validated = sqlSafetyValidator.validate(decision.sql());
        List<Map<String, Object>> rows = safeSqlExecutorService.executeReadOnly(
                validated,
                task.userId(),
                task.workspaceId(),
                task.repositoryId()
        );
        String markdownReply = safeSqlExecutorService.formatResultAsMarkdown(rows);

        return new ChatProcessResult(
                markdownReply,
                "TEXT_TO_SQL",
                validated.sql(),
                decision.provider(),
                decision.model(),
                true
        );
    }
}
