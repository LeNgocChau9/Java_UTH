package com.example.livingdocs_backend.application.dto;

import java.util.List;

public record ChatHistoryResponse(
        Long conversationId,
        Long repositoryId,
        int pendingQueueCount,
        List<ChatMessageDto> messages
) {
}
