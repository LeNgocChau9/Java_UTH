package com.example.livingdocs_backend.infrastructure.web.controller;

import com.example.livingdocs_backend.application.dto.ChatEnqueueResponse;
import com.example.livingdocs_backend.application.dto.ChatHistoryResponse;
import com.example.livingdocs_backend.application.dto.ChatMessageEnqueueRequest;
import com.example.livingdocs_backend.application.service.AdminAiActionService;
import com.example.livingdocs_backend.application.service.AiRuntimeConfigService;
import com.example.livingdocs_backend.application.service.ChatQueueService;
import com.example.livingdocs_backend.application.service.GeneralChatAssistantService;
import com.example.livingdocs_backend.domain.exception.AuthenticationException;
import com.example.livingdocs_backend.infrastructure.ai.GeminiDirectClient;
import com.example.livingdocs_backend.infrastructure.parser.DocxToMarkdownParser;
import com.example.livingdocs_backend.infrastructure.security.PublicChatGuardService;
import com.example.livingdocs_backend.infrastructure.security.TenantAccessService;
import com.example.livingdocs_backend.infrastructure.security.UserPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.*;

/**
 * Controller tiếp nhận yêu cầu hỏi đáp Chatbot AI từ giao diện người dùng.
 * Hỗ trợ cả endpoint đồng bộ (/chat cho public & proofread) và hàng đợi bất đồng bộ (/chat/messages, /chat/history).
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/ai")
public class AiChatController {

    private final RestClient restClient;

    @Autowired(required = false)
    private JdbcTemplate jdbcTemplate;

    @Autowired(required = false)
    private AiRuntimeConfigService aiRuntimeConfigService;

    @Autowired(required = false)
    private GeminiDirectClient geminiDirectClient;

    @Autowired(required = false)
    private TenantAccessService tenantAccessService;

    @Autowired(required = false)
    private PublicChatGuardService publicChatGuardService;

    @Autowired(required = false)
    private AdminAiActionService adminAiActionService;

    @Autowired(required = false)
    private ChatQueueService chatQueueService;

    @Autowired(required = false)
    private GeneralChatAssistantService generalChatAssistantService;

    @Autowired
    public AiChatController(@Value("${ai.engine.url:http://localhost:8000}") String aiEngineUrl) {
        this.restClient = RestClient.builder()
                .baseUrl(aiEngineUrl)
                .requestFactory(new org.springframework.http.client.JdkClientHttpRequestFactory(
                        java.net.http.HttpClient.newBuilder()
                                .version(java.net.http.HttpClient.Version.HTTP_1_1)
                                .connectTimeout(Duration.ofSeconds(10))
                                .build()
                ))
                .build();
    }

    @PostMapping("/chat/messages")
    public ResponseEntity<ChatEnqueueResponse> enqueueChatMessage(
            @RequestBody(required = false) ChatMessageEnqueueRequest request,
            @AuthenticationPrincipal UserPrincipal principal,
            HttpServletRequest httpRequest
    ) {
        UserPrincipal actor = requireAuthenticatedPrincipal(principal);
        chatQueueService.assertAiNotBlocked(actor.getUserId());
        if (request == null || request.message() == null || request.message().trim().isEmpty()) {
            throw new IllegalArgumentException("Nội dung tin nhắn không được để trống.");
        }
        String trimmed = request.message().trim();
        if (trimmed.length() > ChatQueueService.MAX_MESSAGE_LENGTH) {
            throw new IllegalArgumentException("Nội dung tin nhắn vượt quá giới hạn " + ChatQueueService.MAX_MESSAGE_LENGTH + " ký tự.");
        }

        Long workspaceId = actor.getEffectiveWorkspaceId();
        if (tenantAccessService != null) {
            Long repoWorkspaceId = request.repositoryId() != null
                    ? tenantAccessService.requireRepositoryAccess(request.repositoryId())
                    : null;
            Long docWorkspaceId = request.docId() != null
                    ? tenantAccessService.requireDocumentAccess(request.docId())
                    : null;
            TenantAccessService.TenantScope scope = tenantAccessService.currentScope();
            if (scope.hasTenantFilter()) {
                workspaceId = scope.workspaceId();
            } else if (repoWorkspaceId != null) {
                workspaceId = repoWorkspaceId;
            } else if (docWorkspaceId != null) {
                workspaceId = docWorkspaceId;
            }
        }
        // Nếu non-ADMIN chưa có workspaceId (hoặc ADMIN nhưng đã chọn enterprise qua scope), giữ nguyên xử lý;
        // riêng ADMIN ở chế độ "Tất cả doanh nghiệp" (globalAdmin == true, không chọn repo/doc) giữ workspaceId = null
        // để Text-to-SQL thống kê đúng toàn hệ thống (khớp trang Quản trị người dùng).
        boolean isGlobalAdminScope = tenantAccessService != null && tenantAccessService.currentScope().globalAdmin()
                && request.repositoryId() == null && request.docId() == null;
        if (workspaceId == null && actor.isAdmin() && !isGlobalAdminScope) {
            workspaceId = actor.getWorkspaceId() != null ? actor.getWorkspaceId() : 1L;
        }

        ChatEnqueueResponse response = chatQueueService.enqueueMessage(
                actor.getUserId(),
                workspaceId,
                request.conversationId(),
                request.repositoryId(),
                request.docId(),
                trimmed,
                extractClientIp(httpRequest),
                Boolean.TRUE.equals(request.newConversation())
        );
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    @GetMapping("/chat/conversations")
    public ResponseEntity<List<Map<String, Object>>> listUserConversations(
            @RequestParam(required = false) Long repositoryId,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        UserPrincipal actor = requireAuthenticatedPrincipal(principal);
        if (repositoryId != null && tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(repositoryId);
        }
        return ResponseEntity.ok(chatQueueService.listUserConversations(actor.getUserId(), repositoryId));
    }

    @GetMapping("/chat/history")
    public ResponseEntity<ChatHistoryResponse> getChatHistory(
            @RequestParam(required = false) Long conversationId,
            @RequestParam(required = false) Long repositoryId,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        UserPrincipal actor = requireAuthenticatedPrincipal(principal);
        if (repositoryId != null && tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(repositoryId);
        }
        int clampedLimit = Math.max(1, Math.min(limit, 200));
        return ResponseEntity.ok(
                chatQueueService.getHistory(actor.getUserId(), conversationId, repositoryId, clampedLimit)
        );
    }

    @DeleteMapping("/chat/history")
    public ResponseEntity<Map<String, Object>> clearChatHistory(
            @RequestParam(required = false) Long conversationId,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        UserPrincipal actor = requireAuthenticatedPrincipal(principal);
        int deletedCount = chatQueueService.clearHistory(actor.getUserId(), conversationId);
        return ResponseEntity.ok(Map.of(
                "status", "DELETED",
                "deletedCount", deletedCount
        ));
    }

    @PostMapping("/chat/extract-file")
    @org.springframework.security.access.prepost.PreAuthorize("isAuthenticated()")
    public ResponseEntity<Map<String, Object>> extractChatFile(
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("File tải lên không được để trống.");
        }
        String filename = file.getOriginalFilename() != null ? file.getOriginalFilename() : "tai-lieu";
        String lower = filename.toLowerCase(Locale.ROOT);
        String text;
        try {
            if (lower.endsWith(".docx")) {
                text = DocxToMarkdownParser.parseDocxToMarkdown(file.getInputStream());
            } else {
                text = new String(file.getBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
        } catch (Exception ex) {
            throw new IllegalArgumentException("Không thể đọc nội dung file '" + filename + "': " + ex.getMessage(), ex);
        }
        if (text.length() > 12000) {
            text = text.substring(0, 12000) + "\n...(đã rút gọn phần nội dung dài)...";
        }
        return ResponseEntity.ok(Map.of(
                "filename", filename,
                "content", text
        ));
    }

    @PostMapping("/chat/admin-action")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> executeAdminAction(
            @RequestBody Map<String, Object> body,
            @AuthenticationPrincipal UserPrincipal principal) {
        UserPrincipal actor = requireAuthenticatedPrincipal(principal);
        if (adminAiActionService == null) {
            throw new IllegalStateException("AdminAiActionService không khả dụng.");
        }
        return ResponseEntity.ok(adminAiActionService.executeConfirmedAction(body, actor.getUserId(), actor.getEmail()));
    }

    @PostMapping("/chat")
    public ResponseEntity<Map<String, Object>> chatWithAi(
            @RequestBody Map<String, Object> requestPayload,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        log.info("[AiChatController] Nhận tin nhắn chat từ người dùng");
        Map<String, Object> payload = requestPayload != null ? new HashMap<>(requestPayload) : new HashMap<>();

        // 1. Trích xuất context repoId / docId và kiểm tra quyền truy cập multi-tenant TRƯỚC KHI truy vấn DB RAG
        Long repositoryId = extractLong(payload.get("repositoryId"));
        if (repositoryId == null) {
            repositoryId = extractLong(payload.get("repoId"));
        }
        Long docId = extractLong(payload.get("docId"));
        String message = payload.get("message") != null ? String.valueOf(payload.get("message")).trim() : "";

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean isAuthenticated = auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof UserPrincipal;

        if (repositoryId != null || docId != null) {
            if (!isAuthenticated) {
                throw AuthenticationException.unauthorized(
                        "Vui lòng đăng nhập để sử dụng trợ lý AI theo tài liệu hoặc kho mã nguồn của doanh nghiệp.");
            }
            if (tenantAccessService != null) {
                if (repositoryId != null) {
                    tenantAccessService.requireRepositoryAccess(repositoryId);
                }
                if (docId != null) {
                    tenantAccessService.requireDocumentAccess(docId);
                }
            }
        }

        GeneralChatAssistantService assistant = generalChatAssistantService != null
                ? generalChatAssistantService
                : new GeneralChatAssistantService(restClient, jdbcTemplate, aiRuntimeConfigService, geminiDirectClient);

        UserPrincipal actor = (isAuthenticated && auth.getPrincipal() instanceof UserPrincipal p) ? p : null;
        if (actor != null) {
            chatQueueService.assertAiNotBlocked(actor.getUserId());
        }
        String clientIp = extractClientIp(httpRequest);

        // Khách ngoài Landing Page (chưa đăng nhập hoặc gửi từ chế độ landingPublicMode):
        // chặn theo IP/Proxy/Cookie tối đa 3 câu & chỉ trả lời theo Context AI Public
        boolean landingPublicMode = Boolean.TRUE.equals(payload.get("landingPublicMode"));
        if (!isAuthenticated || landingPublicMode) {
            if (publicChatGuardService != null) {
                PublicChatGuardService.GuardResult guard = publicChatGuardService.checkAndConsume(httpRequest, httpResponse);
                if (!guard.allowed()) {
                    return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of(
                            "status", "rate_limited",
                            "remainingQuestions", 0,
                            "message", guard.blockMessage(),
                            "reply", guard.blockMessage()
                    ));
                }
                Map<String, Object> res = new HashMap<>(assistant.answerLandingPageChat(message));
                res.put("remainingQuestions", guard.remaining());
                chatQueueService.recordDirectChatInteraction(
                        actor != null ? actor.getUserId() : null,
                        actor != null ? actor.getEffectiveWorkspaceId() : null,
                        null,
                        "PUBLIC_LANDING",
                        clientIp,
                        message,
                        String.valueOf(res.getOrDefault("reply", "")),
                        String.valueOf(res.getOrDefault("provider", "gemini")),
                        String.valueOf(res.getOrDefault("model", "Gehihi AI"))
                );
                return ResponseEntity.ok(res);
            }
            Map<String, Object> res = assistant.answerLandingPageChat(message);
            chatQueueService.recordDirectChatInteraction(
                    actor != null ? actor.getUserId() : null,
                    actor != null ? actor.getEffectiveWorkspaceId() : null,
                    null,
                    "PUBLIC_LANDING",
                    clientIp,
                    message,
                    String.valueOf(res.getOrDefault("reply", "")),
                    String.valueOf(res.getOrDefault("provider", "gemini")),
                    String.valueOf(res.getOrDefault("model", "Gehihi AI"))
            );
            return ResponseEntity.ok(res);
        }

        Long scopedWorkspaceId = null;
        boolean allowRagQuery = false;
        if (repositoryId != null || docId != null) {
            allowRagQuery = true;
        } else if (tenantAccessService != null) {
            TenantAccessService.TenantScope scope = tenantAccessService.currentScope();
            if (scope.hasTenantFilter()) {
                scopedWorkspaceId = scope.workspaceId();
                allowRagQuery = true;
            }
        }

        Map<String, Object> result = assistant.answerGeneralChat(
                payload,
                message,
                scopedWorkspaceId,
                repositoryId,
                docId,
                allowRagQuery,
                false
        );
        chatQueueService.recordDirectChatInteraction(
                actor != null ? actor.getUserId() : null,
                scopedWorkspaceId != null ? scopedWorkspaceId : (actor != null ? actor.getEffectiveWorkspaceId() : null),
                repositoryId,
                (repositoryId != null || docId != null) ? "RAG_HUB" : "DIRECT_CHAT",
                clientIp,
                message,
                String.valueOf(result.getOrDefault("reply", "")),
                String.valueOf(result.getOrDefault("provider", "gemini")),
                String.valueOf(result.getOrDefault("model", "ZAZA AI"))
        );
        return ResponseEntity.ok(result);
    }

    private String extractClientIp(HttpServletRequest request) {
        if (request == null) return null;
        for (String header : new String[]{"CF-Connecting-IP", "True-Client-IP", "X-Forwarded-For", "X-Real-IP"}) {
            String val = request.getHeader(header);
            if (val != null && !val.isBlank() && !"unknown".equalsIgnoreCase(val.trim())) {
                return val.split(",")[0].trim();
            }
        }
        String remote = request.getRemoteAddr();
        return (remote != null && !remote.isBlank()) ? remote : null;
    }

    private UserPrincipal requireAuthenticatedPrincipal(UserPrincipal principal) {
        if (principal != null && principal.getUserId() != null) {
            return principal;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof UserPrincipal p && p.getUserId() != null) {
            return p;
        }
        throw AuthenticationException.unauthorized("Vui lòng đăng nhập để sử dụng trợ lý AI.");
    }

    private Long extractLong(Object val) {
        if (val instanceof Number n) {
            return n.longValue();
        }
        if (val != null) {
            try {
                return Long.parseLong(val.toString().trim());
            } catch (NumberFormatException ignored) {}
        }
        return null;
    }
}
