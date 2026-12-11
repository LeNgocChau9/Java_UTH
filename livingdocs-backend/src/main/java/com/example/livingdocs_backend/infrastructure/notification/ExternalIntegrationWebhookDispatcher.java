package com.example.livingdocs_backend.infrastructure.notification;

import com.example.livingdocs_backend.infrastructure.persistence.entity.ExternalIntegrationEntity;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataExternalIntegrationRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/**
 * Dispatcher gửi thông báo tự động qua Webhook (Slack Incoming Webhook, Discord Webhook, Custom Webhook)
 * cho 3 sự kiện chính:
 * 1. Cảnh báo sai lệch mã nguồn mức HIGH / CRITICAL (DRIFT_HIGH_CRITICAL)
 * 2. Developer gửi tài liệu cho Staff duyệt (REVIEW_SUBMITTED)
 * 3. Manager phê duyệt xuất bản tài liệu (DOCUMENT_PUBLISHED)
 */
@Slf4j
@Service
public class ExternalIntegrationWebhookDispatcher {

    public static final Long DEFAULT_WORKSPACE_ID = 1L;
    public static final String DEFAULT_TELEGRAM_API_BASE_URL = "https://api.telegram.org";

    public static final String EVENT_DRIFT_HIGH_CRITICAL = "DRIFT_HIGH_CRITICAL";
    public static final String EVENT_REVIEW_SUBMITTED = "REVIEW_SUBMITTED";
    public static final String EVENT_REVIEW_REJECTED = "REVIEW_REJECTED";
    public static final String EVENT_DOCUMENT_PUBLISHED = "DOCUMENT_PUBLISHED";
    public static final String EVENT_MEMBER_JOINED_GROUP = "MEMBER_JOINED_GROUP";
    public static final String EVENT_TEST_CONNECTION = "TEST_CONNECTION";

    public static final String SLACK_COLOR_DRIFT = "#e01e5a";
    public static final String SLACK_COLOR_REVIEW = "#ecb22e";
    public static final String SLACK_COLOR_PUBLISHED = "#36a64f";

    public static final int DISCORD_COLOR_RED = 14768474;
    public static final int DISCORD_COLOR_BLUE = 3447003;
    public static final int DISCORD_COLOR_GREEN = 3066993;

    private final SpringDataExternalIntegrationRepository integrationRepository;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataRepositoryRepository repositoryRepository;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocumentRepository documentRepository;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.security.TenantAccessService tenantAccessService;

    @Autowired
    public ExternalIntegrationWebhookDispatcher(
            SpringDataExternalIntegrationRepository integrationRepository,
            ObjectMapper objectMapper) {
        this(integrationRepository, objectMapper, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(6))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build());
    }

    public ExternalIntegrationWebhookDispatcher(
            SpringDataExternalIntegrationRepository integrationRepository,
            ObjectMapper objectMapper,
            HttpClient httpClient) {
        this.integrationRepository = integrationRepository;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    /**
     * Bắn thông báo bất đồng bộ khi phát hiện Drift HIGH hoặc CRITICAL.
     */
    public void dispatchDriftAlert(Long repositoryId, Long documentId, String severity, String details, String sourceRef) {
        String normSeverity = severity != null ? severity.trim().toUpperCase(Locale.ROOT) : "";
        if (!"HIGH".equals(normSeverity) && !"CRITICAL".equals(normSeverity)) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("severity", normSeverity);
        data.put("repositoryId", repositoryId);
        if (documentId != null) {
            data.put("documentId", documentId);
        }
        if (StringUtils.hasText(sourceRef)) {
            data.put("sourceRef", sourceRef);
        }
        data.put("details", StringUtils.hasText(details) ? details : "Phát hiện sai lệch tài liệu và mã nguồn mức " + normSeverity);

        String title = String.format("[%s] Cảnh báo sai lệch tài liệu (Doc Drift)", normSeverity);
        String summary = String.valueOf(data.get("details"));

        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("Mức độ", normSeverity);
        fields.put("Repository ID", String.valueOf(repositoryId));
        if (documentId != null) {
            fields.put("Document ID", String.valueOf(documentId));
        }
        if (StringUtils.hasText(sourceRef)) {
            fields.put("Nguồn", sourceRef);
        }

        Long targetWorkspaceId = resolveWorkspaceIdForEvent(repositoryId, documentId);
        dispatchAsync(targetWorkspaceId, EVENT_DRIFT_HIGH_CRITICAL, title, summary, SLACK_COLOR_DRIFT, DISCORD_COLOR_RED, fields, data);
    }

    /**
     * Bắn thông báo bất đồng bộ khi Developer gửi tài liệu cho Staff duyệt.
     */
    public void dispatchReviewSubmitted(Long docId, String docTitle, Long actorId, String status) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("docId", docId);
        data.put("title", docTitle);
        data.put("actorId", actorId);
        data.put("status", status != null ? status : "UNDER_REVIEW_STAFF");

        String title = "Tài liệu mới được gửi duyệt (Staff Review)";
        String summary = String.format("Tài liệu \"%s\" (#%d) đã được gửi lên hàng đợi Staff xem xét.",
                StringUtils.hasText(docTitle) ? docTitle : "Tài liệu #" + docId, docId);

        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("Tài liệu", StringUtils.hasText(docTitle) ? docTitle : "#" + docId);
        fields.put("Document ID", String.valueOf(docId));
        fields.put("Trạng thái", String.valueOf(data.get("status")));
        if (actorId != null) {
            fields.put("Người gửi (ID)", String.valueOf(actorId));
        }

        Long targetWorkspaceId = resolveWorkspaceIdForEvent(null, docId);
        dispatchAsync(targetWorkspaceId, EVENT_REVIEW_SUBMITTED, title, summary, SLACK_COLOR_REVIEW, DISCORD_COLOR_BLUE, fields, data);
    }

    /**
     * Bắn thông báo bất đồng bộ khi Staff hoặc Manager từ chối / trả lại tài liệu.
     */
    public void dispatchReviewRejected(Long docId, String docTitle, Long actorId, String reviewerRole, String reason, boolean returnedToStaff) {
        String roleLabel = StringUtils.hasText(reviewerRole) ? reviewerRole.trim().toUpperCase(Locale.ROOT) : "STAFF";
        String status = returnedToStaff ? "UNDER_REVIEW_STAFF" : "REJECTED";
        String cleanReason = StringUtils.hasText(reason) ? reason.trim() : "Không có lý do chi tiết";

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("docId", docId);
        data.put("title", docTitle);
        data.put("actorId", actorId);
        data.put("reviewerRole", roleLabel);
        data.put("status", status);
        data.put("reason", cleanReason);

        String title = returnedToStaff
                ? "Manager trả lại tài liệu cho Staff xem xét"
                : String.format("%s đã từ chối tài liệu", roleLabel);
        String summary = String.format("Tài liệu \"%s\" (#%d) %s. Lý do: %s",
                StringUtils.hasText(docTitle) ? docTitle : "Tài liệu #" + docId,
                docId,
                returnedToStaff ? "đã được trả lại Staff để chỉnh sửa" : "đã bị từ chối",
                cleanReason);

        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("Tài liệu", StringUtils.hasText(docTitle) ? docTitle : "#" + docId);
        fields.put("Document ID", String.valueOf(docId));
        fields.put("Trạng thái", status);
        fields.put("Người xử lý", roleLabel + (actorId != null ? " (#" + actorId + ")" : ""));
        fields.put("Lý do", truncate(cleanReason, 500));

        Long targetWorkspaceId = resolveWorkspaceIdForEvent(null, docId);
        dispatchAsync(targetWorkspaceId, EVENT_REVIEW_REJECTED, title, summary, SLACK_COLOR_DRIFT, DISCORD_COLOR_RED, fields, data);
    }

    /**
     * Bắn thông báo bất đồng bộ khi Staff duyệt cấp 1 và chuyển tài liệu lên Manager (kèm lời nhận xét).
     */
    public void dispatchStaffApproved(Long docId, String docTitle, Long actorId, String reviewerRole, String comment) {
        String roleLabel = StringUtils.hasText(reviewerRole) ? reviewerRole.trim().toUpperCase(Locale.ROOT) : "STAFF";
        String cleanComment = StringUtils.hasText(comment) ? comment.trim() : "";

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("docId", docId);
        data.put("title", docTitle);
        data.put("actorId", actorId);
        data.put("reviewerRole", roleLabel);
        data.put("status", "UNDER_REVIEW_MANAGER");
        if (StringUtils.hasText(cleanComment)) {
            data.put("comment", cleanComment);
        }

        String title = "Staff đã duyệt cấp 1 — chuyển Manager phê duyệt";
        String summary = String.format("Tài liệu \"%s\" (#%d) đã được %s phê duyệt và chuyển lên Manager.",
                StringUtils.hasText(docTitle) ? docTitle : "Tài liệu #" + docId, docId, roleLabel)
                + (StringUtils.hasText(cleanComment) ? " Nhận xét: " + cleanComment : "");

        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("Tài liệu", StringUtils.hasText(docTitle) ? docTitle : "#" + docId);
        fields.put("Document ID", String.valueOf(docId));
        fields.put("Trạng thái", "UNDER_REVIEW_MANAGER");
        fields.put("Người duyệt", roleLabel + (actorId != null ? " (#" + actorId + ")" : ""));
        if (StringUtils.hasText(cleanComment)) {
            fields.put("Nhận xét", truncate(cleanComment, 500));
        }

        Long targetWorkspaceId = resolveWorkspaceIdForEvent(null, docId);
        dispatchAsync(targetWorkspaceId, EVENT_REVIEW_SUBMITTED, title, summary, SLACK_COLOR_PUBLISHED, DISCORD_COLOR_GREEN, fields, data);
    }

    /**
     * Bắn thông báo bất đồng bộ khi tài liệu được phê duyệt xuất bản.
     */
    public void dispatchDocumentPublished(Long docId, String docTitle, Long actorId, String commitSha) {
        dispatchDocumentPublished(docId, docTitle, actorId, commitSha, null);
    }

    public void dispatchDocumentPublished(Long docId, String docTitle, Long actorId, String commitSha, String comment) {
        String cleanComment = StringUtils.hasText(comment) ? comment.trim() : "";

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("docId", docId);
        data.put("title", docTitle);
        data.put("actorId", actorId);
        data.put("status", "PUBLISHED");
        if (StringUtils.hasText(commitSha)) {
            data.put("commitSha", commitSha);
        }
        if (StringUtils.hasText(cleanComment)) {
            data.put("comment", cleanComment);
        }

        String title = "Tài liệu đã được xuất bản";
        String summary = String.format("Tài liệu \"%s\" (#%d) đã được phê duyệt và xuất bản chính thức.",
                StringUtils.hasText(docTitle) ? docTitle : "Tài liệu #" + docId, docId)
                + (StringUtils.hasText(cleanComment) ? " Nhận xét: " + cleanComment : "");

        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("Tài liệu", StringUtils.hasText(docTitle) ? docTitle : "#" + docId);
        fields.put("Document ID", String.valueOf(docId));
        fields.put("Trạng thái", "PUBLISHED");
        if (StringUtils.hasText(commitSha)) {
            fields.put("Git Commit SHA", commitSha);
        }
        if (StringUtils.hasText(cleanComment)) {
            fields.put("Nhận xét", truncate(cleanComment, 500));
        }

        Long targetWorkspaceId = resolveWorkspaceIdForEvent(null, docId);
        dispatchAsync(targetWorkspaceId, EVENT_DOCUMENT_PUBLISHED, title, summary, SLACK_COLOR_PUBLISHED, DISCORD_COLOR_GREEN, fields, data);
    }

    /**
     * Bắn thông báo tới toàn bộ kênh Telegram và Discord đang kết nối khi có thành viên tham gia hoặc được bổ nhiệm vào nhóm.
     */
    public void dispatchMemberJoinedGroup(Long userId, String memberName, String memberEmail, Long workspaceId, String groupName, String actorEmail) {
        if (integrationRepository == null) {
            return;
        }
        List<ExternalIntegrationEntity> allActive;
        try {
            allActive = integrationRepository.findAll().stream()
                    .filter(ExternalIntegrationEntity::isEnabled)
                    .filter(e -> "TELEGRAM".equalsIgnoreCase(e.getProvider()) || "DISCORD".equalsIgnoreCase(e.getProvider()))
                    .toList();
        } catch (Exception ex) {
            log.warn("[WebhookDispatcher] Không thể truy vấn external_integrations cho MEMBER_JOINED_GROUP: {}", ex.getMessage());
            return;
        }
        if (allActive.isEmpty()) {
            return;
        }

        String displayMember = StringUtils.hasText(memberName) ? memberName : (StringUtils.hasText(memberEmail) ? memberEmail : "User #" + userId);
        String displayGroup = StringUtils.hasText(groupName) ? groupName : "Nhóm #" + workspaceId;
        String title = "Thành viên tham gia nhóm";
        String summary = String.format("%s (%s) vừa được bổ nhiệm / tham gia vào nhóm \"%s\".",
                displayMember,
                StringUtils.hasText(memberEmail) ? memberEmail : "N/A",
                displayGroup);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("userId", userId);
        data.put("memberName", displayMember);
        data.put("memberEmail", memberEmail);
        data.put("workspaceId", workspaceId);
        data.put("groupName", displayGroup);
        if (StringUtils.hasText(actorEmail)) {
            data.put("actorEmail", actorEmail);
        }

        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("Thành viên", displayMember);
        if (StringUtils.hasText(memberEmail)) {
            fields.put("Email", memberEmail);
        }
        fields.put("Nhóm", displayGroup);
        if (StringUtils.hasText(actorEmail)) {
            fields.put("Người bổ nhiệm", actorEmail);
        }

        CompletableFuture.runAsync(() -> {
            for (ExternalIntegrationEntity entity : allActive) {
                try {
                    Map<String, Object> cfg = parseConfig(entity.getConfigJson());
                    String targetUrl;
                    String secret = null;
                    String payload;
                    if ("TELEGRAM".equalsIgnoreCase(entity.getProvider())) {
                        String botToken = asString(cfg.get("apiToken"));
                        String chatId = asString(cfg.get("channelName"));
                        if (!StringUtils.hasText(botToken) || !StringUtils.hasText(chatId)) {
                            continue;
                        }
                        targetUrl = buildTelegramSendMessageUrl(botToken, asString(cfg.get("apiBaseUrl")));
                        payload = buildTelegramPayload(chatId, title, summary, fields);
                    } else {
                        targetUrl = asString(cfg.get("webhookUrl"));
                        if (!StringUtils.hasText(targetUrl)) {
                            continue;
                        }
                        secret = asString(cfg.get("secret"));
                        payload = buildPayloadForProvider(
                                entity.getProvider(),
                                EVENT_MEMBER_JOINED_GROUP,
                                title,
                                summary,
                                SLACK_COLOR_PUBLISHED,
                                DISCORD_COLOR_GREEN,
                                fields,
                                data
                        );
                    }
                    sendHttpWebhook(targetUrl, secret, payload);
                } catch (Exception ex) {
                    log.warn("[WebhookDispatcher] Lỗi gửi {} MEMBER_JOINED_GROUP: {}", entity.getProvider(), ex.getMessage());
                }
            }
        });
    }

    private Long resolveWorkspaceIdForEvent(Long repositoryId, Long documentId) {
        try {
            if (repositoryId != null && repositoryRepository != null) {
                var repoOpt = repositoryRepository.findById(repositoryId);
                if (repoOpt.isPresent() && repoOpt.get().getWorkspaceId() != null) {
                    return repoOpt.get().getWorkspaceId();
                }
            }
            if (documentId != null && documentRepository != null && repositoryRepository != null) {
                var docOpt = documentRepository.findById(documentId);
                if (docOpt.isPresent() && docOpt.get().getRepoId() != null) {
                    var repoOpt = repositoryRepository.findById(docOpt.get().getRepoId());
                    if (repoOpt.isPresent() && repoOpt.get().getWorkspaceId() != null) {
                        return repoOpt.get().getWorkspaceId();
                    }
                }
            }
            if (tenantAccessService != null) {
                var scope = tenantAccessService.currentScope();
                if (scope.workspaceId() != null) {
                    return scope.workspaceId();
                }
            }
        } catch (Exception ex) {
            log.debug("[WebhookDispatcher] Không thể phân giải workspaceId cho sự kiện: {}", ex.getMessage());
        }
        // Chỉ fallback DEFAULT_WORKSPACE_ID khi chạy unit test không có repository beans
        return (repositoryRepository == null && documentRepository == null) ? DEFAULT_WORKSPACE_ID : null;
    }

    private void dispatchAsync(
            Long targetWorkspaceId,
            String eventType,
            String title,
            String summary,
            String slackColor,
            int discordColor,
            Map<String, String> fields,
            Map<String, Object> customData) {
        if (integrationRepository == null || targetWorkspaceId == null) {
            return;
        }
        // Đọc danh sách tích hợp đã bật của ĐÚNG doanh nghiệp sở hữu sự kiện (tránh rò rỉ cross-tenant)
        List<ExternalIntegrationEntity> enabledIntegrations;
        try {
            enabledIntegrations = integrationRepository.findByWorkspaceIdAndEnabledTrue(targetWorkspaceId);
        } catch (Exception ex) {
            log.warn("[WebhookDispatcher] Không thể truy vấn external_integrations: {}", ex.getMessage());
            return;
        }
        if (enabledIntegrations == null || enabledIntegrations.isEmpty()) {
            return;
        }

        CompletableFuture.runAsync(() -> {
            for (ExternalIntegrationEntity entity : enabledIntegrations) {
                try {
                    Map<String, Object> cfg = parseConfig(entity.getConfigJson());
                    if (!isEventSubscribed(cfg, eventType)) {
                        log.debug("[WebhookDispatcher] Bỏ qua {} cho sự kiện {} (chưa đăng ký)", entity.getProvider(), eventType);
                        continue;
                    }
                    String targetUrl;
                    String secret = null;
                    String payload;
                    if ("TELEGRAM".equalsIgnoreCase(entity.getProvider())) {
                        String botToken = asString(cfg.get("apiToken"));
                        String chatId = asString(cfg.get("channelName"));
                        if (!StringUtils.hasText(botToken) || !StringUtils.hasText(chatId)) {
                            log.warn("[WebhookDispatcher] Bỏ qua TELEGRAM (workspace={}) vì thiếu apiToken hoặc chatId", targetWorkspaceId);
                            continue;
                        }
                        targetUrl = buildTelegramSendMessageUrl(botToken, asString(cfg.get("apiBaseUrl")));
                        payload = buildTelegramPayload(chatId, title, summary, fields);
                    } else {
                        targetUrl = asString(cfg.get("webhookUrl"));
                        if (!StringUtils.hasText(targetUrl)) {
                            continue;
                        }
                        secret = asString(cfg.get("secret"));
                        payload = buildPayloadForProvider(
                                entity.getProvider(),
                                eventType,
                                title,
                                summary,
                                slackColor,
                                discordColor,
                                fields,
                                customData
                        );
                    }
                    WebhookSendResult result = sendHttpWebhook(targetUrl, secret, payload);
                    if (result.statusCode() >= 200 && result.statusCode() < 300) {
                        log.info("[WebhookDispatcher] Đã gửi sự kiện {} tới {} (workspace={}, HTTP {})",
                                eventType, entity.getProvider(), targetWorkspaceId, result.statusCode());
                    } else {
                        String errDetail = StringUtils.hasText(result.responseBody())
                                ? result.responseBody()
                                : (result.errorMessage() != null ? result.errorMessage().replaceAll("/bot[^/\\s]+", "/bot***") : "unknown");
                        log.warn("[WebhookDispatcher] Gửi sự kiện {} tới {} (workspace={}) thất bại (HTTP {}): {}",
                                eventType, entity.getProvider(), targetWorkspaceId, result.statusCode(), errDetail);
                    }
                } catch (Exception ex) {
                    log.warn("[WebhookDispatcher] Lỗi gửi webhook cho provider {} (event={}): {}",
                            entity.getProvider(), eventType, ex.getMessage());
                }
            }
        });
    }

    public String buildPayloadForProvider(
            String provider,
            String eventType,
            String title,
            String summary,
            String slackColor,
            int discordColor,
            Map<String, String> fields,
            Map<String, Object> customData) throws Exception {
        String p = provider != null ? provider.trim().toUpperCase(Locale.ROOT) : "CUSTOM_WEBHOOK";
        if ("SLACK".equals(p)) {
            return buildSlackPayload(title, summary, slackColor, fields);
        } else if ("DISCORD".equals(p)) {
            return buildDiscordPayload(title, summary, discordColor, fields);
        } else {
            return buildCustomWebhookPayload(eventType, customData != null ? customData : Map.of("title", title, "summary", summary));
        }
    }

    public String buildSlackPayload(String title, String summary, String colorHex, Map<String, String> fields) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("text", "*" + title + "*\n" + summary);

        List<Map<String, Object>> blocks = new ArrayList<>();
        blocks.add(Map.of(
                "type", "header",
                "text", Map.of("type", "plain_text", "text", truncate(title, 150))
        ));
        blocks.add(Map.of(
                "type", "section",
                "text", Map.of("type", "mrkdwn", "text", summary)
        ));
        payload.put("blocks", blocks);

        List<Map<String, Object>> attachmentFields = new ArrayList<>();
        if (fields != null) {
            for (Map.Entry<String, String> entry : fields.entrySet()) {
                attachmentFields.add(Map.of(
                        "title", entry.getKey(),
                        "value", entry.getValue() != null ? entry.getValue() : "",
                        "short", true
                ));
            }
        }

        Map<String, Object> attachment = new LinkedHashMap<>();
        attachment.put("color", StringUtils.hasText(colorHex) ? colorHex : SLACK_COLOR_PUBLISHED);
        attachment.put("title", title);
        attachment.put("text", summary);
        attachment.put("fields", attachmentFields);
        attachment.put("footer", "LivingDocs Notification Engine");
        attachment.put("ts", Instant.now().getEpochSecond());

        payload.put("attachments", List.of(attachment));
        return objectMapper.writeValueAsString(payload);
    }

    public String buildDiscordPayload(String title, String summary, int colorDecimal, Map<String, String> fields) throws Exception {
        List<Map<String, Object>> embedFields = new ArrayList<>();
        if (fields != null) {
            for (Map.Entry<String, String> entry : fields.entrySet()) {
                embedFields.add(Map.of(
                        "name", entry.getKey(),
                        "value", entry.getValue() != null ? entry.getValue() : "-",
                        "inline", true
                ));
            }
        }

        Map<String, Object> embed = new LinkedHashMap<>();
        embed.put("title", truncate(title, 256));
        embed.put("description", truncate(summary, 2048));
        embed.put("color", colorDecimal);
        embed.put("fields", embedFields);
        embed.put("timestamp", Instant.now().toString());
        embed.put("footer", Map.of("text", "LivingDocs Webhook Dispatcher"));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", "LivingDocs Bot");
        payload.put("embeds", List.of(embed));
        return objectMapper.writeValueAsString(payload);
    }

    public String buildTelegramSendMessageUrl(String botToken, String apiBaseUrl) {
        String base = StringUtils.hasText(apiBaseUrl)
                ? apiBaseUrl.trim().replaceAll("/+$", "")
                : DEFAULT_TELEGRAM_API_BASE_URL;
        return base + "/bot" + botToken.trim() + "/sendMessage";
    }

    public String buildTelegramPayload(String chatId, String title, String summary, Map<String, String> fields) throws Exception {
        StringBuilder text = new StringBuilder();
        text.append("<b>").append(escapeHtml(title)).append("</b>\n");
        if (StringUtils.hasText(summary)) {
            text.append(escapeHtml(summary)).append("\n");
        }
        if (fields != null && !fields.isEmpty()) {
            text.append("\n");
            for (Map.Entry<String, String> entry : fields.entrySet()) {
                text.append("• <b>").append(escapeHtml(entry.getKey())).append(":</b> ")
                        .append(escapeHtml(entry.getValue() != null ? entry.getValue() : "-"))
                        .append("\n");
            }
        }
        text.append("\n<i>LivingDocs Notification Engine</i>");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("chat_id", chatId.trim());
        payload.put("text", truncate(text.toString().trim(), 4096));
        payload.put("parse_mode", "HTML");
        payload.put("disable_web_page_preview", true);
        return objectMapper.writeValueAsString(payload);
    }

    public String buildCustomWebhookPayload(String eventType, Map<String, Object> data) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", eventType);
        payload.put("timestamp", Instant.now().toString());
        payload.put("data", data != null ? data : Collections.emptyMap());
        return objectMapper.writeValueAsString(payload);
    }

    public WebhookSendResult sendHttpWebhook(String webhookUrl, String secret, String jsonBody) {
        long start = System.currentTimeMillis();
        try {
            URI uri = URI.create(webhookUrl.trim());
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(uri)
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .header("User-Agent", "LivingDocs-Webhook-Dispatcher/1.0");

            if (StringUtils.hasText(secret)) {
                String signature = computeHmacSha256(jsonBody, secret.trim());
                reqBuilder.header("X-LivingDocs-Signature", "sha256=" + signature);
            }

            HttpRequest request = reqBuilder
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long latency = System.currentTimeMillis() - start;
            return new WebhookSendResult(
                    response.statusCode() >= 200 && response.statusCode() < 300,
                    response.statusCode(),
                    response.body() != null ? response.body() : "",
                    latency,
                    null
            );
        } catch (Exception ex) {
            long latency = System.currentTimeMillis() - start;
            return new WebhookSendResult(false, 0, "", latency, ex.getMessage());
        }
    }

    private boolean isEventSubscribed(Map<String, Object> cfg, String eventType) {
        Object rawEvents = cfg.get("events");
        if (!(rawEvents instanceof Collection<?> list) || list.isEmpty()) {
            return true;
        }
        for (Object item : list) {
            if (item != null && eventType.equalsIgnoreCase(item.toString().trim())) {
                return true;
            }
        }
        return false;
    }

    private Map<String, Object> parseConfig(String configJson) {
        if (!StringUtils.hasText(configJson)) {
            return Collections.emptyMap();
        }
        try {
            return objectMapper.readValue(configJson, new TypeReference<>() {});
        } catch (Exception e) {
            return Collections.emptyMap();
        }
    }

    private String asString(Object val) {
        return val != null ? val.toString().trim() : null;
    }

    private String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }

    public static String computeHmacSha256(String payload, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        SecretKeySpec keySpec = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        mac.init(keySpec);
        byte[] bytes = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(bytes);
    }

    public record WebhookSendResult(boolean success, int statusCode, String responseBody, long latencyMs, String errorMessage) {
    }
}
