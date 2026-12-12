"use client";

import { useRef, useState } from "react";
import { documentService } from "@/services/documentService";
import type { DocumentItem } from "@/types/document";
import {
  AlertCircle,
  ExternalLink,
  FileEdit,
  Globe,
  RefreshCw,
  Upload,
} from "lucide-react";

type InitMode = "MANUAL" | "GOOGLE_DOCS" | "CONFLUENCE";

interface RepoDocGatePanelProps {
  repoId: number;
  repoLabel?: string;
  onLinked: (doc: DocumentItem, mode: InitMode) => void;
  compact?: boolean;
}

/**
 * Cổng khởi tạo tài liệu bắt buộc cho Repository chưa có tài liệu trên hệ thống:
 * Chỉ cho phép 3 phương thức chuẩn: Tự nhập thủ công, Liên kết Google Docs, hoặc Liên kết Confluence.
 */
export function RepoDocGatePanel({
  repoId,
  repoLabel,
  onLinked,
  compact = false,
}: RepoDocGatePanelProps) {
  const shortName = repoLabel ? repoLabel.split("/").pop() || repoLabel : `repo-${repoId}`;
  const [mode, setMode] = useState<InitMode>("MANUAL");
  const [title, setTitle] = useState(`Tài liệu Kỹ thuật - ${shortName}`);
  const [targetPath, setTargetPath] = useState("docs/README.md");
  const [manualContent, setManualContent] = useState(
    `# Tài liệu Kỹ thuật - ${shortName}\n\n## 1. Tổng quan hệ thống\nMô tả kiến trúc, mục tiêu và luồng nghiệp vụ chính.\n\n## 2. Cấu trúc & Thành phần\nCập nhật nội dung đặc tả chi tiết tại đây.`
  );
  const [sourceUrlOrId, setSourceUrlOrId] = useState("");
  const [apiToken, setApiToken] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const docxInputRef = useRef<HTMLInputElement>(null);

  const handleInitManual = async () => {
    const cleanTitle = title.trim() || `Tài liệu Kỹ thuật - ${shortName}`;
    const cleanBody = manualContent.trim() || `# ${cleanTitle}\n\nNội dung tài liệu.`;
    setSubmitting(true);
    setError(null);
    try {
      const created = await documentService.createDocument({
        repoId,
        title: cleanTitle,
        targetPath: targetPath.trim() || "docs/README.md",
        content: cleanBody,
        actorRole: "DEV",
        triggerType: "MANUAL_CREATE",
      });
      onLinked(created, "MANUAL");
    } catch (err: unknown) {
      const msg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
      setError(msg || "Không thể khởi tạo tài liệu thủ công.");
    } finally {
      setSubmitting(false);
    }
  };

  const handleUploadDocx = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    setSubmitting(true);
    setError(null);
    try {
      const formData = new FormData();
      formData.append("file", file);
      formData.append("repoId", String(repoId));
      formData.append("title", title.trim() || file.name.replace(/\.[^.]+$/, ""));
      if (targetPath.trim()) {
        formData.append("targetPath", targetPath.trim());
      }
      const created = await documentService.importDocx(formData);
      onLinked(created, "MANUAL");
    } catch (err: unknown) {
      const msg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
      setError(msg || "Không thể nạp file Word (.docx).");
    } finally {
      setSubmitting(false);
      if (docxInputRef.current) docxInputRef.current.value = "";
    }
  };

  const handleLinkExternal = async (platform: "GOOGLE_DOCS" | "CONFLUENCE") => {
    if (!sourceUrlOrId.trim()) {
      setError(
        platform === "GOOGLE_DOCS"
          ? "Vui lòng nhập Google Docs URL công khai hoặc Document ID."
          : "Vui lòng nhập Confluence Page URL hoặc Content ID."
      );
      return;
    }
    setSubmitting(true);
    setError(null);
    try {
      const created = await documentService.importExternalDoc({
        repoId,
        sourceType: platform,
        sourceUrlOrId: sourceUrlOrId.trim(),
        title:
          title.trim() ||
          (platform === "GOOGLE_DOCS" ? `Google Docs - ${shortName}` : `Confluence - ${shortName}`),
        targetPath:
          targetPath.trim() ||
          (platform === "GOOGLE_DOCS" ? "docs/google-docs.md" : "docs/confluence-doc.md"),
        apiToken: platform === "CONFLUENCE" && apiToken.trim() ? apiToken.trim() : undefined,
      });
      onLinked(created, platform);
    } catch (err: unknown) {
      const msg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
      setError(
        msg ||
          (platform === "GOOGLE_DOCS"
            ? "Không thể đồng bộ Google Docs (kiểm tra quyền chia sẻ công khai hoặc link)."
            : "Không thể đồng bộ Confluence (kiểm tra Page URL hoặc API Token).")
      );
    } finally {
      setSubmitting(false);
    }
  };

  const modeCards: { id: InitMode; label: string; desc: string; icon: React.ReactNode }[] = [
    {
      id: "MANUAL",
      label: "Tự nhập thủ công",
      desc: "Khởi tạo và soạn trực tiếp bằng trình biên tập WYSIWYG hoặc nạp từ .docx",
      icon: <FileEdit size={16} />,
    },
    {
      id: "GOOGLE_DOCS",
      label: "Liên kết Google Docs",
      desc: "Đồng bộ nội dung & bảng từ Google Docs làm tài liệu chính của Repo",
      icon: <Globe size={16} />,
    },
    {
      id: "CONFLUENCE",
      label: "Liên kết Confluence",
      desc: "Kết nối trang Wiki Confluence (hỗ trợ API Token cho không gian riêng tư)",
      icon: <ExternalLink size={16} />,
    },
  ];

  return (
    <div
      style={{
        maxWidth: compact ? "100%" : 760,
        margin: compact ? 0 : "24px auto",
        background: "#ffffff",
        border: "1px solid #cbd5e1",
        borderRadius: 12,
        padding: compact ? 16 : 24,
        boxShadow: "0 4px 16px rgba(15, 23, 42, 0.05)",
      }}
    >
      <div style={{ marginBottom: 16 }}>
        <div
          style={{
            display: "inline-flex",
            alignItems: "center",
            gap: 6,
            padding: "3px 10px",
            borderRadius: 999,
            background: "#fffbeb",
            border: "1px solid #fde68a",
            color: "#92400e",
            fontSize: 11.5,
            fontWeight: 700,
            marginBottom: 8,
          }}
        >
          <AlertCircle size={13} />
          <span>Repository chưa có tài liệu liên kết</span>
        </div>
        <h2 style={{ margin: 0, fontSize: compact ? 16 : 19, fontWeight: 700, color: "#0f172a" }}>
          Khởi tạo tài liệu chính cho {repoLabel || `Repository #${repoId}`}
        </h2>
        <p style={{ margin: "6px 0 0", fontSize: 13, color: "#475569", lineHeight: 1.5 }}>
          Mỗi kho mã nguồn gắn với <strong>1 tài liệu chính duy nhất</strong>. Sau khi khởi tạo hoặc liên kết, mọi chỉnh sửa, đối chiếu và cập nhật AI sẽ thực hiện trực tiếp trên tài liệu này.
        </p>
      </div>

      {/* 3 Phương thức chuẩn */}
      <div
        style={{
          display: "grid",
          gridTemplateColumns: "repeat(auto-fit, minmax(190px, 1fr))",
          gap: 10,
          marginBottom: 18,
        }}
      >
        {modeCards.map((card) => {
          const active = mode === card.id;
          return (
            <button
              key={card.id}
              type="button"
              onClick={() => {
                setMode(card.id);
                setError(null);
              }}
              style={{
                textAlign: "left",
                padding: "12px 14px",
                borderRadius: 10,
                border: active ? "2px solid #087f5b" : "1px solid #e2e8f0",
                background: active ? "#ecfdf5" : "#f8fafc",
                cursor: "pointer",
                display: "flex",
                flexDirection: "column",
                gap: 6,
              }}
            >
              <div
                style={{
                  display: "flex",
                  alignItems: "center",
                  gap: 7,
                  fontSize: 13,
                  fontWeight: 700,
                  color: active ? "#065f46" : "#1e293b",
                }}
              >
                <span style={{ color: active ? "#087f5b" : "#64748b" }}>{card.icon}</span>
                <span>{card.label}</span>
              </div>
              <span style={{ fontSize: 11.5, color: "#64748b", lineHeight: 1.4 }}>{card.desc}</span>
            </button>
          );
        })}
      </div>

      {error && (
        <div
          style={{
            marginBottom: 14,
            padding: "10px 12px",
            borderRadius: 8,
            background: "#fef2f2",
            border: "1px solid #fecaca",
            color: "#b91c1c",
            fontSize: 12.5,
          }}
        >
          {error}
        </div>
      )}

      {/* Common Title + targetPath */}
      <div
        style={{
          display: "grid",
          gridTemplateColumns: "repeat(auto-fit, minmax(220px, 1fr))",
          gap: 12,
          marginBottom: 14,
        }}
      >
        <div>
          <label style={{ display: "block", fontSize: 12, fontWeight: 600, marginBottom: 5, color: "#334155" }}>
            Tiêu đề tài liệu <span style={{ color: "#dc2626" }}>*</span>
          </label>
          <input
            type="text"
            value={title}
            onChange={(e) => setTitle(e.target.value)}
            placeholder="Nhập tiêu đề tài liệu chính..."
            className="ld-input"
            style={{ width: "100%", padding: "8px 10px", fontSize: 13 }}
          />
        </div>
        <div>
          <label style={{ display: "block", fontSize: 12, fontWeight: 600, marginBottom: 5, color: "#334155" }}>
            Đường dẫn đích trong Repo
          </label>
          <input
            type="text"
            value={targetPath}
            onChange={(e) => setTargetPath(e.target.value)}
            placeholder="docs/README.md"
            className="ld-input"
            style={{ width: "100%", padding: "8px 10px", fontSize: 13, fontFamily: "var(--font-mono)" }}
          />
        </div>
      </div>

      {mode === "MANUAL" ? (
        <div>
          <label style={{ display: "block", fontSize: 12, fontWeight: 600, marginBottom: 5, color: "#334155" }}>
            Nội dung khởi tạo ban đầu (có thể chỉnh sửa tiếp trên trình biên tập WYSIWYG)
          </label>
          <textarea
            rows={compact ? 4 : 6}
            value={manualContent}
            onChange={(e) => setManualContent(e.target.value)}
            className="ld-input"
            style={{ width: "100%", padding: "9px 11px", fontSize: 13, lineHeight: 1.5 }}
          />
          <input
            ref={docxInputRef}
            type="file"
            accept=".docx"
            style={{ display: "none" }}
            onChange={handleUploadDocx}
          />
          <div style={{ display: "flex", flexWrap: "wrap", justifyContent: "flex-end", gap: 10, marginTop: 14 }}>
            <button
              type="button"
              disabled={submitting}
              onClick={() => docxInputRef.current?.click()}
              className="ld-btn ld-btn-secondary"
              style={{ fontSize: 12.5, padding: "8px 14px", gap: 6 }}
            >
              <Upload size={14} />
              <span>Hoặc nạp từ Word (.docx)</span>
            </button>
            <button
              type="button"
              disabled={submitting}
              onClick={() => void handleInitManual()}
              className="ld-btn ld-btn-primary"
              style={{ background: "#087f5b", color: "#ffffff", fontSize: 13, padding: "8px 16px", gap: 6 }}
            >
              {submitting ? <RefreshCw size={14} className="animate-spin" /> : <FileEdit size={14} />}
              <span>{submitting ? "Đang khởi tạo..." : "Khởi tạo & Mở trình soạn thảo"}</span>
            </button>
          </div>
        </div>
      ) : (
        <div style={{ display: "flex", flexDirection: "column", gap: 12 }}>
          <div>
            <label style={{ display: "block", fontSize: 12, fontWeight: 600, marginBottom: 5, color: "#334155" }}>
              {mode === "GOOGLE_DOCS"
                ? "Google Docs URL công khai hoặc Document ID"
                : "Confluence Page URL hoặc REST Content ID"}{" "}
              <span style={{ color: "#dc2626" }}>*</span>
            </label>
            <input
              type="text"
              value={sourceUrlOrId}
              onChange={(e) => setSourceUrlOrId(e.target.value)}
              placeholder={
                mode === "GOOGLE_DOCS"
                  ? "https://docs.google.com/document/d/.../edit hoặc Doc ID"
                  : "https://your-domain.atlassian.net/wiki/spaces/.../pages/12345"
              }
              className="ld-input"
              style={{ width: "100%", padding: "8px 10px", fontSize: 13 }}
            />
          </div>

          {mode === "CONFLUENCE" && (
            <div>
              <label style={{ display: "block", fontSize: 12, fontWeight: 600, marginBottom: 5, color: "#334155" }}>
                Atlassian API Token (email:api_token — tùy chọn nếu trang đã công khai)
              </label>
              <input
                type="password"
                value={apiToken}
                onChange={(e) => setApiToken(e.target.value)}
                placeholder="ten@congty.com:ATATT3x..."
                className="ld-input"
                style={{ width: "100%", padding: "8px 10px", fontSize: 13 }}
              />
            </div>
          )}

          <div style={{ display: "flex", justifyContent: "flex-end", marginTop: 4 }}>
            <button
              type="button"
              disabled={submitting}
              onClick={() => void handleLinkExternal(mode)}
              className="ld-btn ld-btn-primary"
              style={{ background: "#087f5b", color: "#ffffff", fontSize: 13, padding: "8px 16px", gap: 6 }}
            >
              {submitting ? <RefreshCw size={14} className="animate-spin" /> : <Globe size={14} />}
              <span>
                {submitting
                  ? "Đang đồng bộ..."
                  : mode === "GOOGLE_DOCS"
                  ? "Liên kết & Đồng bộ Google Docs"
                  : "Liên kết & Đồng bộ Confluence"}
              </span>
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
