package com.example.livingdocs_backend.application.service;

import com.example.livingdocs_backend.infrastructure.persistence.entity.DocumentEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.ExternalIntegrationEntity;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataExternalIntegrationRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dịch vụ ghi ngược các cập nhật tài liệu đã được phê duyệt lên Google Docs hoặc Confluence.
 * Ưu tiên cập nhật đúng đoạn/mục bị thay đổi để giữ nguyên bố cục, bảng biểu, hình ảnh gốc.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ExternalDocWriteBackService {

    public static final String STATUS_SYNCED = "SYNCED";
    public static final String STATUS_SKIPPED_LOCAL_DOC = "SKIPPED_LOCAL_DOC";
    public static final String STATUS_MISSING_WRITE_CONFIG = "MISSING_WRITE_CONFIG";
    public static final String STATUS_FAILED = "FAILED";

    private static final Pattern GOOGLE_DOCS_ID_PATTERN = Pattern.compile("docs\\.google\\.com/document/d/([a-zA-Z0-9_-]+)");
    private static final Pattern CONFLUENCE_PAGE_PATH_PATTERN = Pattern.compile("/pages/(\\d+)");
    private static final Pattern CONFLUENCE_PAGE_QUERY_PATTERN = Pattern.compile("[?&]pageId=(\\d+)");

    private final SpringDataExternalIntegrationRepository integrationRepository;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataRepositoryRepository repositoryRepository;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(12))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public record ExternalSyncOutcome(
            boolean attempted,
            boolean synced,
            String status,
            String provider,
            String message
    ) {
        public static ExternalSyncOutcome skipped() {
            return new ExternalSyncOutcome(false, false, STATUS_SKIPPED_LOCAL_DOC, null, null);
        }

        public static ExternalSyncOutcome synced(String provider, String message) {
            return new ExternalSyncOutcome(true, true, STATUS_SYNCED, provider, message);
        }

        public static ExternalSyncOutcome missingConfig(String provider, String message) {
            return new ExternalSyncOutcome(true, false, STATUS_MISSING_WRITE_CONFIG, provider, message);
        }

        public static ExternalSyncOutcome failed(String provider, String message) {
            return new ExternalSyncOutcome(true, false, STATUS_FAILED, provider, message);
        }
    }

    public ExternalSyncOutcome syncApprovedUpdate(
            DocumentEntity doc,
            String newMarkdownContent,
            String oldMarkdownContent,
            List<ExternalDocSyncAnalyzerService.DocPatchSuggestion> explicitPatches,
            String actorLabel
    ) {
        if (doc == null || !StringUtils.hasText(doc.getSourceType()) || !StringUtils.hasText(doc.getSourceUrl())) {
            return ExternalSyncOutcome.skipped();
        }
        String sourceType = doc.getSourceType().trim().toUpperCase(Locale.ROOT);
        if (!"GOOGLE_DOCS".equals(sourceType) && !"CONFLUENCE".equals(sourceType)) {
            return ExternalSyncOutcome.skipped();
        }

        List<ExternalDocSyncAnalyzerService.DocPatchSuggestion> patches = resolvePatches(
                doc.getDocId(), oldMarkdownContent, newMarkdownContent, explicitPatches
        );

        try {
            if ("CONFLUENCE".equals(sourceType)) {
                return syncToConfluence(doc, newMarkdownContent, patches, actorLabel);
            }
            return syncToGoogleDocs(doc, newMarkdownContent, patches, actorLabel);
        } catch (Exception ex) {
            log.warn("[ExternalWriteBack] Đồng bộ thất bại cho tài liệu #{} ({}): {}",
                    doc.getDocId(), sourceType, ex.getMessage());
            return ExternalSyncOutcome.failed(sourceType,
                    "Đã lưu trên LivingDocs, nhưng đồng bộ ngược lên "
                            + ("CONFLUENCE".equals(sourceType) ? "Confluence" : "Google Docs")
                            + " thất bại: " + ex.getMessage());
        }
    }

    public String testGoogleDocsWriteConnection(Map<String, Object> cfg) {
        String webhookUrl = asString(cfg.get("webhookUrl"));
        String secret = asString(cfg.get("secret"));
        String serviceAccountJson = resolveServiceAccountJson(cfg);

        if (StringUtils.hasText(webhookUrl)) {
            try {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("action", "PING");
                payload.put("secret", secret != null ? secret : "");
                payload.put("source", "LivingDocs");
                HttpResponse<String> resp = postJsonFollowingRedirects(webhookUrl, objectMapper.writeValueAsString(payload));
                if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                    return "Kết nối Google Apps Script Webhook thành công (HTTP " + resp.statusCode() + ").";
                }
                throw new IllegalStateException("Apps Script trả về HTTP " + resp.statusCode() + ": " + truncate(resp.body(), 200));
            } catch (Exception ex) {
                throw new IllegalStateException("Không thể kiểm tra Google Apps Script Webhook: " + ex.getMessage(), ex);
            }
        }
        if (StringUtils.hasText(serviceAccountJson)) {
            try {
                String token = fetchGoogleServiceAccountAccessToken(serviceAccountJson);
                if (!StringUtils.hasText(token)) {
                    throw new IllegalStateException("Không nhận được OAuth token từ Google.");
                }
                return "Xác thực Google Service Account thành công. Hãy đảm bảo bạn đã chia sẻ quyền chỉnh sửa file Google Docs cho email Service Account.";
            } catch (Exception ex) {
                throw new IllegalStateException("Service Account JSON không hợp lệ hoặc xác thực thất bại: " + ex.getMessage(), ex);
            }
        }
        throw new IllegalArgumentException("Vui lòng nhập Google Apps Script Webhook URL hoặc Google Service Account JSON.");
    }

    public String testConfluenceConnection(Map<String, Object> cfg) {
        String baseUrl = asString(cfg.get("apiBaseUrl"));
        String token = asString(cfg.get("apiToken"));
        if (!StringUtils.hasText(token)) {
            token = asString(cfg.get("secret"));
        }
        if (!StringUtils.hasText(baseUrl) || !StringUtils.hasText(token)) {
            throw new IllegalArgumentException("Vui lòng nhập Confluence Base URL và API Token (email:api_token hoặc PAT).");
        }
        String origin = normalizeConfluenceOrigin(baseUrl);
        String testUrl = origin + "/rest/api/user/current";
        try {
            HttpRequest.Builder req = HttpRequest.newBuilder()
                    .uri(URI.create(testUrl))
                    .timeout(Duration.ofSeconds(12))
                    .header("Accept", "application/json")
                    .header("User-Agent", "LivingDocs-WriteBack/1.0")
                    .GET();
            applyConfluenceAuth(req, token);
            HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                return "Kết nối Confluence API thành công (HTTP " + resp.statusCode() + ").";
            }
            throw new IllegalStateException("Confluence API trả về HTTP " + resp.statusCode() + ": " + truncate(resp.body(), 200));
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Không kết nối được Confluence: " + ex.getMessage(), ex);
        }
    }

    private ExternalSyncOutcome syncToConfluence(
            DocumentEntity doc,
            String newMarkdown,
            List<ExternalDocSyncAnalyzerService.DocPatchSuggestion> patches,
            String actorLabel
    ) throws Exception {
        Map<String, Object> cfg = loadIntegrationConfig("CONFLUENCE", resolveWorkspaceId(doc));
        String apiToken = asString(cfg.get("apiToken"));
        if (!StringUtils.hasText(apiToken)) {
            apiToken = asString(cfg.get("secret"));
        }
        if (!StringUtils.hasText(apiToken)) {
            return ExternalSyncOutcome.missingConfig("CONFLUENCE",
                    "Đã duyệt trên LivingDocs, nhưng chưa có Confluence API Token có quyền sửa trong Cài đặt để đẩy ngược lên Confluence.");
        }

        String pageId = extractConfluencePageId(doc.getSourceUrl());
        if (!StringUtils.hasText(pageId)) {
            return ExternalSyncOutcome.failed("CONFLUENCE",
                    "Không trích xuất được Page ID từ liên kết Confluence: " + doc.getSourceUrl());
        }
        String origin = resolveConfluenceApiBase(doc.getSourceUrl(), asString(cfg.get("apiBaseUrl")));
        String getUrl = origin + "/rest/api/content/" + pageId + "?expand=version,title,body.storage";

        HttpRequest.Builder getReq = HttpRequest.newBuilder()
                .uri(URI.create(getUrl))
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json")
                .header("User-Agent", "LivingDocs-WriteBack/1.0")
                .GET();
        applyConfluenceAuth(getReq, apiToken);
        HttpResponse<String> getResp = httpClient.send(getReq.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (getResp.statusCode() < 200 || getResp.statusCode() >= 300) {
            return ExternalSyncOutcome.failed("CONFLUENCE",
                    "Không đọc được trang Confluence (HTTP " + getResp.statusCode() + "). Kiểm tra token có quyền xem/sửa trang.");
        }

        JsonNode pageJson = objectMapper.readTree(getResp.body());
        String title = pageJson.path("title").asText(StringUtils.hasText(doc.getTitle()) ? doc.getTitle() : "Tài liệu kỹ thuật");
        int nextVersion = pageJson.path("version").path("number").asInt(1) + 1;
        String currentStorageHtml = pageJson.path("body").path("storage").path("value").asText("");
        String updatedStorageHtml = applyPatchesToConfluenceHtml(currentStorageHtml, patches, newMarkdown);

        Map<String, Object> bodyMap = new LinkedHashMap<>();
        bodyMap.put("id", pageId);
        bodyMap.put("type", pageJson.path("type").asText("page"));
        bodyMap.put("title", title);
        bodyMap.put("version", Map.of(
                "number", nextVersion,
                "message", "LivingDocs tự động đồng bộ bởi " + (StringUtils.hasText(actorLabel) ? actorLabel : "LivingDocs")
        ));
        bodyMap.put("body", Map.of(
                "storage", Map.of(
                        "value", updatedStorageHtml,
                        "representation", "storage"
                )
        ));

        String putUrl = origin + "/rest/api/content/" + pageId;
        HttpRequest.Builder putReq = HttpRequest.newBuilder()
                .uri(URI.create(putUrl))
                .timeout(Duration.ofSeconds(18))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("User-Agent", "LivingDocs-WriteBack/1.0")
                .PUT(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(bodyMap), StandardCharsets.UTF_8));
        applyConfluenceAuth(putReq, apiToken);

        HttpResponse<String> putResp = httpClient.send(putReq.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (putResp.statusCode() >= 200 && putResp.statusCode() < 300) {
            return ExternalSyncOutcome.synced("CONFLUENCE",
                    "Đã tự động cập nhật trang Confluence (phiên bản v" + nextVersion + ").");
        }
        return ExternalSyncOutcome.failed("CONFLUENCE",
                "Confluence từ chối cập nhật (HTTP " + putResp.statusCode() + "). Kiểm tra quyền Edit của API Token.");
    }

    private ExternalSyncOutcome syncToGoogleDocs(
            DocumentEntity doc,
            String newMarkdown,
            List<ExternalDocSyncAnalyzerService.DocPatchSuggestion> patches,
            String actorLabel
    ) throws Exception {
        String googleDocId = extractGoogleDocId(doc.getSourceUrl());
        if (!StringUtils.hasText(googleDocId)) {
            return ExternalSyncOutcome.failed("GOOGLE_DOCS",
                    "Không trích xuất được Google Document ID từ: " + doc.getSourceUrl());
        }

        Map<String, Object> cfg = loadIntegrationConfig("GOOGLE_DOCS", resolveWorkspaceId(doc));
        String webhookUrl = asString(cfg.get("webhookUrl"));
        String secret = asString(cfg.get("secret"));
        String serviceAccountJson = resolveServiceAccountJson(cfg);

        // Ưu tiên 1: Google Apps Script Webhook (dễ cấu hình nhất cho mọi tài khoản Gmail)
        if (StringUtils.hasText(webhookUrl)) {
            List<Map<String, String>> cleanPatches = patches.stream()
                    .map(p -> Map.of(
                            "action", p.action() != null ? p.action() : "REPLACE",
                            "section", p.section() != null ? p.section() : "",
                            "originalSnippet", stripMarkdownInline(p.originalSnippet()),
                            "suggestedContent", stripMarkdownInline(p.suggestedContent()),
                            "reason", p.reason() != null ? p.reason() : ""
                    ))
                    .toList();

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("action", "PATCH_DOC");
            payload.put("docId", googleDocId);
            payload.put("docUrl", doc.getSourceUrl());
            payload.put("documentTitle", doc.getTitle());
            payload.put("actor", StringUtils.hasText(actorLabel) ? actorLabel : "LivingDocs");
            payload.put("secret", secret != null ? secret : "");
            payload.put("patches", cleanPatches);
            payload.put("fullText", stripMarkdownDocument(newMarkdown));

            log.info("[ExternalWriteBack] Gửi {} patches tới Google Apps Script cho doc #{}", cleanPatches.size(), doc.getDocId());
            HttpResponse<String> resp = postJsonFollowingRedirects(webhookUrl, objectMapper.writeValueAsString(payload));
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                String body = resp.body() != null ? resp.body().trim() : "";
                if (!body.startsWith("{")) {
                    log.warn("[ExternalWriteBack] Apps Script trả về non-JSON (HTTP {}): {}", resp.statusCode(), truncate(body, 250));
                    return ExternalSyncOutcome.failed("GOOGLE_DOCS",
                            "Google Apps Script không trả về JSON hợp lệ (có thể thiếu quyền hoặc lỗi trong script).");
                }
                JsonNode json = objectMapper.readTree(body);
                if (json.has("ok") && !json.path("ok").asBoolean(true)) {
                    return ExternalSyncOutcome.failed("GOOGLE_DOCS",
                            "Google Apps Script báo lỗi: " + json.path("error").asText("Không rõ nguyên nhân"));
                }
                int applied = json.path("appliedCount").asInt(-1);
                if (applied >= 0) {
                    return ExternalSyncOutcome.synced("GOOGLE_DOCS",
                            "Đã tự động cập nhật Google Docs qua Apps Script (" + applied + " thay đổi).");
                }
                return ExternalSyncOutcome.synced("GOOGLE_DOCS", "Đã tự động cập nhật nội dung lên Google Docs qua Apps Script.");
            }
            return ExternalSyncOutcome.failed("GOOGLE_DOCS",
                    "Google Apps Script Webhook trả về HTTP " + resp.statusCode() + ".");
        }

        // Ưu tiên 2: Google Cloud Service Account JSON (Docs API v1 batchUpdate)
        if (StringUtils.hasText(serviceAccountJson)) {
            String accessToken = fetchGoogleServiceAccountAccessToken(serviceAccountJson);
            String docApiUrl = "https://docs.googleapis.com/v1/documents/" + googleDocId;
            HttpRequest docGetReq = HttpRequest.newBuilder()
                    .uri(URI.create(docApiUrl))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> docGetResp = httpClient.send(docGetReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (docGetResp.statusCode() < 200 || docGetResp.statusCode() >= 300) {
                return ExternalSyncOutcome.failed("GOOGLE_DOCS",
                        "Google Docs API từ chối đọc (HTTP " + docGetResp.statusCode() + "). Hãy chia sẻ quyền Chỉnh sửa file cho email Service Account.");
            }

            JsonNode gdocJson = objectMapper.readTree(docGetResp.body());
            String currentPlainText = extractGoogleDocPlainText(gdocJson);
            int bodyEndIndex = extractGoogleDocBodyEndIndex(gdocJson);

            List<Map<String, Object>> batchRequests = buildGoogleDocsBatchRequests(
                    currentPlainText, bodyEndIndex, patches, newMarkdown
            );
            if (batchRequests.isEmpty()) {
                return ExternalSyncOutcome.synced("GOOGLE_DOCS", "Nội dung Google Docs đã khớp, không có đoạn cần sửa.");
            }

            String batchUrl = docApiUrl + ":batchUpdate";
            HttpRequest batchReq = HttpRequest.newBuilder()
                    .uri(URI.create(batchUrl))
                    .timeout(Duration.ofSeconds(18))
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(Map.of("requests", batchRequests)), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> batchResp = httpClient.send(batchReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (batchResp.statusCode() >= 200 && batchResp.statusCode() < 300) {
                return ExternalSyncOutcome.synced("GOOGLE_DOCS",
                        "Đã tự động cập nhật Google Docs qua Google Docs API (" + batchRequests.size() + " thao tác).");
            }
            return ExternalSyncOutcome.failed("GOOGLE_DOCS",
                    "Google Docs API từ chối ghi (HTTP " + batchResp.statusCode() + "). Kiểm tra quyền Editor của Service Account.");
        }

        return ExternalSyncOutcome.missingConfig("GOOGLE_DOCS",
                "Đã duyệt trên LivingDocs, nhưng chưa cấu hình quyền ghi Google Docs (Apps Script Webhook hoặc Service Account JSON trong Cài đặt -> Tích hợp ngoài).");
    }

    private List<ExternalDocSyncAnalyzerService.DocPatchSuggestion> resolvePatches(
            Long docId,
            String oldMarkdown,
            String newMarkdown,
            List<ExternalDocSyncAnalyzerService.DocPatchSuggestion> explicitPatches
    ) {
        if (explicitPatches != null && !explicitPatches.isEmpty()) {
            return explicitPatches;
        }
        if (docId != null && jdbcTemplate != null) {
            try {
                List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                        "SELECT suggestions_json FROM external_doc_sync_cache WHERE document_id = ?",
                        docId
                );
                if (!rows.isEmpty()) {
                    JsonNode root = objectMapper.readTree(String.valueOf(rows.get(0).get("suggestions_json")));
                    List<ExternalDocSyncAnalyzerService.DocPatchSuggestion> suggestions = objectMapper.convertValue(
                            root.path("suggestions"),
                            new TypeReference<List<ExternalDocSyncAnalyzerService.DocPatchSuggestion>>() {}
                    );
                    if (suggestions != null && !suggestions.isEmpty()) {
                        return suggestions;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return computeTargetedDiffPatches(oldMarkdown, newMarkdown);
    }

    /**
     * Trích xuất các đoạn/mục thay đổi giữa bản cũ và bản mới để sửa có mục tiêu, giữ nguyên phần còn lại.
     */
    private List<ExternalDocSyncAnalyzerService.DocPatchSuggestion> computeTargetedDiffPatches(
            String oldMarkdown,
            String newMarkdown
    ) {
        if (!StringUtils.hasText(newMarkdown)) {
            return List.of();
        }
        if (!StringUtils.hasText(oldMarkdown)) {
            return List.of(new ExternalDocSyncAnalyzerService.DocPatchSuggestion(
                    "ADD", "Cập nhật từ LivingDocs", null, "", newMarkdown.trim(), "Đồng bộ bản tài liệu đã duyệt"
            ));
        }

        Map<String, String> oldSections = splitSections(oldMarkdown);
        Map<String, String> newSections = splitSections(newMarkdown);
        List<ExternalDocSyncAnalyzerService.DocPatchSuggestion> patches = new ArrayList<>();

        for (Map.Entry<String, String> entry : newSections.entrySet()) {
            String heading = entry.getKey();
            String newBody = entry.getValue().trim();
            String oldBody = oldSections.get(heading);
            if (oldBody == null) {
                if (StringUtils.hasText(newBody)) {
                    patches.add(new ExternalDocSyncAnalyzerService.DocPatchSuggestion(
                            "ADD", heading, null, "", newBody, "Bổ sung mục mới sau khi duyệt"
                    ));
                }
            } else if (!normalizeComparable(oldBody).equals(normalizeComparable(newBody))) {
                patches.add(new ExternalDocSyncAnalyzerService.DocPatchSuggestion(
                        "REPLACE", heading, null, oldBody.trim(), newBody, "Cập nhật mục bị thay đổi sau khi duyệt"
                ));
            }
        }
        return patches;
    }

    private Map<String, String> splitSections(String markdown) {
        Map<String, String> map = new LinkedHashMap<>();
        String[] lines = markdown.replace("\r\n", "\n").split("\n");
        String currentHeading = "Mở đầu";
        StringBuilder buf = new StringBuilder();
        for (String line : lines) {
            if (line.matches("^#{1,4}\\s+.+$")) {
                if (buf.length() > 0) {
                    map.put(currentHeading, buf.toString().trim());
                }
                currentHeading = line.replaceFirst("^#{1,4}\\s+", "").trim();
                buf = new StringBuilder();
            } else {
                buf.append(line).append("\n");
            }
        }
        if (buf.length() > 0 || !map.containsKey(currentHeading)) {
            map.put(currentHeading, buf.toString().trim());
        }
        return map;
    }

    private String applyPatchesToConfluenceHtml(
            String currentStorageHtml,
            List<ExternalDocSyncAnalyzerService.DocPatchSuggestion> patches,
            String newMarkdown
    ) {
        if (!StringUtils.hasText(currentStorageHtml)) {
            return markdownToConfluenceStorageHtml(newMarkdown);
        }
        if (patches == null || patches.isEmpty()) {
            return currentStorageHtml;
        }
        String result = currentStorageHtml;
        List<ExternalDocSyncAnalyzerService.DocPatchSuggestion> unmatched = new ArrayList<>();

        for (var patch : patches) {
            String origClean = stripMarkdownInline(patch.originalSnippet()).trim();
            String nextHtml = markdownToConfluenceStorageHtml(patch.suggestedContent());
            boolean replaced = false;

            if (StringUtils.hasText(origClean) && origClean.length() >= 8) {
                // Thử khớp trực tiếp text thuần trong HTML trước
                if (result.contains(origClean)) {
                    result = result.replace(origClean, nextHtml);
                    replaced = true;
                } else {
                    String escapedOrig = escapeXml(origClean);
                    if (result.contains(escapedOrig)) {
                        result = result.replace(escapedOrig, nextHtml);
                        replaced = true;
                    }
                }
            }
            if (!replaced && StringUtils.hasText(patch.section())) {
                Pattern headingPattern = Pattern.compile(
                        "(?is)(<h[1-4][^>]*>[^<]*" + Pattern.quote(patch.section().trim()) + "[^<]*</h[1-4]>)(.*?)(?=<h[1-4]|$)"
                );
                Matcher m = headingPattern.matcher(result);
                if (m.find() && !"ADD".equalsIgnoreCase(patch.action())) {
                    result = m.replaceFirst(Matcher.quoteReplacement(m.group(1) + "\n" + nextHtml + "\n"));
                    replaced = true;
                }
            }
            if (!replaced) {
                unmatched.add(patch);
            }
        }

        if (!unmatched.isEmpty()) {
            StringBuilder appendHtml = new StringBuilder(result);
            for (var patch : unmatched) {
                appendHtml.append("\n<hr/>");
                if (StringUtils.hasText(patch.section())) {
                    appendHtml.append("\n<h3>").append(escapeXml(patch.section())).append("</h3>");
                }
                appendHtml.append("\n").append(markdownToConfluenceStorageHtml(patch.suggestedContent()));
            }
            return appendHtml.toString();
        }
        return result;
    }

    private List<Map<String, Object>> buildGoogleDocsBatchRequests(
            String currentPlainText,
            int bodyEndIndex,
            List<ExternalDocSyncAnalyzerService.DocPatchSuggestion> patches,
            String newMarkdown
    ) {
        List<Map<String, Object>> requests = new ArrayList<>();
        StringBuilder appendedText = new StringBuilder();

        if (patches != null) {
            for (var patch : patches) {
                String origText = stripMarkdownInline(patch.originalSnippet()).trim();
                String nextText = stripMarkdownInline(patch.suggestedContent()).trim();
                if (!StringUtils.hasText(nextText)) continue;

                if (StringUtils.hasText(origText) && origText.length() >= 8 && currentPlainText.contains(origText)) {
                    requests.add(Map.of(
                            "replaceAllText", Map.of(
                                    "containsText", Map.of("text", origText, "matchCase", false),
                                    "replaceText", nextText
                            )
                    ));
                } else {
                    if (appendedText.length() > 0) appendedText.append("\n\n");
                    if (StringUtils.hasText(patch.section())) {
                        appendedText.append(patch.section().trim()).append("\n");
                    }
                    appendedText.append(nextText);
                }
            }
        }

        if (requests.isEmpty() && appendedText.length() == 0 && StringUtils.hasText(newMarkdown)) {
            appendedText.append(stripMarkdownDocument(newMarkdown));
        }
        if (appendedText.length() > 0) {
            int insertPos = Math.max(1, bodyEndIndex - 1);
            requests.add(Map.of(
                    "insertText", Map.of(
                            "location", Map.of("index", insertPos),
                            "text", "\n\n" + appendedText
                    )
            ));
        }
        return requests;
    }

    private String fetchGoogleServiceAccountAccessToken(String serviceAccountJson) throws Exception {
        JsonNode sa = objectMapper.readTree(serviceAccountJson);
        String clientEmail = sa.path("client_email").asText("");
        String privateKeyPem = sa.path("private_key").asText("");
        String tokenUri = sa.path("token_uri").asText("https://oauth2.googleapis.com/token");

        if (!StringUtils.hasText(clientEmail) || !StringUtils.hasText(privateKeyPem)) {
            throw new IllegalArgumentException("Service Account JSON thiếu client_email hoặc private_key");
        }

        long now = Instant.now().getEpochSecond();
        String headerJson = objectMapper.writeValueAsString(Map.of("alg", "RS256", "typ", "JWT"));
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", clientEmail);
        claims.put("scope", "https://www.googleapis.com/auth/documents");
        claims.put("aud", tokenUri);
        claims.put("iat", now);
        claims.put("exp", now + 3600);
        String claimsJson = objectMapper.writeValueAsString(claims);

        Base64.Encoder b64Url = Base64.getUrlEncoder().withoutPadding();
        String signingInput = b64Url.encodeToString(headerJson.getBytes(StandardCharsets.UTF_8))
                + "."
                + b64Url.encodeToString(claimsJson.getBytes(StandardCharsets.UTF_8));

        String pemBody = privateKeyPem
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replace("\\n", "")
                .replaceAll("\\s+", "");
        byte[] keyBytes = Base64.getDecoder().decode(pemBody);
        PrivateKey privateKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(keyBytes));
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(privateKey);
        signature.update(signingInput.getBytes(StandardCharsets.UTF_8));
        String jwt = signingInput + "." + b64Url.encodeToString(signature.sign());

        String form = "grant_type=" + URLEncoder.encode("urn:ietf:params:oauth:grant-type:jwt-bearer", StandardCharsets.UTF_8)
                + "&assertion=" + URLEncoder.encode(jwt, StandardCharsets.UTF_8);

        HttpRequest tokenReq = HttpRequest.newBuilder()
                .uri(URI.create(tokenUri))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> tokenResp = httpClient.send(tokenReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (tokenResp.statusCode() < 200 || tokenResp.statusCode() >= 300) {
            throw new IllegalStateException("Google OAuth token HTTP " + tokenResp.statusCode() + ": " + truncate(tokenResp.body(), 200));
        }
        return objectMapper.readTree(tokenResp.body()).path("access_token").asText("");
    }

    private HttpResponse<String> postJsonFollowingRedirects(String url, String jsonBody) throws Exception {
        HttpClient noRedirectClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(12))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("Accept", "application/json, text/plain")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = noRedirectClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        // Google Apps Script /exec trả về 302 tới script.googleusercontent.com để đọc kết quả thực thi GET
        if (resp.statusCode() >= 300 && resp.statusCode() < 400) {
            String location = resp.headers().firstValue("Location").orElse(null);
            if (StringUtils.hasText(location)) {
                HttpRequest getRedirect = HttpRequest.newBuilder()
                        .uri(URI.create(location))
                        .timeout(Duration.ofSeconds(15))
                        .header("Accept", "application/json, text/plain")
                        .GET()
                        .build();
                return httpClient.send(getRedirect, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            }
        }
        return resp;
    }

    private Long resolveWorkspaceId(DocumentEntity doc) {
        if (doc == null || doc.getRepoId() == null || repositoryRepository == null) {
            return null;
        }
        return repositoryRepository.findById(doc.getRepoId())
                .map(r -> r.getWorkspaceId())
                .orElse(null);
    }

    private Map<String, Object> loadIntegrationConfig(String provider, Long workspaceId) {
        if (integrationRepository == null) return Collections.emptyMap();
        Optional<ExternalIntegrationEntity> opt = Optional.empty();
        if (workspaceId != null) {
            opt = integrationRepository.findByProviderAndWorkspaceId(provider, workspaceId);
        }
        if (opt.isEmpty()) {
            opt = integrationRepository.findFirstByProviderOrderByUpdatedAtDesc(provider);
        }
        if (opt.isEmpty() || !StringUtils.hasText(opt.get().getConfigJson())) {
            return Collections.emptyMap();
        }
        try {
            return objectMapper.readValue(opt.get().getConfigJson(), new TypeReference<>() {});
        } catch (Exception ex) {
            return Collections.emptyMap();
        }
    }

    private String resolveServiceAccountJson(Map<String, Object> cfg) {
        String candidate = asString(cfg.get("apiToken"));
        if (!StringUtils.hasText(candidate) || !candidate.trim().startsWith("{")) {
            candidate = asString(cfg.get("secret"));
        }
        if (StringUtils.hasText(candidate) && candidate.trim().startsWith("{") && candidate.contains("private_key")) {
            return candidate.trim();
        }
        return null;
    }

    private String extractGoogleDocId(String urlOrId) {
        if (!StringUtils.hasText(urlOrId)) return null;
        String trimmed = urlOrId.trim();
        Matcher m = GOOGLE_DOCS_ID_PATTERN.matcher(trimmed);
        if (m.find()) return m.group(1);
        if (trimmed.matches("^[a-zA-Z0-9_-]{10,}$")) return trimmed;
        return null;
    }

    private String extractConfluencePageId(String urlOrId) {
        if (!StringUtils.hasText(urlOrId)) return null;
        String trimmed = urlOrId.trim();
        Matcher m1 = CONFLUENCE_PAGE_PATH_PATTERN.matcher(trimmed);
        if (m1.find()) return m1.group(1);
        Matcher m2 = CONFLUENCE_PAGE_QUERY_PATTERN.matcher(trimmed);
        if (m2.find()) return m2.group(1);
        if (trimmed.matches("^\\d+$")) return trimmed;
        return null;
    }

    private String resolveConfluenceApiBase(String sourceUrl, String configuredBase) {
        if (StringUtils.hasText(configuredBase)) {
            return normalizeConfluenceOrigin(configuredBase);
        }
        URI u = URI.create(sourceUrl.trim());
        String prefix = sourceUrl.contains("/wiki/") ? "/wiki" : "";
        return u.getScheme() + "://" + u.getAuthority() + prefix;
    }

    private String normalizeConfluenceOrigin(String baseUrl) {
        String clean = baseUrl.trim().replaceAll("/+$", "");
        if (clean.contains("/wiki")) {
            int idx = clean.indexOf("/wiki");
            return clean.substring(0, idx + 5);
        }
        return clean;
    }

    private void applyConfluenceAuth(HttpRequest.Builder req, String apiToken) {
        String tok = apiToken.trim();
        if (tok.contains(":") && !tok.startsWith("Basic ") && !tok.startsWith("Bearer ")) {
            String encoded = Base64.getEncoder().encodeToString(tok.getBytes(StandardCharsets.UTF_8));
            req.header("Authorization", "Basic " + encoded);
        } else if (!tok.startsWith("Basic ") && !tok.startsWith("Bearer ")) {
            req.header("Authorization", "Bearer " + tok);
        } else {
            req.header("Authorization", tok);
        }
    }

    private String extractGoogleDocPlainText(JsonNode docJson) {
        StringBuilder sb = new StringBuilder();
        JsonNode content = docJson.path("body").path("content");
        if (content.isArray()) {
            for (JsonNode elem : content) {
                JsonNode pElements = elem.path("paragraph").path("elements");
                if (pElements.isArray()) {
                    for (JsonNode pe : pElements) {
                        sb.append(pe.path("textRun").path("content").asText(""));
                    }
                }
            }
        }
        return sb.toString();
    }

    private int extractGoogleDocBodyEndIndex(JsonNode docJson) {
        JsonNode content = docJson.path("body").path("content");
        int maxEnd = 1;
        if (content.isArray()) {
            for (JsonNode elem : content) {
                int end = elem.path("endIndex").asInt(1);
                if (end > maxEnd) maxEnd = end;
            }
        }
        return maxEnd;
    }

    private String markdownToConfluenceStorageHtml(String markdown) {
        if (!StringUtils.hasText(markdown)) return "";
        String[] lines = markdown.replace("\r\n", "\n").split("\n");
        StringBuilder html = new StringBuilder();
        boolean inCode = false;
        StringBuilder codeBuf = new StringBuilder();
        boolean inList = false;

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("```")) {
                if (inList) {
                    html.append("</ul>\n");
                    inList = false;
                }
                if (!inCode) {
                    inCode = true;
                    codeBuf = new StringBuilder();
                } else {
                    inCode = false;
                    html.append("<ac:structured-macro ac:name=\"code\"><ac:plain-text-body><![CDATA[")
                            .append(codeBuf)
                            .append("]]></ac:plain-text-body></ac:structured-macro>\n");
                }
                continue;
            }
            if (inCode) {
                codeBuf.append(line).append("\n");
                continue;
            }
            if (trimmed.isEmpty()) {
                if (inList) {
                    html.append("</ul>\n");
                    inList = false;
                }
                continue;
            }
            if (trimmed.startsWith("# ")) {
                if (inList) { html.append("</ul>\n"); inList = false; }
                html.append("<h1>").append(formatInlineHtml(trimmed.substring(2))).append("</h1>\n");
            } else if (trimmed.startsWith("## ")) {
                if (inList) { html.append("</ul>\n"); inList = false; }
                html.append("<h2>").append(formatInlineHtml(trimmed.substring(3))).append("</h2>\n");
            } else if (trimmed.startsWith("### ")) {
                if (inList) { html.append("</ul>\n"); inList = false; }
                html.append("<h3>").append(formatInlineHtml(trimmed.substring(4))).append("</h3>\n");
            } else if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                if (!inList) {
                    html.append("<ul>\n");
                    inList = true;
                }
                html.append("<li>").append(formatInlineHtml(trimmed.substring(2))).append("</li>\n");
            } else {
                if (inList) { html.append("</ul>\n"); inList = false; }
                html.append("<p>").append(formatInlineHtml(trimmed)).append("</p>\n");
            }
        }
        if (inList) html.append("</ul>\n");
        return html.toString().trim();
    }

    private String formatInlineHtml(String text) {
        String escaped = escapeXml(text);
        escaped = escaped.replaceAll("\\*\\*([^*]+)\\*\\*", "<strong>$1</strong>");
        escaped = escaped.replaceAll("`([^`]+)`", "<code>$1</code>");
        return escaped;
    }

    private String stripMarkdownDocument(String markdown) {
        if (!StringUtils.hasText(markdown)) return "";
        return markdown.replaceAll("(?m)^#{1,6}\\s+", "")
                .replaceAll("\\*\\*([^*]+)\\*\\*", "$1")
                .replaceAll("`([^`]+)`", "$1")
                .trim();
    }

    private String stripMarkdownInline(String text) {
        if (!StringUtils.hasText(text)) return "";
        return text.replaceAll("\\*\\*([^*]+)\\*\\*", "$1")
                .replaceAll("`([^`]+)`", "$1")
                .trim();
    }

    private String normalizeComparable(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim();
    }

    private String escapeXml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private String asString(Object v) {
        return v != null ? v.toString().trim() : null;
    }

    private String truncate(String s, int max) {
        if (s == null || s.length() <= max) return s == null ? "" : s;
        return s.substring(0, max) + "...";
    }
}
