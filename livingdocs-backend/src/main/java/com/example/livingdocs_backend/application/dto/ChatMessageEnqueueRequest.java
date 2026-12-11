package com.example.livingdocs_backend.application.dto;

public record ChatMessageEnqueueRequest(
        String message,
        Long conversationId,
        Long repositoryId,
        Long docId,
        Boolean newConversation
) {
    public ChatMessageEnqueueRequest(String message, Long conversationId, Long repositoryId, Long docId) {
        this(message, conversationId, repositoryId, docId, false);
    }
}
