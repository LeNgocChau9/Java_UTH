package com.example.livingdocs_backend.application.dto;

public record QueuedChatTask(
        Long queueId,
        Long conversationId,
        Long userMessageId,
        Long userId,
        Long workspaceId,
        Long repositoryId,
        Long docId,
        String message,
        int attempts,
        int maxAttempts
) {
}
