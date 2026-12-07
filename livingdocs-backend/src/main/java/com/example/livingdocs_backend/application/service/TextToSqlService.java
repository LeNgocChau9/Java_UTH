package com.example.livingdocs_backend.application.service;

import com.example.livingdocs_backend.infrastructure.ai.GeminiDirectClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.*;

/**
 * Orchestrates privacy-preserving Text-to-SQL generation via AI Engine `/v1/text-to-sql`
 * with schema-only GeminiDirectClient fallback. Never sends DB rows or RAG chunks.
 */
@Slf4j
@Service
public class TextToSqlService {

    public record TextToSqlDecision(
            String intent,
            String sql,
            String reply,
            String provider,
            String model
    ) {
    }

    private final RestClient restClient;
    private final SqlSchemaProvider sqlSchemaProvider;
    private final AiRuntimeConfigService aiRuntimeConfigService;
    private final GeminiDirectClient geminiDirectClient;
    private final ObjectMapper objectMapper;

    @Autowired
    public TextToSqlService(
            @Value("${ai.engine.url:http://localhost:8000}") String aiEngineUrl,
            SqlSchemaProvider sqlSchemaProvider,
            @Autowired(required = false) AiRuntimeConfigService aiRuntimeConfigService,
            @Autowired(required = false) GeminiDirectClient geminiDirectClient,
            ObjectMapper objectMapper
    ) {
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
        this.sqlSchemaProvider = sqlSchemaProvider;
        this.aiRuntimeConfigService = aiRuntimeConfigService;
        this.geminiDirectClient = geminiDirectClient;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    public TextToSqlService(
            RestClient restClient,
            SqlSchemaProvider sqlSchemaProvider,
            AiRuntimeConfigService aiRuntimeConfigService,
            GeminiDirectClient geminiDirectClient,
            ObjectMapper objectMapper
    ) {
        this.restClient = restClient;
        this.sqlSchemaProvider = sqlSchemaProvider;
        this.aiRuntimeConfigService = aiRuntimeConfigService;
        this.geminiDirectClient = geminiDirectClient;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    public TextToSqlDecision generateSqlOrRoute(String question,
                                                Long workspaceId,
                                                Long repositoryId,
                                                Long userId) {
        return generateSqlOrRoute(question, workspaceId, repositoryId, userId, Collections.emptyList());
    }

    public TextToSqlDecision generateSqlOrRoute(String question,
                                                Long workspaceId,
                                                Long repositoryId,
                                                Long userId,
                                                List<Map<String, String>> history) {
        if (!StringUtils.hasText(question)) {
            throw new IllegalArgumentException("Nội dung câu hỏi không được để trống.");
        }

        String cleanQuestion = question.trim();
        String sanitizedDdl = sqlSchemaProvider.getSanitizedSchemaDdl();

        Map<String, Object> context = new LinkedHashMap<>();
        if (workspaceId != null) {
            context.put("workspace_id", workspaceId);
        }
        if (repositoryId != null) {
            context.put("repository_id", repositoryId);
        }
        if (userId != null) {
            context.put("user_id", userId);
        }

        List<Map<String, String>> safeHistory = history != null ? history : List.of();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("question", cleanQuestion);
        payload.put("schema_ddl", sanitizedDdl);
        payload.put("context", context);
        payload.put("history", safeHistory);
        payload.put("context_chunks", List.of());
        payload.put("code_entities", List.of());

        if (aiRuntimeConfigService != null) {
            aiRuntimeConfigService.applyRuntimeSettingsForWorkspace(payload, workspaceId);
        }

        if (restClient != null) {
            try {
                String rawBody = restClient.post()
                        .uri("/v1/text-to-sql")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve()
                        .body(String.class);

                return parseAiEngineResponse(rawBody);
            } catch (HttpClientErrorException clientEx) {
                log.warn("[TextToSqlService] AI Engine từ chối yêu cầu (4xx): {}", clientEx.getStatusCode());
                throw new IllegalArgumentException("Yêu cầu Text-to-SQL không hợp lệ.");
            } catch (HttpServerErrorException | ResourceAccessException transientEx) {
                log.warn("[TextToSqlService] AI Engine tạm thời gián đoạn ({}). Thử GeminiDirectClient...",
                        transientEx.getMessage());
            } catch (IllegalArgumentException invalidPayloadEx) {
                throw invalidPayloadEx;
            } catch (Exception ex) {
                log.warn("[TextToSqlService] Lỗi khi gọi AI Engine /v1/text-to-sql: {}", ex.getMessage());
            }
        }

        if (geminiDirectClient != null && geminiDirectClient.isAvailable(workspaceId)) {
            Optional<GeminiDirectClient.TextToSqlFallbackResult> directOpt = (history != null && !history.isEmpty())
                    ? geminiDirectClient.generateTextToSql(cleanQuestion, sanitizedDdl, workspaceId, repositoryId, userId, history)
                    : geminiDirectClient.generateTextToSql(cleanQuestion, sanitizedDdl, workspaceId, repositoryId, userId);
            if (directOpt.isPresent()) {
                GeminiDirectClient.TextToSqlFallbackResult r = directOpt.get();
                String normalizedSql = "SQL_QUERY".equalsIgnoreCase(r.intent()) ? normalizeSqlFromAi(r.sql()) : null;
                if ("SQL_QUERY".equalsIgnoreCase(r.intent()) && !StringUtils.hasText(normalizedSql)) {
                    throw new IllegalArgumentException("AI không tạo được câu truy vấn SQL hợp lệ.");
                }
                return new TextToSqlDecision(
                        "SQL_QUERY".equalsIgnoreCase(r.intent()) ? "SQL_QUERY" : "GENERAL_CHAT",
                        normalizedSql,
                        r.reply(),
                        r.provider(),
                        r.model()
                );
            }
        }

        throw new IllegalStateException("Dịch vụ AI Text-to-SQL tạm thời không khả dụng. Vui lòng thử lại sau.");
    }

    private TextToSqlDecision parseAiEngineResponse(String rawBody) {
        if (!StringUtils.hasText(rawBody)) {
            throw new IllegalArgumentException("Phản hồi từ dịch vụ AI Text-to-SQL bị rỗng.");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Phản hồi JSON từ dịch vụ AI Text-to-SQL không hợp lệ.");
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Phản hồi từ dịch vụ AI Text-to-SQL không đúng định dạng.");
        }

        String rawIntent = root.path("intent").asText("").trim().toUpperCase(Locale.ROOT);
        String provider = root.path("provider").asText("ai-engine");
        String model = root.path("model").asText("text-to-sql");
        String reply = root.hasNonNull("reply") ? root.get("reply").asText() : null;

        if ("SQL_QUERY".equals(rawIntent)) {
            String rawSql = root.hasNonNull("sql") ? root.get("sql").asText() : null;
            String normalizedSql = normalizeSqlFromAi(rawSql);
            if (!StringUtils.hasText(normalizedSql)) {
                throw new IllegalArgumentException("AI không tạo được câu truy vấn SQL hợp lệ.");
            }
            return new TextToSqlDecision("SQL_QUERY", normalizedSql, null, provider, model);
        }

        if ("GENERAL_CHAT".equals(rawIntent)) {
            return new TextToSqlDecision("GENERAL_CHAT", null, reply, provider, model);
        }

        throw new IllegalArgumentException("Ý định phản hồi từ AI Text-to-SQL không xác định.");
    }

    static String normalizeSqlFromAi(String rawSql) {
        if (!StringUtils.hasText(rawSql)) {
            return null;
        }
        String text = rawSql.trim();
        if (text.startsWith("```")) {
            int firstNewline = text.indexOf('\n');
            if (firstNewline > 0) {
                text = text.substring(firstNewline + 1);
            }
            if (text.endsWith("```")) {
                text = text.substring(0, text.length() - 3);
            }
            text = text.trim();
        }
        // Strip at most one trailing semicolon only when there are no earlier semicolons
        // so stacked-query injections (e.g. "SELECT 1; DROP TABLE users;--") still reach SqlSafetyValidator intact.
        int firstSemi = text.indexOf(';');
        if (firstSemi >= 0 && firstSemi == text.length() - 1) {
            text = text.substring(0, text.length() - 1).trim();
        }
        return text;
    }
}
