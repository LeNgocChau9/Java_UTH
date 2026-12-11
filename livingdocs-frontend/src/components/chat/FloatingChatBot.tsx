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
  Clock,
  Paperclip,
  Mic,
  MicOff,
  X,
  FileText,
  Check,
  History,
  Trash2,
} from "lucide-react";
import {
  aiChatService,
  type ChatMessage,
  type PersistedChatMessageDto,
  type UserChatConversationSummary,
} from "@/services/aiChatService";
import { ACCESS_TOKEN_KEY } from "@/services/apiClient";
import { MarkdownViewer } from "@/components/shared/MarkdownViewer";

const INITIAL_MESSAGE: ChatMessage = {
  id: "init-1",
  role: "assistant",
  content: "Xin chào! Tôi là ZAZA, tôi rất sẵn lòng được giúp đỡ bạn!",
  timestamp: "",
};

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
  const [attachedFile, setAttachedFile] = useState<{ name: string; content: string } | null>(null);
  const [extractingFile, setExtractingFile] = useState(false);
  const [listening, setListening] = useState(false);
  const [voicePulse, setVoicePulse] = useState(false);
  const voicePulseTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const [resolvedAdminActions, setResolvedAdminActions] = useState<Record<string, "CONFIRMED" | "CANCELLED" | "EXECUTING">>({});
  const [showHistoryPanel, setShowHistoryPanel] = useState(false);
  const [conversations, setConversations] = useState<UserChatConversationSummary[]>([]);
  const [loadingConversations, setLoadingConversations] = useState(false);
  const startNewConversationRef = useRef(false);
  const fileInputRef = useRef<HTMLInputElement>(null);
  const recognitionRef = useRef<any>(null);
  const shouldListenRef = useRef(false);
  const voiceBaseInputRef = useRef("");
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
        if (targetConvId == null && startNewConversationRef.current) {
          return;
        }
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
    const el = inputRef.current;
    if (!el) return;
    el.style.height = "auto";
    const nextHeight = Math.min(el.scrollHeight, 140);
    el.style.height = `${nextHeight}px`;
    el.style.overflowY = el.scrollHeight > 140 ? "auto" : "hidden";
  }, [input, isOpen]);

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
  const handleFileSelect = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = "";
    if (!file) return;
    setExtractingFile(true);
    try {
      const lower = file.name.toLowerCase();
      if (lower.endsWith(".docx")) {
        const res = await aiChatService.extractChatFile(file);
        setAttachedFile({ name: res.filename || file.name, content: res.content || "" });
      } else {
        const rawText = await file.text();
        setAttachedFile({ name: file.name, content: rawText.slice(0, 12000) });
      }
    } catch {
      setMessages((prev) => [
        ...prev,
        {
          id: "file-err-" + Date.now(),
          role: "assistant",
          content: `Không thể đọc nội dung file "${file.name}". Hỗ trợ file văn bản, code (.txt, .md, .json, .csv, .java, .py, .ts...) và Word (.docx).`,
          provider: "fallback",
          model: "File Reader",
          timestamp: formatTime(),
        },
      ]);
    } finally {
      setExtractingFile(false);
    }
  };

  useEffect(() => {
    return () => {
      shouldListenRef.current = false;
      if (voicePulseTimerRef.current) clearTimeout(voicePulseTimerRef.current);
      try {
        recognitionRef.current?.stop();
      } catch {}
    };
  }, []);

  const toggleVoiceInput = () => {
    if (typeof window === "undefined") return;
    if (listening && recognitionRef.current) {
      shouldListenRef.current = false;
      if (voicePulseTimerRef.current) clearTimeout(voicePulseTimerRef.current);
      setVoicePulse(false);
      try {
        recognitionRef.current.stop();
      } catch {}
      setListening(false);
      return;
    }
    const SpeechRecognitionCtor =
      (window as any).SpeechRecognition || (window as any).webkitSpeechRecognition;
    if (!SpeechRecognitionCtor) {
      setMessages((prev) => [
        ...prev,
        {
          id: "mic-err-" + Date.now(),
          role: "assistant",
          content: "Trình duyệt hiện tại chưa hỗ trợ nhận diện giọng nói. Bạn vui lòng dùng Chrome hoặc Edge nhé!",
          provider: "fallback",
          model: "Voice Input",
          timestamp: formatTime(),
        },
      ]);
      return;
    }
    const rec = new SpeechRecognitionCtor();
    rec.lang = "vi-VN";
    rec.interimResults = true;
    rec.continuous = true;
    shouldListenRef.current = true;
    voiceBaseInputRef.current = input.trim();
    rec.onresult = (event: any) => {
      let finalChunk = "";
      let interimChunk = "";
      for (let i = event.resultIndex; i < event.results.length; i++) {
        const text = event.results[i][0]?.transcript || "";
        if (event.results[i].isFinal) {
          finalChunk += text;
        } else {
          interimChunk += text;
        }
      }
      if (finalChunk.trim() || interimChunk.trim()) {
        setVoicePulse(true);
        if (voicePulseTimerRef.current) clearTimeout(voicePulseTimerRef.current);
        voicePulseTimerRef.current = setTimeout(() => setVoicePulse(false), 220);
      }
      if (finalChunk.trim()) {
        voiceBaseInputRef.current = [voiceBaseInputRef.current, finalChunk.trim()]
          .filter(Boolean)
          .join(" ");
      }
      setInput(
        [voiceBaseInputRef.current, interimChunk.trim()]
          .filter(Boolean)
          .join(" ")
      );
    };
    rec.onerror = (event: any) => {
      if (event?.error === "not-allowed" || event?.error === "service-not-allowed") {
        shouldListenRef.current = false;
        setListening(false);
      }
    };
    rec.onend = () => {
      if (shouldListenRef.current) {
        setTimeout(() => {
          if (!shouldListenRef.current) return;
          try {
            rec.start();
          } catch {
            shouldListenRef.current = false;
            setListening(false);
          }
        }, 150);
        return;
      }
      setListening(false);
    };
    recognitionRef.current = rec;
    setListening(true);
    rec.start();
  };

  const handleConfirmAdminAction = async (msgId: string, actionJson: string, confirm: boolean) => {
    if (!confirm) {
      setResolvedAdminActions((prev) => ({ ...prev, [msgId]: "CANCELLED" }));
      setMessages((prev) => [
        ...prev,
        {
          id: "adm-cancel-" + Date.now(),
          role: "assistant",
          content: "Đã hủy thao tác quản trị.",
          provider: "policy",
          model: "Admin Action Guard",
          timestamp: formatTime(),
        },
      ]);
      return;
    }
    setResolvedAdminActions((prev) => ({ ...prev, [msgId]: "EXECUTING" }));
    try {
      const payload = JSON.parse(actionJson);
      const res = await aiChatService.executeAdminAction(payload);
      setResolvedAdminActions((prev) => ({ ...prev, [msgId]: "CONFIRMED" }));
      setMessages((prev) => [
        ...prev,
        {
          id: "adm-ok-" + Date.now(),
          role: "assistant",
          content: res.message || "Đã thực thi thao tác quản trị thành công.",
          provider: "policy",
          model: "Admin Action Guard",
          timestamp: formatTime(),
        },
      ]);
    } catch (err: any) {
      setResolvedAdminActions((prev) => {
        const copy = { ...prev };
        delete copy[msgId];
        return copy;
      });
      const errMsg = err?.response?.data?.message || err?.message || "Không thể thực thi thao tác quản trị.";
      setMessages((prev) => [
        ...prev,
        {
          id: "adm-err-" + Date.now(),
          role: "assistant",
          content: `Lỗi thực thi: ${errMsg}`,
          provider: "fallback",
          model: "Admin Action Guard",
          timestamp: formatTime(),
        },
      ]);
    }
  };

  const handleSend = async (textToSend?: string) => {
    const rawText = (textToSend ?? input).trim();
    if ((!rawText && !attachedFile) || sending) return;

    const currentFile = attachedFile;
    const displayContent = currentFile
      ? (rawText ? `[Đính kèm: ${currentFile.name}] ${rawText}` : `[Đính kèm: ${currentFile.name}] Đọc và tóm tắt file này`)
      : rawText;
    const payloadMessage = currentFile
      ? `[Nội dung file ${currentFile.name}]:\n${currentFile.content.slice(0, 11000)}\n\nCâu hỏi: ${rawText || "Hãy đọc và tóm tắt nội dung file này."}`
      : rawText;

    const optimisticUserMsg: ChatMessage = {
      id: "u-" + Date.now(),
      role: "user",
      content: displayContent,
      timestamp: formatTime(),
    };

    setMessages((prev) => [...prev.filter((m) => m.id !== "init-1"), optimisticUserMsg]);
    setInput("");
    voiceBaseInputRef.current = "";
    setAttachedFile(null);
    setSending(true);

    try {
      const { repositoryId: activeRepoId, docId: activeDocId } = resolveActiveContext();

      const res = await aiChatService.enqueueMessage({
        message: payloadMessage,
        conversationId: conversationIdRef.current,
        repositoryId: activeRepoId,
        docId: activeDocId,
        newConversation: startNewConversationRef.current && conversationIdRef.current == null,
      });

      startNewConversationRef.current = false;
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
              : "Bạn không có quyền truy cập ngữ cảnh tài liệu hoặc kho lưu trữ thuộc nhóm khác.";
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

  const handleReset = () => {
    startNewConversationRef.current = true;
    setShowHistoryPanel(false);
    setConversationId(null);
    setPendingQueueCount(0);
    setMessages([{ ...INITIAL_MESSAGE, timestamp: formatTime() }]);
  };

  const handleToggleHistory = async () => {
    const next = !showHistoryPanel;
    setShowHistoryPanel(next);
    if (next) {
      setLoadingConversations(true);
      try {
        const list = await aiChatService.listConversations();
        setConversations(list);
      } catch {
        setConversations([]);
      } finally {
        setLoadingConversations(false);
      }
    }
  };

  const handleSelectConversation = async (convId: number) => {
    startNewConversationRef.current = false;
    setShowHistoryPanel(false);
    setConversationId(convId);
    await loadHistory(convId);
  };

  const handleDeleteConversation = async (convId: number) => {
    try {
      await aiChatService.clearHistory(convId);
      setConversations((prev) => prev.filter((c) => c.conversationId !== convId));
      if (conversationIdRef.current === convId) {
        handleReset();
      }
    } catch {}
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
                  onClick={() => void handleToggleHistory()}
                  title="Lịch sử các cuộc trò chuyện"
                  style={{
                    border: "none",
                    background: showHistoryPanel ? "rgba(255, 255, 255, 0.32)" : "rgba(255, 255, 255, 0.15)",
                    color: "#ffffff",
                    borderRadius: 6,
                    padding: 5,
                    cursor: "pointer",
                    display: "grid",
                    placeItems: "center",
                  }}
                >
                  <History size={13} />
                </button>
                <button
                  type="button"
                  onClick={handleReset}
                  title="Tạo cuộc trò chuyện mới"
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

            {/* History Drawer or Message Area */}
            {showHistoryPanel ? (
              <div
                style={{
                  flex: 1,
                  overflowY: "auto",
                  padding: 14,
                  backgroundColor: "#f8fafc",
                  display: "flex",
                  flexDirection: "column",
                  gap: 8,
                }}
              >
                <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", marginBottom: 4 }}>
                  <span style={{ fontSize: 12, fontWeight: 700, color: "#0f172a" }}>
                    Lịch sử trò chuyện ({conversations.length})
                  </span>
                  <button
                    type="button"
                    onClick={handleReset}
                    style={{
                      border: "none",
                      background: "#059669",
                      color: "#ffffff",
                      borderRadius: 6,
                      padding: "4px 10px",
                      fontSize: 11,
                      fontWeight: 600,
                      cursor: "pointer",
                    }}
                  >
                    + Phiên mới
                  </button>
                </div>
                {loadingConversations ? (
                  <div style={{ fontSize: 12, color: "#64748b", textAlign: "center", padding: "24px 0" }}>
                    Đang tải lịch sử...
                  </div>
                ) : conversations.length === 0 ? (
                  <div style={{ fontSize: 12, color: "#64748b", textAlign: "center", padding: "24px 0" }}>
                    Chưa có cuộc trò chuyện nào được lưu.
                  </div>
                ) : (
                  conversations.map((c) => {
                    const isCurrent = c.conversationId === conversationId;
                    return (
                      <div
                        key={c.conversationId}
                        style={{
                          display: "flex",
                          alignItems: "center",
                          justifyContent: "space-between",
                          gap: 8,
                          padding: "8px 10px",
                          borderRadius: 10,
                          border: isCurrent ? "1px solid #059669" : "1px solid #e2e8f0",
                          backgroundColor: isCurrent ? "#ecfdf5" : "#ffffff",
                        }}
                      >
                        <button
                          type="button"
                          onClick={() => void handleSelectConversation(c.conversationId)}
                          style={{
                            flex: 1,
                            textAlign: "left",
                            border: "none",
                            background: "transparent",
                            cursor: "pointer",
                            overflow: "hidden",
                          }}
                        >
                          <div
                            style={{
                              fontSize: 12,
                              fontWeight: 600,
                              color: "#0f172a",
                              whiteSpace: "nowrap",
                              overflow: "hidden",
                              textOverflow: "ellipsis",
                            }}
                          >
                            {c.title || `Phiên #${c.conversationId}`}
                          </div>
                          <div style={{ fontSize: 10, color: "#64748b", marginTop: 2 }}>
                            {c.messageCount} tin nhắn
                          </div>
                        </button>
                        <button
                          type="button"
                          onClick={() => void handleDeleteConversation(c.conversationId)}
                          title="Xóa khỏi danh sách của tôi"
                          style={{
                            border: "none",
                            background: "transparent",
                            color: "#94a3b8",
                            cursor: "pointer",
                            padding: 4,
                            display: "grid",
                            placeItems: "center",
                            flexShrink: 0,
                          }}
                        >
                          <Trash2 size={13} />
                        </button>
                      </div>
                    );
                  })
                )}
              </div>
            ) : (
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
                          <MarkdownViewer
                            content={m.content}
                            className={isSqlAnswer ? "[&_thead]:hidden" : undefined}
                          />
                          {m.queryMode === "ADMIN_ACTION_CONFIRM" && m.generatedSql && (
                            <div
                              style={{
                                marginTop: 10,
                                padding: "8px 10px",
                                borderRadius: 8,
                                background: "#f8fafc",
                                border: "1px solid #cbd5e1",
                                display: "flex",
                                alignItems: "center",
                                gap: 8,
                                flexWrap: "wrap",
                              }}
                            >
                              {resolvedAdminActions[m.id] === "CONFIRMED" ? (
                                <span style={{ fontSize: 11, fontWeight: 700, color: "#059669", display: "inline-flex", alignItems: "center", gap: 4 }}>
                                  <Check size={13} /> Đã xác nhận thực hiện
                                </span>
                              ) : resolvedAdminActions[m.id] === "CANCELLED" ? (
                                <span style={{ fontSize: 11, fontWeight: 600, color: "#64748b" }}>
                                  Đã hủy thao tác
                                </span>
                              ) : (
                                <>
                                  <button
                                    type="button"
                                    disabled={resolvedAdminActions[m.id] === "EXECUTING"}
                                    onClick={() => void handleConfirmAdminAction(m.id, m.generatedSql!, true)}
                                    style={{
                                      border: "none",
                                      background: "#059669",
                                      color: "#ffffff",
                                      fontSize: 11,
                                      fontWeight: 700,
                                      padding: "5px 10px",
                                      borderRadius: 6,
                                      cursor: "pointer",
                                    }}
                                  >
                                    {resolvedAdminActions[m.id] === "EXECUTING" ? "Đang xử lý..." : "Xác nhận thực hiện"}
                                  </button>
                                  <button
                                    type="button"
                                    disabled={resolvedAdminActions[m.id] === "EXECUTING"}
                                    onClick={() => void handleConfirmAdminAction(m.id, m.generatedSql!, false)}
                                    style={{
                                      border: "1px solid #cbd5e1",
                                      background: "#ffffff",
                                      color: "#475569",
                                      fontSize: 11,
                                      fontWeight: 600,
                                      padding: "5px 10px",
                                      borderRadius: 6,
                                      cursor: "pointer",
                                    }}
                                  >
                                    Hủy
                                  </button>
                                </>
                              )}
                            </div>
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
                          {!isSqlAnswer && m.provider && (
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
                                {m.provider === "gemini" ? (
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

              <div ref={messagesEndRef} />
            </div>
            )}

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
              {attachedFile && (
                <div
                  style={{
                    display: "inline-flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    gap: 6,
                    padding: "4px 8px",
                    borderRadius: 8,
                    backgroundColor: "#ecfdf5",
                    border: "1px solid #a7f3d0",
                    fontSize: 11,
                    color: "#065f46",
                  }}
                >
                  <span style={{ display: "inline-flex", alignItems: "center", gap: 5, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                    <FileText size={12} />
                    <strong>{attachedFile.name}</strong>
                  </span>
                  <button
                    type="button"
                    onClick={() => setAttachedFile(null)}
                    style={{ border: "none", background: "transparent", cursor: "pointer", color: "#065f46", display: "grid", placeItems: "center" }}
                    title="Gỡ file"
                  >
                    <X size={12} />
                  </button>
                </div>
              )}

              <input
                ref={fileInputRef}
                type="file"
                accept=".txt,.md,.json,.csv,.java,.py,.ts,.tsx,.js,.sql,.yml,.yaml,.xml,.docx"
                onChange={(e) => void handleFileSelect(e)}
                style={{ display: "none" }}
              />

              <div
                style={{
                  display: "flex",
                  alignItems: "flex-end",
                  gap: 6,
                  backgroundColor: "#f8fafc",
                  borderRadius: 10,
                  border: "1px solid #cbd5e1",
                  padding: "6px 8px",
                }}
              >
                <button
                  type="button"
                  onClick={() => fileInputRef.current?.click()}
                  disabled={extractingFile || sending}
                  style={{
                    border: "none",
                    background: "transparent",
                    color: "#64748b",
                    cursor: extractingFile ? "wait" : "pointer",
                    display: "grid",
                    placeItems: "center",
                    padding: 3,
                    flexShrink: 0,
                  }}
                  title="Tải file lên (.txt, .md, .docx, code...)"
                >
                  <Paperclip size={15} />
                </button>

                <button
                  type="button"
                  onClick={toggleVoiceInput}
                  disabled={sending}
                  style={{
                    border: "none",
                    background: listening ? "#fee2e2" : "transparent",
                    color: listening ? "#dc2626" : "#64748b",
                    borderRadius: 6,
                    width: 24,
                    height: 24,
                    cursor: "pointer",
                    display: "grid",
                    placeItems: "center",
                    padding: 3,
                    flexShrink: 0,
                    transform: listening && voicePulse ? "scale(1.18) rotate(-6deg)" : "scale(1)",
                    boxShadow: listening && voicePulse ? "0 0 0 4px rgba(220, 38, 38, 0.2)" : "none",
                    transition: "transform 0.12s ease, box-shadow 0.12s ease, background-color 0.15s ease",
                  }}
                  title={listening ? "Đang nghe liên tục... bấm để dừng" : "Nói bằng giọng nói (Micro)"}
                >
                  {listening ? (
                    <span
                      style={{
                        width: 10,
                        height: 10,
                        borderRadius: 2,
                        backgroundColor: "#dc2626",
                        display: "block",
                      }}
                    />
                  ) : (
                    <Mic size={15} />
                  )}
                </button>

                <textarea
                  ref={inputRef}
                  value={input}
                  onChange={(e) => setInput(e.target.value)}
                  onKeyDown={handleKeyDown}
                  placeholder={listening ? "Đang nghe giọng nói..." : "Hỏi ZAZA AI (Enter để gửi)..."}
                  rows={1}
                  disabled={sending}
                  style={{
                    flex: 1,
                    border: "none",
                    outline: "none",
                    backgroundColor: "transparent",
                    fontSize: 12,
                    resize: "none",
                    maxHeight: 140,
                    overflowY: "hidden",
                    padding: "4px 0",
                    lineHeight: 1.4,
                    color: "#0f172a",
                  }}
                />
                <button
                  type="button"
                  onClick={() => void handleSend()}
                  disabled={(!input.trim() && !attachedFile) || sending}
                  style={{
                    border: "none",
                    backgroundColor: (input.trim() || attachedFile) && !sending ? "#059669" : "#cbd5e1",
                    color: "#ffffff",
                    borderRadius: 8,
                    width: 28,
                    height: 28,
                    display: "grid",
                    placeItems: "center",
                    cursor: (input.trim() || attachedFile) && !sending ? "pointer" : "not-allowed",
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
