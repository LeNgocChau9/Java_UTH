"use client";

import { useCallback, useEffect, useState } from "react";
import { AppShell } from "@/components/AppShell";
import { useSession } from "@/hooks/useSession";
import {
  aiChatService,
  type AdminChatMessageLog,
  type AdminChatSessionLog,
} from "@/services/aiChatService";
import {
  AlertTriangle,
  Bot,
  Eye,
  Lock,
  RefreshCw,
  Search,
  ShieldAlert,
  Unlock,
  X,
} from "lucide-react";

function formatDateTime(iso: string | null): string {
  if (!iso) return "—";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toLocaleString("vi-VN", {
    day: "2-digit",
    month: "2-digit",
    year: "numeric",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
  });
}

function sourceLabel(source: string): string {
  switch (source) {
    case "PUBLIC_LANDING":
      return "Gehihi AI (Landing)";
    case "RAG_HUB":
      return "AI Q&A Hub";
    default:
      return "ZAZA AI";
  }
}

export default function AdminAiChatLogsPage() {
  const { roles } = useSession();
  const isAdmin = roles.includes("ADMIN");

  const [sessions, setSessions] = useState<AdminChatSessionLog[]>([]);
  const [loading, setLoading] = useState(true);
  const [search, setSearch] = useState("");
  const [feedback, setFeedback] = useState<{ type: "ok" | "err"; text: string } | null>(null);

  const [selectedSession, setSelectedSession] = useState<AdminChatSessionLog | null>(null);
  const [sessionMessages, setSessionMessages] = useState<AdminChatMessageLog[]>([]);
  const [loadingMessages, setLoadingMessages] = useState(false);

  const [warnTarget, setWarnTarget] = useState<AdminChatSessionLog | null>(null);
  const [warnReason, setWarnReason] = useState("");
  const [submitting, setSubmitting] = useState(false);

  const loadSessions = useCallback(async (query = search) => {
    setLoading(true);
    try {
      const data = await aiChatService.listAdminChatLogs(query, 150);
      setSessions(data);
    } catch {
      setFeedback({ type: "err", text: "Không thể tải nhật ký chat AI. Kiểm tra quyền ADMIN." });
    } finally {
      setLoading(false);
    }
  }, [search]);

  useEffect(() => {
    if (isAdmin) {
      void loadSessions("");
    }
  }, [isAdmin, loadSessions]);

  const handleOpenMessages = async (session: AdminChatSessionLog) => {
    setSelectedSession(session);
    setSessionMessages([]);
    setLoadingMessages(true);
    try {
      const msgs = await aiChatService.getAdminChatSessionMessages(session.conversationId);
      setSessionMessages(msgs);
    } catch {
      setFeedback({ type: "err", text: "Không thể tải chi tiết tin nhắn của phiên này." });
    } finally {
      setLoadingMessages(false);
    }
  };

  const handleToggleLock = async (session: AdminChatSessionLog) => {
    if (!session.userId) return;
    const nextBlocked = !session.aiBlocked;
    setSubmitting(true);
    try {
      await aiChatService.toggleUserAiLock(
        session.userId,
        nextBlocked,
        nextBlocked ? "Vi phạm quy định sử dụng AI trên hệ thống." : undefined
      );
      setFeedback({
        type: "ok",
        text: nextBlocked
          ? `Đã khóa quyền sử dụng AI của ${session.userEmail || "User #" + session.userId}.`
          : `Đã mở lại quyền sử dụng AI cho ${session.userEmail || "User #" + session.userId}.`,
      });
      await loadSessions();
    } catch {
      setFeedback({ type: "err", text: "Không thể cập nhật trạng thái khóa AI (không thể tự khóa chính mình)." });
    } finally {
      setSubmitting(false);
    }
  };

  const handleSubmitWarn = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!warnTarget?.userId) return;
    setSubmitting(true);
    try {
      await aiChatService.warnChatUser(
        warnTarget.userId,
        warnReason.trim() || "Vui lòng sử dụng trợ lý AI đúng mục đích công việc."
      );
      setFeedback({
        type: "ok",
        text: `Đã gửi thông báo cảnh cáo tới ${warnTarget.userEmail || "User #" + warnTarget.userId}.`,
      });
      setWarnTarget(null);
      setWarnReason("");
      await loadSessions();
    } catch {
      setFeedback({ type: "err", text: "Không thể gửi cảnh cáo tới người dùng." });
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <AppShell>
      <div className="mx-auto max-w-7xl space-y-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h1 className="text-2xl font-bold text-slate-900 flex items-center gap-2">
              <Bot className="text-emerald-700" size={24} />
              Nhật ký chat AI
            </h1>
            <p className="text-sm text-slate-500 mt-0.5">
              Theo dõi từng phiên trò chuyện AI, địa chỉ IP, nội dung câu hỏi và cảnh cáo hoặc khóa quyền dùng AI.
            </p>
          </div>
          <button
            type="button"
            onClick={() => void loadSessions()}
            disabled={loading}
            className="inline-flex items-center gap-1.5 rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs font-semibold text-slate-700 hover:bg-slate-50"
          >
            <RefreshCw size={14} className={loading ? "animate-spin" : ""} />
            Làm mới
          </button>
        </div>

        {!isAdmin ? (
          <div className="rounded-xl border border-amber-200 bg-amber-50 p-6 text-sm text-amber-800">
            Chỉ Quản trị viên (ADMIN) mới có quyền xem nhật ký chat AI.
          </div>
        ) : (
          <>
            {feedback && (
              <div
                className={`flex items-center justify-between rounded-lg border px-4 py-2.5 text-sm ${
                  feedback.type === "ok"
                    ? "border-emerald-200 bg-emerald-50 text-emerald-800"
                    : "border-rose-200 bg-rose-50 text-rose-800"
                }`}
              >
                <span>{feedback.text}</span>
                <button type="button" onClick={() => setFeedback(null)} className="p-1">
                  <X size={14} />
                </button>
              </div>
            )}

            <form
              onSubmit={(e) => {
                e.preventDefault();
                void loadSessions(search);
              }}
              className="flex flex-wrap gap-2"
            >
              <div className="relative flex-1 min-w-[260px]">
                <Search size={15} className="absolute left-3 top-1/2 -translate-y-1/2 text-slate-400" />
                <input
                  value={search}
                  onChange={(e) => setSearch(e.target.value)}
                  placeholder="Tìm theo email, tên người dùng, địa chỉ IP hoặc tiêu đề phiên..."
                  className="w-full rounded-lg border border-slate-300 bg-white py-2 pl-9 pr-3 text-sm text-slate-800 focus:border-emerald-600 focus:outline-none"
                />
              </div>
              <button
                type="submit"
                className="rounded-lg bg-emerald-700 px-4 py-2 text-sm font-semibold text-white hover:bg-emerald-800"
              >
                Tìm kiếm
              </button>
            </form>

            <div className="overflow-x-auto rounded-xl border border-slate-200 bg-white shadow-sm">
              <table className="min-w-full divide-y divide-slate-200 text-sm">
                <thead className="bg-slate-50 text-left text-xs font-semibold uppercase text-slate-500">
                  <tr>
                    <th className="px-4 py-3">Phiên</th>
                    <th className="px-4 py-3">Người dùng</th>
                    <th className="px-4 py-3">Địa chỉ IP</th>
                    <th className="px-4 py-3">Kênh AI</th>
                    <th className="px-4 py-3">Câu hỏi gần nhất</th>
                    <th className="px-4 py-3">Cập nhật</th>
                    <th className="px-4 py-3">Quyền AI</th>
                    <th className="px-4 py-3 text-right">Thao tác</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-100">
                  {loading ? (
                    <tr>
                      <td colSpan={8} className="px-4 py-8 text-center text-slate-400">
                        Đang tải dữ liệu phiên chat AI...
                      </td>
                    </tr>
                  ) : sessions.length === 0 ? (
                    <tr>
                      <td colSpan={8} className="px-4 py-8 text-center text-slate-400">
                        Chưa có phiên chat AI nào được ghi nhận.
                      </td>
                    </tr>
                  ) : (
                    sessions.map((s) => (
                      <tr key={s.conversationId} className="hover:bg-slate-50/70">
                        <td className="px-4 py-3 font-mono text-xs text-slate-600">
                          #{s.conversationId}
                          <div className="text-[11px] text-slate-400">{s.messageCount} tin nhắn</div>
                        </td>
                        <td className="px-4 py-3">
                          {s.userId ? (
                            <div>
                              <div className="font-semibold text-slate-900">{s.userName || "User #" + s.userId}</div>
                              <div className="text-xs text-slate-500">{s.userEmail}</div>
                              <span className="mt-0.5 inline-block rounded bg-slate-100 px-1.5 py-0.5 text-[10px] font-semibold text-slate-600">
                                {s.userRole}
                              </span>
                            </div>
                          ) : (
                            <div>
                              <div className="font-semibold text-slate-700">Khách chưa đăng nhập</div>
                              <span className="inline-block rounded bg-amber-100 px-1.5 py-0.5 text-[10px] font-semibold text-amber-800">
                                GUEST
                              </span>
                            </div>
                          )}
                        </td>
                        <td className="px-4 py-3 font-mono text-xs text-slate-700">{s.clientIp}</td>
                        <td className="px-4 py-3 text-xs font-medium text-slate-700">{sourceLabel(s.source)}</td>
                        <td className="px-4 py-3 max-w-xs">
                          <div className="truncate text-xs text-slate-700" title={s.lastQuestion || s.title || ""}>
                            {s.lastQuestion || s.title || "—"}
                          </div>
                        </td>
                        <td className="px-4 py-3 text-xs text-slate-500 whitespace-nowrap">
                          {formatDateTime(s.updatedAt)}
                        </td>
                        <td className="px-4 py-3">
                          {!s.userId ? (
                            <span className="text-xs text-slate-400">Theo IP (3 lượt)</span>
                          ) : s.aiBlocked ? (
                            <span className="inline-flex items-center gap-1 rounded-full bg-rose-100 px-2.5 py-0.5 text-xs font-semibold text-rose-700">
                              <Lock size={11} /> Đã khóa AI
                            </span>
                          ) : (
                            <span className="inline-flex items-center gap-1 rounded-full bg-emerald-100 px-2.5 py-0.5 text-xs font-semibold text-emerald-700">
                              Đang mở
                            </span>
                          )}
                        </td>
                        <td className="px-4 py-3 text-right whitespace-nowrap">
                          <div className="inline-flex items-center gap-1.5">
                            <button
                              type="button"
                              onClick={() => void handleOpenMessages(s)}
                              className="inline-flex items-center gap-1 rounded-md border border-slate-300 bg-white px-2.5 py-1 text-xs font-semibold text-slate-700 hover:bg-slate-50"
                            >
                              <Eye size={13} /> Xem chat
                            </button>
                            {s.userId && (
                              <>
                                <button
                                  type="button"
                                  disabled={submitting}
                                  onClick={() => {
                                    setWarnTarget(s);
                                    setWarnReason("");
                                  }}
                                  className="inline-flex items-center gap-1 rounded-md border border-amber-300 bg-amber-50 px-2.5 py-1 text-xs font-semibold text-amber-800 hover:bg-amber-100"
                                >
                                  <AlertTriangle size={13} /> Cảnh cáo
                                </button>
                                <button
                                  type="button"
                                  disabled={submitting}
                                  onClick={() => void handleToggleLock(s)}
                                  className={`inline-flex items-center gap-1 rounded-md px-2.5 py-1 text-xs font-semibold text-white ${
                                    s.aiBlocked
                                      ? "bg-emerald-600 hover:bg-emerald-700"
                                      : "bg-rose-600 hover:bg-rose-700"
                                  }`}
                                >
                                  {s.aiBlocked ? <Unlock size={13} /> : <Lock size={13} />}
                                  {s.aiBlocked ? "Mở AI" : "Khóa AI"}
                                </button>
                              </>
                            )}
                          </div>
                        </td>
                      </tr>
                    ))
                  )}
                </tbody>
              </table>
            </div>
          </>
        )}
      </div>

      {/* Modal xem chi tiết phiên chat */}
      {selectedSession && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4">
          <div className="flex max-h-[85vh] w-full max-w-3xl flex-col overflow-hidden rounded-2xl bg-white shadow-2xl">
            <div className="flex items-center justify-between border-b border-slate-200 px-5 py-3.5 bg-slate-50">
              <div>
                <h2 className="text-base font-bold text-slate-900">
                  Chi tiết phiên chat #{selectedSession.conversationId}
                </h2>
                <p className="text-xs text-slate-500">
                  {selectedSession.userEmail || "Khách"} • IP: {selectedSession.clientIp} •{" "}
                  {sourceLabel(selectedSession.source)}
                </p>
              </div>
              <button
                type="button"
                onClick={() => setSelectedSession(null)}
                className="rounded-lg p-1.5 text-slate-500 hover:bg-slate-200"
              >
                <X size={18} />
              </button>
            </div>
            <div className="flex-1 overflow-y-auto p-5 space-y-3 bg-slate-50/50">
              {loadingMessages ? (
                <div className="text-center text-sm text-slate-400 py-8">Đang tải hội thoại...</div>
              ) : sessionMessages.length === 0 ? (
                <div className="text-center text-sm text-slate-400 py-8">Không có tin nhắn nào.</div>
              ) : (
                sessionMessages.map((msg) => {
                  const isUser = msg.role === "USER";
                  return (
                    <div
                      key={msg.messageId}
                      className={`rounded-xl border p-3.5 text-sm ${
                        isUser
                          ? "ml-8 border-emerald-200 bg-emerald-50 text-slate-900"
                          : "mr-8 border-slate-200 bg-white text-slate-800"
                      }`}
                    >
                      <div className="mb-1 flex items-center justify-between text-[11px] text-slate-500">
                        <span className="font-bold">
                          {isUser ? "Người dùng hỏi" : `AI trả lời (${msg.model || msg.provider || "AI"})`}
                        </span>
                        <span>
                          {formatDateTime(msg.createdAt)}
                          {msg.clientIp ? ` • IP: ${msg.clientIp}` : ""}
                        </span>
                      </div>
                      <div className="whitespace-pre-wrap break-words leading-relaxed">{msg.content}</div>
                    </div>
                  );
                })
              )}
            </div>
          </div>
        </div>
      )}

      {/* Modal gửi cảnh cáo */}
      {warnTarget && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4">
          <form
            onSubmit={handleSubmitWarn}
            className="w-full max-w-md rounded-2xl bg-white p-5 shadow-2xl space-y-4"
          >
            <div className="flex items-center justify-between">
              <h2 className="text-base font-bold text-slate-900 flex items-center gap-2">
                <ShieldAlert className="text-amber-600" size={18} />
                Gửi cảnh cáo sử dụng AI
              </h2>
              <button type="button" onClick={() => setWarnTarget(null)} className="text-slate-400 hover:text-slate-600">
                <X size={18} />
              </button>
            </div>
            <p className="text-xs text-slate-600">
              Người nhận: <strong>{warnTarget.userName || warnTarget.userEmail}</strong> ({warnTarget.userEmail})
            </p>
            <textarea
              rows={3}
              value={warnReason}
              onChange={(e) => setWarnReason(e.target.value)}
              placeholder="Nhập nội dung cảnh cáo (ví dụ: Không dùng AI để hỏi dữ liệu ngoài phạm vi công việc)..."
              className="w-full rounded-lg border border-slate-300 p-2.5 text-sm focus:border-amber-500 focus:outline-none"
            />
            <div className="flex justify-end gap-2">
              <button
                type="button"
                onClick={() => setWarnTarget(null)}
                className="rounded-lg border border-slate-300 px-3 py-1.5 text-xs font-semibold text-slate-700"
              >
                Hủy
              </button>
              <button
                type="submit"
                disabled={submitting}
                className="rounded-lg bg-amber-600 px-4 py-1.5 text-xs font-semibold text-white hover:bg-amber-700"
              >
                {submitting ? "Đang gửi..." : "Gửi cảnh cáo"}
              </button>
            </div>
          </form>
        </div>
      )}
    </AppShell>
  );
}
