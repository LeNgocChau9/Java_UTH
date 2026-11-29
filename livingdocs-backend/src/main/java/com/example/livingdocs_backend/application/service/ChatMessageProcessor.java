package com.example.livingdocs_backend.application.service;

import com.example.livingdocs_backend.application.dto.ChatProcessResult;
import com.example.livingdocs_backend.application.dto.QueuedChatTask;

public interface ChatMessageProcessor {
    ChatProcessResult process(QueuedChatTask task);
}
