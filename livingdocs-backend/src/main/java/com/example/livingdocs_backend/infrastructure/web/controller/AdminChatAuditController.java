package com.example.livingdocs_backend.infrastructure.web.controller;

import com.example.livingdocs_backend.application.port.AuditServicePort;
import com.example.livingdocs_backend.application.service.NotificationService;
import com.example.livingdocs_backend.domain.model.AuditAction;
import com.example.livingdocs_backend.infrastructure.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.util.*;

@RestController
@RequestMapping("/api/v1/admin/ai-chat-logs")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminChatAuditController {

    private static final String VIOLATION_SQL_PREDICATE = """
        (COALESCE(m.is_violation, FALSE) = TRUE
         OR UPPER(COALESCE(m.query_mode, '')) = 'ROLE_RESTRICTED'
         OR (m.role = 'USER' AND LENGTH(COALESCE(m.content, '')) > 5000)
         OR (m.role = 'ASSISTANT' AND (
                LOWER(COALESCE(m.content, '')) LIKE '%không có quyền truy vấn%'
             OR LOWER(COALESCE(m.content, '')) LIKE '%chỉ trả lời những gì liên quan%'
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
                    WHEN UPPER(COALESCE(m.query_mode, '')) = 'ROLE_RESTRICTED' THEN 'Hỏi dữ liệu vượt quá quyền vai trò'
                    WHEN m.role = 'USER' AND LENGTH(COALESCE(m.content, '')) > 5000 THEN 'Câu hỏi vượt quá 1.500 token'
                    WHEN m.role = 'ASSISTANT' AND LOWER(COALESCE(m.content, '')) LIKE '%không có quyền truy vấn%' THEN 'Bị từ chối do vượt quyền'
                    WHEN m.role = 'ASSISTANT' AND LOWER(COALESCE(m.content, '')) LIKE '%chỉ trả lời những gì liên quan%' THEN 'Hỏi ngoài phạm vi hệ thống'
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
                agg.user_id,
                u.email AS user_email,
                u.full_name AS user_name,
                COALESCE(r.role_name, 'GUEST') AS user_role,
                COALESCE(u.ai_blocked, FALSE) AS ai_blocked,
                agg.message_count,
                agg.prompt_tokens,
                agg.completion_tokens,
                agg.total_tokens,
                agg.violation_count,
                agg.last_active_at
            FROM (
                SELECT
                    m.user_id,
                    COUNT(*) AS message_count,
                    COALESCE(SUM(CASE WHEN m.role = 'USER' THEN """ + TOKEN_EXPR_SQL + """
                        ELSE 0 END), 0) AS prompt_tokens,
                    COALESCE(SUM(CASE WHEN m.role <> 'USER' THEN """ + TOKEN_EXPR_SQL + """
                        ELSE 0 END), 0) AS completion_tokens,
                    COALESCE(SUM(""" + TOKEN_EXPR_SQL + """
                        ), 0) AS total_tokens,
                    COALESCE(SUM(CASE WHEN """ + VIOLATION_SQL_PREDICATE + """
                        THEN 1 ELSE 0 END), 0) AS violation_count,
                    MAX(m.created_at) AS last_active_at
                FROM chat_messages m
                GROUP BY m.user_id
            ) agg
            LEFT JOIN users u ON u.user_id = agg.user_id
            LEFT JOIN roles r ON r.role_id = u.role_id
            ORDER BY agg.total_tokens DESC, agg.message_count DESC
        """;

        List<Map<String, Object>> rows = jdbcTemplate.query(sql, (rs, rowNum) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("userId", rs.getObject("user_id") != null ? rs.getLong("user_id") : null);
            item.put("userEmail", rs.getString("user_email"));
            item.put("userName", rs.getString("user_name"));
            item.put("userRole", rs.getString("user_role"));
            item.put("aiBlocked", rs.getBoolean("ai_blocked"));
            item.put("messageCount", rs.getInt("message_count"));
            item.put("promptTokens", rs.getLong("prompt_tokens"));
            item.put("completionTokens", rs.getLong("completion_tokens"));
            item.put("totalTokens", rs.getLong("total_tokens"));
            item.put("violationCount", rs.getInt("violation_count"));
            Timestamp lastActive = rs.getTimestamp("last_active_at");
            item.put("lastActiveAt", lastActive != null ? lastActive.toInstant().toString() : null);
            return item;
        });

        return ResponseEntity.ok(rows);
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
