package com.example.livingdocs_backend.application.service;

import com.example.livingdocs_backend.application.dto.*;
import com.example.livingdocs_backend.domain.exception.AuthenticationException;
import com.example.livingdocs_backend.infrastructure.security.TenantAccessService;
import com.example.livingdocs_backend.infrastructure.worker.JobWorker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChatQueueService {

    public static final int MAX_MESSAGE_LENGTH = 16000;
    private static final int DEFAULT_MAX_ATTEMPTS = 3;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final NotificationService notificationService;

    public record ChatCompletionOutcome(
            ChatMessageDto assistantMessage,
            NotificationDto notification,
            long unreadCount
    ) {
    }

    private record ResolvedConversation(Long conversationId, Long repositoryId) {
    }

    public record StaleFailureOutcome(
            Long queueId,
            Long conversationId,
            Long userId,
            ChatMessageDto assistantMessage
    ) {
    }

    private static final RowMapper<ChatMessageDto> MESSAGE_ROW_MAPPER = (rs, rowNum) -> new ChatMessageDto(
            rs.getLong("message_id"),
            rs.getLong("conversation_id"),
            rs.getString("role"),
            rs.getString("content"),
            rs.getString("query_mode"),
            rs.getString("generated_sql"),
            rs.getString("provider"),
            rs.getString("model"),
            rs.getString("status"),
            rs.getString("error_message"),
            formatTimestamp(rs.getTimestamp("created_at"))
    );

    public void assertAiNotBlocked(Long userId) {
        if (userId == null) return;
        Boolean blocked = jdbcTemplate.query(
                "SELECT COALESCE(ai_blocked, FALSE) FROM users WHERE user_id = ?",
                rs -> rs.next() ? rs.getBoolean(1) : false,
                userId
        );
        if (Boolean.TRUE.equals(blocked)) {
            throw AuthenticationException.forbidden(
                    "AI_ACCESS_BLOCKED",
                    "Tài khoản của bạn đã bị quản trị viên khóa quyền sử dụng AI. Vui lòng liên hệ quản trị viên để được hỗ trợ."
            );
        }
    }

    public void recordDirectChatInteraction(Long userId,
                                            Long workspaceId,
                                            Long repositoryId,
                                            String source,
                                            String clientIp,
                                            String userMessage,
                                            String assistantReply,
                                            String provider,
                                            String model) {
        try {
            String safeSource = (source != null && !source.isBlank()) ? source : "DIRECT_CHAT";
            String safeIp = (clientIp != null && !clientIp.isBlank()) ? clientIp : "unknown";
            String q = userMessage != null ? userMessage.trim() : "";
            String a = assistantReply != null ? assistantReply.trim() : "";
            if (q.isEmpty()) return;

            transactionTemplate.executeWithoutResult(status -> {
                List<Long> existing = jdbcTemplate.query(
                        """
                            SELECT conversation_id
                            FROM chat_conversations
                            WHERE COALESCE(user_id, -1) = COALESCE(?, -1)
                              AND source = ?
                              AND COALESCE(client_ip, '') = ?
                            ORDER BY updated_at DESC, conversation_id DESC
                            LIMIT 1
                        """,
                        (rs, rowNum) -> rs.getLong("conversation_id"),
                        userId,
                        safeSource,
                        safeIp
                );
                Long convId;
                if (!existing.isEmpty()) {
                    convId = existing.get(0);
                    jdbcTemplate.update(
                            "UPDATE chat_conversations SET updated_at = CURRENT_TIMESTAMP WHERE conversation_id = ?",
                            convId
                    );
                } else {
                    convId = jdbcTemplate.queryForObject(
                            """
                                INSERT INTO chat_conversations (user_id, workspace_id, repository_id, title, client_ip, source)
                                VALUES (?, ?, ?, ?, ?, ?)
                                RETURNING conversation_id
                            """,
                            Long.class,
                            userId,
                            workspaceId,
                            repositoryId,
                            summarizeText(q, 80),
                            safeIp,
                            safeSource
                    );
                }
                boolean promptTooLong = q.length() > 5000;
                String violationReason = detectViolationReason(null, q, a);
                boolean hasViolation = violationReason != null;

                jdbcTemplate.update(
                        "INSERT INTO chat_messages (conversation_id, user_id, role, content, status, client_ip, is_violation, violation_reason) VALUES (?, ?, 'USER', ?, 'COMPLETED', ?, ?, ?)",
                        convId,
                        userId,
                        q,
                        safeIp,
                        promptTooLong,
                        promptTooLong ? "Câu hỏi vượt quá 1.500 token" : null
                );
                if (!a.isEmpty()) {
                    jdbcTemplate.update(
                            "INSERT INTO chat_messages (conversation_id, user_id, role, content, provider, model, status, client_ip, is_violation, violation_reason) VALUES (?, ?, 'ASSISTANT', ?, ?, ?, 'COMPLETED', ?, ?, ?)",
                            convId,
                            userId,
                            a,
                            provider,
                            model,
                            safeIp,
                            hasViolation,
                            violationReason
                    );
                }
                if (hasViolation) {
                    notifyAdminsOfViolation(userId, workspaceId, convId, violationReason, q);
                }
            });
        } catch (Exception ex) {
            log.debug("[ChatQueueService] Không thể ghi log direct chat: {}", ex.getMessage());
        }
    }

    private String detectViolationReason(String queryMode, String userText, String assistantText) {
        if ("ROLE_RESTRICTED".equalsIgnoreCase(queryMode)) {
            return "Hỏi dữ liệu vượt quá quyền vai trò";
        }
        if (userText != null && userText.length() > 5000) {
            return "Câu hỏi vượt quá 1.500 token";
        }
        String lower = assistantText != null ? assistantText.toLowerCase(Locale.ROOT) : "";
        if (lower.contains("không có quyền")
                || lower.contains("không được phép")
                || lower.contains("ngoài phạm vi")
                || lower.contains("vai trò hiện tại")) {
            return "Hỏi dữ liệu vượt quá quyền vai trò";
        }
        if (lower.contains("chỉ trả lời những gì liên quan")
                || lower.contains("chỉ hỗ trợ")
                || lower.contains("chỉ trả lời các câu hỏi")) {
            return "Hỏi ngoài phạm vi hệ thống";
        }
        return null;
    }

    private void notifyAdminsOfViolation(Long offenderUserId,
                                         Long workspaceId,
                                         Long conversationId,
                                         String reason,
                                         String questionPreview) {
        if (notificationService == null || offenderUserId == null || reason == null) return;
        try {
            List<Map<String, Object>> offenderRows = jdbcTemplate.queryForList(
                    "SELECT u.full_name, u.email, COALESCE(r.role_name, 'USER') AS role_name FROM users u LEFT JOIN roles r ON r.role_id = u.role_id WHERE u.user_id = ?",
                    offenderUserId
            );
            String actorLabel = "User #" + offenderUserId;
            if (!offenderRows.isEmpty()) {
                Map<String, Object> u = offenderRows.get(0);
                String name = u.get("full_name") != null ? String.valueOf(u.get("full_name")) : String.valueOf(u.get("email"));
                String role = String.valueOf(u.get("role_name"));
                actorLabel = name + " (" + role + ")";
            }

            List<Long> adminIds = jdbcTemplate.query(
                    """
                        SELECT DISTINCT u.user_id
                        FROM users u
                        JOIN roles r ON r.role_id = u.role_id
                        WHERE UPPER(r.role_name) = 'ADMIN'
                          AND UPPER(COALESCE(u.status, 'ACTIVE')) = 'ACTIVE'
                    """,
                    (rs, rowNum) -> rs.getLong("user_id")
            );
            String preview = summarizeText(questionPreview, 90);
            String msg = actorLabel + " — " + reason + (preview.isEmpty() ? "" : (": \"" + preview + "\""));
            for (Long adminId : adminIds) {
                if (Objects.equals(adminId, offenderUserId)) continue;
                notificationService.createNotification(
                        adminId,
                        workspaceId,
                        "AI_VIOLATION_ALERT",
                        "Phát hiện vi phạm sử dụng AI",
                        msg,
                        "CHAT_CONVERSATION",
                        conversationId
                );
            }
        } catch (Exception ex) {
            log.debug("[ChatQueueService] Không thể gửi thông báo vi phạm AI cho admin: {}", ex.getMessage());
        }
    }

    public ChatEnqueueResponse enqueueMessage(Long userId,
                                              Long workspaceId,
                                              Long conversationId,
                                              Long repositoryId,
                                              Long docId,
                                              String rawMessage) {
        return enqueueMessage(userId, workspaceId, conversationId, repositoryId, docId, rawMessage, null);
    }

    public ChatEnqueueResponse enqueueMessage(Long userId,
                                              Long workspaceId,
                                              Long conversationId,
                                              Long repositoryId,
                                              Long docId,
                                              String rawMessage,
                                              String clientIp) {
        return enqueueMessage(userId, workspaceId, conversationId, repositoryId, docId, rawMessage, clientIp, false);
    }

    public ChatEnqueueResponse enqueueMessage(Long userId,
                                              Long workspaceId,
                                              Long conversationId,
                                              Long repositoryId,
                                              Long docId,
                                              String rawMessage,
                                              String clientIp,
                                              boolean forceNew) {
        if (userId == null) {
            throw AuthenticationException.unauthorized("Vui lòng đăng nhập để gửi tin nhắn.");
        }
        String trimmed = rawMessage != null ? rawMessage.trim() : "";
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Nội dung tin nhắn không được để trống.");
        }
        if (trimmed.length() > MAX_MESSAGE_LENGTH) {
            throw new IllegalArgumentException("Nội dung tin nhắn vượt quá giới hạn " + MAX_MESSAGE_LENGTH + " ký tự.");
        }

        return transactionTemplate.execute(status -> {
            ResolvedConversation resolved = resolveOrCreateConversation(userId, workspaceId, conversationId, repositoryId, trimmed, clientIp, forceNew);
            Long targetConversationId = resolved.conversationId();
            Long effectiveRepositoryId = resolved.repositoryId();

            List<Long> msgIds = jdbcTemplate.query(
                    """
                        INSERT INTO chat_messages (conversation_id, user_id, role, content, status, client_ip)
                        VALUES (?, ?, 'USER', ?, 'COMPLETED', ?)
                        RETURNING message_id
                    """,
                    (rs, rowNum) -> rs.getLong("message_id"),
                    targetConversationId,
                    userId,
                    trimmed,
                    clientIp
            );
            Long userMessageId = msgIds.get(0);

            String payloadJson = serializePayload(trimmed);
            List<ChatEnqueueResponse> enqueued = jdbcTemplate.query(
                    """
                        INSERT INTO chat_message_queue (
                            conversation_id, user_message_id, user_id, workspace_id, repository_id, doc_id,
                            payload_json, status, attempts, max_attempts
                        )
                        VALUES (?, ?, ?, ?, ?, ?, ?, 'QUEUED', 0, ?)
                        RETURNING queue_id, created_at
                    """,
                    (rs, rowNum) -> new ChatEnqueueResponse(
                            rs.getLong("queue_id"),
                            targetConversationId,
                            userMessageId,
                            "QUEUED",
                            formatTimestamp(rs.getTimestamp("created_at"))
                    ),
                    targetConversationId,
                    userMessageId,
                    userId,
                    workspaceId,
                    effectiveRepositoryId,
                    docId,
                    payloadJson,
                    DEFAULT_MAX_ATTEMPTS
            );
            return enqueued.get(0);
        });
    }

    public ChatHistoryResponse getHistory(Long userId, Long conversationId, Long repositoryId, int limit) {
        if (userId == null) {
            throw AuthenticationException.unauthorized("Vui lòng đăng nhập để xem lịch sử trò chuyện.");
        }
        int safeLimit = Math.max(1, Math.min(limit, 200));

        Long targetConversationId;
        Long resolvedRepositoryId = repositoryId;

        if (conversationId != null) {
            List<Map<String, Object>> convRows = jdbcTemplate.query(
                    "SELECT conversation_id, user_id, repository_id FROM chat_conversations WHERE conversation_id = ? AND COALESCE(user_deleted, FALSE) = FALSE",
                    (rs, rowNum) -> {
                        Map<String, Object> m = new HashMap<>();
                        m.put("conversation_id", rs.getLong("conversation_id"));
                        m.put("user_id", rs.getLong("user_id"));
                        m.put("repository_id", rs.getObject("repository_id") != null ? rs.getLong("repository_id") : null);
                        return m;
                    },
                    conversationId
            );
            if (convRows.isEmpty()) {
                return new ChatHistoryResponse(null, repositoryId, 0, List.of());
            }
            Long ownerUserId = (Long) convRows.get(0).get("user_id");
            if (!Objects.equals(ownerUserId, userId)) {
                throw AuthenticationException.forbidden(
                        TenantAccessService.ERR_TENANT_DENIED,
                        "Bạn không có quyền xem lịch sử cuộc trò chuyện của người dùng khác."
                );
            }
            targetConversationId = (Long) convRows.get(0).get("conversation_id");
            Long storedRepositoryId = (Long) convRows.get(0).get("repository_id");
            if (repositoryId != null && storedRepositoryId != null && !Objects.equals(storedRepositoryId, repositoryId)) {
                throw new IllegalArgumentException("Cuộc trò chuyện này đang gắn với repository khác.");
            }
            resolvedRepositoryId = storedRepositoryId;
        } else {
            List<Map<String, Object>> convRows = repositoryId != null
                    ? jdbcTemplate.query(
                        """
                            SELECT conversation_id, repository_id
                            FROM chat_conversations
                            WHERE user_id = ? AND repository_id = ? AND COALESCE(user_deleted, FALSE) = FALSE
                            ORDER BY updated_at DESC, conversation_id DESC
                            LIMIT 1
                        """,
                        (rs, rowNum) -> {
                            Map<String, Object> m = new HashMap<>();
                            m.put("conversation_id", rs.getLong("conversation_id"));
                            m.put("repository_id", rs.getObject("repository_id") != null ? rs.getLong("repository_id") : null);
                            return m;
                        },
                        userId,
                        repositoryId
                    )
                    : jdbcTemplate.query(
                        """
                            SELECT conversation_id, repository_id
                            FROM chat_conversations
                            WHERE user_id = ? AND COALESCE(user_deleted, FALSE) = FALSE
                            ORDER BY updated_at DESC, conversation_id DESC
                            LIMIT 1
                        """,
                        (rs, rowNum) -> {
                            Map<String, Object> m = new HashMap<>();
                            m.put("conversation_id", rs.getLong("conversation_id"));
                            m.put("repository_id", rs.getObject("repository_id") != null ? rs.getLong("repository_id") : null);
                            return m;
                        },
                        userId
                    );
            if (convRows.isEmpty()) {
                return new ChatHistoryResponse(null, repositoryId, 0, List.of());
            }
            targetConversationId = (Long) convRows.get(0).get("conversation_id");
            resolvedRepositoryId = (Long) convRows.get(0).get("repository_id");
        }

        Integer pendingCount = jdbcTemplate.queryForObject(
                """
                    SELECT COUNT(*)
                    FROM chat_message_queue
                    WHERE user_id = ? AND conversation_id = ? AND status IN ('QUEUED', 'PROCESSING')
                """,
                Integer.class,
                userId,
                targetConversationId
        );

        List<ChatMessageDto> latestDesc = jdbcTemplate.query(
                """
                    SELECT message_id, conversation_id, role, content, query_mode, generated_sql,
                           provider, model, status, error_message, created_at
                    FROM chat_messages
                    WHERE conversation_id = ? AND user_id = ?
                    ORDER BY created_at DESC, message_id DESC
                    LIMIT ?
                """,
                MESSAGE_ROW_MAPPER,
                targetConversationId,
                userId,
                safeLimit
        );

        List<ChatMessageDto> chronological = new ArrayList<>(latestDesc);
        Collections.reverse(chronological);

        return new ChatHistoryResponse(
                targetConversationId,
                resolvedRepositoryId,
                pendingCount != null ? pendingCount : 0,
                chronological
        );
    }

    public List<Map<String, Object>> listUserConversations(Long userId, Long repositoryId) {
        if (userId == null) {
            throw AuthenticationException.unauthorized("Vui lòng đăng nhập để xem danh sách cuộc trò chuyện.");
        }
        String sql = repositoryId != null
                ? """
                    SELECT c.conversation_id, c.title, c.repository_id, c.updated_at,
                           (SELECT COUNT(*) FROM chat_messages m WHERE m.conversation_id = c.conversation_id) AS message_count
                    FROM chat_conversations c
                    WHERE c.user_id = ? AND c.repository_id = ? AND COALESCE(c.user_deleted, FALSE) = FALSE
                    ORDER BY c.updated_at DESC, c.conversation_id DESC
                    LIMIT 30
                """
                : """
                    SELECT c.conversation_id, c.title, c.repository_id, c.updated_at,
                           (SELECT COUNT(*) FROM chat_messages m WHERE m.conversation_id = c.conversation_id) AS message_count
                    FROM chat_conversations c
                    WHERE c.user_id = ? AND COALESCE(c.user_deleted, FALSE) = FALSE
                    ORDER BY c.updated_at DESC, c.conversation_id DESC
                    LIMIT 30
                """;
        return repositoryId != null
                ? jdbcTemplate.query(sql, (rs, rowNum) -> mapConversationSummary(rs), userId, repositoryId)
                : jdbcTemplate.query(sql, (rs, rowNum) -> mapConversationSummary(rs), userId);
    }

    private Map<String, Object> mapConversationSummary(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("conversationId", rs.getLong("conversation_id"));
        item.put("title", rs.getString("title"));
        item.put("repositoryId", rs.getObject("repository_id") != null ? rs.getLong("repository_id") : null);
        item.put("messageCount", rs.getInt("message_count"));
        java.sql.Timestamp updated = rs.getTimestamp("updated_at");
        item.put("updatedAt", formatTimestamp(updated));
        return item;
    }

    public int clearHistory(Long userId, Long conversationId) {
        if (userId == null) {
            throw AuthenticationException.unauthorized("Vui lòng đăng nhập để xóa lịch sử trò chuyện.");
        }
        if (conversationId != null) {
            List<Long> owners = jdbcTemplate.query(
                    "SELECT user_id FROM chat_conversations WHERE conversation_id = ?",
                    (rs, rowNum) -> rs.getLong("user_id"),
                    conversationId
            );
            if (!owners.isEmpty() && !Objects.equals(owners.get(0), userId)) {
                throw AuthenticationException.forbidden(
                        TenantAccessService.ERR_TENANT_DENIED,
                        "Bạn không có quyền xóa cuộc trò chuyện của người dùng khác."
                );
            }
            // Soft-delete ở phía người dùng: Admin vẫn xem được toàn bộ lịch sử & token trong Nhật ký chat AI
            return jdbcTemplate.update(
                    "UPDATE chat_conversations SET user_deleted = TRUE WHERE conversation_id = ? AND user_id = ?",
                    conversationId,
                    userId
            );
        }
        return jdbcTemplate.update("UPDATE chat_conversations SET user_deleted = TRUE WHERE user_id = ?", userId);
    }

    public List<StaleFailureOutcome> recoverExpiredStaleLocks(int staleLockSeconds) {
        int safeStaleSeconds = Math.max(10, staleLockSeconds);
        List<StaleFailureOutcome> result = transactionTemplate.execute(status -> failExpiredStaleLocksInternal(safeStaleSeconds));
        return result != null ? result : List.of();
    }

    public Optional<QueuedChatTask> claimNextReadyTask(int staleLockSeconds) {
        int safeStaleSeconds = Math.max(10, staleLockSeconds);
        return transactionTemplate.execute(status -> {
            failExpiredStaleLocksInternal(safeStaleSeconds);

            jdbcTemplate.update(
                    """
                        UPDATE chat_message_queue
                        SET status = 'QUEUED',
                            locked_at = NULL,
                            next_retry_at = CURRENT_TIMESTAMP,
                            last_error = COALESCE(last_error, 'Recovered stale PROCESSING lock'),
                            updated_at = CURRENT_TIMESTAMP
                        WHERE status = 'PROCESSING'
                          AND attempts < max_attempts
                          AND locked_at < CURRENT_TIMESTAMP - (? * INTERVAL '1 second')
                    """,
                    safeStaleSeconds
            );

            String claimSql = """
                WITH next_task AS (
                    SELECT q.queue_id
                    FROM chat_message_queue q
                    WHERE q.status = 'QUEUED'
                      AND (q.next_retry_at IS NULL OR q.next_retry_at <= CURRENT_TIMESTAMP)
                      AND NOT EXISTS (
                          SELECT 1
                          FROM chat_message_queue p
                          WHERE p.conversation_id = q.conversation_id
                            AND (
                                p.status = 'PROCESSING'
                                OR (
                                    p.status = 'QUEUED'
                                    AND (
                                        p.created_at < q.created_at
                                        OR (p.created_at = q.created_at AND p.queue_id < q.queue_id)
                                    )
                                )
                            )
                      )
                    ORDER BY q.created_at ASC, q.queue_id ASC
                    LIMIT 1
                    FOR UPDATE OF q SKIP LOCKED
                )
                UPDATE chat_message_queue q
                SET status = 'PROCESSING',
                    attempts = q.attempts + 1,
                    locked_at = CURRENT_TIMESTAMP,
                    updated_at = CURRENT_TIMESTAMP
                FROM next_task
                WHERE q.queue_id = next_task.queue_id
                RETURNING q.queue_id, q.conversation_id, q.user_message_id, q.user_id,
                          COALESCE(q.workspace_id, (SELECT c.workspace_id FROM chat_conversations c WHERE c.conversation_id = q.conversation_id)) AS workspace_id,
                          COALESCE(q.repository_id, (SELECT c.repository_id FROM chat_conversations c WHERE c.conversation_id = q.conversation_id)) AS repository_id,
                          q.doc_id, q.payload_json,
                          q.attempts, q.max_attempts
            """;

            List<QueuedChatTask> claimed = jdbcTemplate.query(claimSql, (rs, rowNum) -> {
                String payloadJson = rs.getString("payload_json");
                return new QueuedChatTask(
                        rs.getLong("queue_id"),
                        rs.getLong("conversation_id"),
                        rs.getLong("user_message_id"),
                        rs.getLong("user_id"),
                        rs.getObject("workspace_id") != null ? rs.getLong("workspace_id") : null,
                        rs.getObject("repository_id") != null ? rs.getLong("repository_id") : null,
                        rs.getObject("doc_id") != null ? rs.getLong("doc_id") : null,
                        extractMessageFromPayload(payloadJson),
                        rs.getInt("attempts"),
                        rs.getInt("max_attempts")
                );
            });

            return claimed.isEmpty() ? Optional.empty() : Optional.of(claimed.get(0));
        });
    }

    private List<StaleFailureOutcome> failExpiredStaleLocksInternal(int safeStaleSeconds) {
        List<Map<String, Object>> expiredRows = jdbcTemplate.query(
                """
                    UPDATE chat_message_queue
                    SET status = 'FAILED',
                        locked_at = NULL,
                        next_retry_at = NULL,
                        last_error = 'Message processing timed out',
                        updated_at = CURRENT_TIMESTAMP
                    WHERE status = 'PROCESSING'
                      AND attempts >= max_attempts
                      AND locked_at < CURRENT_TIMESTAMP - (? * INTERVAL '1 second')
                    RETURNING queue_id, conversation_id, user_id, last_error
                """,
                (rs, rowNum) -> {
                    Map<String, Object> row = new HashMap<>();
                    row.put("queue_id", rs.getLong("queue_id"));
                    row.put("conversation_id", rs.getLong("conversation_id"));
                    row.put("user_id", rs.getLong("user_id"));
                    row.put("last_error", rs.getString("last_error"));
                    return row;
                },
                safeStaleSeconds
        );
        if (expiredRows.isEmpty()) {
            return List.of();
        }

        List<StaleFailureOutcome> outcomes = new ArrayList<>(expiredRows.size());
        String timeoutMessage = "Xin lỗi, yêu cầu đã hết thời gian xử lý. Vui lòng thử lại sau.";
        for (Map<String, Object> row : expiredRows) {
            Long queueId = (Long) row.get("queue_id");
            Long conversationId = (Long) row.get("conversation_id");
            Long userId = (Long) row.get("user_id");
            String lastError = row.get("last_error") != null ? String.valueOf(row.get("last_error")) : "Message processing timed out";

            List<ChatMessageDto> failedMsgs = jdbcTemplate.query(
                    """
                        INSERT INTO chat_messages (
                            conversation_id, user_id, role, content, query_mode, status, error_message
                        )
                        VALUES (?, ?, 'ASSISTANT', ?, 'ERROR', 'FAILED', ?)
                        RETURNING message_id, conversation_id, role, content, query_mode, generated_sql,
                                  provider, model, status, error_message, created_at
                    """,
                    MESSAGE_ROW_MAPPER,
                    conversationId,
                    userId,
                    timeoutMessage,
                    lastError
            );
            jdbcTemplate.update(
                    "UPDATE chat_conversations SET updated_at = CURRENT_TIMESTAMP WHERE conversation_id = ?",
                    conversationId
            );
            if (!failedMsgs.isEmpty()) {
                outcomes.add(new StaleFailureOutcome(queueId, conversationId, userId, failedMsgs.get(0)));
            }
        }
        return outcomes;
    }

    public ChatCompletionOutcome completeTask(QueuedChatTask task, ChatProcessResult result) {
        return transactionTemplate.execute(status -> {
            List<String> latestUserMsgs = jdbcTemplate.query(
                    "SELECT content FROM chat_messages WHERE conversation_id = ? AND role = 'USER' ORDER BY message_id DESC LIMIT 1",
                    (rs, rowNum) -> rs.getString("content"),
                    task.conversationId()
            );
            String latestQuestion = latestUserMsgs.isEmpty() ? "" : latestUserMsgs.get(0);
            String violationReason = detectViolationReason(result.queryMode(), latestQuestion, result.reply());
            boolean hasViolation = violationReason != null;

            List<ChatMessageDto> inserted = jdbcTemplate.query(
                    """
                        INSERT INTO chat_messages (
                            conversation_id, user_id, role, content, query_mode, generated_sql, provider, model, status, is_violation, violation_reason
                        )
                        VALUES (?, ?, 'ASSISTANT', ?, ?, ?, ?, ?, 'COMPLETED', ?, ?)
                        RETURNING message_id, conversation_id, role, content, query_mode, generated_sql,
                                  provider, model, status, error_message, created_at
                    """,
                    MESSAGE_ROW_MAPPER,
                    task.conversationId(),
                    task.userId(),
                    result.reply(),
                    result.queryMode(),
                    result.generatedSql(),
                    result.provider(),
                    result.model(),
                    hasViolation,
                    violationReason
            );
            ChatMessageDto assistantMsg = inserted.get(0);

            if (hasViolation) {
                notifyAdminsOfViolation(task.userId(), task.workspaceId(), task.conversationId(), violationReason, latestQuestion);
            }

            jdbcTemplate.update(
                    "UPDATE chat_conversations SET updated_at = CURRENT_TIMESTAMP WHERE conversation_id = ?",
                    task.conversationId()
            );

            jdbcTemplate.update(
                    """
                        UPDATE chat_message_queue
                        SET status = 'COMPLETED',
                            locked_at = NULL,
                            last_error = NULL,
                            next_retry_at = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE queue_id = ?
                    """,
                    task.queueId()
            );

            NotificationDto notification = null;
            if (result.dataRetrievalSuccess()) {
                String notifSummary = summarizeText(result.reply(), 160);
                notification = notificationService.createNotification(
                        task.userId(),
                        task.workspaceId(),
                        "ZAZA_CHAT_SUCCESS",
                        "ZAZA AI đã trả lời câu hỏi của bạn",
                        notifSummary,
                        "CHAT_CONVERSATION",
                        task.conversationId()
                );
            }
            long unreadCount = notificationService.countUnreadForUser(task.userId());

            return new ChatCompletionOutcome(assistantMsg, notification, unreadCount);
        });
    }

    public Optional<ChatMessageDto> failOrRetryTask(QueuedChatTask task, Throwable ex, boolean nonRetryable) {
        String errorDetails = extractTruncatedError(ex);
        boolean shouldRetry = !nonRetryable && task.attempts() < task.maxAttempts();

        return transactionTemplate.execute(status -> {
            if (shouldRetry) {
                long backoffSeconds = JobWorker.calculateExponentialBackoff(task.attempts());
                jdbcTemplate.update(
                        """
                            UPDATE chat_message_queue
                            SET status = 'QUEUED',
                                locked_at = NULL,
                                next_retry_at = CURRENT_TIMESTAMP + (? * INTERVAL '1 second'),
                                last_error = ?,
                                updated_at = CURRENT_TIMESTAMP
                            WHERE queue_id = ?
                        """,
                        backoffSeconds,
                        errorDetails,
                        task.queueId()
                );
                return Optional.empty();
            }

            jdbcTemplate.update(
                    """
                        UPDATE chat_message_queue
                        SET status = 'FAILED',
                            locked_at = NULL,
                            next_retry_at = NULL,
                            last_error = ?,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE queue_id = ?
                    """,
                    errorDetails,
                    task.queueId()
            );

            String fallbackContent = nonRetryable && ex != null && ex.getMessage() != null && !ex.getMessage().isBlank()
                    ? ex.getMessage()
                    : "Xin lỗi, hệ thống không thể xử lý yêu cầu này lúc này. Vui lòng thử lại sau.";
            String safeClientError = (ex != null && ex.getMessage() != null && !ex.getMessage().isBlank())
                    ? summarizeText(ex.getMessage(), 500)
                    : "Processing failed";

            List<ChatMessageDto> failedMsgs = jdbcTemplate.query(
                    """
                        INSERT INTO chat_messages (
                            conversation_id, user_id, role, content, query_mode, status, error_message
                        )
                        VALUES (?, ?, 'ASSISTANT', ?, 'ERROR', 'FAILED', ?)
                        RETURNING message_id, conversation_id, role, content, query_mode, generated_sql,
                                  provider, model, status, error_message, created_at
                    """,
                    MESSAGE_ROW_MAPPER,
                    task.conversationId(),
                    task.userId(),
                    fallbackContent,
                    safeClientError
            );

            jdbcTemplate.update(
                    "UPDATE chat_conversations SET updated_at = CURRENT_TIMESTAMP WHERE conversation_id = ?",
                    task.conversationId()
            );

            return Optional.of(failedMsgs.get(0));
        });
    }

    private ResolvedConversation resolveOrCreateConversation(Long userId,
                                                             Long workspaceId,
                                                             Long conversationId,
                                                             Long repositoryId,
                                                             String firstMessage,
                                                             String clientIp,
                                                             boolean forceNew) {
        if (conversationId != null) {
            List<Map<String, Object>> convRows = jdbcTemplate.query(
                    "SELECT conversation_id, user_id, repository_id FROM chat_conversations WHERE conversation_id = ? AND COALESCE(user_deleted, FALSE) = FALSE",
                    (rs, rowNum) -> {
                        Map<String, Object> m = new HashMap<>();
                        m.put("conversation_id", rs.getLong("conversation_id"));
                        m.put("user_id", rs.getLong("user_id"));
                        m.put("repository_id", rs.getObject("repository_id") != null ? rs.getLong("repository_id") : null);
                        return m;
                    },
                    conversationId
            );
            if (convRows.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy cuộc trò chuyện #" + conversationId);
            }
            Long ownerUserId = (Long) convRows.get(0).get("user_id");
            if (!Objects.equals(ownerUserId, userId)) {
                throw AuthenticationException.forbidden(
                        TenantAccessService.ERR_TENANT_DENIED,
                        "Bạn không có quyền gửi tin nhắn vào cuộc trò chuyện của người dùng khác."
                );
            }
            Long existingRepoId = (Long) convRows.get(0).get("repository_id");
            if (repositoryId != null && existingRepoId != null && !Objects.equals(existingRepoId, repositoryId)) {
                throw new IllegalArgumentException("Cuộc trò chuyện này đang gắn với repository khác.");
            }
            if (existingRepoId == null && repositoryId != null) {
                jdbcTemplate.update(
                        "UPDATE chat_conversations SET repository_id = ? WHERE conversation_id = ?",
                        repositoryId,
                        conversationId
                );
            }
            jdbcTemplate.update(
                    "UPDATE chat_conversations SET updated_at = CURRENT_TIMESTAMP, client_ip = COALESCE(?, client_ip) WHERE conversation_id = ?",
                    clientIp,
                    conversationId
            );
            return new ResolvedConversation(conversationId, repositoryId != null ? repositoryId : existingRepoId);
        }

        List<Long> existing = forceNew ? List.of() : (repositoryId != null
                ? jdbcTemplate.query(
                    """
                        SELECT conversation_id
                        FROM chat_conversations
                        WHERE user_id = ? AND repository_id = ? AND COALESCE(user_deleted, FALSE) = FALSE
                        ORDER BY updated_at DESC, conversation_id DESC
                        LIMIT 1
                    """,
                    (rs, rowNum) -> rs.getLong("conversation_id"),
                    userId,
                    repositoryId
                )
                : jdbcTemplate.query(
                    """
                        SELECT conversation_id
                        FROM chat_conversations
                        WHERE user_id = ? AND repository_id IS NULL AND COALESCE(user_deleted, FALSE) = FALSE
                        ORDER BY updated_at DESC, conversation_id DESC
                        LIMIT 1
                    """,
                    (rs, rowNum) -> rs.getLong("conversation_id"),
                    userId
                ));

        if (!existing.isEmpty()) {
            Long foundId = existing.get(0);
            jdbcTemplate.update(
                    "UPDATE chat_conversations SET updated_at = CURRENT_TIMESTAMP, client_ip = COALESCE(?, client_ip) WHERE conversation_id = ?",
                    clientIp,
                    foundId
            );
            return new ResolvedConversation(foundId, repositoryId);
        }

        String title = summarizeText(firstMessage, 80);
        List<Long> created = jdbcTemplate.query(
                """
                    INSERT INTO chat_conversations (user_id, workspace_id, repository_id, title, client_ip, source)
                    VALUES (?, ?, ?, ?, ?, 'ZAZA_CHAT')
                    RETURNING conversation_id
                """,
                (rs, rowNum) -> rs.getLong("conversation_id"),
                userId,
                workspaceId,
                repositoryId,
                title,
                clientIp
        );
        return new ResolvedConversation(created.get(0), repositoryId);
    }

    private String serializePayload(String message) {
        try {
            return objectMapper.writeValueAsString(Map.of("message", message));
        } catch (Exception ex) {
            throw new IllegalStateException("Không thể mã hóa payload tin nhắn", ex);
        }
    }

    private String extractMessageFromPayload(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return "";
        }
        try {
            JsonNode node = objectMapper.readTree(payloadJson);
            if (node != null && node.has("message") && !node.get("message").isNull()) {
                return node.get("message").asText("");
            }
            if (node != null && node.isTextual()) {
                return node.asText("");
            }
        } catch (Exception ex) {
            log.debug("[ChatQueueService] payload_json không phải JSON hợp lệ: {}", ex.getMessage());
            return "";
        }
        return "";
    }

    private static String extractTruncatedError(Throwable ex) {
        if (ex == null) {
            return "Unknown error";
        }
        StringWriter sw = new StringWriter();
        ex.printStackTrace(new PrintWriter(sw));
        String full = sw.toString();
        return full.length() > 2000 ? full.substring(0, 2000) : full;
    }

    private static String summarizeText(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        String clean = text.replaceAll("\\s+", " ").trim();
        if (clean.length() <= maxLen) {
            return clean;
        }
        return clean.substring(0, Math.max(1, maxLen - 3)) + "...";
    }

    private static String formatTimestamp(Timestamp ts) {
        return ts != null ? ts.toInstant().toString() : Instant.now().toString();
    }
}
