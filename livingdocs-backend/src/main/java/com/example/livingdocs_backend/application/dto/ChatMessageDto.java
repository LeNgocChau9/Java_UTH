package com.example.livingdocs_backend.application.dto;

public record ChatMessageDto(
        Long messageId,
        Long conversationId,
        String role,
        String content,
        String queryMode,
        String generatedSql,
        String provider,
        String model,
        String status,
        String errorMessage,
        String createdAt
) {
}
