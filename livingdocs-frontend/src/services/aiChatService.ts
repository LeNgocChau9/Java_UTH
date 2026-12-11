import { apiClient } from "./apiClient";

export interface ChatMessage {
  id: string;
  messageId?: number;
  conversationId?: number;
  role: "user" | "assistant" | "system";
  content: string;
  queryMode?: string | null;
  generatedSql?: string | null;
  provider?: "gemini" | "ollama" | "fallback" | string;
  model?: string;
  status?: string | null;
  errorMessage?: string | null;
  citations?: string[];
  timestamp: string;
}

export interface ChatResponseDto {
  status: string;
  reply: string;
  provider: "gemini" | "ollama" | "fallback" | string;
  model: string;
  citations?: string[];
  remainingQuestions?: number;
}

export interface ChatContextDto {
  repositoryId?: number;
  docId?: number;
}

export interface ChatMessageEnqueueRequest {
  message: string;
  conversationId?: number | null;
  repositoryId?: number | null;
  docId?: number | null;
  newConversation?: boolean;
}

export interface UserChatConversationSummary {
  conversationId: number;
  title: string | null;
  repositoryId: number | null;
  messageCount: number;
  updatedAt: string | null;
}

export interface ChatEnqueueResponse {
  queueId: number;
  conversationId: number;
  userMessageId: number;
  status: string;
  createdAt: string;
}

export interface PersistedChatMessageDto {
  messageId: number;
  conversationId?: number;
  role: string;
  content: string;
  queryMode?: string | null;
  generatedSql?: string | null;
  provider?: string | null;
  model?: string | null;
  status?: string | null;
  errorMessage?: string | null;
  createdAt?: string;
}

export interface ChatHistoryResponse {
  conversationId: number | null;
  repositoryId: number | null;
  pendingQueueCount: number;
  messages: PersistedChatMessageDto[];
}

export interface ChatHistoryQueryParams {
  conversationId?: number | null;
  repositoryId?: number | null;
  limit?: number;
}

export const aiChatService = {
  async sendMessage(
    message: string,
    history: ChatMessage[] = [],
    context?: ChatContextDto
  ): Promise<ChatResponseDto> {
    const formattedHistory = history.map((m) => ({
      role: m.role,
      content: m.content,
    }));

    const res = await apiClient.post<ChatResponseDto>("/api/v1/ai/chat", {
      message,
      history: formattedHistory,
      repositoryId: context?.repositoryId,
      docId: context?.docId,
    });
    return res.data;
  },

  async sendLandingMessage(message: string): Promise<ChatResponseDto> {
    const res = await fetch("/api/v1/ai/chat", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      credentials: "include",
      body: JSON.stringify({ message, landingPublicMode: true }),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      const err: any = new Error(data?.message || "Rate limit exceeded");
      err.response = { status: res.status, data };
      throw err;
    }
    return data as ChatResponseDto;
  },

  async enqueueMessage(
    payload: ChatMessageEnqueueRequest
  ): Promise<ChatEnqueueResponse> {
    const res = await apiClient.post<ChatEnqueueResponse>(
      "/api/v1/ai/chat/messages",
      {
        message: payload.message,
        conversationId: payload.conversationId ?? undefined,
        repositoryId: payload.repositoryId ?? undefined,
        docId: payload.docId ?? undefined,
        newConversation: payload.newConversation ?? undefined,
      }
    );
    return res.data;
  },

  async listConversations(repositoryId?: number | null): Promise<UserChatConversationSummary[]> {
    const res = await apiClient.get<UserChatConversationSummary[]>("/api/v1/ai/chat/conversations", {
      params: repositoryId != null ? { repositoryId } : undefined,
    });
    return res.data;
  },

  async getHistory(
    params?: ChatHistoryQueryParams
  ): Promise<ChatHistoryResponse> {
    const query: Record<string, number> = {};
    if (params?.conversationId != null) {
      query.conversationId = params.conversationId;
    }
    if (params?.repositoryId != null) {
      query.repositoryId = params.repositoryId;
    }
    if (params?.limit != null) {
      query.limit = params.limit;
    }
    const res = await apiClient.get<ChatHistoryResponse>(
      "/api/v1/ai/chat/history",
      { params: query }
    );
    return res.data;
  },

  async clearHistory(
    conversationIdOrOpts?: number | { conversationId?: number | null } | null
  ): Promise<{ status?: string; deletedCount?: number } | null> {
    const conversationId =
      typeof conversationIdOrOpts === "number"
        ? conversationIdOrOpts
        : conversationIdOrOpts?.conversationId;
    const params =
      conversationId != null ? { conversationId } : undefined;
    const res = await apiClient.delete<{ status?: string; deletedCount?: number } | null>(
      "/api/v1/ai/chat/history",
      { params }
    );
    return res.data;
  },

  async extractChatFile(file: File): Promise<{ filename: string; content: string }> {
    const formData = new FormData();
    formData.append("file", file);
    const res = await apiClient.post<{ filename: string; content: string }>(
      "/api/v1/ai/chat/extract-file",
      formData,
      { headers: { "Content-Type": "multipart/form-data" } }
    );
    return res.data;
  },

  async executeAdminAction(payload: Record<string, unknown>): Promise<{ status: string; message: string }> {
    const res = await apiClient.post<{ status: string; message: string }>(
      "/api/v1/ai/chat/admin-action",
      payload
    );
    return res.data;
  },

  async listAdminChatLogs(search = "", limit = 100): Promise<AdminChatSessionLog[]> {
    const res = await apiClient.get<AdminChatSessionLog[]>("/api/v1/admin/ai-chat-logs", {
      params: { search, limit },
    });
    return res.data;
  },

  async getAdminChatSessionMessages(conversationId: number): Promise<AdminChatMessageLog[]> {
    const res = await apiClient.get<AdminChatMessageLog[]>(
      `/api/v1/admin/ai-chat-logs/${conversationId}/messages`
    );
    return res.data;
  },

  async warnChatUser(userId: number, reason: string): Promise<{ success: boolean }> {
    const res = await apiClient.post<{ success: boolean }>(
      `/api/v1/admin/ai-chat-logs/users/${userId}/warn`,
      { reason }
    );
    return res.data;
  },

  async toggleUserAiLock(
    userId: number,
    blocked: boolean,
    reason?: string
  ): Promise<{ success: boolean; aiBlocked: boolean }> {
    const res = await apiClient.post<{ success: boolean; aiBlocked: boolean }>(
      `/api/v1/admin/ai-chat-logs/users/${userId}/toggle-ai-lock`,
      { blocked, reason }
    );
    return res.data;
  },

  async getAdminTokenStats(): Promise<AdminTokenStatItem[]> {
    const res = await apiClient.get<AdminTokenStatItem[]>("/api/v1/admin/ai-chat-logs/token-stats");
    return res.data;
  },

  async restoreAdminChatSession(conversationId: number): Promise<{ success: boolean; conversationId: number }> {
    const res = await apiClient.post<{ success: boolean; conversationId: number }>(
      `/api/v1/admin/ai-chat-logs/${conversationId}/restore`
    );
    return res.data;
  },

  async restoreAdminChatBatch(
    conversationIds: number[]
  ): Promise<{ success: boolean; restoredCount: number; restoredIds: number[] }> {
    const res = await apiClient.post<{ success: boolean; restoredCount: number; restoredIds: number[] }>(
      "/api/v1/admin/ai-chat-logs/restore-batch",
      { conversationIds }
    );
    return res.data;
  },
};

export interface AdminChatSessionLog {
  conversationId: number;
  userId: number | null;
  userEmail: string | null;
  userName: string | null;
  userRole: string;
  aiBlocked: boolean;
  aiWarningMessage: string | null;
  clientIp: string;
  source: string;
  userDeleted?: boolean;
  title: string | null;
  messageCount: number;
  totalTokens: number;
  violationCount: number;
  hasViolation: boolean;
  lastQuestion: string | null;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface AdminChatMessageLog {
  messageId: number;
  conversationId: number;
  userId: number | null;
  role: string;
  content: string;
  queryMode: string | null;
  provider: string | null;
  model: string | null;
  status: string;
  clientIp: string | null;
  tokenCount: number;
  isViolation: boolean;
  violationReason: string | null;
  createdAt: string | null;
}

export interface AdminTokenStatItem {
  userId: number | null;
  userEmail: string | null;
  userName: string | null;
  userRole: string;
  aiBlocked: boolean;
  messageCount: number;
  promptTokens: number;
  completionTokens: number;
  totalTokens: number;
  violationCount: number;
  lastActiveAt: string | null;
}
