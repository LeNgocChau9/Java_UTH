package com.example.livingdocs_backend.infrastructure.worker;

import com.example.livingdocs_backend.application.dto.ChatMessageDto;
import com.example.livingdocs_backend.application.dto.ChatProcessResult;
import com.example.livingdocs_backend.application.dto.QueuedChatTask;
import com.example.livingdocs_backend.application.service.ChatMessageProcessor;
import com.example.livingdocs_backend.application.service.ChatQueueService;
import com.example.livingdocs_backend.infrastructure.sse.SseNotificationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;

@Slf4j
@Component
public class ChatQueueWorker {

    private final ChatQueueService chatQueueService;
    private final ChatMessageProcessor chatMessageProcessor;
    private final SseNotificationService sseNotificationService;

    @Value("${chat.queue.batch-size:5}")
    private int batchSize = 5;

    @Value("${chat.queue.stale-lock-seconds:120}")
    private int staleLockSeconds = 120;

    @Autowired
    public ChatQueueWorker(ChatQueueService chatQueueService,
                           ChatMessageProcessor chatMessageProcessor,
                           SseNotificationService sseNotificationService) {
        this.chatQueueService = chatQueueService;
        this.chatMessageProcessor = chatMessageProcessor;
        this.sseNotificationService = sseNotificationService;
    }

    public ChatQueueWorker(ChatQueueService chatQueueService,
                           ChatMessageProcessor chatMessageProcessor,
                           SseNotificationService sseNotificationService,
                           int batchSize,
                           int staleLockSeconds) {
        this.chatQueueService = chatQueueService;
        this.chatMessageProcessor = chatMessageProcessor;
        this.sseNotificationService = sseNotificationService;
        this.batchSize = batchSize;
        this.staleLockSeconds = staleLockSeconds;
    }

    @Scheduled(fixedDelayString = "${chat.queue.poll-interval-ms:750}")
    public void pollQueue() {
        var staleFailures = chatQueueService.recoverExpiredStaleLocks(staleLockSeconds);
        if (staleFailures != null) {
            for (ChatQueueService.StaleFailureOutcome stale : staleFailures) {
                safeSendToUser(stale.userId(), "chat-reply", Map.of(
                        "queueId", stale.queueId(),
                        "conversationId", stale.conversationId(),
                        "status", "FAILED",
                        "message", stale.assistantMessage()
                ));
            }
        }
        int limit = Math.max(1, batchSize);
        for (int i = 0; i < limit; i++) {
            Optional<QueuedChatTask> taskOpt = chatQueueService.claimNextReadyTask(staleLockSeconds);
            if (taskOpt.isEmpty()) {
                break;
            }
            processClaimedTask(taskOpt.get());
        }
    }

    private void processClaimedTask(QueuedChatTask task) {
        try {
            if (task.message() == null || task.message().trim().isEmpty()) {
                throw new IllegalArgumentException("Nội dung tin nhắn trong hàng đợi không hợp lệ hoặc bị trống.");
            }
            ChatProcessResult result = chatMessageProcessor.process(task);
            ChatQueueService.ChatCompletionOutcome outcome = chatQueueService.completeTask(task, result);

            safeSendToUser(task.userId(), "chat-reply", Map.of(
                    "queueId", task.queueId(),
                    "conversationId", task.conversationId(),
                    "status", "COMPLETED",
                    "message", outcome.assistantMessage()
            ));
            if (outcome.notification() != null) {
                safeSendToUser(task.userId(), "notification", Map.of(
                        "notification", outcome.notification(),
                        "unreadCount", outcome.unreadCount()
                ));
            }
        } catch (Exception ex) {
            boolean nonRetryable = ex instanceof IllegalArgumentException;
            log.warn("[ChatQueueWorker] Task #{} (conversation #{}, attempt {}/{}) failed: {}",
                    task.queueId(), task.conversationId(), task.attempts(), task.maxAttempts(), ex.getMessage());
            Optional<ChatMessageDto> terminalMessage = chatQueueService.failOrRetryTask(task, ex, nonRetryable);
            terminalMessage.ifPresent(msg -> safeSendToUser(task.userId(), "chat-reply", Map.of(
                    "queueId", task.queueId(),
                    "conversationId", task.conversationId(),
                    "status", "FAILED",
                    "message", msg
            )));
        }
    }

    private void safeSendToUser(Long userId, String eventName, Object payload) {
        if (sseNotificationService == null || userId == null) {
            return;
        }
        try {
            sseNotificationService.sendToUser(userId, eventName, payload);
        } catch (Exception ex) {
            log.debug("[ChatQueueWorker] Không thể gửi SSE '{}' cho user #{}: {}", eventName, userId, ex.getMessage());
        }
    }
}
