package com.example.livingdocs_backend.infrastructure.web.controller;

import com.example.livingdocs_backend.application.port.AuditServicePort;
import com.example.livingdocs_backend.application.service.NotificationService;
import com.example.livingdocs_backend.domain.model.AuditAction;
import com.example.livingdocs_backend.infrastructure.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.util.*;

@Slf4j
@RestController
@RequestMapping("/api/v1/admin/ai-chat-logs")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminChatAuditController {

    private static final String VIOLATION_SQL_PREDICATE = """
        (COALESCE(m.is_violation, FALSE) = TRUE
         OR UPPER(COALESCE(m.query_mode, '')) IN ('ROLE_RESTRICTED', 'PUBLIC_CONTEXT_FALLBACK')
         OR (m.role = 'USER' AND LENGTH(COALESCE(m.content, '')) > 5000)
         OR (m.role = 'ASSISTANT' AND (
                LOWER(COALESCE(m.content, '')) LIKE '%không có quyền%'
             OR LOWER(COALESCE(m.content, '')) LIKE '%không được phép%'
             OR LOWER(COALESCE(m.content, '')) LIKE '%ngoài phạm vi%'
             OR LOWER(COALESCE(m.content, '')) LIKE '%vai trò hiện tại%'
             OR LOWER(COALESCE(m.content, '')) LIKE '%chỉ trả lời%'
             OR LOWER(COALESCE(m.content, '')) LIKE '%chỉ hỗ trợ%'
         )))
    """;

    private static final String TOKEN_EXPR_SQL =
            "CASE WHEN COALESCE(m.token_count, 0) > 0 THEN m.token_count ELSE GREATEST(1, CAST(CEIL(LENGTH(COALESCE(m.content, '')) / 3.5) AS INTEGER)) END";

    private final JdbcTemplate jdbcTemplate;

    @Autowired(required = false)
    private NotificationService notificationService;

    @Autowired(required = false)
    private AuditServicePort auditServicePort;

    @GetMapping
    public ResponseEntity<List<Map<String, Object>>> listSessions(
            @RequestParam(required = false, defaultValue = "") String search,
            @RequestParam(required = false, defaultValue = "100") int limit
    ) {
        int safeLimit = Math.max(1, Math.min(limit, 300));
        String q = search != null ? search.trim().toLowerCase(Locale.ROOT) : "";
        String like = "%" + q + "%";

        String sql = """
            SELECT
                c.conversation_id,
                c.user_id,
                u.email AS user_email,
                u.full_name AS user_name,
                COALESCE(r.role_name, 'GUEST') AS user_role,
                COALESCE(u.ai_blocked, FALSE) AS ai_blocked,
                u.ai_warning_message,
                COALESCE(NULLIF(NULLIF(c.client_ip, ''), 'unknown'), (
                    SELECT NULLIF(NULLIF(m.client_ip, ''), 'unknown')
                    FROM chat_messages m
                    WHERE m.conversation_id = c.conversation_id AND m.client_ip IS NOT NULL
                    ORDER BY m.message_id DESC LIMIT 1
                )) AS client_ip,
                COALESCE(c.source, 'ZAZA_CHAT') AS source,
                COALESCE(c.user_deleted, FALSE) AS user_deleted,
                c.title,
                c.created_at,
                c.updated_at,
                (SELECT COUNT(*) FROM chat_messages m WHERE m.conversation_id = c.conversation_id) AS message_count,
                (SELECT COALESCE(SUM(""" + TOKEN_EXPR_SQL + """
                    ), 0) FROM chat_messages m WHERE m.conversation_id = c.conversation_id) AS total_tokens,
                (SELECT COUNT(*) FROM chat_messages m WHERE m.conversation_id = c.conversation_id AND """ + VIOLATION_SQL_PREDICATE + """
                    ) AS violation_count,
                (SELECT m.content FROM chat_messages m
                 WHERE m.conversation_id = c.conversation_id AND m.role = 'USER'
                 ORDER BY m.message_id DESC LIMIT 1) AS last_question
            FROM chat_conversations c
            LEFT JOIN users u ON u.user_id = c.user_id
            LEFT JOIN roles r ON r.role_id = u.role_id
            WHERE (? = '' OR LOWER(COALESCE(u.email, '')) LIKE ?
                 OR LOWER(COALESCE(u.full_name, '')) LIKE ?
                 OR LOWER(COALESCE(c.client_ip, '')) LIKE ?
                 OR LOWER(COALESCE(c.title, '')) LIKE ?)
            ORDER BY c.updated_at DESC, c.conversation_id DESC
            LIMIT ?
        """;

        List<Map<String, Object>> rows = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    String ip = rs.getString("client_ip");
                    int violationCount = rs.getInt("violation_count");
                    item.put("conversationId", rs.getLong("conversation_id"));
                    item.put("userId", rs.getObject("user_id") != null ? rs.getLong("user_id") : null);
                    item.put("userEmail", rs.getString("user_email"));
                    item.put("userName", rs.getString("user_name"));
                    item.put("userRole", rs.getString("user_role"));
                    item.put("aiBlocked", rs.getBoolean("ai_blocked"));
                    item.put("aiWarningMessage", rs.getString("ai_warning_message"));
                    item.put("clientIp", (ip != null && !ip.isBlank()) ? ip : "Chưa ghi nhận");
                    item.put("source", rs.getString("source"));
                    item.put("userDeleted", rs.getBoolean("user_deleted"));
                    item.put("title", rs.getString("title"));
                    item.put("messageCount", rs.getInt("message_count"));
                    item.put("totalTokens", rs.getLong("total_tokens"));
                    item.put("violationCount", violationCount);
                    item.put("hasViolation", violationCount > 0);
                    item.put("lastQuestion", rs.getString("last_question"));
                    Timestamp created = rs.getTimestamp("created_at");
                    Timestamp updated = rs.getTimestamp("updated_at");
                    item.put("createdAt", created != null ? created.toInstant().toString() : null);
                    item.put("updatedAt", updated != null ? updated.toInstant().toString() : null);
                    return item;
                },
                q, like, like, like, like, safeLimit
        );

        return ResponseEntity.ok(rows);
    }

    @GetMapping("/{conversationId}/messages")
    public ResponseEntity<List<Map<String, Object>>> listMessages(@PathVariable Long conversationId) {
        String sql = """
            SELECT
                m.message_id,
                m.conversation_id,
                m.user_id,
                m.role,
                m.content,
                m.query_mode,
                m.provider,
                m.model,
                m.status,
                m.client_ip,
                m.created_at,
                (""" + TOKEN_EXPR_SQL + """
                ) AS token_count,
                """ + VIOLATION_SQL_PREDICATE + """
                AS is_violation,
                CASE
                    WHEN COALESCE(m.violation_reason, '') <> '' THEN m.violation_reason
                    WHEN UPPER(COALESCE(m.query_mode, '')) IN ('ROLE_RESTRICTED', 'PUBLIC_CONTEXT_FALLBACK') THEN 'Hỏi dữ liệu vượt quá quyền vai trò'
                    WHEN m.role = 'USER' AND LENGTH(COALESCE(m.content, '')) > 5000 THEN 'Câu hỏi vượt quá 1.500 token'
                    WHEN m.role = 'ASSISTANT' AND (
                           LOWER(COALESCE(m.content, '')) LIKE '%không có quyền%'
                        OR LOWER(COALESCE(m.content, '')) LIKE '%không được phép%'
                        OR LOWER(COALESCE(m.content, '')) LIKE '%ngoài phạm vi%'
                        OR LOWER(COALESCE(m.content, '')) LIKE '%vai trò hiện tại%'
                    ) THEN 'Bị từ chối do vượt quyền hoặc ngoài phạm vi'
                    WHEN m.role = 'ASSISTANT' AND (
                           LOWER(COALESCE(m.content, '')) LIKE '%chỉ trả lời%'
                        OR LOWER(COALESCE(m.content, '')) LIKE '%chỉ hỗ trợ%'
                    ) THEN 'Hỏi ngoài phạm vi hệ thống'
                    ELSE NULL
                END AS violation_reason
            FROM chat_messages m
            WHERE m.conversation_id = ?
            ORDER BY m.created_at ASC, m.message_id ASC
        """;
        List<Map<String, Object>> rows = jdbcTemplate.query(sql, (rs, rowNum) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("messageId", rs.getLong("message_id"));
            item.put("conversationId", rs.getLong("conversation_id"));
            item.put("userId", rs.getObject("user_id") != null ? rs.getLong("user_id") : null);
            item.put("role", rs.getString("role"));
            item.put("content", rs.getString("content"));
            item.put("queryMode", rs.getString("query_mode"));
            item.put("provider", rs.getString("provider"));
            item.put("model", rs.getString("model"));
            item.put("status", rs.getString("status"));
            item.put("clientIp", rs.getString("client_ip"));
            item.put("tokenCount", rs.getInt("token_count"));
            item.put("isViolation", rs.getBoolean("is_violation"));
            item.put("violationReason", rs.getString("violation_reason"));
            Timestamp created = rs.getTimestamp("created_at");
            item.put("createdAt", created != null ? created.toInstant().toString() : null);
            return item;
        }, conversationId);
        return ResponseEntity.ok(rows);
    }

    @GetMapping("/token-stats")
    public ResponseEntity<List<Map<String, Object>>> getTokenStats() {
        String sql = """
            SELECT
                m.user_id,
                m.role,
                m.content,
                m.query_mode,
                m.token_count,
                m.is_violation,
                m.created_at,
                u.email AS user_email,
                u.full_name AS user_name,
                COALESCE(r.role_name, 'GUEST') AS user_role,
                COALESCE(u.ai_blocked, FALSE) AS ai_blocked
            FROM chat_messages m
            LEFT JOIN users u ON u.user_id = m.user_id
            LEFT JOIN roles r ON r.role_id = u.role_id
        """;

        Map<Long, Map<String, Object>> grouped = new LinkedHashMap<>();
        try {
            jdbcTemplate.query(sql, rs -> {
                Long userId = rs.getObject("user_id") != null ? rs.getLong("user_id") : null;
                Long key = userId != null ? userId : -1L;

                String role = rs.getString("role");
                String content = rs.getString("content");
                String queryMode = rs.getString("query_mode");
                int storedTokens = rs.getInt("token_count");
                boolean explicitViolation = rs.getBoolean("is_violation");
                Timestamp created = rs.getTimestamp("created_at");

                int tokens = storedTokens > 0
                        ? storedTokens
                        : Math.max(1, (int) Math.ceil((content != null ? content.length() : 0) / 3.5));

                String lowerContent = content != null ? content.toLowerCase(Locale.ROOT) : "";
                boolean isViolation = explicitViolation
                        || "ROLE_RESTRICTED".equalsIgnoreCase(queryMode)
                        || "PUBLIC_CONTEXT_FALLBACK".equalsIgnoreCase(queryMode)
                        || ("USER".equalsIgnoreCase(role) && content != null && content.length() > 5000)
                        || ("ASSISTANT".equalsIgnoreCase(role) && (
                                lowerContent.contains("không có quyền")
                             || lowerContent.contains("không được phép")
                             || lowerContent.contains("ngoài phạm vi")
                             || lowerContent.contains("vai trò hiện tại")
                             || lowerContent.contains("chỉ trả lời")
                             || lowerContent.contains("chỉ hỗ trợ")));

                Map<String, Object> acc = grouped.get(key);
                if (acc == null) {
                    acc = new LinkedHashMap<>();
                    acc.put("userId", userId);
                    acc.put("userEmail", rs.getString("user_email"));
                    acc.put("userName", rs.getString("user_name"));
                    acc.put("userRole", rs.getString("user_role"));
                    acc.put("aiBlocked", rs.getBoolean("ai_blocked"));
                    acc.put("messageCount", 0);
                    acc.put("promptTokens", 0L);
                    acc.put("completionTokens", 0L);
                    acc.put("totalTokens", 0L);
                    acc.put("violationCount", 0);
                    acc.put("lastActiveAt", null);
                    grouped.put(key, acc);
                }

                acc.put("messageCount", ((Integer) acc.get("messageCount")) + 1);
                if ("USER".equalsIgnoreCase(role)) {
                    acc.put("promptTokens", ((Long) acc.get("promptTokens")) + tokens);
                } else {
                    acc.put("completionTokens", ((Long) acc.get("completionTokens")) + tokens);
                }
                acc.put("totalTokens", ((Long) acc.get("totalTokens")) + tokens);
                if (isViolation) {
                    acc.put("violationCount", ((Integer) acc.get("violationCount")) + 1);
                }
                if (created != null) {
                    String iso = created.toInstant().toString();
                    String prev = (String) acc.get("lastActiveAt");
                    if (prev == null || iso.compareTo(prev) > 0) {
                        acc.put("lastActiveAt", iso);
                    }
                }
            });
        } catch (Exception ex) {
            log.error("[AdminChatAudit] Lỗi tải token-stats: {}", ex.getMessage(), ex);
            throw ex;
        }

        List<Map<String, Object>> result = new ArrayList<>(grouped.values());
        result.sort((a, b) -> Long.compare((Long) b.get("totalTokens"), (Long) a.get("totalTokens")));
        return ResponseEntity.ok(result);
    }

    @PostMapping("/{conversationId}/restore")
    public ResponseEntity<Map<String, Object>> restoreConversation(
            @PathVariable Long conversationId,
            @AuthenticationPrincipal UserPrincipal actor
    ) {
        List<Long> ownerIds = jdbcTemplate.query(
                "SELECT user_id FROM chat_conversations WHERE conversation_id = ?",
                (rs, rowNum) -> rs.getObject("user_id") != null ? rs.getLong("user_id") : null,
                conversationId
        );
        if (ownerIds.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Long ownerId = ownerIds.get(0);

        jdbcTemplate.update(
                "UPDATE chat_conversations SET user_deleted = FALSE WHERE conversation_id = ?",
                conversationId
        );

        if (notificationService != null && ownerId != null) {
            try {
                notificationService.createNotification(
                        ownerId,
                        null,
                        "AI_CHAT_RESTORED",
                        "Đoạn chat AI đã được khôi phục",
                        "Quản trị viên đã khôi phục lại phiên trò chuyện #" + conversationId + " vào danh sách lịch sử ZAZA AI của bạn.",
                        "CHAT_CONVERSATION",
                        conversationId
                );
            } catch (Exception ignored) {}
        }

        if (auditServicePort != null && actor != null) {
            auditServicePort.recordSecurityAction(
                    actor.getUserId(),
                    AuditAction.USER_UPDATED,
                    "AI_CHAT_CONVERSATION",
                    String.valueOf(conversationId),
                    "Admin (" + actor.getEmail() + ") khôi phục phiên chat #" + conversationId
            );
        }

        return ResponseEntity.ok(Map.of(
                "success", true,
                "conversationId", conversationId
        ));
    }

    @PostMapping("/restore-batch")
    public ResponseEntity<Map<String, Object>> restoreConversationsBatch(
            @RequestBody(required = false) Map<String, Object> body,
            @AuthenticationPrincipal UserPrincipal actor
    ) {
        Object rawIds = body != null ? body.get("conversationIds") : null;
        if (!(rawIds instanceof List<?> list) || list.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", "Vui lòng chọn ít nhất một phiên chat để khôi phục."
            ));
        }

        List<Long> restoredIds = new ArrayList<>();
        for (Object item : list) {
            if (item == null) continue;
            long convId;
            try {
                convId = item instanceof Number num ? num.longValue() : Long.parseLong(String.valueOf(item));
            } catch (NumberFormatException ignored) {
                continue;
            }
            List<Long> ownerIds = jdbcTemplate.query(
                    "SELECT user_id FROM chat_conversations WHERE conversation_id = ?",
                    (rs, rowNum) -> rs.getObject("user_id") != null ? rs.getLong("user_id") : null,
                    convId
            );
            if (ownerIds.isEmpty()) continue;
            jdbcTemplate.update(
                    "UPDATE chat_conversations SET user_deleted = FALSE WHERE conversation_id = ?",
                    convId
            );
            restoredIds.add(convId);
            Long ownerId = ownerIds.get(0);
            if (notificationService != null && ownerId != null) {
                try {
                    notificationService.createNotification(
                            ownerId,
                            null,
                            "AI_CHAT_RESTORED",
                            "Đoạn chat AI đã được khôi phục",
                            "Quản trị viên đã khôi phục lại phiên trò chuyện #" + convId + " vào danh sách lịch sử ZAZA AI của bạn.",
                            "CHAT_CONVERSATION",
                            convId
                    );
                } catch (Exception ignored) {}
            }
        }

        if (auditServicePort != null && actor != null && !restoredIds.isEmpty()) {
            auditServicePort.recordSecurityAction(
                    actor.getUserId(),
                    AuditAction.USER_UPDATED,
                    "AI_CHAT_CONVERSATION",
                    restoredIds.toString(),
                    "Admin (" + actor.getEmail() + ") khôi phục " + restoredIds.size() + " phiên chat: " + restoredIds
            );
        }

        return ResponseEntity.ok(Map.of(
                "success", true,
                "restoredCount", restoredIds.size(),
                "restoredIds", restoredIds
        ));
    }

    @PostMapping("/users/{userId}/warn")
    public ResponseEntity<Map<String, Object>> warnUser(
            @PathVariable Long userId,
            @RequestBody(required = false) Map<String, String> body,
            @AuthenticationPrincipal UserPrincipal actor
    ) {
        String reason = body != null && body.get("reason") != null && !body.get("reason").isBlank()
                ? body.get("reason").trim()
                : "Vui lòng sử dụng trợ lý AI đúng mục đích công việc và tuân thủ quy định bảo mật của hệ thống.";

        int updated = jdbcTemplate.update(
                "UPDATE users SET ai_warning_message = ?, ai_warned_at = CURRENT_TIMESTAMP WHERE user_id = ?",
                reason,
                userId
        );
        if (updated == 0) {
            return ResponseEntity.notFound().build();
        }

        if (notificationService != null) {
            try {
                notificationService.createNotification(
                        userId,
                        null,
                        "AI_USAGE_WARNING",
                        "Cảnh cáo sử dụng trợ lý AI",
                        "Quản trị viên đã gửi cảnh cáo về lịch sử chat AI của bạn: " + reason,
                        "USER",
                        userId
                );
            } catch (Exception ignored) {}
        }

        if (auditServicePort != null && actor != null) {
            auditServicePort.recordSecurityAction(
                    actor.getUserId(),
                    AuditAction.USER_UPDATED,
                    "USER_AI_ACCESS",
                    String.valueOf(userId),
                    "Admin (" + actor.getEmail() + ") gửi cảnh cáo sử dụng AI cho user #" + userId + ": " + reason
            );
        }

        return ResponseEntity.ok(Map.of(
                "success", true,
                "userId", userId,
                "warningMessage", reason
        ));
    }

    @PostMapping("/users/{userId}/toggle-ai-lock")
    public ResponseEntity<Map<String, Object>> toggleAiLock(
            @PathVariable Long userId,
            @RequestBody(required = false) Map<String, Object> body,
            @AuthenticationPrincipal UserPrincipal actor
    ) {
        if (actor != null && Objects.equals(actor.getUserId(), userId)) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", "Bạn không thể tự khóa quyền sử dụng AI của chính mình."
            ));
        }

        boolean blocked = body != null && Boolean.TRUE.equals(body.get("blocked"));
        String reason = body != null && body.get("reason") != null
                ? String.valueOf(body.get("reason")).trim()
                : "";

        int updated = jdbcTemplate.update(
                "UPDATE users SET ai_blocked = ? WHERE user_id = ?",
                blocked,
                userId
        );
        if (updated == 0) {
            return ResponseEntity.notFound().build();
        }

        if (notificationService != null) {
            try {
                String title = blocked ? "Quyền sử dụng AI đã bị khóa" : "Quyền sử dụng AI đã được mở lại";
                String msg = blocked
                        ? "Quản trị viên đã khóa quyền sử dụng ZAZA AI của bạn." + (!reason.isEmpty() ? " Lý do: " + reason : "")
                        : "Quản trị viên đã mở lại quyền sử dụng ZAZA AI cho tài khoản của bạn.";
                notificationService.createNotification(
                        userId,
                        null,
                        blocked ? "AI_ACCESS_BLOCKED" : "AI_ACCESS_UNBLOCKED",
                        title,
                        msg,
                        "USER",
                        userId
                );
            } catch (Exception ignored) {}
        }

        if (auditServicePort != null && actor != null) {
            auditServicePort.recordSecurityAction(
                    actor.getUserId(),
                    AuditAction.USER_UPDATED,
                    "USER_AI_ACCESS",
                    String.valueOf(userId),
                    "Admin (" + actor.getEmail() + ") " + (blocked ? "khóa" : "mở khóa") + " quyền dùng AI của user #" + userId
            );
        }

        return ResponseEntity.ok(Map.of(
                "success", true,
                "userId", userId,
                "aiBlocked", blocked
        ));
    }
}
