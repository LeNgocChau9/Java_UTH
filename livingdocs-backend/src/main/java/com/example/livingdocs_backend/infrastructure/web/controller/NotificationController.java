package com.example.livingdocs_backend.infrastructure.web.controller;

import com.example.livingdocs_backend.application.dto.NotificationListResponse;
import com.example.livingdocs_backend.application.service.NotificationService;
import com.example.livingdocs_backend.domain.exception.AuthenticationException;
import com.example.livingdocs_backend.infrastructure.security.UserPrincipal;
import com.example.livingdocs_backend.infrastructure.sse.SseNotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

@RestController
@RequestMapping("/api/notifications")
@PreAuthorize("isAuthenticated()")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;
    private final SseNotificationService sseNotificationService;

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamNotifications(@AuthenticationPrincipal UserPrincipal principal) {
        Long userId = requireUserId(principal);
        Long workspaceId = principal.getEffectiveWorkspaceId();
        boolean globalAdmin = principal.isAdmin() && workspaceId == null;
        return sseNotificationService.subscribeUser(userId, workspaceId, globalAdmin);
    }

    @GetMapping
    public ResponseEntity<NotificationListResponse> listNotifications(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(defaultValue = "false") boolean unreadOnly,
            @RequestParam(defaultValue = "20") int limit
    ) {
        Long userId = requireUserId(principal);
        return ResponseEntity.ok(notificationService.getNotificationsForUser(userId, unreadOnly, limit));
    }

    @PatchMapping("/{id}/read")
    public ResponseEntity<Map<String, Long>> markAsRead(
            @PathVariable Long id,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        Long userId = requireUserId(principal);
        long unreadCount = notificationService.markAsRead(id, userId);
        return ResponseEntity.ok(Map.of("unreadCount", unreadCount));
    }

    @PatchMapping("/read-all")
    public ResponseEntity<Map<String, Long>> markAllAsRead(@AuthenticationPrincipal UserPrincipal principal) {
        Long userId = requireUserId(principal);
        long unreadCount = notificationService.markAllAsRead(userId);
        return ResponseEntity.ok(Map.of("unreadCount", unreadCount));
    }

    private Long requireUserId(UserPrincipal principal) {
        if (principal == null || principal.getUserId() == null) {
            throw AuthenticationException.unauthorized("Vui lòng đăng nhập để truy cập thông báo.");
        }
        return principal.getUserId();
    }
}
