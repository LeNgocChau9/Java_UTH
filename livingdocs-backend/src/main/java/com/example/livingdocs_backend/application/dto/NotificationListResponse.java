package com.example.livingdocs_backend.application.dto;

import java.util.List;

public record NotificationListResponse(
        long unreadCount,
        List<NotificationDto> notifications
) {
}
