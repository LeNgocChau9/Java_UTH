package com.example.livingdocs_backend.application.dto;

public record NotificationDto(
        Long notificationId,
        Long userId,
        Long workspaceId,
        String type,
        String title,
        String message,
        String referenceType,
        Long referenceId,
        boolean isRead,
        String createdAt
) {
}
