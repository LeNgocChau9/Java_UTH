"use client";

import { useCallback, useEffect, useState } from "react";
import { AppShell } from "@/components/AppShell";
import { useSession } from "@/hooks/useSession";
import {
  aiChatService,
  type AdminChatMessageLog,
  type AdminChatSessionLog,
  type AdminTokenStatItem,
} from "@/services/aiChatService";
import {
  AlertTriangle,
  BarChart3,
  Bot,
  Check,
  Eye,
  Lock,
  MessageSquare,
  RefreshCw,
  RotateCcw,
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

  const [activeTab, setActiveTab] = useState<"sessions" | "tokens">("sessions");
  const [sessions, setSessions] = useState<AdminChatSessionLog[]>([]);
  const [tokenStats, setTokenStats] = useState<AdminTokenStatItem[]>([]);
  const [loading, setLoading] = useState(true);
  const [search, setSearch] = useState("");
  const [feedback, setFeedback] = useState<{ type: "ok" | "err"; text: string } | null>(null);

  const [selectedSession, setSelectedSession] = useState<AdminChatSessionLog | null>(null);
  const [sessionMessages, setSessionMessages] = useState<AdminChatMessageLog[]>([]);
  const [loadingMessages, setLoadingMessages] = useState(false);

  const [warnTarget, setWarnTarget] = useState<{ userId: number; userName: string | null; userEmail: string | null } | null>(null);
  const [warnReason, setWarnReason] = useState("");
  const [showRestoreModal, setShowRestoreModal] = useState(false);
  const [selectedRestoreIds, setSelectedRestoreIds] = useState<number[]>([]);
  const [submitting, setSubmitting] = useState(false);

  const deletedSessions = sessions.filter((s) => s.userDeleted);

  const loadAll = useCallback(async (query = search) => {
    setLoading(true);
    try {
      const [sessionRes, statsRes] = await Promise.allSettled([
        aiChatService.listAdminChatLogs(query, 150),
        aiChatService.getAdminTokenStats(),
      ]);
      if (sessionRes.status === "fulfilled") {
        setSessions(sessionRes.value);
      }
      if (statsRes.status === "fulfilled") {
        setTokenStats(statsRes.value);
      }
      if (sessionRes.status === "rejected" || statsRes.status === "rejected") {
        setFeedback({
          type: "err",
          text: "Một phần dữ liệu Nhật ký chưa tải được (máy chủ có thể đang cập nhật). Vui lòng bấm Làm mới sau vài giây.",
        });
      } else {
        setFeedback(null);
      }
    } finally {
      setLoading(false);
    }
  }, [search]);

  useEffect(() => {
    if (isAdmin) {
      void loadAll("");
    }
  }, [isAdmin, loadAll]);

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

  const handleToggleLock = async (userId: number | null, currentBlocked: boolean, userEmail: string | null) => {
    if (!userId) return;
    const nextBlocked = !currentBlocked;
    setSubmitting(true);
    try {
      await aiChatService.toggleUserAiLock(
        userId,
        nextBlocked,
        nextBlocked ? "Vi phạm quy định sử dụng AI trên hệ thống." : undefined
      );
      setFeedback({
        type: "ok",
        text: nextBlocked
          ? `Đã khóa quyền sử dụng AI của ${userEmail || "User #" + userId}.`
          : `Đã mở lại quyền sử dụng AI cho ${userEmail || "User #" + userId}.`,
      });
      await loadAll();
    } catch {
      setFeedback({ type: "err", text: "Không thể cập nhật trạng thái khóa AI (không thể tự khóa chính mình)." });
    } finally {
      setSubmitting(false);
    }
  };

  const handleRestoreConversation = async (session: AdminChatSessionLog) => {
    setSubmitting(true);
    try {
      await aiChatService.restoreAdminChatSession(session.conversationId);
      setFeedback({
        type: "ok",
        text: `Đã khôi phục phiên chat #${session.conversationId} cho ${session.userEmail || "người dùng"}.`,
      });
      await loadAll();
    } catch {
      setFeedback({ type: "err", text: "Không thể khôi phục phiên chat này." });
    } finally {
      setSubmitting(false);
    }
  };

  const handleBatchRestore = async () => {
    if (selectedRestoreIds.length === 0) return;
    setSubmitting(true);
    try {
      const res = await aiChatService.restoreAdminChatBatch(selectedRestoreIds);
      setFeedback({
        type: "ok",
        text: `Đã khôi phục ${res.restoredCount} phiên chat đã chọn.`,
      });
      setShowRestoreModal(false);
      setSelectedRestoreIds([]);
      await loadAll();
    } catch {
      setFeedback({ type: "err", text: "Không thể khôi phục các phiên chat đã chọn." });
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
      await loadAll();
    } catch {
      setFeedback({ type: "err", text: "Không thể gửi cảnh cáo tới người dùng." });
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <AppShell>
      <div className="w-full space-y-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <h1 className="text-2xl font-bold text-slate-900 flex items-center gap-2">
            <Bot className="text-emerald-700" size={24} />
            Nhật ký chat AI
          </h1>
          <div className="flex flex-wrap items-center gap-2">
            {isAdmin && deletedSessions.length > 0 && (
              <button
                type="button"
                onClick={() => {
                  setSelectedRestoreIds([]);
                  setShowRestoreModal(true);
                }}
                className="inline-flex items-center gap-1.5 rounded-lg border border-emerald-300 bg-emerald-50 px-3 py-2 text-xs font-semibold text-emerald-800 hover:bg-emerald-100"
              >
                <RotateCcw size={14} />
                Khôi phục chọn lọc ({deletedSessions.length})
              </button>
            )}
            <button
              type="button"
              onClick={() => void loadAll()}
              disabled={loading}
              className="inline-flex items-center gap-1.5 rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs font-semibold text-slate-700 hover:bg-slate-50"
            >
              <RefreshCw size={14} className={loading ? "animate-spin" : ""} />
              Làm mới
            </button>
          </div>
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

            {/* Tabs */}
            <div className="flex items-center gap-2 border-b border-slate-200">
              <button
                type="button"
                onClick={() => setActiveTab("sessions")}
                className={`inline-flex items-center gap-1.5 border-b-2 px-4 py-2.5 text-sm font-semibold transition ${
                  activeTab === "sessions"
                    ? "border-emerald-700 text-emerald-800"
                    : "border-transparent text-slate-500 hover:text-slate-800"
                }`}
              >
                <MessageSquare size={15} />
                Phiên chat
              </button>
              <button
                type="button"
                onClick={() => setActiveTab("tokens")}
                className={`inline-flex items-center gap-1.5 border-b-2 px-4 py-2.5 text-sm font-semibold transition ${
                  activeTab === "tokens"
                    ? "border-emerald-700 text-emerald-800"
                    : "border-transparent text-slate-500 hover:text-slate-800"
                }`}
              >
                <BarChart3 size={15} />
                Tiêu thụ
              </button>
            </div>

            {activeTab === "sessions" ? (
              <>
                <form
                  onSubmit={(e) => {
                    e.preventDefault();
                    void loadAll(search);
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
                  <table className="w-full divide-y divide-slate-200 text-xs">
                    <thead className="bg-slate-50 text-left text-[11px] font-semibold uppercase text-slate-500">
                      <tr>
                        <th className="px-2.5 py-2.5">Phiên</th>
                        <th className="px-2.5 py-2.5">Người dùng</th>
                        <th className="px-2.5 py-2.5">IP</th>
                        <th className="px-2.5 py-2.5">Kênh</th>
                        <th className="px-2.5 py-2.5">Câu hỏi gần nhất</th>
                        <th className="px-2.5 py-2.5 text-center">Vi phạm</th>
                        <th className="px-2.5 py-2.5">Cập nhật</th>
                        <th className="px-2.5 py-2.5">Quyền</th>
                        <th className="px-2.5 py-2.5 text-right">Thao tác</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-slate-100">
                      {loading ? (
                        <tr>
                          <td colSpan={9} className="px-4 py-8 text-center text-slate-400">
                            Đang tải dữ liệu phiên chat AI...
                          </td>
                        </tr>
                      ) : sessions.length === 0 ? (
                        <tr>
                          <td colSpan={9} className="px-4 py-8 text-center text-slate-400">
                            Chưa có phiên chat AI nào được ghi nhận.
                          </td>
                        </tr>
                      ) : (
                        sessions.map((s) => (
                          <tr key={s.conversationId} className="hover:bg-slate-50/70">
                            <td className="px-2.5 py-2.5 font-mono text-xs text-slate-600 align-top">
                              #{s.conversationId}
                              <div className="text-[11px] text-slate-400 whitespace-nowrap">
                                {s.messageCount} tin • {s.totalTokens.toLocaleString("vi-VN")} tok
                              </div>
                              {s.userDeleted && (
                                <span className="mt-1 inline-block rounded bg-slate-200 px-1.5 py-0.5 font-sans text-[10px] font-semibold text-slate-700">
                                  User đã xóa
                                </span>
                              )}
                            </td>
                            <td className="px-2.5 py-2.5 align-top">
                              {s.userId ? (
                                <div className="max-w-[180px]">
                                  <div className="truncate font-semibold text-slate-900">{s.userName || "User #" + s.userId}</div>
                                  <div className="truncate text-[11px] text-slate-500">{s.userEmail}</div>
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
                            <td className="px-2.5 py-2.5 font-mono text-[11px] text-slate-700 align-top whitespace-nowrap">{s.clientIp}</td>
                            <td className="px-2.5 py-2.5 text-[11px] font-medium text-slate-700 align-top whitespace-nowrap">{sourceLabel(s.source)}</td>
                            <td className="px-2.5 py-2.5 max-w-[200px] align-top">
                              <div className="truncate text-xs text-slate-700" title={s.lastQuestion || s.title || ""}>
                                {s.lastQuestion || s.title || "—"}
                              </div>
                            </td>
                            <td className="px-2.5 py-2.5 text-center align-top whitespace-nowrap">
                              {s.hasViolation ? (
                                <span
                                  className="inline-flex items-center gap-1 rounded-full bg-rose-100 px-2 py-0.5 text-[11px] font-bold text-rose-700"
                                  title="Phát hiện câu hỏi vượt quyền hoặc quá ngưỡng token"
                                >
                                  <Check size={11} /> Vi phạm ({s.violationCount})
                                </span>
                              ) : (
                                <span className="text-xs text-slate-400">—</span>
                              )}
                            </td>
                            <td className="px-2.5 py-2.5 text-[11px] text-slate-500 align-top whitespace-nowrap">
                              {formatDateTime(s.updatedAt)}
                            </td>
                            <td className="px-2.5 py-2.5 align-top whitespace-nowrap">
                              {!s.userId ? (
                                <span className="text-[11px] text-slate-400">Theo IP (3 lượt)</span>
                              ) : s.aiBlocked ? (
                                <span className="inline-flex items-center gap-1 rounded-full bg-rose-100 px-2 py-0.5 text-[11px] font-semibold text-rose-700">
                                  <Lock size={10} /> Đã khóa
                                </span>
                              ) : (
                                <span className="inline-flex items-center gap-1 rounded-full bg-emerald-100 px-2 py-0.5 text-[11px] font-semibold text-emerald-700">
                                  Đang mở
                                </span>
                              )}
                            </td>
                            <td className="px-2.5 py-2.5 text-right align-top">
                              <div className="flex flex-wrap items-center justify-end gap-1 min-w-[165px]">
                                <button
                                  type="button"
                                  onClick={() => void handleOpenMessages(s)}
                                  className="inline-flex items-center gap-1 rounded border border-slate-300 bg-white px-2 py-1 text-[11px] font-semibold text-slate-700 hover:bg-slate-50"
                                >
                                  <Eye size={12} /> Xem
                                </button>
                                {s.userDeleted && (
                                  <button
                                    type="button"
                                    disabled={submitting}
                                    onClick={() => void handleRestoreConversation(s)}
                                    className="inline-flex items-center gap-1 rounded border border-emerald-300 bg-emerald-50 px-2 py-1 text-[11px] font-semibold text-emerald-800 hover:bg-emerald-100"
                                    title="Khôi phục đoạn chat này về lịch sử của người dùng"
                                  >
                                    <RotateCcw size={12} /> Khôi phục
                                  </button>
                                )}
                                {s.userId && (
                                  <>
                                    <button
                                      type="button"
                                      disabled={submitting}
                                      onClick={() => {
                                        setWarnTarget({ userId: s.userId!, userName: s.userName, userEmail: s.userEmail });
                                        setWarnReason("");
                                      }}
                                      className="inline-flex items-center gap-1 rounded border border-amber-300 bg-amber-50 px-2 py-1 text-[11px] font-semibold text-amber-800 hover:bg-amber-100"
                                    >
                                      <AlertTriangle size={12} /> Cảnh cáo
                                    </button>
                                    <button
                                      type="button"
                                      disabled={submitting}
                                      onClick={() => void handleToggleLock(s.userId, s.aiBlocked, s.userEmail)}
                                      className={`inline-flex items-center gap-1 rounded px-2 py-1 text-[11px] font-semibold text-white ${
                                        s.aiBlocked
                                          ? "bg-emerald-600 hover:bg-emerald-700"
                                          : "bg-rose-600 hover:bg-rose-700"
                                      }`}
                                    >
                                      {s.aiBlocked ? <Unlock size={12} /> : <Lock size={12} />}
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
            ) : (
              /* Tab 2: Top Token Consumption */
              <div className="overflow-x-auto rounded-xl border border-slate-200 bg-white shadow-sm">
                <table className="min-w-full divide-y divide-slate-200 text-sm">
                  <thead className="bg-slate-50 text-left text-xs font-semibold uppercase text-slate-500">
                    <tr>
                      <th className="px-4 py-3">Top</th>
                      <th className="px-4 py-3">Người dùng</th>
                      <th className="px-4 py-3 text-right">Tin nhắn</th>
                      <th className="px-4 py-3 text-right">Token hỏi</th>
                      <th className="px-4 py-3 text-right">Token AI trả lời</th>
                      <th className="px-4 py-3 text-right">Tổng Token</th>
                      <th className="px-4 py-3 text-center">Vi phạm</th>
                      <th className="px-4 py-3">Quyền AI</th>
                      <th className="px-4 py-3 text-right">Thao tác</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-100">
                    {loading ? (
                      <tr>
                        <td colSpan={9} className="px-4 py-8 text-center text-slate-400">
                          Đang tải thống kê token...
                        </td>
                      </tr>
                    ) : tokenStats.length === 0 ? (
                      <tr>
                        <td colSpan={9} className="px-4 py-8 text-center text-slate-400">
                          Chưa có dữ liệu tiêu thụ token.
                        </td>
                      </tr>
                    ) : (
                      tokenStats.map((u, idx) => (
                        <tr key={u.userId ?? `guest-${idx}`} className="hover:bg-slate-50/70">
                          <td className="px-4 py-3 font-mono text-xs font-bold text-slate-700">#{idx + 1}</td>
                          <td className="px-4 py-3">
                            {u.userId ? (
                              <div>
                                <div className="font-semibold text-slate-900">{u.userName || "User #" + u.userId}</div>
                                <div className="text-xs text-slate-500">{u.userEmail}</div>
                                <span className="mt-0.5 inline-block rounded bg-slate-100 px-1.5 py-0.5 text-[10px] font-semibold text-slate-600">
                                  {u.userRole}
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
                          <td className="px-4 py-3 text-right tabular-nums text-slate-700">
                            {u.messageCount.toLocaleString("vi-VN")}
                          </td>
                          <td className="px-4 py-3 text-right tabular-nums text-sky-700 font-medium">
                            {u.promptTokens.toLocaleString("vi-VN")}
                          </td>
                          <td className="px-4 py-3 text-right tabular-nums text-emerald-700 font-medium">
                            {u.completionTokens.toLocaleString("vi-VN")}
                          </td>
                          <td className="px-4 py-3 text-right tabular-nums font-bold text-slate-900">
                            {u.totalTokens.toLocaleString("vi-VN")}
                          </td>
                          <td className="px-4 py-3 text-center">
                            {u.violationCount > 0 ? (
                              <span className="inline-flex items-center gap-1 rounded-full bg-rose-100 px-2.5 py-0.5 text-xs font-bold text-rose-700">
                                <Check size={12} /> {u.violationCount}
                              </span>
                            ) : (
                              <span className="text-xs text-slate-400">0</span>
                            )}
                          </td>
                          <td className="px-4 py-3">
                            {!u.userId ? (
                              <span className="text-xs text-slate-400">Theo IP</span>
                            ) : u.aiBlocked ? (
                              <span className="inline-flex items-center gap-1 rounded-full bg-rose-100 px-2.5 py-0.5 text-xs font-semibold text-rose-700">
                                <Lock size={11} /> Đã khóa
                              </span>
                            ) : (
                              <span className="inline-flex items-center gap-1 rounded-full bg-emerald-100 px-2.5 py-0.5 text-xs font-semibold text-emerald-700">
                                Đang mở
                              </span>
                            )}
                          </td>
                          <td className="px-4 py-3 text-right whitespace-nowrap">
                            {u.userId && (
                              <div className="inline-flex items-center gap-1.5">
                                <button
                                  type="button"
                                  disabled={submitting}
                                  onClick={() => {
                                    setWarnTarget({ userId: u.userId!, userName: u.userName, userEmail: u.userEmail });
                                    setWarnReason("");
                                  }}
                                  className="inline-flex items-center gap-1 rounded-md border border-amber-300 bg-amber-50 px-2.5 py-1 text-xs font-semibold text-amber-800 hover:bg-amber-100"
                                >
                                  <AlertTriangle size={13} /> Cảnh cáo
                                </button>
                                <button
                                  type="button"
                                  disabled={submitting}
                                  onClick={() => void handleToggleLock(u.userId, u.aiBlocked, u.userEmail)}
                                  className={`inline-flex items-center gap-1 rounded-md px-2.5 py-1 text-xs font-semibold text-white ${
                                    u.aiBlocked
                                      ? "bg-emerald-600 hover:bg-emerald-700"
                                      : "bg-rose-600 hover:bg-rose-700"
                                  }`}
                                >
                                  {u.aiBlocked ? <Unlock size={13} /> : <Lock size={13} />}
                                  {u.aiBlocked ? "Mở AI" : "Khóa AI"}
                                </button>
                              </div>
                            )}
                          </td>
                        </tr>
                      ))
                    )}
                  </tbody>
                </table>
              </div>
            )}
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
                  {sourceLabel(selectedSession.source)} • {selectedSession.totalTokens.toLocaleString("vi-VN")} token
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
                        msg.isViolation
                          ? "border-rose-300 bg-rose-50/80 text-slate-900"
                          : isUser
                          ? "ml-8 border-emerald-200 bg-emerald-50 text-slate-900"
                          : "mr-8 border-slate-200 bg-white text-slate-800"
                      }`}
                    >
                      <div className="mb-1 flex flex-wrap items-center justify-between gap-2 text-[11px] text-slate-500">
                        <span className="font-bold flex items-center gap-1.5">
                          {isUser ? "Người dùng hỏi" : `AI trả lời (${msg.model || msg.provider || "AI"})`}
                          {msg.isViolation && (
                            <span className="inline-flex items-center gap-1 rounded-full bg-rose-600 px-2 py-0.5 text-[10px] font-bold text-white">
                              <Check size={10} /> Vi phạm{msg.violationReason ? `: ${msg.violationReason}` : ""}
                            </span>
                          )}
                        </span>
                        <span>
                          {msg.tokenCount} token • {formatDateTime(msg.createdAt)}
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

      {/* Modal chọn phiên chat đã xóa để khôi phục */}
      {showRestoreModal && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4">
          <div className="w-full max-w-2xl rounded-2xl bg-white p-5 shadow-2xl space-y-4">
            <div className="flex items-center justify-between">
              <h2 className="text-base font-bold text-slate-900 flex items-center gap-2">
                <RotateCcw className="text-emerald-700" size={18} />
                Chọn phiên chat để khôi phục ({deletedSessions.length})
              </h2>
              <button
                type="button"
                onClick={() => setShowRestoreModal(false)}
                className="text-slate-400 hover:text-slate-600"
              >
                <X size={18} />
              </button>
            </div>

            <div className="flex items-center justify-between text-xs text-slate-600">
              <span>Đánh dấu các phiên chat mà người dùng đã xóa bạn muốn khôi phục lại:</span>
              <button
                type="button"
                onClick={() => {
                  if (selectedRestoreIds.length === deletedSessions.length) {
                    setSelectedRestoreIds([]);
                  } else {
                    setSelectedRestoreIds(deletedSessions.map((s) => s.conversationId));
                  }
                }}
                className="font-semibold text-emerald-700 hover:underline"
              >
                {selectedRestoreIds.length === deletedSessions.length ? "Bỏ chọn tất cả" : "Chọn tất cả"}
              </button>
            </div>

            <div className="max-h-72 overflow-y-auto divide-y divide-slate-100 rounded-xl border border-slate-200">
              {deletedSessions.map((s) => {
                const checked = selectedRestoreIds.includes(s.conversationId);
                return (
                  <label
                    key={s.conversationId}
                    className={`flex items-start gap-3 p-3 text-xs cursor-pointer transition ${
                      checked ? "bg-emerald-50/70" : "hover:bg-slate-50"
                    }`}
                  >
                    <input
                      type="checkbox"
                      checked={checked}
                      onChange={() =>
                        setSelectedRestoreIds((prev) =>
                          prev.includes(s.conversationId)
                            ? prev.filter((id) => id !== s.conversationId)
                            : [...prev, s.conversationId]
                        )
                      }
                      className="mt-0.5 h-4 w-4 rounded border-slate-300 text-emerald-700 focus:ring-emerald-600"
                    />
                    <div className="min-w-0 flex-1">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <span className="font-semibold text-slate-900">
                          #{s.conversationId} • {s.userName || s.userEmail || "Khách"} ({s.userRole})
                        </span>
                        <span className="text-[11px] text-slate-400">
                          {s.messageCount} tin • {formatDateTime(s.updatedAt)}
                        </span>
                      </div>
                      <p className="mt-1 truncate text-slate-600">{s.lastQuestion || s.title || "—"}</p>
                    </div>
                  </label>
                );
              })}
            </div>

            <div className="flex justify-end gap-2">
              <button
                type="button"
                onClick={() => setShowRestoreModal(false)}
                className="rounded-lg border border-slate-300 px-3 py-1.5 text-xs font-semibold text-slate-700"
              >
                Hủy
              </button>
              <button
                type="button"
                disabled={submitting || selectedRestoreIds.length === 0}
                onClick={() => void handleBatchRestore()}
                className="inline-flex items-center gap-1.5 rounded-lg bg-emerald-700 px-4 py-1.5 text-xs font-semibold text-white hover:bg-emerald-800 disabled:opacity-50"
              >
                <RotateCcw size={13} />
                {submitting ? "Đang khôi phục..." : `Khôi phục (${selectedRestoreIds.length})`}
              </button>
            </div>
          </div>
        </div>
      )}
    </AppShell>
  );
}
