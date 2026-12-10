package com.example.livingdocs_backend.application.service;

import com.example.livingdocs_backend.application.dto.ai.AiSettingDto;
import com.example.livingdocs_backend.infrastructure.ai.GeminiDirectClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Helper dùng chung cho hỏi đáp tổng quát (RAG + AI Engine /v1/chat + GeminiDirectClient + fallback)
 * giữa đồng bộ POST /api/v1/ai/chat và bất đồng bộ DefaultChatMessageProcessor.
 */
@Slf4j
@Service
public class GeneralChatAssistantService {

    private final RestClient restClient;

    @Autowired(required = false)
    private JdbcTemplate jdbcTemplate;

    @Autowired(required = false)
    private AiRuntimeConfigService aiRuntimeConfigService;

    @Autowired(required = false)
    private GeminiDirectClient geminiDirectClient;

    @Autowired
    public GeneralChatAssistantService(@Value("${ai.engine.url:http://localhost:8000}") String aiEngineUrl) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(Duration.ofSeconds(10))
                        .build()
        );
        requestFactory.setReadTimeout(Duration.ofSeconds(25));
        this.restClient = RestClient.builder()
                .baseUrl(aiEngineUrl)
                .requestFactory(requestFactory)
                .build();
    }

    public GeneralChatAssistantService(RestClient restClient,
                                       JdbcTemplate jdbcTemplate,
                                       AiRuntimeConfigService aiRuntimeConfigService,
                                       GeminiDirectClient geminiDirectClient) {
        this.restClient = restClient;
        this.jdbcTemplate = jdbcTemplate;
        this.aiRuntimeConfigService = aiRuntimeConfigService;
        this.geminiDirectClient = geminiDirectClient;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> answerGeneralChat(Map<String, Object> basePayload,
                                                   String message,
                                                   Long workspaceId,
                                                   Long repositoryId,
                                                   Long docId,
                                                   boolean allowRagQuery,
                                                   boolean explicitWorkspace) {
        Map<String, Object> payload = basePayload != null ? new HashMap<>(basePayload) : new HashMap<>();
        String cleanMessage = message != null ? message.trim() : "";

        if (aiRuntimeConfigService != null) {
            if (explicitWorkspace) {
                AiSettingDto settings = aiRuntimeConfigService.getRawSettingsForWorkspace(workspaceId);
                AiRuntimeConfigService.applySettingsToPayload(payload, settings);
            } else {
                aiRuntimeConfigService.applyRuntimeSettings(payload);
            }
        }

        if (allowRagQuery && !cleanMessage.isBlank() && jdbcTemplate != null) {
            if (repositoryId != null) {
                enrichWithGroundingContextByRepo(payload, repositoryId, cleanMessage, workspaceId, explicitWorkspace);
            } else if (docId != null) {
                enrichWithGroundingContextByDoc(payload, docId, cleanMessage, workspaceId, explicitWorkspace);
            } else if (workspaceId != null) {
                enrichWithGroundingContextByWorkspace(payload, workspaceId, cleanMessage, explicitWorkspace);
            }
        }

        String publicContext = loadPublicContext();
        String roleRestrictionNote = payload.get("role_restriction_note") != null
                ? String.valueOf(payload.get("role_restriction_note")).trim()
                : "";
        String selectedRepoNote = payload.get("selected_repo_note") != null
                ? String.valueOf(payload.get("selected_repo_note")).trim()
                : "";
        if (!selectedRepoNote.isBlank()) {
            List<Map<String, Object>> withRepoHeader = new ArrayList<>();
            withRepoHeader.add(Map.of(
                    "source_path", "Kho lưu trữ đang chọn",
                    "content", selectedRepoNote
            ));
            if (payload.get("context_chunks") instanceof List<?> existing) {
                for (Object item : existing) {
                    if (item instanceof Map<?, ?> m) {
                        withRepoHeader.add((Map<String, Object>) m);
                    }
                }
            }
            payload.put("context_chunks", withRepoHeader);
            payload.put("contextChunks", withRepoHeader);
        }
        if (!publicContext.isBlank()) {
            payload.put("public_context", publicContext);
            List<Map<String, Object>> mergedChunks = new ArrayList<>();
            mergedChunks.add(Map.of(
                    "source_path", "Context AI Public (Admin)",
                    "content", publicContext
            ));
            if (payload.get("context_chunks") instanceof List<?> existing) {
                for (Object item : existing) {
                    if (item instanceof Map<?, ?> m) {
                        mergedChunks.add((Map<String, Object>) m);
                    }
                }
            }
            payload.put("context_chunks", mergedChunks);
            payload.put("contextChunks", mergedChunks);
        }

        if (restClient != null) {
            try {
                Map<String, Object> response = restClient.post()
                        .uri("/v1/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve()
                        .body(Map.class);

                Object replyObj = response != null ? response.get("reply") : null;
                if (replyObj != null && !String.valueOf(replyObj).isBlank()) {
                    return response;
                }
            } catch (Exception ex) {
                log.warn("[GeneralChatAssistant] Không thể kết nối AI Engine (/v1/chat): {}. Chuyển sang Gemini Cloud...",
                        ex.getMessage());
            }
        }

        if (geminiDirectClient != null && geminiDirectClient.isAvailable()) {
            try {
                StringBuilder ragContext = new StringBuilder();
                if (!roleRestrictionNote.isBlank()) {
                    ragContext.append("### QUY TẮC PHÂN QUYỀN:\n").append(roleRestrictionNote).append("\n\n");
                }
                if (!selectedRepoNote.isBlank()) {
                    ragContext.append("### KHO LƯU TRỮ ĐÃ CHỌN:\n").append(selectedRepoNote).append("\n\n");
                }
                if (!publicContext.isBlank()) {
                    ragContext.append("### TRI THỨC MẶC ĐỊNH (CONTEXT AI PUBLIC DO ADMIN CẤU HÌNH):\n")
                            .append(publicContext)
                            .append("\n\n");
                }
                if (payload.get("context_chunks") instanceof List<?> chunks && !chunks.isEmpty()) {
                    ragContext.append("### TÀI LIỆU LIÊN QUAN:\n");
                    for (Object c : chunks) {
                        ragContext.append(c.toString()).append("\n");
                    }
                }
                if (payload.get("code_entities") instanceof List<?> entities && !entities.isEmpty()) {
                    ragContext.append("\n### THỰC THỂ MÃ NGUỒN LIÊN QUAN:\n");
                    for (Object e : entities) {
                        ragContext.append(e.toString()).append("\n");
                    }
                }

                List<Map<String, String>> history = Collections.emptyList();
                if (payload.get("history") instanceof List<?> rawHistory && !rawHistory.isEmpty()) {
                    List<Map<String, String>> parsedHistory = new ArrayList<>();
                    for (Object h : rawHistory) {
                        if (h instanceof Map<?, ?> m) {
                            Object r = m.get("role");
                            Object c = m.get("content");
                            if (c != null && !String.valueOf(c).isBlank()) {
                                parsedHistory.add(Map.of(
                                        "role", r != null ? String.valueOf(r) : "user",
                                        "content", String.valueOf(c)
                                ));
                            }
                        }
                    }
                    history = parsedHistory;
                }

                Optional<String> geminiReply = geminiDirectClient.answerChat(
                        cleanMessage,
                        ragContext.toString(),
                        history,
                        explicitWorkspace ? workspaceId : null
                );
                if (geminiReply.isPresent() && !geminiReply.get().isBlank()) {
                    return Map.of(
                            "status", "success",
                            "provider", "gemini",
                            "model", "Google Gemini Flash",
                            "reply", geminiReply.get()
                    );
                }
            } catch (Exception ex) {
                log.warn("[GeneralChatAssistant] Lỗi khi gọi Gemini Direct Chat: {}", ex.getMessage());
            }
        }

        String fallbackReply = "Chào bạn! Tôi là **Trợ lý AI LivingDocs**.\n\n"
                + "Tôi sẵn sàng hỗ trợ bạn về:\n"
                + "- **Workspace:** Soạn thảo, nạp và xuất tài liệu Word (`.docx`), đối chiếu Template chuẩn.\n"
                + "- **Khoảng trống tài liệu:** Tìm kiếm các Class, Method chưa có tài liệu và tự động sinh bổ sung.\n"
                + "- **Cây mã nguồn (AST):** Bóc tách các thành phần mã nguồn bằng Tree-sitter AST.\n"
                + "- **Cảnh báo sai lệch (Drift):** Phát hiện code thay đổi so với tài liệu hiện tại.\n\n"
                + "*Hệ thống đang sẵn sàng, bạn hãy đặt câu hỏi chi tiết để được hỗ trợ nhé!*";

        return Map.of(
                "status", "success",
                "provider", "fallback",
                "model", "LivingDocs Assistant (Offline Guide)",
                "reply", fallbackReply
        );
    }

    /**
     * Trả lời riêng cho khách chưa đăng nhập ngoài Landing Page:
     * CHỈ dựa trên nội dung Context AI Public do Admin cấu hình, không gọi DB/RAG nội bộ.
     */
    public Map<String, Object> answerLandingPageChat(String message) {
        String cleanMessage = message != null ? message.trim() : "";
        String publicContext = loadPublicContext();
        if (publicContext.isBlank()) {
            return Map.of(
                    "status", "success",
                    "provider", "policy",
                    "model", "Context AI Public",
                    "reply", "Hiện tại trợ lý công khai chưa được quản trị viên cấu hình nội dung giới thiệu. Vui lòng đăng nhập để sử dụng đầy đủ tính năng ZaZa AI."
            );
        }
        if (cleanMessage.isBlank()) {
            return Map.of(
                    "status", "success",
                    "provider", "policy",
                    "model", "Context AI Public",
                    "reply", "Vui lòng nhập câu hỏi của bạn."
            );
        }

        if (geminiDirectClient != null && geminiDirectClient.isAvailable()) {
            String landingSystemPrompt = "Bạn là Gehihi AI — trợ lý giới thiệu công khai trên trang chủ của LivingDocs.\n"
                    + "Quy tắc bắt buộc:\n"
                    + "1. CHỈ trả lời ngắn gọn, thân thiện bằng tiếng Việt thuần văn bản (KHÔNG dùng ký tự Markdown như ** hay ##) dựa trên TRI THỨC CÔNG KHAI bên dưới.\n"
                    + "2. TUYỆT ĐỐI KHÔNG dùng kiến thức bên ngoài và KHÔNG suy diễn.\n"
                    + "3. Nếu câu hỏi không liên quan đến LivingDocs hoặc không nằm trong TRI THỨC CÔNG KHAI, chỉ trả lời ngắn gọn đúng 1 câu: "
                    + "\"Tôi chỉ trả lời những thông tin liên quan đến LivingDocs thôi ạ.\" — không giải thích dài dòng.";

            String userPrompt = "### TRI THỨC CÔNG KHAI:\n" + publicContext + "\n\nCâu hỏi của khách: " + cleanMessage;

            Optional<String> reply = geminiDirectClient.callGemini(
                    landingSystemPrompt,
                    Collections.emptyList(),
                    userPrompt,
                    0.2,
                    null
            );
            if (reply.isPresent() && !reply.get().isBlank()) {
                return Map.of(
                        "status", "success",
                        "provider", "gemini",
                        "model", "Gehihi AI",
                        "reply", reply.get().replace("**", "")
                );
            }
        }

        return Map.of(
                "status", "success",
                "provider", "policy",
                "model", "Context AI Public",
                "reply", publicContext
        );
    }

    private void enrichWithGroundingContextByRepo(Map<String, Object> payload,
                                                  Long repositoryId,
                                                  String message,
                                                  Long workspaceId,
                                                  boolean explicitWorkspace) {
        List<Map<String, Object>> contextChunks = new ArrayList<>();
        List<Map<String, Object>> codeEntities = new ArrayList<>();

        String vectorStr = fetchQueryEmbedding(message, workspaceId, explicitWorkspace);

        try {
            if (vectorStr != null) {
                String sql = """
                    SELECT source_path, content
                    FROM knowledge_chunks
                    WHERE repository_id = ? AND embedding IS NOT NULL
                    ORDER BY embedding <=> ?::vector ASC
                    LIMIT 10
                """;
                contextChunks.addAll(queryChunks(sql, repositoryId, vectorStr));
            }
        } catch (Exception ex) {
            log.debug("[GeneralChatAssistant] Không thể truy vấn vector similarity: {}", ex.getMessage());
        }

        if (contextChunks.size() < 5) {
            fetchKeywordOrRepoChunks(contextChunks, repositoryId, null, null, message);
        }

        try {
            String tokenPattern = "%" + firstToken(message) + "%";
            String sql = """
                SELECT file_path, signature, doc_status
                FROM code_entities
                WHERE repository_id = ? AND (signature ILIKE ? OR class_name ILIKE ? OR method_name ILIKE ?)
                LIMIT 10
            """;
            codeEntities.addAll(queryCodeEntities(sql, repositoryId, tokenPattern, tokenPattern, tokenPattern));
            if (codeEntities.isEmpty()) {
                codeEntities.addAll(queryCodeEntities(
                        "SELECT file_path, signature, doc_status FROM code_entities WHERE repository_id = ? ORDER BY entity_id ASC LIMIT 10",
                        repositoryId));
            }
        } catch (Exception ex) {
            log.debug("[GeneralChatAssistant] Không thể truy vấn code_entities: {}", ex.getMessage());
        }

        try {
            Map<String, Object> repoRow = jdbcTemplate.queryForMap(
                    "SELECT repo_name, repo_full_name, default_branch FROM repositories WHERE repository_id = ?",
                    repositoryId);
            String fullName = repoRow.get("repo_full_name") != null
                    ? String.valueOf(repoRow.get("repo_full_name"))
                    : String.valueOf(repoRow.getOrDefault("repo_name", "Repo #" + repositoryId));
            String branch = repoRow.get("default_branch") != null ? String.valueOf(repoRow.get("default_branch")) : "main";

            List<String> docSummaries = jdbcTemplate.query(
                    "SELECT title, target_path, status FROM documents WHERE repo_id = ? ORDER BY updated_at DESC LIMIT 10",
                    (rs, rowNum) -> rs.getString("title") + " (" + rs.getString("target_path") + ", " + rs.getString("status") + ")",
                    repositoryId);

            StringBuilder note = new StringBuilder();
            note.append("Người dùng ĐÃ CHỌN sẵn kho lưu trữ `").append(fullName).append("` (nhánh `").append(branch).append("`). ")
                .append("Hãy trả lời trực tiếp dựa trên dữ liệu tài liệu, chunks và thực thể mã nguồn dưới đây; ")
                .append("TUYỆT ĐỐI KHÔNG yêu cầu người dùng cung cấp lại đường dẫn (link) GitHub hay tải file lên.");
            if (!docSummaries.isEmpty()) {
                note.append("\nDanh sách tài liệu trong kho: ").append(String.join("; ", docSummaries));
            }
            payload.put("selected_repo_note", note.toString());
        } catch (Exception ex) {
            log.debug("[GeneralChatAssistant] Không thể đọc metadata repo #{}: {}", repositoryId, ex.getMessage());
        }

        attachContext(payload, contextChunks, codeEntities);
    }

    private void enrichWithGroundingContextByDoc(Map<String, Object> payload,
                                                 Long docId,
                                                 String message,
                                                 Long workspaceId,
                                                 boolean explicitWorkspace) {
        List<Map<String, Object>> contextChunks = new ArrayList<>();
        String vectorStr = fetchQueryEmbedding(message, workspaceId, explicitWorkspace);

        try {
            if (vectorStr != null) {
                String sql = """
                    SELECT source_path, content
                    FROM knowledge_chunks
                    WHERE document_id = ? AND embedding IS NOT NULL
                    ORDER BY embedding <=> ?::vector ASC
                    LIMIT 10
                """;
                contextChunks.addAll(queryChunks(sql, docId, vectorStr));
            }
        } catch (Exception ex) {
            log.debug("[GeneralChatAssistant] Không thể truy vấn vector similarity theo docId: {}", ex.getMessage());
        }

        if (contextChunks.size() < 5) {
            fetchKeywordOrRepoChunks(contextChunks, null, docId, null, message);
        }

        attachContext(payload, contextChunks, Collections.emptyList());
    }

    private void enrichWithGroundingContextByWorkspace(Map<String, Object> payload,
                                                       Long workspaceId,
                                                       String message,
                                                       boolean explicitWorkspace) {
        List<Map<String, Object>> contextChunks = new ArrayList<>();
        List<Map<String, Object>> codeEntities = new ArrayList<>();

        String vectorStr = fetchQueryEmbedding(message, workspaceId, explicitWorkspace);

        try {
            if (vectorStr != null) {
                String sql = """
                    SELECT kc.source_path, kc.content
                    FROM knowledge_chunks kc
                    JOIN repositories r ON r.repository_id = kc.repository_id
                    WHERE r.workspace_id = ? AND kc.embedding IS NOT NULL
                    ORDER BY kc.embedding <=> ?::vector ASC
                    LIMIT 10
                """;
                contextChunks.addAll(queryChunks(sql, workspaceId, vectorStr));
            }
        } catch (Exception ex) {
            log.debug("[GeneralChatAssistant] Không thể truy vấn vector similarity theo workspace: {}", ex.getMessage());
        }

        if (contextChunks.size() < 5) {
            fetchKeywordOrRepoChunks(contextChunks, null, null, workspaceId, message);
        }

        try {
            String tokenPattern = "%" + firstToken(message) + "%";
            String sql = """
                SELECT ce.file_path, ce.signature, ce.doc_status
                FROM code_entities ce
                JOIN repositories r ON r.repository_id = ce.repository_id
                WHERE r.workspace_id = ? AND (ce.signature ILIKE ? OR ce.class_name ILIKE ? OR ce.method_name ILIKE ?)
                LIMIT 3
            """;
            codeEntities.addAll(queryCodeEntities(sql, workspaceId, tokenPattern, tokenPattern, tokenPattern));
        } catch (Exception ex) {
            log.debug("[GeneralChatAssistant] Không thể truy vấn code_entities theo workspace: {}", ex.getMessage());
        }

        attachContext(payload, contextChunks, codeEntities);
    }

    @SuppressWarnings("unchecked")
    private String fetchQueryEmbedding(String message, Long workspaceId, boolean explicitWorkspace) {
        if (restClient != null) {
            try {
                Map<String, Object> embReq = new HashMap<>();
                embReq.put("text", message);
                if (aiRuntimeConfigService != null) {
                    if (explicitWorkspace) {
                        AiRuntimeConfigService.applySettingsToPayload(
                                embReq, aiRuntimeConfigService.getRawSettingsForWorkspace(workspaceId));
                    } else {
                        aiRuntimeConfigService.applyRuntimeSettings(embReq);
                    }
                }
                Map<String, Object> embResp = restClient.post()
                        .uri("/v1/embeddings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(embReq)
                        .retrieve()
                        .body(Map.class);
                if (embResp != null && embResp.get("embedding") instanceof List<?> list) {
                    return formatVector(list);
                }
            } catch (Exception ex) {
                log.debug("[GeneralChatAssistant] AI Engine embedding không khả dụng, thử Gemini trực tiếp: {}", ex.getMessage());
            }
        }
        if (geminiDirectClient != null) {
            return geminiDirectClient.embedText(message, explicitWorkspace ? workspaceId : null)
                    .map(this::formatVector)
                    .orElse(null);
        }
        return null;
    }

    private void fetchKeywordOrRepoChunks(
            List<Map<String, Object>> target,
            Long repositoryId,
            Long docId,
            Long workspaceId,
            String message) {
        if (jdbcTemplate == null) return;
        Set<String> seenContents = target.stream()
                .map(m -> String.valueOf(m.getOrDefault("content", "")))
                .collect(Collectors.toSet());
        try {
            // 1. Quét Full-Text Search trên toàn bộ chunks của phạm vi đã chọn
            String scopeWhere;
            Object scopeParam;
            if (repositoryId != null) {
                scopeWhere = "kc.repository_id = ?";
                scopeParam = repositoryId;
            } else if (docId != null) {
                scopeWhere = "kc.document_id = ?";
                scopeParam = docId;
            } else if (workspaceId != null) {
                scopeWhere = "r.workspace_id = ?";
                scopeParam = workspaceId;
            } else {
                return;
            }

            String ftsSql = """
                SELECT kc.source_path, kc.content
                FROM knowledge_chunks kc
                JOIN repositories r ON r.repository_id = kc.repository_id
                WHERE """ + scopeWhere + """
                  AND to_tsvector('simple', COALESCE(kc.content, '')) @@ plainto_tsquery('simple', ?)
                ORDER BY ts_rank_cd(to_tsvector('simple', COALESCE(kc.content, '')), plainto_tsquery('simple', ?)) DESC, kc.chunk_id ASC
                LIMIT 10
            """;
            for (Map<String, Object> row : queryChunks(ftsSql, scopeParam, message, message)) {
                String c = String.valueOf(row.getOrDefault("content", ""));
                if (seenContents.add(c)) {
                    target.add(row);
                }
                if (target.size() >= 10) return;
            }

            // 2. Nếu câu hỏi tổng quát (hoặc ít từ khóa khớp), lấy thêm tối đa 10 chunk đại diện của kho để AI đọc trọn ngữ cảnh
            if (target.size() < 5) {
                String fallbackSql = """
                    SELECT kc.source_path, kc.content
                    FROM knowledge_chunks kc
                    JOIN repositories r ON r.repository_id = kc.repository_id
                    WHERE """ + scopeWhere + """
                    ORDER BY kc.chunk_id ASC
                    LIMIT 10
                """;
                for (Map<String, Object> row : queryChunks(fallbackSql, scopeParam)) {
                    String c = String.valueOf(row.getOrDefault("content", ""));
                    if (seenContents.add(c)) {
                        target.add(row);
                    }
                    if (target.size() >= 10) return;
                }
            }
        } catch (Exception ex) {
            log.debug("[GeneralChatAssistant] Lỗi fetchKeywordOrRepoChunks: {}", ex.getMessage());
        }
    }

    private List<Map<String, Object>> queryChunks(String sql, Object... args) {
        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            Map<String, Object> item = new HashMap<>();
            item.put("source_path", rs.getString("source_path"));
            item.put("title", rs.getString("source_path"));
            item.put("content", rs.getString("content"));
            return item;
        }, args);
    }

    private List<Map<String, Object>> queryCodeEntities(String sql, Object... args) {
        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            Map<String, Object> item = new HashMap<>();
            item.put("file_path", rs.getString("file_path"));
            item.put("signature", rs.getString("signature"));
            item.put("docstring", rs.getString("doc_status"));
            return item;
        }, args);
    }

    private void attachContext(Map<String, Object> payload,
                               List<Map<String, Object>> contextChunks,
                               List<Map<String, Object>> codeEntities) {
        if (!contextChunks.isEmpty()) {
            payload.put("context_chunks", contextChunks);
            payload.put("contextChunks", contextChunks);
        }
        if (!codeEntities.isEmpty()) {
            payload.put("code_entities", codeEntities);
            payload.put("codeEntities", codeEntities);
        }
    }

    private String firstToken(String message) {
        String[] tokens = message.split("\\s+");
        return tokens.length > 0 ? tokens[0] : message;
    }

    private String loadPublicContext() {
        if (jdbcTemplate == null) {
            return "";
        }
        try {
            String val = jdbcTemplate.queryForObject(
                    "SELECT setting_value ->> 'content' FROM admin_settings WHERE setting_key = 'context_ai_public'",
                    String.class);
            return val != null ? val.trim() : "";
        } catch (Exception ex) {
            return "";
        }
    }

    private String formatVector(List<?> list) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        return "[" + list.stream().map(Object::toString).collect(Collectors.joining(",")) + "]";
    }
}
