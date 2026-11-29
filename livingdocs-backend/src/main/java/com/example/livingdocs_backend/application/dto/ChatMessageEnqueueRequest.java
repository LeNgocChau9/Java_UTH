package com.example.livingdocs_backend.application.dto;

public record ChatMessageEnqueueRequest(
        String message,
        Long conversationId,
        Long repositoryId,
        Long docId
) {
}
