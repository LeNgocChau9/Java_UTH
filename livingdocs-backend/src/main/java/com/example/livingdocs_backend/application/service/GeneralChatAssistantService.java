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
                    LIMIT 3
                """;
                contextChunks.addAll(queryChunks(sql, repositoryId, vectorStr));
            }
        } catch (Exception ex) {
            log.debug("[GeneralChatAssistant] Không thể truy vấn vector similarity: {}", ex.getMessage());
        }

        if (contextChunks.isEmpty()) {
            try {
                String kw = "%" + message.replaceAll("\\s+", "%") + "%";
                String sql = "SELECT source_path, content FROM knowledge_chunks WHERE repository_id = ? AND content ILIKE ? LIMIT 3";
                contextChunks.addAll(queryChunks(sql, repositoryId, kw));
            } catch (Exception ex) {
                log.debug("[GeneralChatAssistant] Bỏ qua fallback FTS cho knowledge_chunks: {}", ex.getMessage());
            }
        }

        try {
            String tokenPattern = "%" + firstToken(message) + "%";
            String sql = """
                SELECT file_path, signature, doc_status
                FROM code_entities
                WHERE repository_id = ? AND (signature ILIKE ? OR class_name ILIKE ? OR method_name ILIKE ?)
                LIMIT 3
            """;
            codeEntities.addAll(queryCodeEntities(sql, repositoryId, tokenPattern, tokenPattern, tokenPattern));
        } catch (Exception ex) {
            log.debug("[GeneralChatAssistant] Không thể truy vấn code_entities: {}", ex.getMessage());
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
                    LIMIT 3
                """;
                contextChunks.addAll(queryChunks(sql, docId, vectorStr));
            }
        } catch (Exception ex) {
            log.debug("[GeneralChatAssistant] Không thể truy vấn vector similarity theo docId: {}", ex.getMessage());
        }

        if (contextChunks.isEmpty()) {
            try {
                String kw = "%" + message.replaceAll("\\s+", "%") + "%";
                String sql = "SELECT source_path, content FROM knowledge_chunks WHERE document_id = ? AND content ILIKE ? LIMIT 3";
                contextChunks.addAll(queryChunks(sql, docId, kw));
            } catch (Exception ex) {
                log.debug("[GeneralChatAssistant] Bỏ qua fallback FTS theo docId: {}", ex.getMessage());
            }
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
                    LIMIT 3
                """;
                contextChunks.addAll(queryChunks(sql, workspaceId, vectorStr));
            }
        } catch (Exception ex) {
            log.debug("[GeneralChatAssistant] Không thể truy vấn vector similarity theo workspace: {}", ex.getMessage());
        }

        if (contextChunks.isEmpty()) {
            try {
                String kw = "%" + message.replaceAll("\\s+", "%") + "%";
                String sql = """
                    SELECT kc.source_path, kc.content
                    FROM knowledge_chunks kc
                    JOIN repositories r ON r.repository_id = kc.repository_id
                    WHERE r.workspace_id = ? AND kc.content ILIKE ?
                    LIMIT 3
                """;
                contextChunks.addAll(queryChunks(sql, workspaceId, kw));
            } catch (Exception ex) {
                log.debug("[GeneralChatAssistant] Bỏ qua fallback FTS theo workspace: {}", ex.getMessage());
            }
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
        if (restClient == null) {
            return null;
        }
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
            log.debug("[GeneralChatAssistant] Không thể tạo vector embedding cho câu hỏi: {}", ex.getMessage());
        }
        return null;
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

    private String formatVector(List<?> list) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        return "[" + list.stream().map(Object::toString).collect(Collectors.joining(",")) + "]";
    }
}
