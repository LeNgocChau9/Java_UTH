package com.example.livingdocs_backend.application.dto;

public record ChatEnqueueResponse(
        Long queueId,
        Long conversationId,
        Long userMessageId,
        String status,
        String createdAt
) {
}
