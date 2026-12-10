package com.example.livingdocs_backend.infrastructure.web.controller;

import com.example.livingdocs_backend.application.dto.ai.AiSettingDto;
import com.example.livingdocs_backend.infrastructure.persistence.entity.AdminSettingEntity;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataAdminSettingRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

@Slf4j
@RestController
@RequestMapping("/api/v1/settings")
@RequiredArgsConstructor
public class AiSettingController {

    private final com.example.livingdocs_backend.application.service.AiRuntimeConfigService aiRuntimeConfigService;
    private final SpringDataAdminSettingRepository adminSettingRepository;
    private final ObjectMapper objectMapper;
    public static final String AI_SETTING_KEY = "ai_configuration";
    public static final String CONTEXT_AI_PUBLIC_KEY = "context_ai_public";

    @GetMapping("/ai")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    public ResponseEntity<AiSettingDto> getAiSettings() {
        return ResponseEntity.ok(aiRuntimeConfigService.getMaskedSettings());
    }

    @PostMapping("/ai")
    @PreAuthorize("hasAnyRole('ADMIN','TECH_LEAD','MANAGER')")
    public ResponseEntity<AiSettingDto> saveAiSettings(@RequestBody AiSettingDto dto) {
        return ResponseEntity.ok(aiRuntimeConfigService.saveSettings(dto));
    }

    @PutMapping("/ai")
    @PreAuthorize("hasAnyRole('ADMIN','TECH_LEAD','MANAGER')")
    public ResponseEntity<AiSettingDto> updateAiSettings(@RequestBody AiSettingDto dto) {
        return ResponseEntity.ok(aiRuntimeConfigService.saveSettings(dto));
    }

    @GetMapping("/ai/scan-local-models")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    public ResponseEntity<Map<String, Object>> scanLocalModels(@RequestParam(name = "url", required = false) String customUrl) {
        String baseUrl = StringUtils.hasText(customUrl) ? customUrl.trim() : "http://127.0.0.1:11434";
        String tagsUrl = baseUrl.replaceAll("/+$", "") + "/api/tags";

        log.info("[AiSettingController] Đang quét model AI Local tại {}", tagsUrl);
        try {
            var requestFactory = new org.springframework.http.client.JdkClientHttpRequestFactory(
                    java.net.http.HttpClient.newBuilder()
                            .version(java.net.http.HttpClient.Version.HTTP_1_1)
                            .connectTimeout(Duration.ofSeconds(3))
                            .build()
            );

            RestClient client = RestClient.builder()
                    .requestFactory(requestFactory)
                    .build();

            String responseBody = client.get()
                    .uri(URI.create(tagsUrl))
                    .retrieve()
                    .body(String.class);

            List<String> models = new ArrayList<>();
            if (StringUtils.hasText(responseBody)) {
                JsonNode root = objectMapper.readTree(responseBody);
                JsonNode modelsNode = root.path("models");
                if (modelsNode.isArray()) {
                    for (JsonNode m : modelsNode) {
                        String name = m.path("name").asText();
                        if (StringUtils.hasText(name)) {
                            models.add(name);
                        }
                    }
                }
            }

            Map<String, Object> result = new HashMap<>();
            result.put("status", "SUCCESS");
            result.put("connected", true);
            result.put("models", models);
            result.put("count", models.size());
            return ResponseEntity.ok(result);

        } catch (Exception ex) {
            log.warn("[AiSettingController] Không thể kết nối quét model tại {}: {}", tagsUrl, ex.getMessage());
            Map<String, Object> errorResult = new HashMap<>();
            errorResult.put("status", "UNAVAILABLE");
            errorResult.put("connected", false);
            errorResult.put("models", Collections.emptyList());
            errorResult.put("message", "Không thể kết nối đến AI Local (" + ex.getMessage() + "). Hãy kiểm tra xem ứng dụng Ollama đã được mở chưa.");
            return ResponseEntity.ok(errorResult);
        }
    }

    @GetMapping("/context-ai-public")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> getContextAiPublic() {
        String content = "";
        Instant updatedAt = null;
        Optional<AdminSettingEntity> opt = adminSettingRepository.findById(CONTEXT_AI_PUBLIC_KEY);
        if (opt.isPresent()) {
            updatedAt = opt.get().getUpdatedAt();
            try {
                JsonNode node = objectMapper.readTree(opt.get().getSettingValue());
                content = node.path("content").asText("");
            } catch (Exception ignored) {}
        }
        Map<String, Object> resp = new HashMap<>();
        resp.put("content", content);
        resp.put("updatedAt", updatedAt);
        return ResponseEntity.ok(resp);
    }

    @PutMapping("/context-ai-public")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> saveContextAiPublic(
            @RequestBody Map<String, Object> body,
            @org.springframework.security.core.annotation.AuthenticationPrincipal com.example.livingdocs_backend.infrastructure.security.UserPrincipal principal) {
        String content = body != null && body.get("content") != null
                ? String.valueOf(body.get("content")).trim()
                : "";
        try {
            String json = objectMapper.writeValueAsString(Map.of("content", content));
            AdminSettingEntity entity = adminSettingRepository.findById(CONTEXT_AI_PUBLIC_KEY)
                    .orElseGet(() -> AdminSettingEntity.builder().settingKey(CONTEXT_AI_PUBLIC_KEY).build());
            entity.setSettingValue(json);
            if (principal != null && principal.getUserId() != null) {
                entity.setUpdatedBy(principal.getUserId());
            }
            entity.setUpdatedAt(Instant.now());
            AdminSettingEntity saved = adminSettingRepository.save(entity);
            Map<String, Object> resp = new HashMap<>();
            resp.put("content", content);
            resp.put("updatedAt", saved.getUpdatedAt());
            return ResponseEntity.ok(resp);
        } catch (Exception ex) {
            throw new IllegalStateException("Không thể lưu Context AI Public: " + ex.getMessage(), ex);
        }
    }

    private AiSettingDto defaultSettings() {
        return AiSettingDto.builder()
                .cloudProvider("gemini")
                .apiKey("")
                .localAiUrl("http://127.0.0.1:11434")
                .localModel("qwen2.5-coder:7b")
                .routingMode("auto")
                .build();
    }
}
