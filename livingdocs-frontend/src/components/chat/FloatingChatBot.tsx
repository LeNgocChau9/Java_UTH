"use client";

import { useState, useRef, useEffect, useCallback, Suspense } from "react";
import { useSearchParams } from "next/navigation";
import axios from "axios";
import {
  Sparkles,
  Send,
  RefreshCw,
  Minus,
  Zap,
  Database,
  Clock,
} from "lucide-react";
import {
  aiChatService,
  type ChatMessage,
  type PersistedChatMessageDto,
} from "@/services/aiChatService";
import { ACCESS_TOKEN_KEY } from "@/services/apiClient";
import { MarkdownViewer } from "@/components/shared/MarkdownViewer";

const INITIAL_MESSAGE: ChatMessage = {
  id: "init-1",
  role: "assistant",
  content:
    "Xin chào! Tôi là **ZAZA AI** của LivingDocs.\n\n" +
    "Tôi xử lý yêu cầu qua hàng đợi bất đồng bộ và hỗ trợ truy vấn dữ liệu thật an toàn (Text-to-SQL chỉ đọc schema, Java tự thực thi):\n" +
    "- **Thống kê dữ liệu thật:** Đếm tài liệu, cảnh báo sai lệch, kho lưu trữ theo ngữ cảnh của bạn.\n" +
    "- **Workspace & Template:** Soạn thảo, nạp & xuất Word (`.docx`), đối chiếu chuẩn.\n" +
    "- **Cây mã nguồn & Drift:** Bóc tách AST và kiểm tra code thay đổi so với tài liệu.\n\n" +
    "Bạn cần hỗ trợ điều gì hôm nay?",
  timestamp: "",
};

const SUGGESTIONS = [
  "Có bao nhiêu tài liệu trong kho lưu trữ hiện tại?",
  "Liệt kê các cảnh báo sai lệch (Drift) đang mở",
  "Workspace & Xuất Word hoạt động ra sao?",
  "Cảnh báo sai lệch (Drift) là gì?",
];

function formatTime(iso?: string): string {
  if (!iso) {
    return new Date().toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  }
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) {
    return new Date().toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  }
  return d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
}

function mapPersistedMessage(dto: PersistedChatMessageDto): ChatMessage {
  const normalizedRole = dto.role?.toLowerCase();
  const role: ChatMessage["role"] =
    normalizedRole === "user"
      ? "user"
      : normalizedRole === "system"
      ? "system"
      : "assistant";
  return {
    id: `db-${dto.messageId}`,
    messageId: dto.messageId,
    conversationId: dto.conversationId,
    role,
    content: dto.content,
    queryMode: dto.queryMode ?? null,
    generatedSql: dto.generatedSql ?? null,
    provider: dto.provider ?? undefined,
    model: dto.model ?? undefined,
    status: dto.status ?? null,
    errorMessage: dto.errorMessage ?? null,
    timestamp: formatTime(dto.createdAt),
  };
}

export function FloatingChatBot() {
  return (
    <Suspense fallback={null}>
      <FloatingChatBotInner />
    </Suspense>
  );
}

function FloatingChatBotInner() {
  const searchParams = useSearchParams();
  const [isOpen, setIsOpen] = useState(false);
  const [messages, setMessages] = useState<ChatMessage[]>([
    { ...INITIAL_MESSAGE, timestamp: formatTime() },
  ]);
  const [conversationId, setConversationId] = useState<number | null>(null);
  const [pendingQueueCount, setPendingQueueCount] = useState(0);
  const [input, setInput] = useState("");
  const [sending, setSending] = useState(false);
  const [unreadCount, setUnreadCount] = useState(0);

  const messagesEndRef = useRef<HTMLDivElement>(null);
  const messagesContainerRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLTextAreaElement>(null);
  const conversationIdRef = useRef<number | null>(null);
  const isOpenRef = useRef(false);
  const isNearBottomRef = useRef(true);
  const lastMessageKeyRef = useRef("");

  conversationIdRef.current = conversationId;
  isOpenRef.current = isOpen;

  const resolveActiveContext = useCallback(() => {
    const paramRepo = searchParams?.get("repositoryId") || searchParams?.get("repoId");
    const paramDoc = searchParams?.get("docId") || searchParams?.get("id");
    let activeRepoId: number | undefined = paramRepo ? parseInt(paramRepo, 10) : undefined;
    const activeDocId: number | undefined = paramDoc ? parseInt(paramDoc, 10) : undefined;

    if (!activeRepoId && typeof window !== "undefined") {
      const stored =
        localStorage.getItem("livingdocs_selected_repo_id") ||
        localStorage.getItem("selected_repository_id");
      if (stored) {
        const parsed = parseInt(stored, 10);
        if (!Number.isNaN(parsed)) {
          activeRepoId = parsed;
        }
      }
    }

    if (activeRepoId !== undefined && Number.isNaN(activeRepoId)) {
      activeRepoId = undefined;
    }
    return {
      repositoryId: activeRepoId,
      docId: activeDocId !== undefined && !Number.isNaN(activeDocId) ? activeDocId : undefined,
    };
  }, [searchParams]);

  const loadHistory = useCallback(
    async (explicitConversationId?: number | null) => {
      if (typeof window === "undefined" || !localStorage.getItem(ACCESS_TOKEN_KEY)) {
        return;
      }
      try {
        const { repositoryId } = resolveActiveContext();
        const targetConvId =
          explicitConversationId !== undefined
            ? explicitConversationId
            : conversationIdRef.current;
        const res = await aiChatService.getHistory({
          conversationId: targetConvId,
          repositoryId,
          limit: 50,
        });
        if (res.conversationId != null) {
          setConversationId(res.conversationId);
        }
        setPendingQueueCount(Number(res.pendingQueueCount ?? 0));
        if (Array.isArray(res.messages) && res.messages.length > 0) {
          const mapped = res.messages.map(mapPersistedMessage);
          setMessages((prev) => {
            if (prev.length === mapped.length) {
              const prevLast = prev[prev.length - 1];
              const nextLast = mapped[mapped.length - 1];
              if (
                prevLast?.id === nextLast?.id &&
                prevLast?.content === nextLast?.content &&
                prevLast?.status === nextLast?.status
              ) {
                return prev;
              }
            }
            return mapped;
          });
        } else {
          setMessages((prev) =>
            prev.length === 1 && prev[0].id === "init-1"
              ? prev
              : [{ ...INITIAL_MESSAGE, timestamp: formatTime() }]
          );
        }
      } catch {
        // Keep current messages intact if history fetch temporarily fails
      }
    },
    [resolveActiveContext]
  );

  // Track whether user is near the bottom so scrolling up to read long replies is never interrupted
  const handleMessagesScroll = () => {
    const el = messagesContainerRef.current;
    if (!el) return;
    isNearBottomRef.current = el.scrollHeight - el.scrollTop - el.clientHeight < 80;
  };

  const scrollToBottom = () => {
    messagesEndRef.current?.scrollIntoView({ behavior: "smooth" });
  };

  useEffect(() => {
    if (isOpen) {
      isNearBottomRef.current = true;
      scrollToBottom();
      setUnreadCount(0);
      setTimeout(() => inputRef.current?.focus(), 150);
    }
  }, [isOpen]);

  useEffect(() => {
    const lastMsg = messages[messages.length - 1];
    const currentKey = `${messages.length}:${lastMsg?.id ?? ""}:${lastMsg?.status ?? ""}`;
    if (currentKey === lastMessageKeyRef.current) {
      return;
    }
    lastMessageKeyRef.current = currentKey;
    if (isOpen && (lastMsg?.role === "user" || isNearBottomRef.current)) {
      scrollToBottom();
    }
  }, [isOpen, messages]);

  // Reload persisted chat history from DB when reopened
  useEffect(() => {
    if (isOpen) {
      void loadHistory();
    }
  }, [isOpen, loadHistory]);

  // Allow Notification Bell in AppShell to open ZAZA AI directly to a conversation
  useEffect(() => {
    const onOpenChat = (event: Event) => {
      const detail = (event as CustomEvent<{ conversationId?: number | null }>).detail;
      setIsOpen(true);
      if (detail?.conversationId != null) {
        setConversationId(detail.conversationId);
        void loadHistory(detail.conversationId);
      } else {
        void loadHistory();
      }
    };
    window.addEventListener("livingdocs:open_zaza_chat", onOpenChat);
    return () => {
      window.removeEventListener("livingdocs:open_zaza_chat", onOpenChat);
    };
  }, [loadHistory]);

  // Real-time SSE listener for async chat replies + polling fallback when SSE drops or queue is pending
  useEffect(() => {
    if (typeof window === "undefined" || !localStorage.getItem(ACCESS_TOKEN_KEY)) {
      return;
    }

    let eventSource: EventSource | null = null;
    try {
      eventSource = new EventSource("/api/notifications/stream");
      eventSource.addEventListener("chat-reply", (evt: MessageEvent) => {
        try {
          const payload = JSON.parse(evt.data || "{}") as {
            conversationId?: number;
            message?: PersistedChatMessageDto;
          };
          if (
            payload.conversationId != null &&
            conversationIdRef.current != null &&
            payload.conversationId !== conversationIdRef.current
          ) {
            return;
          }
          if (payload.conversationId != null && conversationIdRef.current == null) {
            setConversationId(payload.conversationId);
          }
          if (payload.message && payload.message.messageId != null) {
            const incoming = mapPersistedMessage(payload.message);
            setMessages((prev) => {
              const filtered = prev.filter((m) => m.id !== "init-1");
              if (filtered.some((m) => m.messageId === incoming.messageId)) {
                return filtered;
              }
              return [...filtered, incoming];
            });
            setPendingQueueCount((c) => Math.max(0, c - 1));
          } else {
            void loadHistory(payload.conversationId);
          }
          if (!isOpenRef.current) {
            setUnreadCount((c) => c + 1);
          }
        } catch {
          void loadHistory();
        }
      });
      eventSource.onerror = () => {
        eventSource?.close();
      };
    } catch {
      // Fallback cleanly to polling below
    }

    const pollInterval = setInterval(() => {
      if (pendingQueueCount > 0) {
        void loadHistory();
      }
    }, 3500);

    return () => {
      clearInterval(pollInterval);
      if (eventSource) {
        eventSource.close();
      }
    };
  }, [loadHistory, pendingQueueCount]);

  // Enqueue message asynchronously into PostgreSQL MQ
  const handleSend = async (textToSend?: string) => {
    const text = (textToSend ?? input).trim();
    if (!text || sending) return;

    const optimisticUserMsg: ChatMessage = {
      id: "u-" + Date.now(),
      role: "user",
      content: text,
      timestamp: formatTime(),
    };

    setMessages((prev) => [...prev.filter((m) => m.id !== "init-1"), optimisticUserMsg]);
    setInput("");
    setSending(true);

    try {
      const { repositoryId: activeRepoId, docId: activeDocId } = resolveActiveContext();

      const res = await aiChatService.enqueueMessage({
        message: text,
        conversationId: conversationIdRef.current,
        repositoryId: activeRepoId,
        docId: activeDocId,
      });

      if (res.conversationId != null) {
        setConversationId(res.conversationId);
      }
      setPendingQueueCount((c) => c + 1);
    } catch (caught) {
      let replyText =
        "Xin lỗi bạn, kết nối tới dịch vụ AI tạm thời bị gián đoạn. Bạn vui lòng thử lại sau giây lát hoặc kiểm tra kết nối mạng nhé!";
      if (axios.isAxiosError(caught)) {
        const backendMsg = (caught.response?.data as { message?: string } | undefined)?.message;
        if (caught.response?.status === 403) {
          replyText =
            typeof backendMsg === "string" && backendMsg.trim()
              ? backendMsg
              : "Bạn không có quyền truy cập ngữ cảnh tài liệu hoặc kho lưu trữ thuộc doanh nghiệp khác.";
        } else if (caught.response?.status === 400 || caught.response?.status === 401) {
          replyText =
            typeof backendMsg === "string" && backendMsg.trim()
              ? backendMsg
              : "Yêu cầu không hợp lệ hoặc phiên đăng nhập đã hết hạn.";
        }
      }
      const errorMsg: ChatMessage = {
        id: "err-" + Date.now(),
        role: "assistant",
        content: replyText,
        provider: "fallback",
        model: "Offline Fallback",
        timestamp: formatTime(),
      };
      setMessages((prev) => [...prev, errorMsg]);
    } finally {
      setSending(false);
    }
  };

  const handleKeyDown = (e: React.KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.key === "Enter" && !e.shiftKey) {
      e.preventDefault();
      void handleSend();
    }
  };

  const handleReset = async () => {
    try {
      await aiChatService.clearHistory(conversationIdRef.current);
    } catch {
      // Reset local view even if server had no conversation yet
    }
    setConversationId(null);
    setPendingQueueCount(0);
    setMessages([{ ...INITIAL_MESSAGE, timestamp: formatTime() }]);
  };

  const isProcessing = sending || pendingQueueCount > 0;

  return (
    <>
      {/* FLOATING ACTION LAUNCHER BUTTON */}
      <div
        style={{
          position: "fixed",
          bottom: 24,
          right: 24,
          zIndex: 9999,
          display: "flex",
          flexDirection: "column",
          alignItems: "flex-end",
        }}
      >
        {!isOpen && (
          <button
            type="button"
            onClick={() => setIsOpen(true)}
            style={{
              width: 54,
              height: 54,
              padding: 0,
              borderRadius: "50%",
              background: "#ffffff",
              color: "#0f172a",
              border: "2px solid #0f2942",
              cursor: "pointer",
              boxShadow: "0 10px 25px -3px rgba(15, 41, 66, 0.28), 0 4px 8px -2px rgba(15, 41, 66, 0.16)",
              transition: "all 0.2s cubic-bezier(0.16, 1, 0.3, 1)",
              transform: "scale(1)",
              display: "flex",
              alignItems: "center",
              justifyContent: "center",
              position: "relative",
            }}
            onMouseEnter={(e) => {
              e.currentTarget.style.transform = "scale(1.08)";
              e.currentTarget.style.boxShadow = "0 14px 28px -3px rgba(15, 41, 66, 0.38)";
            }}
            onMouseLeave={(e) => {
              e.currentTarget.style.transform = "scale(1)";
              e.currentTarget.style.boxShadow = "0 10px 25px -3px rgba(15, 41, 66, 0.28), 0 4px 8px -2px rgba(15, 41, 66, 0.16)";
            }}
            title="Mở ZAZA AI"
          >
            <div
              style={{
                width: "100%",
                height: "100%",
                borderRadius: "50%",
                overflow: "hidden",
                backgroundColor: "#ffffff",
                padding: 5,
                display: "flex",
                alignItems: "center",
                justifyContent: "center",
              }}
            >
              {/* eslint-disable-next-line @next/next/no-img-element */}
              <img
                src="/images/zaza-ai-avatar.png"
                alt="ZAZA AI"
                style={{ width: "100%", height: "100%", objectFit: "contain", display: "block" }}
              />
            </div>
            <span
              style={{
                position: "absolute",
                top: 0,
                right: 0,
                width: 10,
                height: 10,
                borderRadius: "50%",
                backgroundColor: "#22c55e",
                border: "2px solid #ffffff",
              }}
            />
            {unreadCount > 0 && (
              <span
                style={{
                  position: "absolute",
                  top: -3,
                  right: -3,
                  fontSize: 10,
                  fontWeight: 700,
                  background: "#111827",
                  color: "#ffffff",
                  padding: "1px 6px",
                  borderRadius: 10,
                  border: "2px solid #ffffff",
                }}
              >
                {unreadCount}
              </span>
            )}
          </button>
        )}

        {/* CHATBOT WINDOW DIALOG */}
        {isOpen && (
          <div
            style={{
              width: "min(400px, calc(100vw - 32px))",
              height: "min(580px, calc(100vh - 100px))",
              backgroundColor: "#ffffff",
              borderRadius: 16,
              border: "1px solid #e2e8f0",
              boxShadow: "0 20px 35px -5px rgba(0, 0, 0, 0.15), 0 10px 15px -5px rgba(0, 0, 0, 0.08)",
              display: "flex",
              flexDirection: "column",
              overflow: "hidden",
              animation: "fadeInUp 0.2s cubic-bezier(0.16, 1, 0.3, 1)",
            }}
          >
            {/* Header */}
            <div
              style={{
                padding: "12px 16px",
                background: "linear-gradient(135deg, #065f46 0%, #059669 100%)",
                color: "#ffffff",
                display: "flex",
                alignItems: "center",
                justifyContent: "space-between",
                flexShrink: 0,
              }}
            >
              <div style={{ display: "flex", alignItems: "center", gap: 10, minWidth: 0 }}>
                <div
                  style={{
                    width: 34,
                    height: 34,
                    borderRadius: "50%",
                    overflow: "hidden",
                    border: "1.5px solid rgba(255, 255, 255, 0.7)",
                    backgroundColor: "#ffffff",
                    padding: 3,
                    display: "grid",
                    placeItems: "center",
                    flexShrink: 0,
                  }}
                >
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img
                    src="/images/zaza-ai-avatar.png"
                    alt="ZAZA AI"
                    style={{ width: "100%", height: "100%", objectFit: "contain" }}
                  />
                </div>
                <div style={{ minWidth: 0 }}>
                  <div style={{ fontSize: 14, fontWeight: 700, lineHeight: 1.2 }}>
                    ZAZA AI
                  </div>
                </div>
              </div>

              {/* Header Actions */}
              <div style={{ display: "flex", alignItems: "center", gap: 4 }}>
                <button
                  type="button"
                  onClick={() => void handleReset()}
                  title="Làm mới & xóa lịch sử hội thoại"
                  style={{
                    border: "none",
                    background: "rgba(255, 255, 255, 0.15)",
                    color: "#ffffff",
                    borderRadius: 6,
                    padding: 5,
                    cursor: "pointer",
                    display: "grid",
                    placeItems: "center",
                  }}
                >
                  <RefreshCw size={13} />
                </button>
                <button
                  type="button"
                  onClick={() => setIsOpen(false)}
                  title="Thu nhỏ Chatbot"
                  style={{
                    border: "none",
                    background: "rgba(255, 255, 255, 0.15)",
                    color: "#ffffff",
                    borderRadius: 6,
                    padding: 5,
                    cursor: "pointer",
                    display: "grid",
                    placeItems: "center",
                  }}
                >
                  <Minus size={14} />
                </button>
              </div>
            </div>

            {/* Message Area */}
            <div
              ref={messagesContainerRef}
              onScroll={handleMessagesScroll}
              style={{
                flex: 1,
                overflowY: "auto",
                padding: "14px 14px 8px 14px",
                backgroundColor: "#f8fafc",
                display: "flex",
                flexDirection: "column",
                gap: 12,
              }}
            >
              {messages.map((m) => {
                const isUser = m.role === "user";
                const isSqlAnswer =
                  m.queryMode === "TEXT_TO_SQL" || m.queryMode === "SQL_QUERY";
                return (
                  <div
                    key={m.id}
                    style={{
                      display: "flex",
                      flexDirection: "column",
                      alignItems: isUser ? "flex-end" : "flex-start",
                    }}
                  >
                    <div
                      style={{
                        maxWidth: "88%",
                        padding: isUser ? "8px 12px" : "10px 14px",
                        borderRadius: isUser ? "14px 14px 2px 14px" : "14px 14px 14px 2px",
                        backgroundColor: isUser ? "#059669" : "#ffffff",
                        color: isUser ? "#ffffff" : "#0f172a",
                        boxShadow: isUser
                          ? "0 2px 6px rgba(5, 150, 105, 0.25)"
                          : "0 1px 3px rgba(0, 0, 0, 0.08)",
                        border: isUser ? "none" : "1px solid #e2e8f0",
                        fontSize: 12.5,
                        lineHeight: 1.5,
                        wordBreak: "break-word",
                      }}
                    >
                      {isUser ? (
                        <span>{m.content}</span>
                      ) : (
                        <div>
                          <MarkdownViewer content={m.content} />
                          {isSqlAnswer && m.generatedSql && (
                            <details
                              style={{
                                marginTop: 8,
                                paddingTop: 6,
                                borderTop: "1px dashed #e2e8f0",
                                fontSize: 10.5,
                                color: "#475569",
                              }}
                            >
                              <summary
                                style={{
                                  cursor: "pointer",
                                  fontWeight: 600,
                                  color: "#047857",
                                  display: "inline-flex",
                                  alignItems: "center",
                                  gap: 4,
                                }}
                              >
                                <Database size={11} />
                                <span>Truy vấn SQL chỉ đọc (Java thực thi nội bộ)</span>
                              </summary>
                              <pre
                                style={{
                                  marginTop: 6,
                                  padding: "6px 8px",
                                  borderRadius: 6,
                                  backgroundColor: "#f1f5f9",
                                  color: "#0f172a",
                                  overflowX: "auto",
                                  fontSize: 10,
                                  whiteSpace: "pre-wrap",
                                  wordBreak: "break-word",
                                }}
                              >
                                {m.generatedSql}
                              </pre>
                            </details>
                          )}
                          {m.citations && m.citations.length > 0 && (
                            <div
                              style={{
                                marginTop: 8,
                                paddingTop: 6,
                                borderTop: "1px dashed #e2e8f0",
                                display: "flex",
                                flexDirection: "column",
                                gap: 4,
                              }}
                            >
                              <span style={{ fontSize: 10, fontWeight: 700, color: "#047857" }}>
                                📌 Trích dẫn nguồn xác thực:
                              </span>
                              <div style={{ display: "flex", flexWrap: "wrap", gap: 4 }}>
                                {m.citations.map((c, idx) => (
                                  <span
                                    key={idx}
                                    style={{
                                      fontSize: 10,
                                      padding: "1px 6px",
                                      borderRadius: 4,
                                      background: "#ecfdf5",
                                      color: "#065f46",
                                      border: "1px solid #a7f3d0",
                                      fontFamily: "monospace",
                                    }}
                                  >
                                    [Nguồn: {c}]
                                  </span>
                                ))}
                              </div>
                            </div>
                          )}
                          {(m.provider || isSqlAnswer) && (
                            <div
                              style={{
                                marginTop: 8,
                                paddingTop: 6,
                                borderTop: "1px dashed #e2e8f0",
                                display: "flex",
                                alignItems: "center",
                                justifyContent: "space-between",
                                fontSize: 9.5,
                                color: "#64748b",
                              }}
                            >
                              <span style={{ display: "flex", alignItems: "center", gap: 4 }}>
                                {isSqlAnswer ? (
                                  <>
                                    <Database size={11} style={{ color: "#059669" }} />
                                    <span>Text-to-SQL · Java Execution</span>
                                  </>
                                ) : m.provider === "gemini" ? (
                                  <>
                                    <Sparkles size={11} style={{ color: "#2563eb" }} />
                                    <span>Gemini API (Cloud)</span>
                                  </>
                                ) : m.provider === "ollama" ? (
                                  <>
                                    <Zap size={11} style={{ color: "#d97706" }} />
                                    <span>AI Local (Ollama GPU)</span>
                                  </>
                                ) : (
                                  <span>Trợ lý Dự phòng</span>
                                )}
                              </span>
                              <span>{m.timestamp}</span>
                            </div>
                          )}
                        </div>
                      )}
                    </div>
                  </div>
                );
              })}

              {/* Async Queue / Typing indicator */}
              {isProcessing && (
                <div style={{ display: "flex", alignItems: "center", gap: 8, padding: "4px 8px" }}>
                  <div
                    style={{
                      width: 24,
                      height: 24,
                      borderRadius: "50%",
                      overflow: "hidden",
                      border: "1px solid #cbd5e1",
                      backgroundColor: "#ffffff",
                      padding: 2,
                      flexShrink: 0,
                    }}
                  >
                    {/* eslint-disable-next-line @next/next/no-img-element */}
                    <img
                      src="/images/zaza-ai-avatar.png"
                      alt="ZAZA AI"
                      style={{ width: "100%", height: "100%", objectFit: "contain" }}
                    />
                  </div>
                  <span
                    style={{
                      fontSize: 11,
                      color: "#64748b",
                      fontStyle: "italic",
                      display: "inline-flex",
                      alignItems: "center",
                      gap: 4,
                    }}
                  >
                    <Clock size={11} />
                    {sending
                      ? "Đang đẩy tin nhắn vào hàng đợi..."
                      : `Đang xử lý tuần tự trong hàng đợi (${pendingQueueCount})...`}
                  </span>
                </div>
              )}

              {/* Initial Suggestions */}
              {messages.length === 1 && messages[0].id === "init-1" && !isProcessing && (
                <div style={{ marginTop: 8 }}>
                  <div style={{ fontSize: 11, fontWeight: 700, color: "#64748b", marginBottom: 6 }}>
                    Gợi ý câu hỏi nhanh:
                  </div>
                  <div style={{ display: "flex", flexDirection: "column", gap: 4 }}>
                    {SUGGESTIONS.map((s, idx) => (
                      <button
                        key={idx}
                        type="button"
                        onClick={() => void handleSend(s)}
                        style={{
                          textAlign: "left",
                          padding: "6px 10px",
                          borderRadius: 8,
                          border: "1px solid #cbd5e1",
                          backgroundColor: "#ffffff",
                          fontSize: 11,
                          color: "#1e293b",
                          cursor: "pointer",
                          transition: "all 0.15s ease",
                        }}
                        onMouseEnter={(e) => {
                          e.currentTarget.style.backgroundColor = "#eff6ff";
                          e.currentTarget.style.borderColor = "#93c5fd";
                        }}
                        onMouseLeave={(e) => {
                          e.currentTarget.style.backgroundColor = "#ffffff";
                          e.currentTarget.style.borderColor = "#cbd5e1";
                        }}
                      >
                        💡 {s}
                      </button>
                    ))}
                  </div>
                </div>
              )}

              <div ref={messagesEndRef} />
            </div>

            {/* Input Footer */}
            <div
              style={{
                padding: "8px 12px 10px 12px",
                backgroundColor: "#ffffff",
                borderTop: "1px solid #e2e8f0",
                display: "flex",
                flexDirection: "column",
                gap: 6,
                flexShrink: 0,
              }}
            >
              <div
                style={{
                  display: "flex",
                  alignItems: "center",
                  gap: 8,
                  backgroundColor: "#f8fafc",
                  borderRadius: 10,
                  border: "1px solid #cbd5e1",
                  padding: "4px 8px",
                }}
              >
                <textarea
                  ref={inputRef}
                  value={input}
                  onChange={(e) => setInput(e.target.value)}
                  onKeyDown={handleKeyDown}
                  placeholder="Hỏi ZAZA AI (Enter để gửi)..."
                  rows={1}
                  disabled={sending}
                  style={{
                    flex: 1,
                    border: "none",
                    outline: "none",
                    backgroundColor: "transparent",
                    fontSize: 12,
                    resize: "none",
                    maxHeight: 70,
                    lineHeight: 1.4,
                    color: "#0f172a",
                  }}
                />
                <button
                  type="button"
                  onClick={() => void handleSend()}
                  disabled={!input.trim() || sending}
                  style={{
                    border: "none",
                    backgroundColor: input.trim() && !sending ? "#059669" : "#cbd5e1",
                    color: "#ffffff",
                    borderRadius: 8,
                    width: 28,
                    height: 28,
                    display: "grid",
                    placeItems: "center",
                    cursor: input.trim() && !sending ? "pointer" : "not-allowed",
                    transition: "background-color 0.15s ease",
                    flexShrink: 0,
                  }}
                  title="Gửi câu hỏi"
                >
                  <Send size={13} />
                </button>
              </div>
            </div>
          </div>
        )}
      </div>
    </>
  );
}
