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
import java.util.Optional;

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

    private static final int MAX_MESSAGE_LENGTH = 16000;

    private final TextToSqlService textToSqlService;
    private final SqlSafetyValidator sqlSafetyValidator;
    private final SafeSqlExecutorService safeSqlExecutorService;
    private final DefaultChatMessageProcessor defaultChatMessageProcessor;

    @Autowired(required = false)
    private JdbcTemplate jdbcTemplate;

    @Autowired(required = false)
    private GeminiDirectClient geminiDirectClient;

    @Autowired(required = false)
    private GeneralChatAssistantService generalChatAssistantService;

    @Autowired(required = false)
    private AdminAiActionService adminAiActionService;

    @Override
    public ChatProcessResult process(QueuedChatTask task) {
        if (task == null || task.message() == null || task.message().trim().isEmpty()) {
            throw new IllegalArgumentException("Nội dung tin nhắn không được để trống.");
        }
        String trimmed = task.message().trim();
        if (trimmed.length() > MAX_MESSAGE_LENGTH) {
            throw new IllegalArgumentException("Nội dung tin nhắn vượt quá giới hạn " + MAX_MESSAGE_LENGTH + " ký tự.");
        }

        String activeRole = resolveActiveRole(task.userId());
        if ("ADMIN".equals(activeRole) && adminAiActionService != null) {
            Optional<ChatProcessResult> adminAction = adminAiActionService.tryPrepareAdminAction(trimmed, task.userId());
            if (adminAction.isPresent()) {
                return adminAction.get();
            }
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

        String userRole = resolveActiveRole(task.userId());
        SqlSafetyValidator.ValidatedSql validated;
        try {
            validated = sqlSafetyValidator.validateForRole(decision.sql(), userRole);
        } catch (SecurityException ex) {
            log.info("[TextToSqlChatMessageProcessor] Chặn truy vấn SQL ngoài quyền role={} userId={}: {}",
                    userRole, task.userId(), ex.getMessage());
            return answerRestrictedQuestionWithPublicContext(task, trimmed, history, userRole, ex.getMessage());
        }

        boolean globalAdminScope = task.workspaceId() == null && "ADMIN".equals(userRole);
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

    private ChatProcessResult answerRestrictedQuestionWithPublicContext(
            QueuedChatTask task,
            String message,
            List<Map<String, String>> history,
            String userRole,
            String reason) {
        if (generalChatAssistantService == null) {
            return new ChatProcessResult(
                    "Vai trò hiện tại không có quyền truy vấn thông tin hệ thống này. Vui lòng liên hệ quản trị viên nếu cần hỗ trợ.",
                    "ROLE_RESTRICTED",
                    null,
                    "policy",
                    "Role Guard",
                    true
            );
        }
        Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("message", message);
        if (!history.isEmpty()) {
            payload.put("history", history);
        }
        payload.put("role_restriction_note",
                "Người dùng đang có vai trò " + userRole + " và KHÔNG có quyền truy vấn dữ liệu thống kê hệ thống, nhân sự hoặc nhóm. "
                        + "Chỉ trả lời dựa trên tri thức mặc định được cấu hình sẵn nếu có thông tin phù hợp; "
                        + "nếu không có, hãy từ chối lịch sự rằng vai trò hiện tại không có quyền xem thông tin này. "
                        + "TUYỆT ĐỐI KHÔNG tiết lộ tên bảng, tên view, tên cột, câu lệnh SQL hay tên chức năng cấu hình nội bộ trong câu trả lời.");

        Map<String, Object> resp = generalChatAssistantService.answerGeneralChat(
                payload, message, task.workspaceId(), task.repositoryId(), task.docId(), false, true);
        String reply = resp != null && resp.get("reply") != null
                ? String.valueOf(resp.get("reply"))
                : "Vai trò **" + userRole + "** không có quyền truy vấn thông tin hệ thống này.";
        String provider = resp != null && resp.get("provider") != null ? String.valueOf(resp.get("provider")) : "policy";
        String model = resp != null && resp.get("model") != null ? String.valueOf(resp.get("model")) : "Role Guard";
        return new ChatProcessResult(reply, "ROLE_RESTRICTED", null, provider, model, true);
    }

    private String resolveActiveRole(Long userId) {
        if (jdbcTemplate == null || userId == null) {
            return "DEVELOPER";
        }
        try {
            String role = jdbcTemplate.queryForObject(
                    """
                        SELECT UPPER(COALESCE(r.role_name, 'DEVELOPER'))
                        FROM public.users u
                        LEFT JOIN public.roles r ON r.role_id = u.role_id
                        WHERE u.user_id = ?
                          AND UPPER(COALESCE(u.status, 'ACTIVE')) = 'ACTIVE'
                    """,
                    String.class,
                    userId
            );
            if (role == null || role.isBlank()) {
                return "DEVELOPER";
            }
            return role.startsWith("ROLE_") ? role.substring(5) : role;
        } catch (Exception ex) {
            log.debug("[TextToSqlChatMessageProcessor] Không thể xác định role cho user #{}: {}", userId, ex.getMessage());
            return "DEVELOPER";
        }
    }
}
