package com.example.livingdocs_backend.application.service;

import com.example.livingdocs_backend.application.dto.ChatProcessResult;
import com.example.livingdocs_backend.application.port.AdminUserServicePort;
import com.example.livingdocs_backend.infrastructure.ai.GeminiDirectClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses natural-language/voice Admin management commands (lock/unlock user, assign user to group)
 * into a confirmed structured action executed safely through {@link AdminUserServicePort}.
 */
@Slf4j
@Service
public class AdminAiActionService {

    private static final Pattern ADMIN_HINT = Pattern.compile(
            "(khóa|khoá|mở khóa|mở khoá|chặn|thêm|chuyển|đưa|gán).*(tài khoản|user|người dùng|nhóm|workspace|doanh nghiệp)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private final JdbcTemplate jdbcTemplate;
    private final GeminiDirectClient geminiDirectClient;
    private final AdminUserServicePort adminUserServicePort;
    private final ObjectMapper objectMapper;

    @Autowired
    public AdminAiActionService(
            @Autowired(required = false) JdbcTemplate jdbcTemplate,
            @Autowired(required = false) GeminiDirectClient geminiDirectClient,
            @Autowired(required = false) AdminUserServicePort adminUserServicePort,
            ObjectMapper objectMapper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.geminiDirectClient = geminiDirectClient;
        this.adminUserServicePort = adminUserServicePort;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    public Optional<ChatProcessResult> tryPrepareAdminAction(String message, Long actorUserId) {
        if (!StringUtils.hasText(message) || jdbcTemplate == null) {
            return Optional.empty();
        }
        String trimmed = message.trim();
        // Skip if attached file prompt or clearly not an admin user/group management command
        if (trimmed.startsWith("[Nội dung file") || !ADMIN_HINT.matcher(trimmed).find()) {
            return Optional.empty();
        }

        ParsedCommand cmd = parseCommand(trimmed);
        if (cmd == null || !StringUtils.hasText(cmd.actionType())) {
            return Optional.empty();
        }

        if (!StringUtils.hasText(cmd.targetUser())) {
            return Optional.of(new ChatProcessResult(
                    "Vui lòng nêu rõ **tên** hoặc **email** của tài khoản bạn muốn thao tác nhé.",
                    "GENERAL",
                    null,
                    "policy",
                    "Admin Action Guard",
                    true
            ));
        }

        List<Map<String, Object>> matchedUsers = findUsers(cmd.targetUser());
        if (matchedUsers.isEmpty()) {
            return Optional.of(new ChatProcessResult(
                    "Không tìm thấy tài khoản nào khớp với **" + cmd.targetUser() + "**. Bạn vui lòng kiểm tra lại tên hoặc email.",
                    "GENERAL",
                    null,
                    "policy",
                    "Admin Action Guard",
                    true
            ));
        }
        if (matchedUsers.size() > 1) {
            StringBuilder sb = new StringBuilder("Tìm thấy nhiều tài khoản khớp với **")
                    .append(cmd.targetUser())
                    .append("**. Bạn vui lòng chỉ rõ email của tài khoản cần thao tác:\n");
            for (Map<String, Object> u : matchedUsers) {
                sb.append("- **").append(u.get("full_name")).append("** (`").append(u.get("email")).append("`)\n");
            }
            return Optional.of(new ChatProcessResult(sb.toString(), "GENERAL", null, "policy", "Admin Action Guard", true));
        }

        Map<String, Object> targetUser = matchedUsers.get(0);
        Long targetUserId = ((Number) targetUser.get("user_id")).longValue();
        String fullName = String.valueOf(targetUser.get("full_name"));
        String email = String.valueOf(targetUser.get("email"));

        if ("LOCK_USER".equals(cmd.actionType()) && actorUserId != null && actorUserId.equals(targetUserId)) {
            return Optional.of(new ChatProcessResult(
                    "Không thể tự khóa tài khoản Quản trị viên đang đăng nhập.",
                    "GENERAL",
                    null,
                    "policy",
                    "Admin Action Guard",
                    true
            ));
        }

        Long workspaceId = null;
        String workspaceName = null;
        if ("ASSIGN_GROUP".equals(cmd.actionType())) {
            if (!StringUtils.hasText(cmd.targetGroup())) {
                return Optional.of(new ChatProcessResult(
                        "Bạn muốn thêm tài khoản **" + fullName + "** (`" + email + "`) vào nhóm/workspace nào?",
                        "GENERAL",
                        null,
                        "policy",
                        "Admin Action Guard",
                        true
                ));
            }
            List<Map<String, Object>> matchedGroups = findWorkspaces(cmd.targetGroup());
            if (matchedGroups.isEmpty()) {
                return Optional.of(new ChatProcessResult(
                        "Không tìm thấy nhóm/workspace nào khớp với **" + cmd.targetGroup() + "**.",
                        "GENERAL",
                        null,
                        "policy",
                        "Admin Action Guard",
                        true
                ));
            }
            if (matchedGroups.size() > 1) {
                StringBuilder sb = new StringBuilder("Tìm thấy nhiều nhóm khớp với **")
                        .append(cmd.targetGroup()).append("**:\n");
                for (Map<String, Object> ws : matchedGroups) {
                    sb.append("- **").append(ws.get("name")).append("**\n");
                }
                sb.append("Vui lòng nói rõ tên nhóm đầy đủ.");
                return Optional.of(new ChatProcessResult(sb.toString(), "GENERAL", null, "policy", "Admin Action Guard", true));
            }
            workspaceId = ((Number) matchedGroups.get(0).get("workspace_id")).longValue();
            workspaceName = String.valueOf(matchedGroups.get(0).get("name"));
        }

        String summary = switch (cmd.actionType()) {
            case "LOCK_USER" -> "Khóa tài khoản **" + fullName + "** (`" + email + "`)";
            case "UNLOCK_USER" -> "Mở khóa tài khoản **" + fullName + "** (`" + email + "`)";
            case "ASSIGN_GROUP" -> "Thêm tài khoản **" + fullName + "** (`" + email + "`) vào nhóm **" + workspaceName + "**";
            default -> "Thực thi thao tác quản trị";
        };

        try {
            Map<String, Object> actionPayload = new LinkedHashMap<>();
            actionPayload.put("actionType", cmd.actionType());
            actionPayload.put("userId", targetUserId);
            actionPayload.put("fullName", fullName);
            actionPayload.put("email", email);
            actionPayload.put("workspaceId", workspaceId);
            actionPayload.put("workspaceName", workspaceName);
            actionPayload.put("summary", summary.replace("**", "").replace("`", ""));
            String actionJson = objectMapper.writeValueAsString(actionPayload);

            return Optional.of(new ChatProcessResult(
                    "Tôi đã tìm thấy yêu cầu quản trị:\n\n- " + summary + "\n\nVui lòng bấm **Xác nhận thực hiện** bên dưới để hoàn tất.",
                    "ADMIN_ACTION_CONFIRM",
                    actionJson,
                    "policy",
                    "Admin Action Guard",
                    true
            ));
        } catch (Exception ex) {
            log.warn("[AdminAiAction] Lỗi đóng gói payload xác nhận: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    public Map<String, Object> executeConfirmedAction(Map<String, Object> body, Long actorId, String actorEmail) {
        if (adminUserServicePort == null) {
            throw new IllegalStateException("AdminUserServicePort không khả dụng.");
        }
        String actionType = body.get("actionType") != null ? String.valueOf(body.get("actionType")).trim().toUpperCase(Locale.ROOT) : "";
        Long userId = body.get("userId") instanceof Number n ? n.longValue() : null;
        Long workspaceId = body.get("workspaceId") instanceof Number n ? n.longValue() : null;
        if (userId == null) {
            throw new IllegalArgumentException("Thiếu userId cần thực thi.");
        }

        return switch (actionType) {
            case "LOCK_USER" -> {
                if (actorId != null && actorId.equals(userId)) {
                    throw new IllegalArgumentException("Không thể tự khóa tài khoản đang đăng nhập.");
                }
                var res = adminUserServicePort.changeStatus(userId, false, actorId, actorEmail);
                yield Map.of("status", "SUCCESS", "message", "Đã khóa tài khoản " + res.getFullName() + " (" + res.getEmail() + ").");
            }
            case "UNLOCK_USER" -> {
                var res = adminUserServicePort.changeStatus(userId, true, actorId, actorEmail);
                yield Map.of("status", "SUCCESS", "message", "Đã mở khóa tài khoản " + res.getFullName() + " (" + res.getEmail() + ").");
            }
            case "ASSIGN_GROUP" -> {
                if (workspaceId == null) {
                    throw new IllegalArgumentException("Thiếu nhóm/workspace cần gán.");
                }
                var res = adminUserServicePort.assignUserEnterprise(userId, workspaceId, actorId, actorEmail);
                yield Map.of("status", "SUCCESS", "message", "Đã thêm tài khoản " + res.getFullName() + " (" + res.getEmail() + ") vào nhóm thành công.");
            }
            default -> throw new IllegalArgumentException("Hành động quản trị không được hỗ trợ: " + actionType);
        };
    }

    private record ParsedCommand(String actionType, String targetUser, String targetGroup) {
    }

    private ParsedCommand parseCommand(String message) {
        if (geminiDirectClient != null && geminiDirectClient.isAvailable()) {
            try {
                String sys = "Bạn là bộ phân tích câu lệnh quản trị hệ thống LivingDocs.\n"
                        + "Chỉ trả về đúng 1 JSON object hợp lệ (không markdown, không giải thích) với 3 trường:\n"
                        + "{\"actionType\": \"LOCK_USER\" | \"UNLOCK_USER\" | \"ASSIGN_GROUP\" | \"NONE\", \"targetUser\": \"tên hoặc email người dùng\", \"targetGroup\": \"tên nhóm nếu là ASSIGN_GROUP, ngược lại null\"}";
                Optional<String> rawOpt = geminiDirectClient.callGemini(sys, Collections.emptyList(), message, 0.0, null);
                if (rawOpt.isPresent()) {
                    String raw = rawOpt.get().trim().replaceAll("^```(?:json)?\\s*", "").replaceAll("\\s*```$", "").trim();
                    JsonNode node = objectMapper.readTree(raw);
                    String action = node.path("actionType").asText("NONE").trim().toUpperCase(Locale.ROOT);
                    if (!"NONE".equals(action)) {
                        String u = node.path("targetUser").isNull() ? null : node.path("targetUser").asText("").trim();
                        String g = node.path("targetGroup").isNull() ? null : node.path("targetGroup").asText("").trim();
                        return new ParsedCommand(action, u, g);
                    }
                }
            } catch (Exception ex) {
                log.debug("[AdminAiAction] Gemini parse fallback sang regex: {}", ex.getMessage());
            }
        }

        // Deterministic regex fallback
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("mở khóa") || lower.contains("mở khoá")) {
            Matcher m = Pattern.compile("(?:tài khoản|user|người dùng)\\s+([^,.;\\n]+)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(message);
            return new ParsedCommand("UNLOCK_USER", m.find() ? m.group(1).trim() : null, null);
        }
        if (lower.contains("khóa") || lower.contains("khoá") || lower.contains("chặn")) {
            Matcher m = Pattern.compile("(?:tài khoản|user|người dùng)\\s+([^,.;\\n]+)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(message);
            return new ParsedCommand("LOCK_USER", m.find() ? m.group(1).trim() : null, null);
        }
        if (lower.contains("nhóm") || lower.contains("workspace") || lower.contains("doanh nghiệp")) {
            Matcher m = Pattern.compile("(?:tài khoản|user|người dùng)\\s+(.+?)\\s+(?:vào|vô|sang)\\s+(?:nhóm|workspace|doanh nghiệp)\\s+([^,.;\\n]+)",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(message);
            if (m.find()) {
                return new ParsedCommand("ASSIGN_GROUP", m.group(1).trim(), m.group(2).trim());
            }
        }
        return null;
    }

    private List<Map<String, Object>> findUsers(String query) {
        String clean = query.trim();
        String like = "%" + clean.toLowerCase(Locale.ROOT) + "%";
        return jdbcTemplate.queryForList(
                """
                SELECT user_id, full_name, email, status
                FROM public.users
                WHERE LOWER(email) = LOWER(?)
                   OR LOWER(email) LIKE ?
                   OR LOWER(full_name) LIKE ?
                ORDER BY user_id ASC
                LIMIT 5
                """,
                clean, like, like
        );
    }

    private List<Map<String, Object>> findWorkspaces(String query) {
        String clean = query.trim();
        String like = "%" + clean.toLowerCase(Locale.ROOT) + "%";
        return jdbcTemplate.queryForList(
                """
                SELECT workspace_id, name
                FROM public.workspaces
                WHERE LOWER(name) = LOWER(?)
                   OR LOWER(name) LIKE ?
                ORDER BY workspace_id ASC
                LIMIT 5
                """,
                clean, like
        );
    }
}
