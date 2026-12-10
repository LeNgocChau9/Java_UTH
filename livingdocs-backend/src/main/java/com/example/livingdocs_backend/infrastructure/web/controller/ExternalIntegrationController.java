package com.example.livingdocs_backend.infrastructure.web.controller;

import com.example.livingdocs_backend.application.dto.integration.ExternalIntegrationDto;
import com.example.livingdocs_backend.application.dto.integration.TestExternalIntegrationRequest;
import com.example.livingdocs_backend.application.dto.integration.TestExternalIntegrationResponse;
import com.example.livingdocs_backend.application.dto.integration.UpdateExternalIntegrationRequest;
import com.example.livingdocs_backend.application.service.ExternalIntegrationService;
import com.example.livingdocs_backend.infrastructure.security.UserPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/external-integrations")
@RequiredArgsConstructor
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "External Integrations", description = "Quản lý cấu hình tích hợp ngoài (Slack, Discord, Telegram Bot, Custom Webhook) và kiểm tra kết nối")
public class ExternalIntegrationController {

    private final ExternalIntegrationService integrationService;

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Danh sách cấu hình tích hợp ngoài", description = "Trả về cấu hình Slack, Discord, Telegram Bot, Custom Webhook và các tích hợp mở rộng theo workspace.")
    public ResponseEntity<List<ExternalIntegrationDto>> listIntegrations(
            @RequestParam(value = "workspaceId", required = false) Long workspaceId,
            org.springframework.security.core.Authentication authentication) {
        List<ExternalIntegrationDto> list = integrationService.listIntegrations(workspaceId);
        if (!canManageIntegrations(authentication)) {
            list = list.stream().map(this::redactSecrets).toList();
        }
        return ResponseEntity.ok(list);
    }

    @GetMapping("/{provider}")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Xem chi tiết cấu hình tích hợp theo provider")
    public ResponseEntity<ExternalIntegrationDto> getIntegration(
            @PathVariable String provider,
            @RequestParam(value = "workspaceId", required = false) Long workspaceId,
            org.springframework.security.core.Authentication authentication) {
        ExternalIntegrationDto dto = integrationService.getIntegration(provider, workspaceId);
        return ResponseEntity.ok(canManageIntegrations(authentication) ? dto : redactSecrets(dto));
    }

    private boolean canManageIntegrations(org.springframework.security.core.Authentication authentication) {
        if (authentication == null || authentication.getAuthorities() == null) {
            return false;
        }
        return authentication.getAuthorities().stream()
                .map(org.springframework.security.core.GrantedAuthority::getAuthority)
                .anyMatch(a -> "ROLE_ADMIN".equals(a) || "ROLE_TECH_LEAD".equals(a) || "ROLE_MANAGER".equals(a));
    }

    private ExternalIntegrationDto redactSecrets(ExternalIntegrationDto src) {
        if (src == null) return null;
        java.util.Map<String, Object> safeExtra = src.getExtraConfig() != null
                ? new java.util.HashMap<>(src.getExtraConfig())
                : new java.util.HashMap<>();
        if (safeExtra.get("chatId") != null && !String.valueOf(safeExtra.get("chatId")).isBlank()) {
            safeExtra.put("chatId", "••••••••");
        }
        return ExternalIntegrationDto.builder()
                .integrationId(src.getIntegrationId())
                .provider(src.getProvider())
                .workspaceId(src.getWorkspaceId())
                .enabled(src.isEnabled())
                .webhookUrl(hasText(src.getWebhookUrl()) ? "••••••••" : "")
                .channelName(src.getChannelName())
                .apiBaseUrl(src.getApiBaseUrl())
                .secret(hasText(src.getSecret()) ? "••••••••" : "")
                .apiToken(hasText(src.getApiToken()) ? "••••••••" : "")
                .secretConfigured(src.isSecretConfigured())
                .events(src.getEvents())
                .extraConfig(safeExtra)
                .updatedBy(src.getUpdatedBy())
                .updatedAt(src.getUpdatedAt())
                .build();
    }

    private boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    @PutMapping("/{provider}")
    @PreAuthorize("hasAnyRole('ADMIN','TECH_LEAD','MANAGER')")
    @Operation(summary = "Lưu hoặc cập nhật cấu hình tích hợp ngoài")
    public ResponseEntity<ExternalIntegrationDto> updateIntegration(
            @PathVariable String provider,
            @RequestBody UpdateExternalIntegrationRequest request,
            @RequestParam(value = "workspaceId", required = false) Long workspaceId,
            @AuthenticationPrincipal UserPrincipal principal) {
        Long actorId = principal != null ? principal.getUserId() : null;
        return ResponseEntity.ok(integrationService.upsertIntegration(provider, request, actorId, workspaceId));
    }

    @PostMapping("/test")
    @PreAuthorize("hasAnyRole('ADMIN','TECH_LEAD','MANAGER')")
    @Operation(summary = "Kiểm tra kết nối tích hợp ngoài", description = "Gửi payload thử nghiệm thực tế tới Slack / Discord / Telegram Bot / Custom Webhook và trả về mã trạng thái HTTP.")
    public ResponseEntity<TestExternalIntegrationResponse> testConnection(
            @Valid @RequestBody TestExternalIntegrationRequest request,
            @RequestParam(value = "workspaceId", required = false) Long workspaceId) {
        return ResponseEntity.ok(integrationService.testConnection(request, workspaceId));
    }
}
