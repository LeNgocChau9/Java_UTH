package com.example.livingdocs_backend.infrastructure.ai;

import com.example.livingdocs_backend.application.service.AiRuntimeConfigService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Client kết nối trực tiếp Google Gemini API Cloud (R10) từ Spring Boot backend.
 * Giải quyết triệt để tình huống môi trường Production (Render) không có FastAPI/Ollama chạy nội bộ (localhost:8000),
 * giúp toàn bộ tính năng Sinh tài liệu, Chatbot RAG, Soát sai lệch (Drift), Viết lại tài liệu (Rewrite)
 * hoạt động mượt mà với chùm API Key Gemini và cơ chế luân phiên Model thông minh.
 */
@Slf4j
@Component
public class GeminiDirectClient {

    private static final List<String> CANDIDATE_MODELS = List.of(
            "gemini-3.1-flash-lite",
            "gemini-3.5-flash-lite",
            "gemini-3.6-flash",
            "gemini-3.8-flash",
            "gemini-flash-latest"
    );

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final List<String> configuredKeys;
    private final AtomicInteger keyIndex = new AtomicInteger(0);

    @Autowired(required = false)
    private AiRuntimeConfigService aiRuntimeConfigService;

    public GeminiDirectClient(
            ObjectMapper objectMapper,
            @Value("${gemini.api-keys:}") String geminiApiKeys,
            @Value("${gemini.api-key:}") String geminiApiKey
    ) {
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        Set<String> keys = new LinkedHashSet<>();
        if (StringUtils.hasText(geminiApiKeys)) {
            for (String k : geminiApiKeys.split(",")) {
                if (StringUtils.hasText(k)) {
                    keys.add(k.trim());
                }
            }
        }
        if (StringUtils.hasText(geminiApiKey)) {
            for (String k : geminiApiKey.split(",")) {
                if (StringUtils.hasText(k)) {
                    keys.add(k.trim());
                }
            }
        }
        String envKey = System.getenv("GEMINI_API_KEY");
        if (StringUtils.hasText(envKey)) {
            for (String k : envKey.split(",")) {
                if (StringUtils.hasText(k)) {
                    keys.add(k.trim());
                }
            }
        }
        this.configuredKeys = new ArrayList<>(keys);
        log.info("[GeminiDirectClient] Khởi tạo thành công với {} Google Gemini API keys dự phòng", this.configuredKeys.size());
    }

    public record TextToSqlFallbackResult(
            String intent,
            String sql,
            String reply,
            String provider,
            String model
    ) {
    }

    /**
     * Thu thập danh sách toàn bộ API Key khả dụng (tách biệt từng key từ DB và Environment).
     */
    public List<String> getAllAvailableKeys() {
        return getAllAvailableKeys(null);
    }

    public List<String> getAllAvailableKeys(Long workspaceId) {
        Set<String> keys = new LinkedHashSet<>();
        if (aiRuntimeConfigService != null) {
            try {
                var raw = workspaceId != null
                        ? aiRuntimeConfigService.getRawSettingsForWorkspace(workspaceId)
                        : aiRuntimeConfigService.getRawSettings();
                if (raw != null && StringUtils.hasText(raw.apiKey()) && !AiRuntimeConfigService.isMasked(raw.apiKey())) {
                    for (String k : raw.apiKey().split(",")) {
                        String clean = k.trim();
                        if (StringUtils.hasText(clean) && !AiRuntimeConfigService.isMasked(clean)) {
                            keys.add(clean);
                        }
                    }
                }
            } catch (Exception e) {
                log.debug("[GeminiDirectClient] Không đọc được key từ AdminSettings: {}", e.getMessage());
            }
        }
        for (String k : configuredKeys) {
            if (StringUtils.hasText(k)) {
                keys.add(k.trim());
            }
        }
        return new ArrayList<>(keys);
    }

    /**
     * Lấy 1 API Key đơn lẻ đang hoạt động để gửi request.
     */
    public String getEffectiveApiKey() {
        return getEffectiveApiKey(null);
    }

    public String getEffectiveApiKey(Long workspaceId) {
        List<String> keys = getAllAvailableKeys(workspaceId);
        if (keys.isEmpty()) {
            return "";
        }
        int idx = Math.abs(keyIndex.get() % keys.size());
        return keys.get(idx);
    }

    /**
     * Xoay sang API Key kế tiếp khi gặp lỗi quá hạn mức (HTTP 429) hoặc không xác thực (HTTP 401).
     */
    public void rotateKey() {
        List<String> keys = getAllAvailableKeys();
        if (!keys.isEmpty()) {
            int next = keyIndex.incrementAndGet();
            log.warn("[GeminiDirectClient] Xoay sang API Key kế tiếp (index: {}) do lỗi hạn mức hoặc xác thực", Math.abs(next % keys.size()));
        }
    }

    public boolean isAvailable() {
        return isAvailable(null);
    }

    public boolean isAvailable(Long workspaceId) {
        return !getAllAvailableKeys(workspaceId).isEmpty();
    }

    /**
     * Gọi Google Gemini API để sinh nội dung văn bản tổng quát.
     * Tự động thử qua danh sách Candidate Models khi gặp 503 (bận) hoặc 404 (model cũ).
     */
    public Optional<String> callGemini(String systemPrompt, String userPrompt, Double temperature) {
        return callGemini(systemPrompt, userPrompt, temperature, null);
    }

    public Optional<String> callGemini(String systemPrompt, String userPrompt, Double temperature, Long workspaceId) {
        return callGemini(systemPrompt, Collections.emptyList(), userPrompt, temperature, workspaceId);
    }

    public Optional<String> callGemini(
            String systemPrompt,
            List<Map<String, String>> history,
            String userPrompt,
            Double temperature,
            Long workspaceId) {
        return callGeminiParts(systemPrompt, history, List.of(Map.of("text", userPrompt)), temperature, workspaceId);
    }

    public Optional<String> analyzeDiagramImage(
            byte[] imageBytes,
            String mimeType,
            String prompt,
            Long workspaceId) {
        if (imageBytes == null || imageBytes.length == 0) {
            return Optional.empty();
        }
        String safeMime = StringUtils.hasText(mimeType) ? mimeType : "image/png";
        String base64 = Base64.getEncoder().encodeToString(imageBytes);
        List<Map<String, Object>> parts = List.of(
                Map.of("text", prompt),
                Map.of("inline_data", Map.of(
                        "mime_type", safeMime,
                        "data", base64
                ))
        );
        return callGeminiParts(
                "Bạn là kiến trúc sư phần mềm chuyên đọc sơ đồ kỹ thuật (Architecture, Sequence, ERD, Flowchart).",
                Collections.emptyList(),
                parts,
                0.2,
                workspaceId
        );
    }

    private Optional<String> callGeminiParts(
            String systemPrompt,
            List<Map<String, String>> history,
            List<Map<String, Object>> userParts,
            Double temperature,
            Long workspaceId) {
        List<String> availableKeys = getAllAvailableKeys(workspaceId);
        if (availableKeys.isEmpty()) {
            log.warn("[GeminiDirectClient] Không có API Key Gemini khả dụng");
            return Optional.empty();
        }

        List<Map<String, Object>> contents = new ArrayList<>();
        if (history != null && !history.isEmpty()) {
            for (Map<String, String> turn : history) {
                if (turn == null) continue;
                String text = turn.get("content");
                if (!StringUtils.hasText(text)) continue;
                String role = turn.get("role");
                String geminiRole = ("assistant".equalsIgnoreCase(role) || "model".equalsIgnoreCase(role))
                        ? "model"
                        : "user";
                contents.add(Map.of(
                        "role", geminiRole,
                        "parts", List.of(Map.of("text", text.trim()))
                ));
            }
        }
        contents.add(Map.of(
                "role", "user",
                "parts", userParts
        ));

        int maxKeyAttempts = Math.min(availableKeys.size(), 3);
        for (int keyAttempt = 0; keyAttempt < maxKeyAttempts; keyAttempt++) {
            String apiKey = getEffectiveApiKey(workspaceId);
            if (!StringUtils.hasText(apiKey)) {
                break;
            }

            for (String model : CANDIDATE_MODELS) {
                String url = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent?key=" + apiKey;
                try {
                    Map<String, Object> bodyMap = new HashMap<>();
                    if (StringUtils.hasText(systemPrompt)) {
                        bodyMap.put("system_instruction", Map.of(
                                "parts", List.of(Map.of("text", systemPrompt))
                        ));
                    }
                    bodyMap.put("contents", contents);
                    bodyMap.put("generationConfig", Map.of(
                            "temperature", temperature != null ? temperature : 0.3,
                            "maxOutputTokens", 8192
                    ));

                    String jsonPayload = objectMapper.writeValueAsString(bodyMap);

                    HttpRequest request = HttpRequest.newBuilder()
                            .uri(URI.create(url))
                            .timeout(Duration.ofSeconds(25))
                            .header("Content-Type", "application/json")
                            .header("x-goog-api-key", apiKey)
                            .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                            .build();

                    HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                    int status = response.statusCode();

                    if (status == 200) {
                        JsonNode root = objectMapper.readTree(response.body());
                        JsonNode candidates = root.path("candidates");
                        if (candidates.isArray() && !candidates.isEmpty()) {
                            JsonNode textNode = candidates.get(0).path("content").path("parts").get(0).path("text");
                            if (!textNode.isMissingNode() && StringUtils.hasText(textNode.asText())) {
                                log.info("[GeminiDirectClient] Gọi thành công Gemini Model: {} (ký tự trả về: {})", model, textNode.asText().length());
                                return Optional.of(textNode.asText());
                            }
                        }
                    } else if (status == 401 || status == 429) {
                        log.warn("[GeminiDirectClient] Key gặp lỗi HTTP {} trên model {}. Đang xoay key...", status, model);
                        rotateKey();
                        break; // Chuyển sang thử key kế tiếp ngay
                    } else if (status == 503 || status == 404) {
                        log.warn("[GeminiDirectClient] Model {} trả về HTTP {}. Chuyển sang model kế tiếp...", model, status);
                    } else {
                        log.warn("[GeminiDirectClient] Gemini API lỗi HTTP {}: {}", status, response.body());
                    }
                } catch (Exception e) {
                    log.warn("[GeminiDirectClient] Lỗi khi gọi Gemini model {}: {}", model, e.getMessage());
                }
            }
        }

        return Optional.empty();
    }

    /**
     * Sinh tài liệu kỹ thuật hoàn chỉnh dựa trên phân tích AST và mẫu tài liệu.
     */
    public Optional<String> generateTechnicalDoc(
            String templateType,
            String targetName,
            String filePath,
            String commitHash,
            List<?> entities,
            String sourceCode,
            String repoSummary
    ) {
        String entitiesJson = "";
        try {
            entitiesJson = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(entities != null ? entities : List.of());
        } catch (Exception ignored) {
        }

        String codeSnippet = "";
        if (StringUtils.hasText(sourceCode)) {
            codeSnippet = "\n### ĐOẠN MÃ NGUỒN THAM CHIẾU:\n```\n"
                    + (sourceCode.length() > 12000 ? sourceCode.substring(0, 12000) + "\n...[cắt bớt để tối ưu]" : sourceCode)
                    + "\n```\n";
        }

        String systemPrompt = "Bạn là Chuyên gia Kiến trúc Phần mềm và Senior Technical Writer cao cấp của hệ thống LivingDocs.\n"
                + "Nhiệm vụ của bạn là phân tích sâu sắc cấu trúc mã nguồn thực tế và viết tài liệu kỹ thuật chuyên nghiệp, chi tiết, đầy đủ bằng định dạng MARKDOWN tiếng Việt.\n"
                + "Tuyệt đối không viết tài liệu chung chung, không bịa đặt các thành phần không có trong mã nguồn.\n"
                + "Hãy tự động tạo các biểu đồ Mermaid trực quan (flowchart, sequenceDiagram, classDiagram) phù hợp với nghiệp vụ thực tế của repository này.";

        String userPrompt = "Hãy tạo tài liệu kỹ thuật hoàn chỉnh cho đối tượng sau:\n"
                + "- Tên thành phần: " + targetName + "\n"
                + "- Đường dẫn tệp: " + filePath + "\n"
                + "- Mã Commit: " + (commitHash != null ? commitHash : "HEAD") + "\n"
                + "- Mẫu tài liệu: " + templateType + "\n"
                + (StringUtils.hasText(repoSummary) ? "- Tổng quan Repository:\n" + repoSummary + "\n" : "")
                + "- Danh sách thực thể mã nguồn (Classes/Methods/Fields):\n" + entitiesJson + "\n"
                + codeSnippet + "\n\n"
                + "YÊU CẦU ĐẶC BIỆT:\n"
                + "1. Cấu trúc bài viết mạch lạc, sử dụng các tiêu đề (#, ##, ###), bảng tóm tắt API/Phương thức, tham số và giá trị trả về.\n"
                + "2. Vẽ biểu đồ Mermaid thực tế biểu diễn luồng hoạt động của thành phần này.\n"
                + "3. Hướng dẫn sử dụng và kiểm thử rõ ràng.\n"
                + "4. Chỉ trả về nội dung Markdown thuần túy (không bọc trong thẻ giải thích bên ngoài).";

        return callGemini(systemPrompt, userPrompt, 0.2);
    }

    /**
     * Hỗ trợ hỏi đáp thông minh (Chatbot Assistant) kết hợp ngữ cảnh RAG từ tài liệu và mã nguồn.
     */
    public Optional<String> answerChat(String userMessage, String ragContext) {
        return answerChat(userMessage, ragContext, Collections.emptyList(), null);
    }

    public Optional<String> answerChat(
            String userMessage,
            String ragContext,
            List<Map<String, String>> history,
            Long workspaceId) {
        String systemPrompt = "Bạn là ZaZa AI — Trợ lý AI Thông minh của nền tảng LivingDocs (AI Documentation Platform).\n"
                + "Bạn am hiểu sâu sắc về kiến trúc phần mềm, quy trình Living Documentation, phân tích AST, kiểm soát sai lệch tài liệu (Drift Detection), và các công nghệ Java, TypeScript, Next.js, Spring Boot.\n"
                + "Hãy ghi nhớ ngữ cảnh các tin nhắn trước trong cùng cuộc trò chuyện và trả lời người dùng một cách thân thiện, chính xác, ngắn gọn nhưng đầy đủ chuyên môn bằng tiếng Việt có định dạng Markdown đẹp mắt.";

        String userPrompt = userMessage;
        if (StringUtils.hasText(ragContext)) {
            userPrompt = "Dưới đây là ngữ cảnh liên quan từ kho tài liệu và mã nguồn của dự án:\n"
                    + "```\n" + ragContext + "\n```\n\n"
                    + "Câu hỏi của người dùng: " + userMessage;
        }

        return callGemini(systemPrompt, history, userPrompt, 0.4, workspaceId);
    }

    /**
     * Tự động viết lại mục tài liệu bị tác động bởi thay đổi mã nguồn (Auto-Draft on Drift).
     */
    public Optional<String> rewriteDocSnippet(String currentDoc, String codeDiff, String entityName) {
        String systemPrompt = "Bạn là Senior Technical Writer chuyên về tài liệu sống (Living Documentation).\n"
                + "Nhiệm vụ của bạn là phân tích đoạn code diff (thay đổi mã nguồn) và cập nhật lại bản thảo tài liệu kỹ thuật hiện tại sao cho phản ánh chính xác nhất logic mới, giữ nguyên định dạng Markdown và phong cách của tài liệu ban đầu.\n"
                + "QUY TẮC QUAN TRỌNG: Chỉ trả về thuần nội dung tài liệu Markdown sau khi cập nhật. Tuyệt đối không viết lời chào, không mở đầu kiểu 'Chào bạn...', không bọc khối ```markdown thừa thãi.";

        String userPrompt = "Tài liệu hiện tại:\n```markdown\n" + currentDoc + "\n```\n\n"
                + "Mã nguồn thay đổi (Code Diff):\n```diff\n" + codeDiff + "\n```\n\n"
                + "Hãy phân tích thay đổi của thành phần '" + entityName + "' và cập nhật lại toàn bộ tài liệu Markdown hoàn chỉnh phản ánh đúng logic mới.";

        return callGemini(systemPrompt, userPrompt, 0.2);
    }

    /**
     * Fallback Text-to-SQL trực tiếp qua Gemini khi AI Engine không khả dụng.
     * Chỉ gửi schema DDL đã làm sạch, câu hỏi và context IDs (tuyệt đối không gửi dữ liệu DB thô).
     */
    public Optional<TextToSqlFallbackResult> generateTextToSql(
            String question,
            String schemaDdl,
            Long workspaceId,
            Long repositoryId,
            Long userId
    ) {
        return generateTextToSql(question, schemaDdl, workspaceId, repositoryId, userId, Collections.emptyList());
    }

    public Optional<TextToSqlFallbackResult> generateTextToSql(
            String question,
            String schemaDdl,
            Long workspaceId,
            Long repositoryId,
            Long userId,
            List<Map<String, String>> history
    ) {
        if (!StringUtils.hasText(question) || !isAvailable(workspaceId)) {
            return Optional.empty();
        }

        String systemPrompt = "Bạn là bộ phân loại ý định và sinh truy vấn PostgreSQL chỉ đọc (Text-to-SQL) cho LivingDocs.\n"
                + "Trả về DUY NHẤT một đối tượng JSON hợp lệ (không markdown bọc ngoài) có dạng:\n"
                + "{\"intent\":\"SQL_QUERY\"|\"GENERAL_CHAT\",\"sql\":string|null,\"reply\":string|null}\n"
                + "Quy tắc:\n"
                + "1. Nếu câu hỏi hỏi về số liệu/danh sách/thống kê trong DB (kể cả câu hỏi nối tiếp từ các lượt chat trước), đặt intent=\"SQL_QUERY\", sql là 1 câu SELECT hoặc WITH...SELECT không dấu ';', dùng đúng tên bảng không tiền tố public., không comment.\n"
                + "2. Nếu câu hỏi mang tính khái niệm/hướng dẫn hoặc hỏi lại về nội dung hội thoại trước mà không cần truy vấn DB, đặt intent=\"GENERAL_CHAT\", sql=null, reply ngắn gọn bằng tiếng Việt.\n"
                + "3. Tuyệt đối không sinh INSERT/UPDATE/DELETE/DROP/ALTER/TRUNCATE/COPY/pg_sleep hoặc truy cập bảng nhạy cảm.\n"
                + "4. Khi câu hỏi hỏi về số lượng/tên/email/vai trò/trạng thái người dùng hoặc thành viên, hãy truy vấn bảng v_member_directory (KHÔNG tự thêm điều kiện lọc status='ACTIVE' trừ khi người dùng hỏi riêng người đang hoạt động).";

        StringBuilder userPrompt = new StringBuilder();
        userPrompt.append("### SANITIZED SCHEMA DDL (NO RAW ROWS):\n")
                .append(StringUtils.hasText(schemaDdl) ? schemaDdl : "(empty)")
                .append("\n\n### ACTIVE CONTEXT:\n");
        if (workspaceId != null) {
            userPrompt.append("- workspace_id: ").append(workspaceId).append("\n");
        } else {
            userPrompt.append("- scope: ALL_WORKSPACES (Toàn hệ thống)\n");
        }
        if (repositoryId != null) {
            userPrompt.append("- repository_id: ").append(repositoryId).append("\n");
        }
        if (userId != null) {
            userPrompt.append("- user_id: ").append(userId).append("\n");
        }
        userPrompt.append("\n### USER QUESTION:\n").append(question.trim());

        Optional<String> rawOpt = callGemini(systemPrompt, history, userPrompt.toString(), 0.1, workspaceId);
        if (rawOpt.isEmpty() || !StringUtils.hasText(rawOpt.get())) {
            return Optional.empty();
        }

        String raw = rawOpt.get().trim();
        String cleaned = stripCodeFence(raw);
        try {
            JsonNode node = objectMapper.readTree(cleaned);
            if (node.isObject() && node.has("intent")) {
                String intent = node.path("intent").asText("GENERAL_CHAT").trim().toUpperCase(Locale.ROOT);
                String sql = node.hasNonNull("sql") ? node.get("sql").asText() : null;
                String reply = node.hasNonNull("reply") ? node.get("reply").asText() : null;
                return Optional.of(new TextToSqlFallbackResult(intent, sql, reply, "gemini", "gemini-direct"));
            }
        } catch (Exception ignored) {
            // Fall through to plain SQL or general text interpretation
        }

        String upper = cleaned.toUpperCase(Locale.ROOT);
        if (upper.startsWith("SELECT ") || upper.startsWith("WITH ")) {
            return Optional.of(new TextToSqlFallbackResult("SQL_QUERY", cleaned, null, "gemini", "gemini-direct"));
        }
        return Optional.of(new TextToSqlFallbackResult("GENERAL_CHAT", null, raw, "gemini", "gemini-direct"));
    }

    /**
     * Kết hợp câu hỏi gốc, ngữ cảnh hội thoại và kết quả SQL thực tế để trả lời bằng ngôn ngữ tự nhiên hợp lý.
     */
    public Optional<String> formatSqlResultNaturally(
            String question,
            String executedSql,
            String markdownTableResult,
            List<Map<String, String>> history,
            Long workspaceId,
            boolean globalScope) {
        if (!StringUtils.hasText(question) || !isAvailable(workspaceId)) {
            return Optional.empty();
        }
        String systemPrompt = "Bạn là ZaZa AI — trợ lý dữ liệu thông minh của LivingDocs.\n"
                + "Nhiệm vụ: Dựa vào CÂU HỎI của người dùng và KẾT QUẢ TRUY VẤN SQL thực tế từ cơ sở dữ liệu, hãy trả lời bằng tiếng Việt tự nhiên, rõ ràng, thân thiện và chính xác tuyệt đối theo số liệu đã truy vấn.\n"
                + "Quy tắc:\n"
                + "1. Tuyệt đối KHÔNG bịa thêm số liệu ngoài kết quả SQL được cung cấp.\n"
                + "2. Nếu chỉ có 1 con số/giá trị (ví dụ đếm số lượng), hãy trả lời thành câu hoàn chỉnh tự nhiên nêu rõ phạm vi ("
                + (globalScope ? "toàn hệ thống" : "trong doanh nghiệp hiện tại")
                + ").\n"
                + "3. Nếu có nhiều dòng dữ liệu (danh sách), hãy tóm tắt ngắn gọn ở đầu câu rồi giữ lại bảng Markdown gọn đẹp để người dùng dễ đọc.\n"
                + "4. Không hiển thị câu lệnh SQL thô trong câu trả lời trừ khi người dùng hỏi.";

        String userPrompt = "Câu hỏi của người dùng: " + question.trim() + "\n"
                + "Phạm vi dữ liệu: " + (globalScope ? "Toàn hệ thống" : "Doanh nghiệp ID #" + workspaceId) + "\n"
                + "Kết quả truy vấn SQL:\n" + markdownTableResult;

        return callGemini(systemPrompt, history, userPrompt, 0.2, workspaceId);
    }

    /**
     * Tạo vector embedding 768 chiều (L2 normalized) trực tiếp qua Google Gemini API
     * khi AI Engine nội bộ không khả dụng.
     */
    public Optional<List<Double>> embedText(String text, Long workspaceId) {
        if (!StringUtils.hasText(text)) {
            return Optional.empty();
        }
        List<String> availableKeys = getAllAvailableKeys(workspaceId);
        if (availableKeys.isEmpty()) {
            return Optional.empty();
        }
        String trimmed = text.trim();
        if (trimmed.length() > 8000) {
            trimmed = trimmed.substring(0, 8000);
        }

        List<String> embedModels = List.of("gemini-embedding-001", "text-embedding-004");
        int maxKeyAttempts = Math.min(availableKeys.size(), 3);
        for (int keyAttempt = 0; keyAttempt < maxKeyAttempts; keyAttempt++) {
            String apiKey = getEffectiveApiKey(workspaceId);
            if (!StringUtils.hasText(apiKey)) {
                break;
            }
            for (String model : embedModels) {
                String url = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":embedContent?key=" + apiKey;
                try {
                    Map<String, Object> bodyMap = new HashMap<>();
                    bodyMap.put("content", Map.of("parts", List.of(Map.of("text", trimmed))));
                    bodyMap.put("outputDimensionality", 768);
                    String bodyJson = objectMapper.writeValueAsString(bodyMap);

                    HttpRequest req = HttpRequest.newBuilder()
                            .uri(URI.create(url))
                            .timeout(Duration.ofSeconds(15))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(bodyJson))
                            .build();

                    HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                    if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                        JsonNode valuesNode = objectMapper.readTree(resp.body()).path("embedding").path("values");
                        if (valuesNode.isArray() && !valuesNode.isEmpty()) {
                            List<Double> raw = new ArrayList<>(768);
                            for (JsonNode n : valuesNode) {
                                if (raw.size() >= 768) break;
                                raw.add(n.asDouble());
                            }
                            while (raw.size() < 768) {
                                raw.add(0.0);
                            }
                            double norm = 0.0;
                            for (double v : raw) norm += v * v;
                            norm = Math.sqrt(norm);
                            if (norm > 0.0) {
                                for (int i = 0; i < raw.size(); i++) {
                                    raw.set(i, raw.get(i) / norm);
                                }
                            }
                            return Optional.of(raw);
                        }
                    } else if (resp.statusCode() == 429 || resp.statusCode() == 401 || resp.statusCode() == 403) {
                        rotateKey();
                        break;
                    }
                } catch (Exception ex) {
                    log.debug("[GeminiDirectClient] Embed {} thất bại: {}", model, ex.getMessage());
                }
            }
        }
        return Optional.empty();
    }

    private static String stripCodeFence(String text) {
        String trimmed = text.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            if (firstNewline > 0) {
                trimmed = trimmed.substring(firstNewline + 1);
            }
            if (trimmed.endsWith("```")) {
                trimmed = trimmed.substring(0, trimmed.length() - 3);
            }
        }
        return trimmed.trim();
    }
}
