"use client";

/**
 * Task tuần 7: GitHub PR Inline Code-Review Bot (```suggestion Patches) & Sửa Triệt Để Trang Cảnh Báo Sai Lệch
 * - Sửa lỗi hiển thị diff lặp oldCode === newCode bằng thuật toán Side-by-Side Diff LCS
 * - Sửa nút Chỉnh sửa truyền đúng documentId thay vì alertItem.id
 * - Xóa bỏ logic nuốt lỗi tự giả lập RESOLVED (v2.1)
 * - Tích hợp đầy đủ 4 API CodeDiffController & PrMergeBlockingController
 */

import { useState, useMemo, useRef, useEffect, useCallback, Suspense } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { AppShell } from "@/components/AppShell";
import {
  AlertTriangle,
  GitPullRequest,
  FileText,
  Clock,
  ChevronRight,
  RefreshCw,
  Zap,
  CheckCircle2,
  FileCode,
  ArrowRight,
  ShieldAlert,
  SlidersHorizontal,
  Search,
  ExternalLink,
  Code,
  FileCheck,
  Sparkles,
  Info,
  Edit3,
  XCircle,
  EyeOff,
  Filter,
  Layers,
  FileDiff,
  Check,
  FolderGit2,
  Maximize2,
  Minimize2,
} from "lucide-react";
import { apiClient } from "@/services/apiClient";
import { documentService } from "@/services/documentService";
import { useSession } from "@/hooks/useSession";
import { repoService, RepoItem } from "@/services/repoService";
import { healthReportService } from "@/services/healthReportService";
import { codeDiffService } from "@/services/codeDiffService";

export type SeverityType = "low" | "medium" | "high" | "critical";
export type ClassificationType = "SIGNATURE" | "SEMANTIC" | "REFERENCE";

export interface DriftAlertItem {
  id: number;
  documentId?: number;
  repositoryId?: number;
  docTitle: string;
  docPath: string;
  docSourceType?: string;
  docSourceUrl?: string;
  repo: string;
  classification: ClassificationType;
  pr?: {
    number: number;
    title: string;
    branch: string;
    author: string;
    mergedAt: string;
  } | null;
  daysStale: number;
  affectedFiles: string[];
  severity: SeverityType;
  status: "OPEN" | "DRAFT_CREATED" | "RESOLVED" | "IGNORED";
  driftReason: string;
  aiSuggestion: string;
  codeDiff: {
    fileName: string;
    oldCode: string;
    newCode: string;
  };
  docDiff: {
    sectionTitle: string;
    outdatedContent: string;
    suggestedContent: string;
  };
  draftVersionId?: number;
  hasDraftSuggestion?: boolean;
}

const INITIAL_ALERTS: DriftAlertItem[] = [];

const SEVERITY_CONFIG: Record<
  SeverityType,
  {
    label: string;
    bg: string;
    color: string;
    border: string;
    badgeBg: string;
    badgeText: string;
  }
> = {
  low: {
    label: "Thấp",
    bg: "#f0fdf4",
    color: "#166534",
    border: "#bbf7d0",
    badgeBg: "#dcfce7",
    badgeText: "#15803d",
  },
  medium: {
    label: "Trung bình",
    bg: "#ecfdf5",
    color: "#047857",
    border: "#a7f3d0",
    badgeBg: "#eaf6ef",
    badgeText: "#07543f",
  },
  high: {
    label: "Cao",
    bg: "#fffbeb",
    color: "#b45309",
    border: "#fde68a",
    badgeBg: "#fef3c7",
    badgeText: "#92400e",
  },
  critical: {
    label: "Nghiêm trọng",
    bg: "#fef2f2",
    color: "#b91c1c",
    border: "#fecaca",
    badgeBg: "#fee2e2",
    badgeText: "#991b1b",
  },
};

const CLASSIFICATION_CONFIG: Record<
  ClassificationType,
  {
    label: string;
    description: string;
    color: string;
    bg: string;
    border: string;
  }
> = {
  SIGNATURE: {
    label: "Chữ ký hàm",
    description: "Thay đổi tên hàm, tham số, kiểu trả về",
    color: "#0284c7",
    bg: "#f0f9ff",
    border: "#bae6fd",
  },
  SEMANTIC: {
    label: "Ngữ nghĩa logic",
    description: "Thay đổi luồng xử lý hoặc quy tắc nghiệp vụ",
    color: "#7c3aed",
    bg: "#f5f3ff",
    border: "#ddd6fe",
  },
  REFERENCE: {
    label: "Tham chiếu cấu trúc",
    description: "Thay đổi bảng DB, thư mục hoặc thực thể liên kết",
    color: "#b45309",
    bg: "#fffbeb",
    border: "#fde68a",
  },
};

interface AlignedDiffLine {
  lineNo: number | null;
  text: string;
  type: "delete" | "insert" | "equal" | "empty";
}

interface AlignedDiffPair {
  left: AlignedDiffLine;
  right: AlignedDiffLine;
}

/**
 * Thuật toán so khớp từng dòng (LCS) để sinh giao diện Side-by-Side Diff chuẩn GitHub:
 * Các dòng giống nhau giữ màu trắng trung tính, dòng cũ bị xóa bôi đỏ nhẹ (-), dòng mới thêm bôi xanh nhẹ (+).
 */
function computeSideBySideDiff(oldText: string, newText: string): AlignedDiffPair[] {
  const oldLines = (oldText || "").split("\n");
  const newLines = (newText || "").split("\n");

  const m = oldLines.length;
  const n = newLines.length;

  const dp: number[][] = Array.from({ length: m + 1 }, () => new Array(n + 1).fill(0));
  for (let i = 0; i < m; i++) {
    for (let j = 0; j < n; j++) {
      if (oldLines[i].trimEnd() === newLines[j].trimEnd()) {
        dp[i + 1][j + 1] = dp[i][j] + 1;
      } else {
        dp[i + 1][j + 1] = Math.max(dp[i + 1][j], dp[i][j + 1]);
      }
    }
  }

  type Op = { type: "equal" | "delete" | "insert"; oldIdx?: number; newIdx?: number };
  const ops: Op[] = [];
  let i = m;
  let j = n;

  while (i > 0 || j > 0) {
    if (i > 0 && j > 0 && oldLines[i - 1].trimEnd() === newLines[j - 1].trimEnd()) {
      ops.push({ type: "equal", oldIdx: i - 1, newIdx: j - 1 });
      i--;
      j--;
    } else if (j > 0 && (i === 0 || dp[i][j - 1] >= dp[i - 1][j])) {
      ops.push({ type: "insert", newIdx: j - 1 });
      j--;
    } else if (i > 0 && (j === 0 || dp[i][j - 1] < dp[i - 1][j])) {
      ops.push({ type: "delete", oldIdx: i - 1 });
      i--;
    } else {
      break;
    }
  }

  ops.reverse();

  const pairs: AlignedDiffPair[] = [];
  let idx = 0;
  while (idx < ops.length) {
    if (ops[idx].type === "equal") {
      const op = ops[idx];
      pairs.push({
        left: {
          lineNo: (op.oldIdx ?? 0) + 1,
          text: oldLines[op.oldIdx!],
          type: "equal",
        },
        right: {
          lineNo: (op.newIdx ?? 0) + 1,
          text: newLines[op.newIdx!],
          type: "equal",
        },
      });
      idx++;
    } else {
      const dels: number[] = [];
      const inss: number[] = [];
      while (idx < ops.length && ops[idx].type !== "equal") {
        if (ops[idx].type === "delete") dels.push(ops[idx].oldIdx!);
        else if (ops[idx].type === "insert") inss.push(ops[idx].newIdx!);
        idx++;
      }
      const maxRows = Math.max(dels.length, inss.length);
      for (let r = 0; r < maxRows; r++) {
        const dIdx = dels[r];
        const iIdx = inss[r];
        pairs.push({
          left: dIdx !== undefined
            ? { lineNo: dIdx + 1, text: oldLines[dIdx], type: "delete" }
            : { lineNo: null, text: "", type: "empty" },
          right: iIdx !== undefined
            ? { lineNo: iIdx + 1, text: newLines[iIdx], type: "insert" }
            : { lineNo: null, text: "", type: "empty" },
        });
      }
    }
  }

  return pairs;
}

function CanhBaoSaiLechContent() {
  const router = useRouter();
  const searchParams = useSearchParams();
  const { roles } = useSession();
  const canAcceptDraftDirectly = roles.some((r) => ["STAFF", "MANAGER", "TECH_LEAD", "ADMIN"].includes(r));
  const alertIdParam = searchParams.get("alertId");
  const repoIdParam = searchParams.get("repoId");
  const targetAlertId = alertIdParam ? Number(alertIdParam) : null;
  const [repositories, setRepositories] = useState<RepoItem[]>([]);
  const [selectedRepoId, setSelectedRepoId] = useState<string>(repoIdParam || "all");
  const [isRepoNotConfigured, setIsRepoNotConfigured] = useState<boolean>(false);
  const [alerts, setAlerts] = useState<DriftAlertItem[]>([]);
  const [selectedAlertId, setSelectedAlertId] = useState<number | null>(null);
  const [severityFilter, setSeverityFilter] = useState<"all" | SeverityType>("all");
  const [classificationFilter, setClassificationFilter] = useState<"all" | ClassificationType>("all");
  const [statusFilter, setStatusFilter] = useState<"all" | "OPEN" | "RESOLVED" | "IGNORED">("all");
  const [searchQuery, setSearchQuery] = useState("");
  const [acceptingId, setAcceptingId] = useState<number | null>(null);
  const [isBatchApproving, setIsBatchApproving] = useState<boolean>(false);
  const [generatingDraftId, setGeneratingDraftId] = useState<number | null>(null);
  const [ignoringId, setIgnoringId] = useState<number | null>(null);
  const [copiedCodeSide, setCopiedCodeSide] = useState<"old" | "new" | null>(null);
  const [fullscreenPane, setFullscreenPane] = useState<"doc" | "code" | null>(null);
  const [externalSyncResult, setExternalSyncResult] = useState<{
    documentId: number;
    title: string;
    sourceType: string;
    sourceUrl?: string | null;
    cachedHit: boolean;
    totalSections: number;
    sentSections: number;
    estimatedSavedPercent: number;
    summary: string;
    suggestions: Array<{
      action: string;
      section: string;
      codeTrigger: string;
      originalSnippet: string;
      suggestedContent: string;
      reason: string;
    }>;
    diagrams: Array<{
      section: string;
      altText: string;
      sha256: string;
      fromCache: boolean;
      summary: string;
    }>;
  } | null>(null);
  const [loadingExternalSync, setLoadingExternalSync] = useState(false);
  const [copiedPatchIdx, setCopiedPatchIdx] = useState<number | null>(null);
  const [isScanning, setIsScanning] = useState(false);
  const [hasLoaded, setHasLoaded] = useState(false);

  // State cho Modal Kích hoạt phân tích sai lệch thủ công (Task #212)
  const [showManualModal, setShowManualModal] = useState(false);
  const [manualMode, setManualMode] = useState<"PULL_REQUEST" | "DOCUMENT">("PULL_REQUEST");
  const [reposList, setReposList] = useState<any[]>([]);
  const [manualRepoId, setManualRepoId] = useState<string>("");
  const [prsList, setPrsList] = useState<any[]>([]);
  const [selectedPrNumber, setSelectedPrNumber] = useState<string>("");
  const [docsList, setDocsList] = useState<any[]>([]);
  const [selectedDocId, setSelectedDocId] = useState<string>("");
  const [isAnalyzingManual, setIsAnalyzingManual] = useState(false);
  const [successToast, setSuccessToast] = useState<{
    show: boolean;
    title: string;
    message: string;
    showIntegrationLink?: boolean;
  }>({ show: false, title: "", message: "" });

  // Refs phục vụ cuộn đồng bộ 2 bên (Synchronized Scrolling)
  const leftDocDiffRef = useRef<HTMLDivElement>(null);
  const rightDocDiffRef = useRef<HTMLDivElement>(null);
  const isSyncingDocRef = useRef(false);

  const leftCodeDiffRef = useRef<HTMLDivElement>(null);
  const rightCodeDiffRef = useRef<HTMLDivElement>(null);
  const isSyncingCodeRef = useRef(false);

  useEffect(() => {
    if (!fullscreenPane) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        setFullscreenPane(null);
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [fullscreenPane]);

  const handleDocScroll = (source: "left" | "right") => {
    if (isSyncingDocRef.current) return;
    isSyncingDocRef.current = true;
    if (source === "left" && leftDocDiffRef.current && rightDocDiffRef.current) {
      rightDocDiffRef.current.scrollTop = leftDocDiffRef.current.scrollTop;
      rightDocDiffRef.current.scrollLeft = leftDocDiffRef.current.scrollLeft;
    } else if (source === "right" && leftDocDiffRef.current && rightDocDiffRef.current) {
      leftDocDiffRef.current.scrollTop = rightDocDiffRef.current.scrollTop;
      leftDocDiffRef.current.scrollLeft = rightDocDiffRef.current.scrollLeft;
    }
    setTimeout(() => {
      isSyncingDocRef.current = false;
    }, 20);
  };

  const handleCodeScroll = (source: "left" | "right") => {
    if (isSyncingCodeRef.current) return;
    isSyncingCodeRef.current = true;
    if (source === "left" && leftCodeDiffRef.current && rightCodeDiffRef.current) {
      rightCodeDiffRef.current.scrollTop = leftCodeDiffRef.current.scrollTop;
      rightCodeDiffRef.current.scrollLeft = leftCodeDiffRef.current.scrollLeft;
    } else if (source === "right" && leftCodeDiffRef.current && rightCodeDiffRef.current) {
      leftCodeDiffRef.current.scrollTop = rightCodeDiffRef.current.scrollTop;
      leftCodeDiffRef.current.scrollLeft = rightCodeDiffRef.current.scrollLeft;
    }
    setTimeout(() => {
      isSyncingCodeRef.current = false;
    }, 20);
  };

  // State & Handlers cho API CodeDiffController & PrMergeBlockingController
  const [prModalState, setPrModalState] = useState<{
    isOpen: boolean;
    type: "diff" | "ast" | "preview" | "blocking" | null;
    loading: boolean;
    title: string;
    data: any;
    repoId?: number;
    prNumber?: number;
  }>({
    isOpen: false,
    type: null,
    loading: false,
    title: "",
    data: null,
  });
  const [isPostingReview, setIsPostingReview] = useState(false);

  const getTargetRepoId = useCallback(() => {
    if (selectedRepoId && selectedRepoId !== "all" && !isNaN(Number(selectedRepoId))) {
      return Number(selectedRepoId);
    }
    if (repositories.length > 0 && repositories[0].repositoryId) {
      return repositories[0].repositoryId;
    }
    return 1;
  }, [selectedRepoId, repositories]);

  const handleOpenPrDiff = async (prNumber: number, repoIdParam?: number) => {
    const repoId = repoIdParam || getTargetRepoId();
    setPrModalState({
      isOpen: true,
      type: "diff",
      loading: true,
      title: `Git Diff - Pull Request #${prNumber}`,
      data: null,
      repoId,
      prNumber,
    });
    try {
      const res = await codeDiffService.pullDiff(repoId, prNumber);
      setPrModalState((prev) => ({ ...prev, loading: false, data: res }));
    } catch (err: any) {
      setPrModalState((prev) => ({
        ...prev,
        loading: false,
        data: { error: err.response?.data?.message || err.message || "Không thể tải Git Diff từ GitHub" },
      }));
    }
  };

  const handleOpenPrAst = async (prNumber: number, repoIdParam?: number) => {
    const repoId = repoIdParam || getTargetRepoId();
    setPrModalState({
      isOpen: true,
      type: "ast",
      loading: true,
      title: `Phân tích AST & Bắt sai lệch - PR #${prNumber}`,
      data: null,
      repoId,
      prNumber,
    });
    try {
      const res = await codeDiffService.pullAndAnalyze(repoId, prNumber);
      setPrModalState((prev) => ({ ...prev, loading: false, data: res }));
    } catch (err: any) {
      setPrModalState((prev) => ({
        ...prev,
        loading: false,
        data: { error: err.response?.data?.message || err.message || "Không thể phân tích AST PR" },
      }));
    }
  };

  const handleOpenPrPreviewComment = async (prNumber: number, repoIdParam?: number) => {
    const repoId = repoIdParam || getTargetRepoId();
    setPrModalState({
      isOpen: true,
      type: "preview",
      loading: true,
      title: `Xem trước GitHub Inline Review Bot (suggestion patch) - PR #${prNumber}`,
      data: null,
      repoId,
      prNumber,
    });
    try {
      const res = await codeDiffService.previewComment(repoId, prNumber);
      setPrModalState((prev) => ({ ...prev, loading: false, data: res }));
    } catch (err: any) {
      setPrModalState((prev) => ({
        ...prev,
        loading: false,
        data: { error: err.response?.data?.message || err.message || "Không thể tải trước review comment" },
      }));
    }
  };

  const handleOpenPrBlocking = async (prNumber: number, repoIdParam?: number) => {
    const repoId = repoIdParam || getTargetRepoId();
    setPrModalState({
      isOpen: true,
      type: "blocking",
      loading: true,
      title: `Kiểm tra Chặn Hợp nhất - PR #${prNumber}`,
      data: null,
      repoId,
      prNumber,
    });
    try {
      const res = await codeDiffService.evaluatePrBlocking(repoId, prNumber);
      setPrModalState((prev) => ({ ...prev, loading: false, data: res }));
    } catch (err: any) {
      setPrModalState((prev) => ({
        ...prev,
        loading: false,
        data: { error: err.response?.data?.message || err.message || "Không thể đánh giá chặn merge" },
      }));
    }
  };

  const handlePostReviewComment = async (repoId: number, prNumber: number) => {
    setIsPostingReview(true);
    try {
      const res = await codeDiffService.postDriftComment(repoId, prNumber);
      alert(`Đã gửi GitHub Pull Request Review thành công!\nReview ID: ${res?.reviewId || "N/A"}\nURL: ${res?.reviewUrl || "Đã gửi lên GitHub"}`);
    } catch (err: any) {
      alert("Lỗi khi đăng bình luận: " + (err.response?.data?.message || err.message));
    } finally {
      setIsPostingReview(false);
    }
  };

  const counts = useMemo(() => {
    return {
      all: alerts.length,
      low: alerts.filter((a) => a.severity === "low").length,
      medium: alerts.filter((a) => a.severity === "medium").length,
      high: alerts.filter((a) => a.severity === "high").length,
      critical: alerts.filter((a) => a.severity === "critical").length,
      signature: alerts.filter((a) => a.classification === "SIGNATURE").length,
      semantic: alerts.filter((a) => a.classification === "SEMANTIC").length,
      reference: alerts.filter((a) => a.classification === "REFERENCE").length,
      open: alerts.filter((a) => a.status === "OPEN").length,
      resolved: alerts.filter((a) => a.status === "RESOLVED" || a.status === "DRAFT_CREATED" || (a.status as string) === "ACCEPTED").length,
      ignored: alerts.filter((a) => a.status === "IGNORED").length,
    };
  }, [alerts]);

  const filteredAlerts = useMemo(() => {
    return alerts.filter((item) => {
      const matchSeverity =
        severityFilter === "all" || item.severity === severityFilter;
      const matchClassification =
        classificationFilter === "all" || item.classification === classificationFilter;
      const matchStatus =
        statusFilter === "all" ||
        (statusFilter === "OPEN" && item.status === "OPEN") ||
        (statusFilter === "RESOLVED" && (item.status === "RESOLVED" || item.status === "DRAFT_CREATED" || (item.status as string) === "ACCEPTED")) ||
        (statusFilter === "IGNORED" && item.status === "IGNORED");
      const matchSearch =
        searchQuery.trim() === "" ||
        item.docTitle.toLowerCase().includes(searchQuery.toLowerCase()) ||
        item.repo.toLowerCase().includes(searchQuery.toLowerCase()) ||
        item.affectedFiles.some((f) =>
          f.toLowerCase().includes(searchQuery.toLowerCase())
        );
      return matchSeverity && matchClassification && matchStatus && matchSearch;
    });
  }, [alerts, severityFilter, classificationFilter, statusFilter, searchQuery]);

  const actionableAlerts = useMemo(
    () =>
      filteredAlerts.filter((item) => {
        const s = (item.status || "").toUpperCase();
        return s === "OPEN" || s === "PENDING";
      }),
    [filteredAlerts]
  );

  const selectedAlert = useMemo(() => {
    if (alerts.length === 0) return null;
    return (
      alerts.find((a) => a.id === selectedAlertId) ||
      filteredAlerts[0] ||
      alerts[0] ||
      null
    );
  }, [alerts, selectedAlertId, filteredAlerts]);

  useEffect(() => {
    let active = true;
    const resolveAndLoad = async () => {
      let docId = selectedAlert?.documentId;
      if (!docId && selectedAlert?.repositoryId) {
        try {
          const canon = await documentService.getCanonicalDocumentByRepo(selectedAlert.repositoryId);
          if (canon.linked && canon.document?.docId) {
            docId = canon.document.docId;
          }
        } catch {
          // ignore
        }
      }
      if (!docId) {
        if (active) setExternalSyncResult(null);
        return;
      }
      try {
        const res = await apiClient.get<any>(`/api/drift-alerts/external-sync-cache/${docId}`);
        if (!active) return;
        setExternalSyncResult(res.data && res.data.documentId ? res.data : null);
      } catch {
        if (active) setExternalSyncResult(null);
      }
    };
    void resolveAndLoad();
    return () => {
      active = false;
    };
  }, [selectedAlert?.documentId, selectedAlert?.repositoryId]);

  const handleAnalyzeExternalDoc = async (forceRefresh = true) => {
    let targetDocId = selectedAlert?.documentId;
    if (!targetDocId && selectedAlert?.repositoryId) {
      try {
        const canon = await documentService.getCanonicalDocumentByRepo(selectedAlert.repositoryId);
        if (canon.linked && canon.document?.docId) targetDocId = canon.document.docId;
      } catch {
        // ignore
      }
    }
    if (!targetDocId || !selectedAlert) return;
    setLoadingExternalSync(true);
    try {
      const codeSnippet = [
        selectedAlert.codeDiff?.fileName ? `File: ${selectedAlert.codeDiff.fileName}` : "",
        selectedAlert.codeDiff?.oldCode ? `--- Old ---\n${selectedAlert.codeDiff.oldCode}` : "",
        selectedAlert.codeDiff?.newCode ? `+++ New +++\n${selectedAlert.codeDiff.newCode}` : "",
      ]
        .filter(Boolean)
        .join("\n");
      const res = await apiClient.post<any>("/api/drift-alerts/external-sync-analyze", {
        documentId: targetDocId,
        commitSha: selectedAlert.pr?.branch || undefined,
        codeDiff: codeSnippet,
        forceRefresh,
      });
      if (res.data?.documentId) {
        setExternalSyncResult(res.data);
      }
      setSuccessToast({
        show: true,
        title: "Đã đối chiếu tài liệu & sơ đồ!",
        message: res.data?.cachedHit
          ? "Dùng kết quả cache SHA-256 (0 token)."
          : `Đã lọc ${res.data?.sentSections ?? 0}/${res.data?.totalSections ?? 0} mục (tiết kiệm ~${res.data?.estimatedSavedPercent ?? 0}% token).`,
      });
      setTimeout(() => setSuccessToast((prev) => ({ ...prev, show: false })), 4500);
    } catch (err: any) {
      setSuccessToast({
        show: true,
        title: "Chưa thể đối chiếu tài liệu ngoài",
        message: err?.response?.data?.message || "Kiểm tra link Google Docs / Confluence hoặc quota AI.",
      });
      setTimeout(() => setSuccessToast((prev) => ({ ...prev, show: false })), 4500);
    } finally {
      setLoadingExternalSync(false);
    }
  };

  // Sinh danh sách các cặp dòng diff đối chiếu song song chuẩn GitHub
  const docDiffPairs = useMemo(() => {
    if (!selectedAlert?.docDiff) return [];
    return computeSideBySideDiff(
      selectedAlert.docDiff.outdatedContent,
      selectedAlert.docDiff.suggestedContent
    );
  }, [selectedAlert?.docDiff]);

  const codeDiffPairs = useMemo(() => {
    if (!selectedAlert?.codeDiff) return [];
    return computeSideBySideDiff(
      selectedAlert.codeDiff.oldCode,
      selectedAlert.codeDiff.newCode
    );
  }, [selectedAlert?.codeDiff]);

  // Thống kê chênh lệch số dòng cho tài liệu và mã nguồn
  const docDiffStats = useMemo(() => {
    let added = 0;
    let deleted = 0;
    for (const pair of docDiffPairs) {
      if (pair.left.type === "delete") deleted++;
      if (pair.right.type === "insert") added++;
    }
    return { added, deleted, total: docDiffPairs.length };
  }, [docDiffPairs]);

  const codeDiffStats = useMemo(() => {
    let added = 0;
    let deleted = 0;
    for (const pair of codeDiffPairs) {
      if (pair.left.type === "delete") deleted++;
      if (pair.right.type === "insert") added++;
    }
    return { added, deleted, total: codeDiffPairs.length };
  }, [codeDiffPairs]);

  // Nạp danh sách repositories ban đầu
  useEffect(() => {
    repoService
      .getRepositories()
      .then((data) => {
        if (Array.isArray(data)) {
          setRepositories(data);
        }
      })
      .catch((err) => {
        console.warn("Không thể tải danh sách kho:", err);
      });
  }, []);

  // Quét & Đồng bộ dữ liệu thật từ hệ thống backend CSDL theo Repository được chọn (Tuyệt đối không quét tự động các repo khác)
  const handleScan = useCallback(async (repoIdToScan?: string) => {
    const activeRepoId = repoIdToScan !== undefined ? repoIdToScan : selectedRepoId;
    setIsScanning(true);
    try {
      let realAlerts: any[] = [];
      let isUnconfigured = false;

      if (activeRepoId !== "all") {
        const repoIdNum = Number(activeRepoId);

        // Kiểm tra điều kiện tiên quyết: kho đã có dữ liệu mã nguồn hoặc kết nối MCP chưa
        const healthRes = await healthReportService.getHealthReport(repoIdNum).catch(() => null);
        const r = healthRes as any;
        isUnconfigured = Boolean(
          r?.readyForScan === false ||
          r?.compliance?.rating === "NOT_CONFIGURED" ||
          ((r?.scannedClassesAndFunctions ?? r?.totalScannedEntities ?? 0) === 0 && (r?.totalDocuments ?? 0) === 0)
        );
        setIsRepoNotConfigured(isUnconfigured);

        // 1. Lấy dữ liệu cảnh báo từ document_change_alerts được giới hạn theo repositoryId
        try {
          const driftRes = await apiClient.get<any[]>("/api/drift-alerts", {
            params: { repositoryId: repoIdNum },
          });
          if (Array.isArray(driftRes?.data) && driftRes.data.length > 0) {
            realAlerts = driftRes.data;
          }
        } catch {
          // bỏ qua nếu endpoint chưa sẵn sàng
        }

        // 2. Nếu chưa có trong document_change_alerts, lấy từ bảng drift_alerts của repo này
        if (realAlerts.length === 0) {
          try {
            const alertsRes = await apiClient.get<any[]>(`/api/ci/drift-scan/repositories/${repoIdNum}`);
            if (Array.isArray(alertsRes?.data) && alertsRes.data.length > 0) {
              realAlerts = alertsRes.data;
            }
          } catch {
            // bỏ qua nếu repo chưa có drift alert
          }
        }
      } else {
        // Scope toàn hệ thống ("all")
        setIsRepoNotConfigured(false);
        try {
          const driftRes = await apiClient.get<any[]>("/api/drift-alerts");
          if (Array.isArray(driftRes?.data) && driftRes.data.length > 0) {
            realAlerts = driftRes.data;
          }
        } catch {
          // bỏ qua
        }
      }

      if (realAlerts.length > 0) {
        const mapped: DriftAlertItem[] = realAlerts.map((item, idx) => {
          const alertId = item.alertId || item.id || idx + 1;
          const realPrNumber = item.prNumber ?? (item.sourcePrId ? Number(item.sourcePrId) : null);
          const realFilePath = item.filePath || item.documentPath || "";
          const realMethod = item.methodName || "";
          const realRepo = item.repoFullName || (item.repoId || item.repositoryId ? `Repository #${item.repoId || item.repositoryId}` : "");
          const realDaysStale = item.createdAt
            ? Math.max(0, Math.floor((Date.now() - new Date(item.createdAt).getTime()) / 86400000))
            : 0;

          const rawDiff = typeof item.diffSnippet === "string" ? item.diffSnippet.trim() : "";
          const diffLines = rawDiff ? rawDiff.split("\n") : [];
          const hasUnifiedMarkers = diffLines.some((l: string) => l.startsWith("-") || l.startsWith("+"));

          const oldCode = rawDiff
            ? (hasUnifiedMarkers
                ? diffLines
                    .filter((l: string) => l.startsWith("-") || (!l.startsWith("+") && !l.startsWith("@@")))
                    .map((l: string) => (l.startsWith("-") ? l.substring(1).trimStart() : l))
                    .join("\n")
                    .trim() || "(Không có dòng mã cũ bị xóa — thay đổi dạng bổ sung mới)"
                : rawDiff)
            : item.oldSignature
            ? item.oldSignature
            : "(Chưa có bản ghi code cũ từ Git diff cho cảnh báo này)";

          const newCode = rawDiff
            ? (hasUnifiedMarkers
                ? diffLines
                    .filter((l: string) => l.startsWith("+") || (!l.startsWith("-") && !l.startsWith("@@")))
                    .map((l: string) => (l.startsWith("+") ? l.substring(1).trimStart() : l))
                    .join("\n")
                    .trim() || rawDiff
                : rawDiff)
            : item.newSignature
            ? item.newSignature
            : item.details || "(Chưa có đoạn code mới từ Git diff)";

          const currentDocContent = typeof item.currentDocContent === "string" && item.currentDocContent.trim()
            ? item.currentDocContent.trim()
            : "";
          const draftDocContent = typeof item.draftDocContent === "string" && item.draftDocContent.trim()
            ? item.draftDocContent.trim()
            : "";
          const aiSuggestionText = item.aiExplanation
            || (realMethod
              ? `Rà soát và cập nhật đặc tả cho \`${realMethod}\` trong tài liệu cho khớp với mã nguồn mới nhất.`
              : "Rà soát và đồng bộ lại tài liệu kỹ thuật cho khớp với mã nguồn mới nhất.");

          return {
            id: alertId,
            documentId: item.documentId || item.docId || undefined,
            repositoryId: item.repositoryId || item.repoId || undefined,
            docTitle: item.documentTitle
              || (realMethod
                ? `Tài liệu phương thức ${realMethod}()`
                : realFilePath
                ? `Cảnh báo sai lệch ${realFilePath}`
                : `Cảnh báo trôi dạt #${alertId}`),
            docPath: item.documentPath || realFilePath || "",
            docSourceType: item.documentSourceType || item.sourceType || undefined,
            docSourceUrl: item.documentSourceUrl || item.sourceUrl || undefined,
            repo: realRepo,
            classification: item.classification === "SIGNATURE" || item.changeType === "SIGNATURE"
              ? "SIGNATURE"
              : item.classification === "REFERENCE" || item.changeType === "REFERENCE"
              ? "REFERENCE"
              : "SEMANTIC",
            pr: realPrNumber
              ? {
                  number: realPrNumber,
                  title: item.prTitle
                    || (item.sourceCommit ? `Pull Request #${realPrNumber} (${item.sourceCommit.substring(0, 7)})` : `Pull Request #${realPrNumber}`),
                  branch: item.prBranch || "—",
                  author: item.prAuthor || "GitHub",
                  mergedAt: item.createdAt ? new Date(item.createdAt).toLocaleDateString("vi-VN") : "—",
                }
              : null,
            daysStale: realDaysStale,
            affectedFiles: realFilePath ? [realFilePath] : [],
            severity: (item.severity?.toLowerCase() as SeverityType) || "medium",
            status: (item.status as any) || "OPEN",
            driftReason: item.details || `Phát hiện sai lệch trong ${realMethod || realFilePath || "mã nguồn liên kết"}.`,
            aiSuggestion: aiSuggestionText,
            codeDiff: {
              fileName: realFilePath || "Chưa gắn file mã nguồn",
              oldCode,
              newCode,
            },
            docDiff: {
              sectionTitle: realMethod
                ? `Thực thể liên quan: ${realMethod}`
                : item.documentTitle || "Nội dung tài liệu hiện tại",
              outdatedContent: currentDocContent || "(Tài liệu hiện chưa có nội dung phiên bản trong cơ sở dữ liệu)",
              suggestedContent: draftDocContent
                || (currentDocContent
                  ? `${currentDocContent}\n\n---\n> **Chưa có bản đề xuất AI cho commit này** — Bấm "Sinh đề xuất AI từ Git Diff" để AI đọc code diff và viết lại nội dung cần bổ sung.`
                  : aiSuggestionText),
            },
            draftVersionId: item.draftVersionId || undefined,
            hasDraftSuggestion: Boolean(draftDocContent),
          };
        });
        setAlerts(mapped);
        if (targetAlertId) {
          const found = mapped.find((a) => a.id === targetAlertId);
          setSelectedAlertId(found ? found.id : mapped[0].id);
        } else {
          setSelectedAlertId(mapped[0].id);
        }
      } else {
        // KHÔNG DÙNG MOCK DATA: Khi DB chưa có cảnh báo thì hiển thị 0 cảnh báo thật
        setAlerts([]);
        setSelectedAlertId(null);
      }

      setSuccessToast({
        show: true,
        title: "Quét hoàn tất!",
        message: realAlerts.length > 0
          ? `Đã nạp ${realAlerts.length} cảnh báo sai lệch từ cơ sở dữ liệu.`
          : isUnconfigured
          ? "Kho lưu trữ này chưa có mã nguồn hoặc chưa kết nối tài liệu qua MCP."
          : "Cơ sở dữ liệu đang sạch: Không có cảnh báo sai lệch nào tồn đọng.",
      });
      setTimeout(() => {
        setSuccessToast((prev) => ({ ...prev, show: false }));
      }, 4000);
    } catch (err) {
      console.warn("Scan failed", err);
      setAlerts([]);
      setSelectedAlertId(null);
    } finally {
      setIsScanning(false);
      setHasLoaded(true);
    }
  }, [selectedRepoId, targetAlertId]);

  useEffect(() => {
    handleScan(selectedRepoId);
  }, [selectedRepoId, handleScan]);

  useEffect(() => {
    if (targetAlertId && alerts.length > 0) {
      const found = alerts.find((a) => a.id === targetAlertId);
      if (found) {
        setSelectedAlertId(found.id);
      }
    }
  }, [targetAlertId, alerts]);

  // Mở Modal Phân tích sai lệch thủ công và nạp danh sách Repo / PR / Tài liệu thật từ CSDL
  const openManualAnalyzeModal = async () => {
    setShowManualModal(true);
    try {
      const [reposRes, docsRes] = await Promise.all([
        apiClient.get<any[]>("/api/repos").catch(() => ({ data: [] })),
        apiClient.get<any[]>("/api/documents").catch(() => ({ data: [] })),
      ]);
      const rList = Array.isArray(reposRes.data) ? reposRes.data : [];
      const dList = Array.isArray(docsRes.data) ? docsRes.data : [];
      setReposList(rList);
      setDocsList(dList);

      if (rList.length > 0 && !manualRepoId) {
        const firstRepoId = String(rList[0].repositoryId || rList[0].id);
        setManualRepoId(firstRepoId);
        await handleRepoSelectForManual(firstRepoId);
      }
      if (dList.length > 0 && !selectedDocId) {
        setSelectedDocId(String(dList[0].docId || dList[0].id));
      }
    } catch (e) {
      console.warn("Không thể tải danh sách repo/tài liệu cho phân tích thủ công:", e);
    }
  };

  const handleRepoSelectForManual = async (repoIdStr: string) => {
    setManualRepoId(repoIdStr);
    if (!repoIdStr) {
      setPrsList([]);
      setSelectedPrNumber("");
      return;
    }
    try {
      const prsRes = await apiClient.get<any[]>(`/api/repos/${repoIdStr}/pulls`).catch(() => ({ data: [] }));
      const pList = Array.isArray(prsRes.data) ? prsRes.data : [];
      setPrsList(pList);
      if (pList.length > 0) {
        setSelectedPrNumber(String(pList[0].prNumber));
      } else {
        setSelectedPrNumber("");
      }
    } catch {
      setPrsList([]);
    }
  };

  const handleTriggerManualAnalysis = async () => {
    if (manualMode === "PULL_REQUEST" && (!manualRepoId || !selectedPrNumber)) {
      alert("Vui lòng chọn Kho lưu trữ và nhập/chọn số hiệu Pull Request cần phân tích!");
      return;
    }
    if (manualMode === "DOCUMENT" && !selectedDocId) {
      alert("Vui lòng chọn Tài liệu cụ thể cần phân tích sai lệch!");
      return;
    }

    setIsAnalyzingManual(true);
    try {
      const payload =
        manualMode === "PULL_REQUEST"
          ? {
              mode: "PULL_REQUEST",
              repositoryId: Number(manualRepoId),
              prNumber: Number(selectedPrNumber),
            }
          : {
              mode: "DOCUMENT",
              documentId: Number(selectedDocId),
            };

      const res = await apiClient.post<any>("/api/drift-alerts/manual-analyze", payload);
      setShowManualModal(false);
      await handleScan(selectedRepoId);

      const firstCreatedId = res.data?.alerts?.[0]?.alertId;
      if (firstCreatedId) {
        setSelectedAlertId(Number(firstCreatedId));
      }

      setSuccessToast({
        show: true,
        title: "Phân tích sai lệch thủ công hoàn tất!",
        message:
          res.data?.message ||
          `Đã thực hiện đối chiếu mã nguồn và lưu vết ${res.data?.totalDriftsDetected || 0} cảnh báo vào lịch sử phân tích.`,
      });
      setTimeout(() => {
        setSuccessToast((prev) => ({ ...prev, show: false }));
      }, 5000);
    } catch (err: any) {
      alert("Phân tích sai lệch thủ công thất bại: " + (err.response?.data?.message || err.message || "Lỗi hệ thống"));
    } finally {
      setIsAnalyzingManual(false);
    }
  };

  // Hành động 1: Chấp nhận đề xuất (Tạo bản nháp mới nếu chưa có & giải quyết cảnh báo + đồng bộ tài liệu liên kết)
  const handleAcceptFix = async (alertItem: DriftAlertItem) => {
    setAcceptingId(alertItem.id);
    try {
      let finalVersionId = alertItem.draftVersionId || alertItem.documentId || 1;
      if (!alertItem.draftVersionId) {
        const draftRes = await apiClient.post(`/api/drift-alerts/${alertItem.id}/auto-draft`);
        finalVersionId = draftRes?.data?.versionId || finalVersionId;
      }

      let syncMessage = "";
      let externalSynced = false;
      let missingWriteConfig = false;

      if (canAcceptDraftDirectly) {
        const acceptRes = await apiClient.post(`/api/drift-alerts/${alertItem.id}/accept-draft`);
        finalVersionId = acceptRes?.data?.versionId || finalVersionId;
        externalSynced = Boolean(acceptRes?.data?.externalSynced);
        missingWriteConfig = acceptRes?.data?.externalSyncStatus === "MISSING_WRITE_CONFIG";
        syncMessage = acceptRes?.data?.externalSyncMessage || "";
      } else {
        await apiClient.patch(`/api/drift-alerts/${alertItem.id}`, {
          action: "RESOLVE",
          comment: "Developer đã tạo bản nháp từ đề xuất AI và đẩy vào hàng đợi duyệt",
        });
      }

      setAlerts((prev) =>
        prev.map((a) =>
          a.id === alertItem.id
            ? {
                ...a,
                status: "RESOLVED",
                draftVersionId: finalVersionId,
              }
            : a
        )
      );

      setSuccessToast({
        show: true,
        title: externalSynced
          ? "Đã chấp nhận & Đồng bộ lên tài liệu gốc!"
          : canAcceptDraftDirectly
          ? "Đã chấp nhận đề xuất & Tạo bản nháp mới!"
          : "Đã tạo bản nháp mới & Đẩy vào hàng đợi duyệt!",
        message:
          syncMessage ||
          `Đã áp dụng nội dung AI đề xuất cho "${alertItem.docTitle}". Cảnh báo #${alertItem.id} đã được đánh dấu RESOLVED.`,
        showIntegrationLink: missingWriteConfig,
      });

      setTimeout(() => {
        setSuccessToast((prev) => ({ ...prev, show: false }));
      }, 7000);
    } catch (err: any) {
      console.error("Lỗi khi giải quyết cảnh báo:", err);
      alert("Không thể tạo bản nháp / giải quyết cảnh báo: " + (err.response?.data?.message || err.message || "Lỗi hệ thống"));
    } finally {
      setAcceptingId(null);
    }
  };

  // Duyệt hết tất cả cảnh báo đang mở theo bộ lọc hiện tại & đồng bộ ra tài liệu gốc
  const handleBatchApprove = async () => {
    if (actionableAlerts.length === 0 || isBatchApproving) return;
    setIsBatchApproving(true);
    try {
      const res = await apiClient.post("/api/drift-alerts/batch-approve", {
        repositoryId: selectedRepoId !== "all" ? Number(selectedRepoId) : null,
        alertIds: actionableAlerts.map((a) => a.id),
      });
      const data = res.data || {};
      await handleScan(selectedRepoId);

      setSuccessToast({
        show: true,
        title: data.directAccepted
          ? `Đã duyệt ${data.processedCount || 0}/${data.total || actionableAlerts.length} cảnh báo`
          : `Đã tạo bản nháp hàng loạt cho ${data.processedCount || 0} cảnh báo`,
        message:
          data.message ||
          "Đã xử lý hàng loạt tất cả cảnh báo đang chờ.",
        showIntegrationLink: Number(data.missingConfigCount || 0) > 0,
      });

      setTimeout(() => {
        setSuccessToast((prev) => ({ ...prev, show: false }));
      }, 8000);
    } catch (err: any) {
      alert("Không thể duyệt hàng loạt: " + (err.response?.data?.message || err.message || "Lỗi hệ thống"));
    } finally {
      setIsBatchApproving(false);
    }
  };

  // Hành động 2: Chỉnh sửa (Mở trực tiếp sang trang Trình soạn thảo Editor kèm nội dung tài liệu & đề xuất)
  const handleEdit = async (alertItem: DriftAlertItem) => {
    let targetDocId = alertItem.documentId;
    if (!targetDocId && alertItem.repositoryId) {
      try {
        const canon = await documentService.getCanonicalDocumentByRepo(alertItem.repositoryId);
        if (canon.linked && canon.document?.docId) {
          targetDocId = canon.document.docId;
        }
      } catch {
        // ignore
      }
    }
    if (!targetDocId) {
      router.push("/workspace");
      return;
    }
    router.push(`/workspace?docId=${targetDocId}&fromAlert=${alertItem.id}`);
  };

  const isAlertActionable = (status?: string) => {
    const s = (status || "").toUpperCase();
    return s === "OPEN" || s === "PENDING";
  };

  // Hành động 3: Bỏ qua (Đánh dấu trạng thái IGNORED)
  const handleIgnore = async (alertItem: DriftAlertItem) => {
    if (!isAlertActionable(alertItem.status)) {
      return;
    }
    setIgnoringId(alertItem.id);
    try {
      await apiClient.patch(`/api/drift-alerts/${alertItem.id}`, {
        action: "IGNORE",
        comment: "Người dùng chọn bỏ qua cảnh báo này từ Trung tâm Cảnh báo",
      });

      setAlerts((prev) =>
        prev.map((a) => (a.id === alertItem.id ? { ...a, status: "IGNORED" } : a))
      );

      setSuccessToast({
        show: true,
        title: "Đã bỏ qua cảnh báo",
        message: `Cảnh báo cho "${alertItem.docTitle}" đã được chuyển sang trạng thái IGNORED.`,
      });

      setTimeout(() => {
        setSuccessToast((prev) => ({ ...prev, show: false }));
      }, 4000);
    } catch (err: any) {
      alert("Không thể bỏ qua cảnh báo: " + (err.response?.data?.message || err.message || "Lỗi hệ thống"));
    } finally {
      setIgnoringId(null);
    }
  };

  const copyCode = (code: string, side: "old" | "new") => {
    navigator.clipboard.writeText(code);
    setCopiedCodeSide(side);
    setTimeout(() => setCopiedCodeSide(null), 2000);
  };

  return (
    <AppShell>
      <div
        style={{
          maxWidth: 1400,
          width: "100%",
          minWidth: 0,
          margin: "0 auto",
          minHeight: "calc(100vh - 116px)",
          display: "flex",
          flexDirection: "column",
        }}
      >
        {/* Header trang chuẩn màu sáng Emerald Green */}
        <div
          style={{
            display: "flex",
            justifyContent: "space-between",
            alignItems: "flex-start",
            marginBottom: 16,
            flexWrap: "wrap",
            gap: 16,
            flexShrink: 0,
          }}
        >
          <div>
            <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
              <div
                style={{
                  width: 36,
                  height: 36,
                  borderRadius: 10,
                  background: "#eaf6ef",
                  display: "grid",
                  placeItems: "center",
                  color: "#087f5b",
                  border: "1px solid #b8dec5",
                }}
              >
                <AlertTriangle size={20} />
              </div>
              <div>
                <h1
                  style={{
                    fontSize: 22,
                    fontWeight: 700,
                    color: "#0f172a",
                    margin: 0,
                    lineHeight: 1.2,
                  }}
                >
                  Cảnh báo sai lệch tài liệu
                </h1>
              </div>
            </div>
          </div>

          <div style={{ display: "flex", alignItems: "center", gap: 10, flexWrap: "wrap" }}>
            <div style={{ display: "flex", alignItems: "center", gap: 6 }}>
              <span style={{ fontSize: 12, fontWeight: 600, color: "#475569" }}>
                Kho lưu trữ:
              </span>
              <select
                value={selectedRepoId}
                onChange={(e) => setSelectedRepoId(e.target.value)}
                style={{
                  fontSize: 12,
                  fontWeight: 600,
                  padding: "6px 12px",
                  borderRadius: 8,
                  border: "1px solid #cbd5e1",
                  background: "#ffffff",
                  color: "#0f172a",
                  cursor: "pointer",
                  maxWidth: 240,
                }}
              >
                <option value="all">📁 Tất cả kho (Toàn hệ thống)</option>
                {repositories.map((repo) => (
                  <option key={repo.repositoryId} value={String(repo.repositoryId)}>
                    {repo.repoFullName || repo.repoName}
                  </option>
                ))}
              </select>
            </div>

            <button
              type="button"
              onClick={openManualAnalyzeModal}
              className="ld-btn ld-btn-sm"
              style={{
                gap: 6,
                fontSize: 13,
                fontWeight: 600,
                background: "#0284c7",
                color: "#ffffff",
                border: "1px solid #0369a1",
                boxShadow: "0 2px 6px rgba(2, 132, 199, 0.25)",
                cursor: "pointer",
              }}
            >
              <Zap size={14} />
              Phân tích thủ công (PR / Tài liệu)
            </button>
            <button
              type="button"
              onClick={() => handleScan(selectedRepoId)}
              disabled={isScanning}
              className="ld-btn ld-btn-secondary ld-btn-sm"
              style={{
                gap: 6,
                fontSize: 13,
                background: "#ffffff",
                border: "1px solid #e2e8f0",
                cursor: isScanning ? "not-allowed" : "pointer",
                opacity: isScanning ? 0.8 : 1,
              }}
            >
              <RefreshCw
                size={14}
                className={isScanning ? "animate-spin" : ""}
                style={{
                  animation: isScanning ? "spin 0.8s linear infinite" : undefined,
                }}
              />
              {isScanning ? "Đang quét..." : "Quét lại"}
            </button>
            {actionableAlerts.length > 0 && (
              <button
                type="button"
                onClick={handleBatchApprove}
                disabled={isBatchApproving}
                className="ld-btn ld-btn-primary ld-btn-sm"
                style={{
                  gap: 6,
                  fontSize: 13,
                  fontWeight: 600,
                  background: "#0f766e",
                  color: "#ffffff",
                  border: "1px solid #0d9488",
                  cursor: isBatchApproving ? "not-allowed" : "pointer",
                  opacity: isBatchApproving ? 0.75 : 1,
                }}
              >
                {isBatchApproving ? (
                  <RefreshCw size={14} className="animate-spin" style={{ animation: "spin 0.8s linear infinite" }} />
                ) : (
                  <CheckCircle2 size={14} />
                )}
                {isBatchApproving ? "Đang duyệt hết..." : `Duyệt hết (${actionableAlerts.length})`}
              </button>
            )}
            <a
              href="/tai-lieu-cua-toi"
              className="ld-btn ld-btn-primary ld-btn-sm"
              style={{
                gap: 6,
                fontSize: 13,
                background: "#087f5b",
                color: "#ffffff",
                boxShadow: "0 2px 6px rgba(8, 127, 91, 0.2)",
              }}
            >
              <FileCheck size={14} />
              Kho tài liệu ({alerts.length})
            </a>
          </div>
        </div>

        {/* Thông báo Toast thành công */}
        {successToast.show && (
          <div
            style={{
              marginBottom: 14,
              flexShrink: 0,
              padding: "12px 16px",
              borderRadius: 8,
              background: "#ecfdf5",
              border: "1px solid #a7f3d0",
              color: "#065f46",
              display: "flex",
              alignItems: "center",
              justifyContent: "space-between",
              boxShadow: "0 4px 12px rgba(4, 120, 87, 0.08)",
              animation: "fadeIn 0.2s ease-out",
            }}
          >
            <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
              <CheckCircle2 size={18} style={{ color: "#059669", flexShrink: 0 }} />
              <div>
                <strong style={{ fontSize: 13, display: "block" }}>{successToast.title}</strong>
                <span style={{ fontSize: 12, color: "#047857" }}>{successToast.message}</span>
                {successToast.showIntegrationLink && (
                  <a
                    href="/cai-dat?tab=integrations"
                    style={{
                      display: "inline-block",
                      marginLeft: 8,
                      fontSize: 12,
                      fontWeight: 700,
                      color: "#0f766e",
                      textDecoration: "underline",
                    }}
                  >
                    Cài đặt quyền ghi →
                  </a>
                )}
              </div>
            </div>
            <button
              type="button"
              onClick={() => setSuccessToast((prev) => ({ ...prev, show: false }))}
              style={{
                background: "none",
                border: "none",
                color: "#059669",
                cursor: "pointer",
                fontWeight: 600,
                fontSize: 12,
              }}
            >
              ✕
            </button>
          </div>
        )}

        {/* Thanh lọc theo Mức độ nghiêm trọng, Dạng sai lệch & Tìm kiếm */}
        <div
          className="ld-card"
          style={{
            padding: "14px 18px",
            marginBottom: 16,
            flexShrink: 0,
            display: "flex",
            flexDirection: "column",
            gap: 12,
            background: "#ffffff",
            border: "1px solid #e4eae6",
            borderRadius: 10,
          }}
        >
          {/* Tầng 1: Bộ lọc Mức độ nghiêm trọng & Ô tìm kiếm */}
          <div
            style={{
              display: "flex",
              justifyContent: "space-between",
              alignItems: "center",
              flexWrap: "wrap",
              gap: 12,
            }}
          >
            <div style={{ display: "flex", gap: 6, flexWrap: "wrap", alignItems: "center" }}>
              <span style={{ fontSize: 12, fontWeight: 700, color: "#475569", marginRight: 4, display: "flex", alignItems: "center", gap: 4 }}>
                <Filter size={13} style={{ color: "#087f5b" }} /> Mức độ:
              </span>
              <button
                type="button"
                onClick={() => setSeverityFilter("all")}
                style={{
                  padding: "5px 12px",
                  borderRadius: 20,
                  fontSize: 12,
                  fontWeight: 600,
                  cursor: "pointer",
                  border: severityFilter === "all" ? "1.5px solid #087f5b" : "1px solid #e2e8f0",
                  background: "transparent",
                  color: severityFilter === "all" ? "#07543f" : "#475569",
                  transition: "all 0.15s ease",
                }}
              >
                Tất cả ({counts.all})
              </button>

              <button
                type="button"
                onClick={() => setSeverityFilter("critical")}
                style={{
                  padding: "5px 12px",
                  borderRadius: 20,
                  fontSize: 12,
                  fontWeight: 600,
                  cursor: "pointer",
                  border: severityFilter === "critical" ? "1.5px solid #b91c1c" : "1px solid #e2e8f0",
                  background: "transparent",
                  color: severityFilter === "critical" ? "#b91c1c" : "#475569",
                  transition: "all 0.15s ease",
                }}
              >
                Nghiêm trọng ({counts.critical})
              </button>

              <button
                type="button"
                onClick={() => setSeverityFilter("high")}
                style={{
                  padding: "5px 12px",
                  borderRadius: 20,
                  fontSize: 12,
                  fontWeight: 600,
                  cursor: "pointer",
                  border: severityFilter === "high" ? "1.5px solid #b45309" : "1px solid #e2e8f0",
                  background: "transparent",
                  color: severityFilter === "high" ? "#b45309" : "#475569",
                  transition: "all 0.15s ease",
                }}
              >
                Cao ({counts.high})
              </button>

              <button
                type="button"
                onClick={() => setSeverityFilter("medium")}
                style={{
                  padding: "5px 12px",
                  borderRadius: 20,
                  fontSize: 12,
                  fontWeight: 600,
                  cursor: "pointer",
                  border: severityFilter === "medium" ? "1.5px solid #087f5b" : "1px solid #e2e8f0",
                  background: "transparent",
                  color: severityFilter === "medium" ? "#047857" : "#475569",
                  transition: "all 0.15s ease",
                }}
              >
                Trung bình ({counts.medium})
              </button>

              <button
                type="button"
                onClick={() => setSeverityFilter("low")}
                style={{
                  padding: "5px 12px",
                  borderRadius: 20,
                  fontSize: 12,
                  fontWeight: 600,
                  cursor: "pointer",
                  border: severityFilter === "low" ? "1.5px solid #166534" : "1px solid #e2e8f0",
                  background: "transparent",
                  color: severityFilter === "low" ? "#166534" : "#475569",
                  transition: "all 0.15s ease",
                }}
              >
                Thấp ({counts.low})
              </button>
            </div>

            {/* Ô tìm kiếm nhanh */}
            <div style={{ position: "relative", minWidth: 260 }}>
              <Search
                size={14}
                style={{
                  position: "absolute",
                  left: 10,
                  top: "50%",
                  transform: "translateY(-50%)",
                  color: "#94a3b8",
                }}
              />
              <input
                type="text"
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                placeholder="Tìm theo tài liệu, repo, file..."
                style={{
                  width: "100%",
                  padding: "7px 10px 7px 32px",
                  fontSize: 12,
                  borderRadius: 6,
                  border: "1px solid #e2e8f0",
                  background: "#ffffff",
                  color: "#0f172a",
                  outline: "none",
                }}
              />
            </div>
          </div>

          {/* Tầng 2: Bộ lọc Dạng sai lệch (SIGNATURE / SEMANTIC / REFERENCE) */}
          <div
            style={{
              display: "flex",
              alignItems: "center",
              gap: 8,
              flexWrap: "wrap",
              paddingTop: 8,
              borderTop: "1px dashed #e2e8f0",
            }}
          >
            <span style={{ fontSize: 12, fontWeight: 700, color: "#475569", marginRight: 4, display: "flex", alignItems: "center", gap: 4 }}>
              <Layers size={13} style={{ color: "#0284c7" }} /> Dạng sai lệch:
            </span>

            <button
              type="button"
              onClick={() => setClassificationFilter("all")}
              style={{
                padding: "4px 10px",
                borderRadius: 6,
                fontSize: 11,
                fontWeight: 600,
                cursor: "pointer",
                border: classificationFilter === "all" ? "1.5px solid #087f5b" : "1px solid #e2e8f0",
                background: "transparent",
                color: classificationFilter === "all" ? "#07543f" : "#475569",
                transition: "all 0.15s ease",
              }}
            >
              Tất cả dạng ({alerts.length})
            </button>

            <button
              type="button"
              onClick={() => setClassificationFilter("SIGNATURE")}
              style={{
                padding: "4px 10px",
                borderRadius: 6,
                fontSize: 11,
                fontWeight: 600,
                cursor: "pointer",
                border: classificationFilter === "SIGNATURE" ? "1.5px solid #0284c7" : "1px solid #e2e8f0",
                background: "transparent",
                color: classificationFilter === "SIGNATURE" ? "#0284c7" : "#475569",
                transition: "all 0.15s ease",
              }}
            >
              Chữ ký hàm ({counts.signature})
            </button>

            <button
              type="button"
              onClick={() => setClassificationFilter("SEMANTIC")}
              style={{
                padding: "4px 10px",
                borderRadius: 6,
                fontSize: 11,
                fontWeight: 600,
                cursor: "pointer",
                border: classificationFilter === "SEMANTIC" ? "1.5px solid #7c3aed" : "1px solid #e2e8f0",
                background: "transparent",
                color: classificationFilter === "SEMANTIC" ? "#7c3aed" : "#475569",
                transition: "all 0.15s ease",
              }}
            >
              Ngữ nghĩa logic ({counts.semantic})
            </button>

            <button
              type="button"
              onClick={() => setClassificationFilter("REFERENCE")}
              style={{
                padding: "4px 10px",
                borderRadius: 6,
                fontSize: 11,
                fontWeight: 600,
                cursor: "pointer",
                border: classificationFilter === "REFERENCE" ? "1.5px solid #b45309" : "1px solid #e2e8f0",
                background: "transparent",
                color: classificationFilter === "REFERENCE" ? "#b45309" : "#475569",
                transition: "all 0.15s ease",
              }}
            >
              Tham chiếu cấu trúc ({counts.reference})
            </button>
          </div>

          {/* Tầng 3: Bộ lọc Lịch sử & Trạng thái giải quyết (OPEN / RESOLVED / IGNORED) */}
          <div
            style={{
              display: "flex",
              alignItems: "center",
              gap: 8,
              flexWrap: "wrap",
              paddingTop: 8,
              borderTop: "1px dashed #e2e8f0",
            }}
          >
            <span style={{ fontSize: 12, fontWeight: 700, color: "#475569", marginRight: 4, display: "flex", alignItems: "center", gap: 4 }}>
              <Clock size={13} style={{ color: "#087f5b" }} /> Lịch sử & Trạng thái giải quyết:
            </span>

            <button
              type="button"
              onClick={() => setStatusFilter("all")}
              style={{
                padding: "4px 10px",
                borderRadius: 6,
                fontSize: 11,
                fontWeight: 600,
                cursor: "pointer",
                border: statusFilter === "all" ? "1.5px solid #087f5b" : "1px solid #e2e8f0",
                background: "transparent",
                color: statusFilter === "all" ? "#07543f" : "#475569",
                transition: "all 0.15s ease",
              }}
            >
              Tất cả lịch sử ({counts.all})
            </button>

            <button
              type="button"
              onClick={() => setStatusFilter("OPEN")}
              style={{
                padding: "4px 10px",
                borderRadius: 6,
                fontSize: 11,
                fontWeight: 600,
                cursor: "pointer",
                border: statusFilter === "OPEN" ? "1.5px solid #b45309" : "1px solid #e2e8f0",
                background: "transparent",
                color: statusFilter === "OPEN" ? "#b45309" : "#475569",
                transition: "all 0.15s ease",
              }}
            >
              Đang chờ xử lý ({counts.open})
            </button>

            <button
              type="button"
              onClick={() => setStatusFilter("RESOLVED")}
              style={{
                padding: "4px 10px",
                borderRadius: 6,
                fontSize: 11,
                fontWeight: 600,
                cursor: "pointer",
                border: statusFilter === "RESOLVED" ? "1.5px solid #087f5b" : "1px solid #e2e8f0",
                background: "transparent",
                color: statusFilter === "RESOLVED" ? "#087f5b" : "#475569",
                transition: "all 0.15s ease",
              }}
            >
              Đã chấp nhận / Giải quyết ({counts.resolved})
            </button>

            <button
              type="button"
              onClick={() => setStatusFilter("IGNORED")}
              style={{
                padding: "4px 10px",
                borderRadius: 6,
                fontSize: 11,
                fontWeight: 600,
                cursor: "pointer",
                border: statusFilter === "IGNORED" ? "1.5px solid #64748b" : "1px solid #e2e8f0",
                background: "transparent",
                color: statusFilter === "IGNORED" ? "#475569" : "#64748b",
                transition: "all 0.15s ease",
              }}
            >
              Đã bỏ qua ({counts.ignored})
            </button>
          </div>
        </div>

        {/* MODAL KÍCH HOẠT THỦ CÔNG PHÂN TÍCH SAI LỆCH THEO PR HOẶC TÀI LIỆU CỤ THỂ */}
        {showManualModal && (
          <div
            style={{
              position: "fixed",
              inset: 0,
              background: "rgba(15, 23, 42, 0.55)",
              display: "flex",
              alignItems: "center",
              justifyContent: "center",
              zIndex: 1000,
              padding: 16,
            }}
          >
            <div
              className="ld-card"
              style={{
                width: "100%",
                maxWidth: 540,
                background: "#ffffff",
                borderRadius: 14,
                padding: 24,
                boxShadow: "0 20px 45px rgba(15, 23, 42, 0.2)",
                border: "1px solid #e2e8f0",
              }}
            >
              <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 16 }}>
                <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                  <div
                    style={{
                      width: 36,
                      height: 36,
                      borderRadius: 10,
                      background: "#e0f2fe",
                      color: "#0284c7",
                      display: "grid",
                      placeItems: "center",
                    }}
                  >
                    <Zap size={18} />
                  </div>
                  <div>
                    <h3 style={{ margin: 0, fontSize: 16, fontWeight: 700, color: "#0f172a" }}>
                      Kích hoạt Phân tích Sai lệch Thủ công
                    </h3>
                    <p style={{ margin: "2px 0 0", fontSize: 12, color: "#64748b" }}>
                      Chủ động đối chiếu AST & ngữ nghĩa ngay lập tức không cần chờ Webhook
                    </p>
                  </div>
                </div>
                <button
                  type="button"
                  onClick={() => setShowManualModal(false)}
                  style={{
                    background: "none",
                    border: "none",
                    fontSize: 18,
                    color: "#64748b",
                    cursor: "pointer",
                  }}
                >
                  ✕
                </button>
              </div>

              {/* Chuyển đổi 2 chế độ: Theo Pull Request hoặc Theo Tài liệu cụ thể */}
              <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 8, marginBottom: 18 }}>
                <button
                  type="button"
                  onClick={() => setManualMode("PULL_REQUEST")}
                  style={{
                    padding: "10px 12px",
                    borderRadius: 8,
                    fontSize: 13,
                    fontWeight: 600,
                    cursor: "pointer",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "center",
                    gap: 6,
                    border: manualMode === "PULL_REQUEST" ? "1.5px solid #0284c7" : "1px solid #e2e8f0",
                    background: manualMode === "PULL_REQUEST" ? "#f0f9ff" : "#ffffff",
                    color: manualMode === "PULL_REQUEST" ? "#0369a1" : "#475569",
                  }}
                >
                  <GitPullRequest size={15} /> Theo Pull Request
                </button>
                <button
                  type="button"
                  onClick={() => setManualMode("DOCUMENT")}
                  style={{
                    padding: "10px 12px",
                    borderRadius: 8,
                    fontSize: 13,
                    fontWeight: 600,
                    cursor: "pointer",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "center",
                    gap: 6,
                    border: manualMode === "DOCUMENT" ? "1.5px solid #087f5b" : "1px solid #e2e8f0",
                    background: manualMode === "DOCUMENT" ? "#ecfdf5" : "#ffffff",
                    color: manualMode === "DOCUMENT" ? "#065f46" : "#475569",
                  }}
                >
                  <FileText size={15} /> Theo Tài liệu cụ thể
                </button>
              </div>

              {manualMode === "PULL_REQUEST" ? (
                <div style={{ display: "flex", flexDirection: "column", gap: 14 }}>
                  <div>
                    <label style={{ display: "block", fontSize: 12, fontWeight: 600, color: "#334155", marginBottom: 6 }}>
                      1. Chọn Kho lưu trữ
                    </label>
                    <select
                      className="ld-input"
                      value={manualRepoId}
                      onChange={(e) => handleRepoSelectForManual(e.target.value)}
                      style={{ width: "100%", fontSize: 13, padding: "8px 10px" }}
                    >
                      <option value="">-- Chọn Repository --</option>
                      {reposList.map((r) => {
                        const rId = r.repositoryId || r.id;
                        return (
                          <option key={rId} value={String(rId)}>
                            {r.repoFullName || r.repoName || `Repo #${rId}`}
                          </option>
                        );
                      })}
                    </select>
                  </div>

                  <div>
                    <label style={{ display: "block", fontSize: 12, fontWeight: 600, color: "#334155", marginBottom: 6 }}>
                      2. Chọn Pull Request hoặc nhập số hiệu PR
                    </label>
                    {prsList.length > 0 ? (
                      <select
                        className="ld-input"
                        value={selectedPrNumber}
                        onChange={(e) => setSelectedPrNumber(e.target.value)}
                        style={{ width: "100%", fontSize: 13, padding: "8px 10px", marginBottom: 8 }}
                      >
                        {prsList.map((pr) => (
                          <option key={pr.prNumber} value={String(pr.prNumber)}>
                            PR #{pr.prNumber} — {pr.title} ({pr.state})
                          </option>
                        ))}
                      </select>
                    ) : null}
                    <input
                      type="number"
                      className="ld-input"
                      placeholder="Hoặc nhập trực tiếp số hiệu PR (VD: 212)..."
                      value={selectedPrNumber}
                      onChange={(e) => setSelectedPrNumber(e.target.value)}
                      style={{ width: "100%", fontSize: 13, padding: "8px 10px" }}
                    />
                  </div>
                </div>
              ) : (
                <div style={{ display: "flex", flexDirection: "column", gap: 14 }}>
                  <div>
                    <label style={{ display: "block", fontSize: 12, fontWeight: 600, color: "#334155", marginBottom: 6 }}>
                      Chọn Tài liệu kỹ thuật cần đối chiếu với mã nguồn mới nhất
                    </label>
                    <select
                      className="ld-input"
                      value={selectedDocId}
                      onChange={(e) => setSelectedDocId(e.target.value)}
                      style={{ width: "100%", fontSize: 13, padding: "8px 10px" }}
                    >
                      <option value="">-- Chọn Tài liệu trong hệ thống --</option>
                      {docsList.map((doc) => {
                        const dId = doc.docId || doc.id;
                        return (
                          <option key={dId} value={String(dId)}>
                            #{dId} — {doc.title} ({doc.targetPath || "docs"})
                          </option>
                        );
                      })}
                    </select>
                  </div>
                </div>
              )}

              <div style={{ display: "flex", justifyContent: "flex-end", gap: 10, marginTop: 22 }}>
                <button
                  type="button"
                  onClick={() => setShowManualModal(false)}
                  className="ld-btn ld-btn-secondary ld-btn-sm"
                  style={{ fontSize: 13 }}
                >
                  Hủy
                </button>
                <button
                  type="button"
                  onClick={handleTriggerManualAnalysis}
                  disabled={isAnalyzingManual}
                  className="ld-btn ld-btn-primary ld-btn-sm"
                  style={{
                    gap: 6,
                    fontSize: 13,
                    background: "#087f5b",
                    color: "#ffffff",
                    padding: "8px 18px",
                  }}
                >
                  <Zap size={14} className={isAnalyzingManual ? "animate-spin" : ""} />
                  {isAnalyzingManual ? "Đang đối chiếu AST & AI..." : "Chạy Phân tích Ngay"}
                </button>
              </div>
            </div>
          </div>
        )}

        {/* KHUNG BỐ CỤC: NẾU CSDL CHƯA CÓ CẢNH BÁO NÀO THÌ HIỆN EMPTY STATE THỰC TẾ, NẾU CÓ THÌ HIỆN 2 CỘT */}
        {alerts.length === 0 ? (
          isRepoNotConfigured ? (
            <div
              className="ld-card"
              style={{
                padding: "60px 24px",
                textAlign: "center",
                background: "#ffffff",
                border: "1px dashed #fcd34d",
                borderRadius: 12,
                display: "flex",
                flexDirection: "column",
                alignItems: "center",
                justifyContent: "center",
                gap: 16,
                flex: 1,
                boxShadow: "0 2px 10px rgba(0,0,0,0.02)",
              }}
            >
              <div
                style={{
                  width: 64,
                  height: 64,
                  borderRadius: "50%",
                  background: "#fef3c7",
                  color: "#d97706",
                  display: "grid",
                  placeItems: "center",
                  border: "1px solid #fde68a",
                }}
              >
                <FolderGit2 size={36} />
              </div>
              <div>
                <h2 style={{ fontSize: 18, fontWeight: 700, color: "#0f172a", margin: "0 0 6px" }}>
                  Kho lưu trữ chưa có dữ liệu mã nguồn hoặc tài liệu
                </h2>
                <p style={{ fontSize: 13, color: "#64748b", margin: 0, maxWidth: 520, lineHeight: 1.6 }}>
                  Kho lưu trữ này chưa tải lên mã nguồn hoặc chưa kết nối tài liệu qua MCP. Vui lòng tải lên tài liệu/mã nguồn hoặc kết nối MCP để hệ thống bắt đầu quét và phát hiện sai lệch.
                </p>
              </div>
              <div style={{ display: "flex", gap: 12, marginTop: 8 }}>
                <button
                  type="button"
                  onClick={() => router.push("/tai-lieu-cua-toi")}
                  className="ld-btn ld-btn-primary ld-btn-sm"
                  style={{ gap: 6, background: "#087f5b", color: "#ffffff", padding: "8px 18px", fontSize: 13, cursor: "pointer" }}
                >
                  Tải lên tài liệu
                </button>
                <button
                  type="button"
                  onClick={() => router.push("/tai-lieu-cua-toi?tab=mcp")}
                  className="ld-btn ld-btn-secondary ld-btn-sm"
                  style={{ gap: 6, background: "#ffffff", border: "1px solid #cbd5e1", padding: "8px 18px", fontSize: 13, cursor: "pointer" }}
                >
                  Kết nối MCP
                </button>
              </div>
            </div>
          ) : (
            <div
              className="ld-card"
              style={{
                padding: "60px 24px",
                textAlign: "center",
                background: "#ffffff",
                border: "1px solid #e2e8f0",
                borderRadius: 12,
                display: "flex",
                flexDirection: "column",
                alignItems: "center",
                justifyContent: "center",
                gap: 16,
                flex: 1,
                boxShadow: "0 2px 10px rgba(0,0,0,0.02)",
              }}
            >
              <div
                style={{
                  width: 64,
                  height: 64,
                  borderRadius: "50%",
                  background: "#ecfdf5",
                  color: "#087f5b",
                  display: "grid",
                  placeItems: "center",
                  border: "1px solid #a7f3d0",
                }}
              >
                <CheckCircle2 size={36} />
              </div>
              <div>
                <h2 style={{ fontSize: 18, fontWeight: 700, color: "#0f172a", margin: "0 0 6px" }}>
                  Không có cảnh báo sai lệch nào trong CSDL (0 Cảnh báo)
                </h2>
                <p style={{ fontSize: 13, color: "#64748b", margin: 0, maxWidth: 520, lineHeight: 1.6 }}>
                  Hệ thống đang kết nối trực tiếp cơ sở dữ liệu thật. Hiện tại toàn bộ tài liệu kỹ thuật đều đang đồng bộ chính xác với mã nguồn Git, không có tài liệu nào bị trôi dạt.
                </p>
              </div>
              <div style={{ display: "flex", gap: 10, marginTop: 8 }}>
                <button
                  type="button"
                  onClick={openManualAnalyzeModal}
                  className="ld-btn ld-btn-sm"
                  style={{ gap: 6, background: "#0284c7", color: "#ffffff", padding: "8px 18px", fontSize: 13, cursor: "pointer" }}
                >
                  <Zap size={14} />
                  Phân tích thủ công (PR / Tài liệu)
                </button>
                <button
                  type="button"
                  onClick={() => handleScan(selectedRepoId)}
                  disabled={isScanning}
                  className="ld-btn ld-btn-primary ld-btn-sm"
                  style={{ gap: 6, background: "#087f5b", color: "#ffffff", padding: "8px 18px", fontSize: 13, cursor: "pointer" }}
                >
                  <RefreshCw size={14} className={isScanning ? "animate-spin" : ""} />
                  {isScanning ? "Đang quét..." : "Quét lại từ Git"}
                </button>
              </div>
            </div>
          )
        ) : (
          <div
            style={{
              display: "grid",
              gridTemplateColumns: "minmax(280px, 340px) minmax(0, 1fr)",
              gap: 18,
              alignItems: "start",
              flex: 1,
              minWidth: 0,
            }}
          >
            {/* CỘT TRÁI: DANH SÁCH CẢNH BÁO */}
            <div
              style={{
                height: "calc(100vh - 250px)",
                minHeight: 420,
                overflowY: "auto",
                overscrollBehavior: "contain",
                scrollbarGutter: "stable",
                paddingRight: 6,
                minWidth: 0,
              }}
            >
              <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
              {filteredAlerts.length === 0 ? (
                <div
                  className="ld-card"
                  style={{ textAlign: "center", padding: "40px 16px", background: "#ffffff" }}
                >
                  <CheckCircle2 size={32} style={{ color: "#087f5b", margin: "0 auto 8px" }} />
                  <p style={{ fontSize: 14, fontWeight: 600, color: "#0f172a", margin: 0 }}>
                    Không tìm thấy cảnh báo nào
                  </p>
                  <p style={{ fontSize: 12, color: "#64748b", margin: "4px 0 0" }}>
                    Hãy thử chọn mức độ hoặc dạng sai lệch khác, hoặc xóa ô tìm kiếm.
                  </p>
                </div>
              ) : (
                filteredAlerts.map((alert) => {
                  const isSelected = alert.id === selectedAlert?.id;
                const sev = SEVERITY_CONFIG[alert.severity];
                const cls = CLASSIFICATION_CONFIG[alert.classification];

                return (
                  <div
                    key={alert.id}
                    onClick={() => setSelectedAlertId(alert.id)}
                    style={{
                      background: isSelected ? "#f0fdf4" : "#ffffff",
                      border: isSelected ? "1.5px solid #087f5b" : "1px solid #e2e8f0",
                      borderRadius: 10,
                      padding: "14px 16px",
                      cursor: "pointer",
                      transition: "all 0.15s ease",
                      boxShadow: isSelected ? "0 4px 14px rgba(8, 127, 91, 0.1)" : "0 1px 3px rgba(0,0,0,0.02)",
                      position: "relative",
                    }}
                  >
                    <div style={{ display: "flex", justifyContent: "space-between", alignItems: "flex-start", gap: 8, flexWrap: "wrap" }}>
                      <div style={{ display: "flex", gap: 6, alignItems: "center" }}>
                        <span
                          style={{
                            fontSize: 10,
                            fontWeight: 700,
                            padding: "2px 7px",
                            borderRadius: 9999,
                            background: sev.badgeBg,
                            color: sev.badgeText,
                            border: `1px solid ${sev.border}`,
                            textTransform: "uppercase",
                            letterSpacing: 0.4,
                          }}
                        >
                          {sev.label}
                        </span>
                        <span
                          style={{
                            fontSize: 10,
                            fontWeight: 700,
                            padding: "2px 7px",
                            borderRadius: 4,
                            background: cls.bg,
                            color: cls.color,
                            border: `1px solid ${cls.border}`,
                          }}
                        >
                          {alert.classification}
                        </span>
                      </div>

                      {alert.status === "RESOLVED" || alert.status === "DRAFT_CREATED" ? (
                        <span
                          style={{
                            fontSize: 11,
                            fontWeight: 600,
                            padding: "2px 8px",
                            borderRadius: 6,
                            background: "#eaf6ef",
                            color: "#087f5b",
                            display: "inline-flex",
                            alignItems: "center",
                            gap: 4,
                          }}
                        >
                          <CheckCircle2 size={12} /> Đã tạo bản nháp
                        </span>
                      ) : alert.status === "IGNORED" ? (
                        <span
                          style={{
                            fontSize: 11,
                            fontWeight: 600,
                            padding: "2px 8px",
                            borderRadius: 6,
                            background: "#f1f5f9",
                            color: "#64748b",
                            display: "inline-flex",
                            alignItems: "center",
                            gap: 4,
                          }}
                        >
                          <EyeOff size={12} /> Đã bỏ qua
                        </span>
                      ) : (
                        <span style={{ fontSize: 11, color: "#94a3b8", display: "flex", alignItems: "center", gap: 4 }}>
                          <Clock size={11} /> {alert.daysStale} ngày trước
                        </span>
                      )}
                    </div>

                    <h3
                      style={{
                        fontSize: 14,
                        fontWeight: 600,
                        color: isSelected ? "#07543f" : "#0f172a",
                        margin: "8px 0 4px",
                        lineHeight: 1.4,
                        overflowWrap: "anywhere",
                        wordBreak: "break-word",
                      }}
                    >
                      {alert.docTitle}
                    </h3>

                    <div style={{ fontSize: 11, color: "#64748b", display: "flex", alignItems: "center", gap: 6, flexWrap: "wrap" }}>
                      <span style={{ fontWeight: 500, color: "#334155" }}>{alert.repo}</span>
                      {alert.pr && (
                        <>
                          <span>•</span>
                          <span style={{ color: "#087f5b", fontWeight: 600 }}>PR #{alert.pr.number}</span>
                        </>
                      )}
                    </div>

                    <p
                      style={{
                        fontSize: 12,
                        color: "#475569",
                        margin: "8px 0 0",
                        lineHeight: 1.4,
                        overflow: "hidden",
                        textOverflow: "ellipsis",
                        display: "-webkit-box",
                        WebkitLineClamp: 2,
                        WebkitBoxOrient: "vertical",
                      }}
                    >
                      {alert.driftReason}
                    </p>
                  </div>
                );
              })
            )}
              </div>
          </div>

          {/* CỘT PHẢI: MÀN HÌNH XEM CHI TIẾT & ĐỐI CHIẾU DIFF CODE - TÀI LIỆU */}
          <div
            style={{
              height: "calc(100vh - 250px)",
              minHeight: 420,
              overflowY: "auto",
              overscrollBehavior: "contain",
              minWidth: 0,
              paddingRight: 6,
            }}
          >
            {selectedAlert && (
              <div
                className="ld-card"
                style={{
                  background: "#ffffff",
                  border: "1px solid #e4eae6",
                  padding: "20px 24px",
                  borderRadius: 10,
                  boxShadow: "0 2px 10px rgba(0,0,0,0.03)",
                  minWidth: 0,
                }}
              >
              {/* Tiêu đề & Thanh trạng thái chi tiết */}
              <div
                style={{
                  display: "flex",
                  justifyContent: "space-between",
                  alignItems: "flex-start",
                  borderBottom: "1px solid #e2e8f0",
                  paddingBottom: 16,
                  marginBottom: 18,
                  gap: 16,
                  flexWrap: "wrap",
                  minWidth: 0,
                }}
              >
                <div style={{ minWidth: 0, flex: 1 }}>
                  <div style={{ display: "flex", alignItems: "center", gap: 8, marginBottom: 4 }}>
                    <span
                      style={{
                        fontSize: 11,
                        fontWeight: 700,
                        padding: "2px 8px",
                        borderRadius: 9999,
                        background: "transparent",
                        color: SEVERITY_CONFIG[selectedAlert.severity].color,
                        border: `1px solid ${SEVERITY_CONFIG[selectedAlert.severity].border}`,
                      }}
                    >
                      Mức độ: {SEVERITY_CONFIG[selectedAlert.severity].label}
                    </span>
                    <span style={{ fontSize: 12, color: "#64748b" }}>
                      Kho lưu trữ: <strong style={{ color: "#0f172a" }}>{selectedAlert.repo}</strong>
                    </span>
                  </div>

                  <h2
                    style={{
                      fontSize: 18,
                      fontWeight: 700,
                      color: "#0f172a",
                      margin: "4px 0 2px",
                      overflowWrap: "anywhere",
                      wordBreak: "break-word",
                    }}
                  >
                    {selectedAlert.docTitle}
                  </h2>
                  {(() => {
                    const isExternalSource =
                      (selectedAlert.docSourceType === "GOOGLE_DOCS" || selectedAlert.docSourceType === "CONFLUENCE") &&
                      Boolean(selectedAlert.docSourceUrl);
                    if (isExternalSource) {
                      const sourceLabel =
                        selectedAlert.docSourceType === "CONFLUENCE" ? "Nguồn Confluence:" : "Nguồn Google Docs:";
                      return (
                        <p
                          style={{
                            fontSize: 12,
                            color: "#64748b",
                            margin: 0,
                            display: "flex",
                            alignItems: "center",
                            gap: 6,
                            flexWrap: "wrap",
                            overflowWrap: "anywhere",
                            wordBreak: "break-word",
                          }}
                        >
                          <span>{sourceLabel}</span>
                          <a
                            href={selectedAlert.docSourceUrl}
                            target="_blank"
                            rel="noopener noreferrer"
                            style={{
                              color: "#087f5b",
                              fontWeight: 600,
                              textDecoration: "underline",
                              display: "inline-flex",
                              alignItems: "center",
                              gap: 4,
                              overflowWrap: "anywhere",
                              wordBreak: "break-word",
                            }}
                          >
                            {selectedAlert.docSourceUrl}
                            <ExternalLink size={12} style={{ flexShrink: 0 }} />
                          </a>
                        </p>
                      );
                    }
                    if (!selectedAlert.docPath) return null;
                    return (
                      <p style={{ fontSize: 12, color: "#64748b", margin: 0, fontFamily: "var(--font-mono)", overflowWrap: "anywhere", wordBreak: "break-word" }}>
                        Tệp GitHub: {selectedAlert.docPath}
                      </p>
                    );
                  })()}
                </div>

                {/* 3 NÚT HÀNH ĐỘNG NHANH TRÊN HEADER: Chấp nhận đề xuất, Chỉnh sửa, Bỏ qua */}
                <div style={{ display: "flex", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
                  {/* Nút 1: Chấp nhận đề xuất (Tạo bản nháp mới) */}
                  {!isAlertActionable(selectedAlert.status) ? (
                    <button
                      type="button"
                      onClick={() => handleEdit(selectedAlert)}
                      className="ld-btn ld-btn-primary ld-btn-sm"
                      style={{
                        background: "#087f5b",
                        color: "#ffffff",
                        gap: 6,
                        fontSize: 12,
                        padding: "7px 14px",
                        fontWeight: 600,
                      }}
                    >
                      <CheckCircle2 size={14} />
                      {selectedAlert.status === "IGNORED" ? "Đã bỏ qua (Mở Editor)" : "Đã giải quyết (Mở Editor)"}
                    </button>
                  ) : (
                    <button
                      type="button"
                      disabled={acceptingId === selectedAlert.id}
                      onClick={() => handleAcceptFix(selectedAlert)}
                      className="ld-btn ld-btn-primary ld-btn-sm"
                      title="Tự động áp dụng đề xuất của AI và tạo bản nháp DRAFT v2.1"
                      style={{
                        background: "#087f5b",
                        color: "#ffffff",
                        gap: 6,
                        fontSize: 12,
                        padding: "7px 16px",
                        fontWeight: 600,
                        boxShadow: "0 2px 8px rgba(8, 127, 91, 0.25)",
                        cursor: acceptingId === selectedAlert.id ? "not-allowed" : "pointer",
                      }}
                    >
                      {acceptingId === selectedAlert.id ? (
                        <>
                          <RefreshCw size={14} className="animate-spin" />
                          Đang tạo bản nháp...
                        </>
                      ) : (
                        <>
                          <Sparkles size={14} />
                          Chấp nhận đề xuất
                        </>
                      )}
                    </button>
                  )}

                  {/* Nút 2: Chỉnh sửa (Mở Trình soạn thảo Split Editor) */}
                  <button
                    type="button"
                    onClick={() => handleEdit(selectedAlert)}
                    className="ld-btn ld-btn-secondary ld-btn-sm"
                    title="Mở trình soạn thảo Markdown với nội dung tài liệu để chỉnh sửa thủ công"
                    style={{
                      gap: 6,
                      fontSize: 12,
                      padding: "7px 14px",
                      fontWeight: 600,
                      background: "#ffffff",
                      border: "1px solid #cbd5e1",
                      color: "#334155",
                    }}
                  >
                    <Edit3 size={14} style={{ color: "#0284c7" }} />
                    Chỉnh sửa
                  </button>

                  {/* Nút 3: Bỏ qua (Đánh dấu trạng thái IGNORED) */}
                  {isAlertActionable(selectedAlert.status) && (
                    <button
                      type="button"
                      disabled={ignoringId === selectedAlert.id}
                      onClick={() => handleIgnore(selectedAlert)}
                      className="ld-btn ld-btn-ghost ld-btn-sm"
                      title="Bỏ qua cảnh báo này và không cập nhật tài liệu"
                      style={{
                        gap: 5,
                        fontSize: 12,
                        padding: "7px 12px",
                        fontWeight: 600,
                        color: "#dc2626",
                        background: "#ffffff",
                        border: "1px solid #fca5a5",
                        cursor: ignoringId === selectedAlert.id ? "not-allowed" : "pointer",
                      }}
                    >
                      {ignoringId === selectedAlert.id ? (
                        <RefreshCw size={13} className="animate-spin" />
                      ) : (
                        <XCircle size={13} />
                      )}
                      Bỏ qua
                    </button>
                  )}
                </div>
              </div>

              {/* Thông tin Pull Request liên quan & Các công cụ CodeDiff/PrMergeBlocking */}
              {selectedAlert.pr && (
                <div
                  style={{
                    background: "#f8fafc",
                    border: "1px solid #e2e8f0",
                    borderRadius: 8,
                    padding: "12px 16px",
                    marginBottom: 16,
                    display: "flex",
                    flexDirection: "column",
                    gap: 10,
                  }}
                >
                  <div
                    style={{
                      display: "flex",
                      alignItems: "center",
                      justifyContent: "space-between",
                      flexWrap: "wrap",
                      gap: 10,
                    }}
                  >
                    <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
                      <GitPullRequest size={16} style={{ color: "#087f5b" }} />
                      <span style={{ fontSize: 13, fontWeight: 600, color: "#0f172a" }}>
                        PR #{selectedAlert.pr.number}: {selectedAlert.pr.title}
                      </span>
                    </div>
                    <div style={{ fontSize: 11, color: "#64748b" }}>
                      Nhánh: <code style={{ background: "#e2e8f0", padding: "1px 5px", borderRadius: 3, color: "#0f172a" }}>{selectedAlert.pr.branch}</code> • Bởi: <strong>{selectedAlert.pr.author}</strong> ({selectedAlert.pr.mergedAt})
                    </div>
                  </div>

                  {/* Thanh công cụ CodeDiff & Merge Gate Bot */}
                  <div style={{ display: "flex", alignItems: "center", gap: 8, flexWrap: "wrap", paddingTop: 8, borderTop: "1px dashed #cbd5e1" }}>
                    <span style={{ fontSize: 11, fontWeight: 700, color: "#475569", marginRight: 4 }}>
                      Công cụ PR Review Bot & Quality Gate:
                    </span>
                    <button
                      type="button"
                      onClick={() => handleOpenPrDiff(selectedAlert.pr!.number)}
                      className="ld-btn ld-btn-secondary ld-btn-xs"
                      style={{ fontSize: 11, padding: "5px 10px", background: "#ffffff", border: "1px solid #cbd5e1" }}
                    >
                      <FileDiff size={12} style={{ color: "#0284c7" }} />
                      Kéo Git Diff (/pull-diff)
                    </button>
                    <button
                      type="button"
                      onClick={() => handleOpenPrAst(selectedAlert.pr!.number)}
                      className="ld-btn ld-btn-secondary ld-btn-xs"
                      style={{ fontSize: 11, padding: "5px 10px", background: "#ffffff", border: "1px solid #cbd5e1" }}
                    >
                      <Zap size={12} style={{ color: "#f59e0b" }} />
                      Phân tích AST (/pull-and-analyze)
                    </button>
                    <button
                      type="button"
                      onClick={() => handleOpenPrPreviewComment(selectedAlert.pr!.number)}
                      className="ld-btn ld-btn-secondary ld-btn-xs"
                      style={{ fontSize: 11, padding: "5px 10px", background: "#ffffff", border: "1px solid #cbd5e1" }}
                    >
                      <Code size={12} style={{ color: "#7c3aed" }} />
                      Xem trước Review Bot (/preview-comment)
                    </button>
                    <button
                      type="button"
                      onClick={() => handleOpenPrBlocking(selectedAlert.pr!.number)}
                      className="ld-btn ld-btn-secondary ld-btn-xs"
                      style={{ fontSize: 11, padding: "5px 10px", background: "#ffffff", border: "1px solid #cbd5e1" }}
                    >
                      <ShieldAlert size={12} style={{ color: "#dc2626" }} />
                      Chặn PR Gate (/evaluate)
                    </button>
                  </div>
                </div>
              )}

              {/* PHẦN 1: SO SÁNH DIFF TÀI LIỆU 2 CỘT CHUẨN GITHUB VỚI CUỘN ĐỒNG BỘ */}
              {fullscreenPane === "doc" && (
                <div
                  onClick={() => setFullscreenPane(null)}
                  style={{
                    position: "fixed",
                    inset: 0,
                    background: "rgba(15, 23, 42, 0.45)",
                    zIndex: 55,
                  }}
                />
              )}
              <div
                style={
                  fullscreenPane === "doc"
                    ? {
                        position: "fixed",
                        inset: 16,
                        zIndex: 60,
                        background: "#ffffff",
                        borderRadius: 12,
                        padding: 18,
                        boxShadow: "0 20px 50px rgba(0, 0, 0, 0.25)",
                        display: "flex",
                        flexDirection: "column",
                        overflow: "hidden",
                      }
                    : { marginBottom: 24 }
                }
              >
                <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 10, gap: 8, flexWrap: "wrap" }}>
                  <div style={{ display: "flex", alignItems: "center", gap: 7 }}>
                    <FileDiff size={17} style={{ color: "#087f5b" }} />
                    <h3 style={{ fontSize: 15, fontWeight: 700, color: "#0f172a", margin: 0 }}>
                      So sánh Diff 2 cột trực quan: Tài liệu hiện tại vs Đề xuất AI
                    </h3>
                  </div>
                  <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
                    <span
                      style={{
                        fontSize: 11,
                        color: "#047857",
                        fontWeight: 600,
                        background: "#eaf6ef",
                        padding: "2px 8px",
                        borderRadius: 4,
                        border: "1px solid #b8dec5",
                      }}
                    >
                      {selectedAlert.docDiff.sectionTitle}
                    </span>
                    <button
                      type="button"
                      onClick={() => setFullscreenPane((p) => (p === "doc" ? null : "doc"))}
                      className="ld-btn ld-btn-secondary ld-btn-xs"
                      title={fullscreenPane === "doc" ? "Thu nhỏ" : "Mở toàn màn hình để dễ đối chiếu"}
                      style={{
                        fontSize: 11,
                        padding: "4px 10px",
                        gap: 5,
                        background: fullscreenPane === "doc" ? "#0f766e" : "#ffffff",
                        color: fullscreenPane === "doc" ? "#ffffff" : "#334155",
                        border: fullscreenPane === "doc" ? "1px solid #0f766e" : "1px solid #cbd5e1",
                        fontWeight: 600,
                      }}
                    >
                      {fullscreenPane === "doc" ? <Minimize2 size={12} /> : <Maximize2 size={12} />}
                      {fullscreenPane === "doc" ? "Thu nhỏ" : "Toàn màn hình"}
                    </button>
                  </div>
                </div>

                {/* Diff Viewer 2 cột kiểu GitHub: Nền trung tính, chỉ tô màu các dòng thay đổi, cuộn 1 bên thì 2 bên cùng kéo */}
                <div
                  style={{
                    border: "1px solid #e2e8f0",
                    borderRadius: 8,
                    overflow: "hidden",
                    background: "#ffffff",
                    boxShadow: "0 1px 3px rgba(0,0,0,0.02)",
                    ...(fullscreenPane === "doc" ? { flex: 1, display: "flex", flexDirection: "column", minHeight: 0 } : {}),
                  }}
                >
                  {/* THANH THAO TÁC NHANH (QUICK ACTIONS TOOLBAR) VÀ THỐNG KÊ DIFF */}
                  <div
                    style={{
                      padding: "8px 14px",
                      borderBottom: "1px solid #e2e8f0",
                      background: "#f8fafc",
                      display: "flex",
                      justifyContent: "space-between",
                      alignItems: "center",
                      flexWrap: "wrap",
                      gap: 10,
                    }}
                  >
                    {/* Thống kê chênh lệch số dòng */}
                    <div style={{ display: "flex", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
                      <span
                        style={{
                          fontSize: 11,
                          fontWeight: 700,
                          color: "#047857",
                          background: "#ecfdf5",
                          border: "1px solid #a7f3d0",
                          padding: "2px 8px",
                          borderRadius: 4,
                        }}
                      >
                        +{docDiffStats.added} thêm mới
                      </span>
                      <span
                        style={{
                          fontSize: 11,
                          fontWeight: 700,
                          color: "#b91c1c",
                          background: "#fef2f2",
                          border: "1px solid #fecaca",
                          padding: "2px 8px",
                          borderRadius: 4,
                        }}
                      >
                        -{docDiffStats.deleted} lược bỏ
                      </span>
                      <span style={{ fontSize: 11, color: "#64748b" }}>
                        ({docDiffStats.total} dòng đối chiếu)
                      </span>
                    </div>

                    {/* 3 Nút thao tác nhanh ngay trên khung Diff: Sinh đề xuất AI (nếu chưa có), Chấp nhận đề xuất, Chỉnh sửa thêm, Loại bỏ phiên bản cập nhật */}
                    <div style={{ display: "flex", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
                      {selectedAlert.documentId && !selectedAlert.hasDraftSuggestion && (
                        <button
                          type="button"
                          disabled={generatingDraftId === selectedAlert.id}
                          onClick={async () => {
                            setGeneratingDraftId(selectedAlert.id);
                            try {
                              const res = await apiClient.post<{
                                versionId?: number;
                                updatedDoc?: string;
                                summaryOfChanges?: string;
                              }>(`/api/drift-alerts/${selectedAlert.id}/auto-draft`);
                              const updatedDoc = res.data?.updatedDoc;
                              const versionId = res.data?.versionId;
                              if (updatedDoc) {
                                setAlerts((prev) =>
                                  prev.map((a) =>
                                    a.id === selectedAlert.id
                                      ? {
                                          ...a,
                                          draftVersionId: versionId ?? a.draftVersionId,
                                          hasDraftSuggestion: true,
                                          aiSuggestion: res.data?.summaryOfChanges || a.aiSuggestion,
                                          docDiff: { ...a.docDiff, suggestedContent: updatedDoc },
                                        }
                                      : a
                                  )
                                );
                              }
                              setSuccessToast({
                                show: true,
                                title: "Đã sinh đề xuất AI!",
                                message: "AI đã đọc Git Diff thực tế và cập nhật nội dung đề xuất trong khung so sánh.",
                              });
                              setTimeout(() => setSuccessToast((prev) => ({ ...prev, show: false })), 4000);
                            } catch (err: any) {
                              setSuccessToast({
                                show: true,
                                title: "Không thể sinh đề xuất AI",
                                message: err?.response?.data?.message || "Vui lòng kiểm tra tài liệu liên kết hoặc thử lại.",
                              });
                              setTimeout(() => setSuccessToast((prev) => ({ ...prev, show: false })), 4000);
                            } finally {
                              setGeneratingDraftId(null);
                            }
                          }}
                          className="ld-btn ld-btn-secondary ld-btn-sm"
                          style={{
                            gap: 6,
                            fontSize: 12,
                            padding: "6px 12px",
                            fontWeight: 600,
                            background: "#eef2ff",
                            border: "1px solid #c7d2fe",
                            color: "#4338ca",
                          }}
                        >
                          {generatingDraftId === selectedAlert.id ? (
                            <>
                              <RefreshCw size={13} className="animate-spin" />
                              Đang sinh đề xuất AI...
                            </>
                          ) : (
                            <>
                              <Sparkles size={13} />
                              Sinh đề xuất AI từ Git Diff
                            </>
                          )}
                        </button>
                      )}
                      {(selectedAlert.documentId || selectedAlert.repositoryId) && (
                        <button
                          type="button"
                          disabled={loadingExternalSync}
                          onClick={() => void handleAnalyzeExternalDoc(true)}
                          className="ld-btn ld-btn-secondary ld-btn-sm"
                          title="Kéo Google Docs / Confluence mới nhất, lọc theo mục lục (tiết kiệm ~90% token) & băm SHA-256 sơ đồ SRS"
                          style={{
                            gap: 6,
                            fontSize: 12,
                            padding: "6px 12px",
                            fontWeight: 600,
                            background: "#f0fdf4",
                            border: "1px solid #86efac",
                            color: "#065f46",
                          }}
                        >
                          {loadingExternalSync ? (
                            <>
                              <RefreshCw size={13} className="animate-spin" />
                              Đang đối chiếu...
                            </>
                          ) : (
                            <>
                              <Layers size={13} />
                              Đối chiếu GG Docs / Confluence
                            </>
                          )}
                        </button>
                      )}
                      {/* Nút 1: Chấp nhận đề xuất */}
                      {isAlertActionable(selectedAlert.status) && (
                        <button
                          type="button"
                          disabled={acceptingId === selectedAlert.id}
                          onClick={() => handleAcceptFix(selectedAlert)}
                          className="ld-btn ld-btn-primary ld-btn-sm"
                          title="Tự động áp dụng đề xuất của AI và tạo bản nháp DRAFT v2.1"
                          style={{
                            background: "#087f5b",
                            color: "#ffffff",
                            gap: 6,
                            fontSize: 12,
                            padding: "6px 14px",
                            fontWeight: 600,
                            boxShadow: "0 2px 6px rgba(8, 127, 91, 0.2)",
                            cursor: acceptingId === selectedAlert.id ? "not-allowed" : "pointer",
                          }}
                        >
                          {acceptingId === selectedAlert.id ? (
                            <>
                              <RefreshCw size={13} className="animate-spin" />
                              Đang xử lý...
                            </>
                          ) : (
                            <>
                              <CheckCircle2 size={13} />
                              Chấp nhận đề xuất
                            </>
                          )}
                        </button>
                      )}

                      {/* Nút 2: Chỉnh sửa thêm */}
                      <button
                        type="button"
                        onClick={() => handleEdit(selectedAlert)}
                        className="ld-btn ld-btn-secondary ld-btn-sm"
                        title="Mở trình soạn thảo Markdown với nội dung tài liệu để chỉnh sửa thủ công"
                        style={{
                          gap: 6,
                          fontSize: 12,
                          padding: "6px 12px",
                          fontWeight: 600,
                          background: "#ffffff",
                          border: "1px solid #cbd5e1",
                          color: "#334155",
                        }}
                      >
                        <Edit3 size={13} style={{ color: "#0284c7" }} />
                        Chỉnh sửa thêm
                      </button>

                      {/* Nút 3: Loại bỏ phiên bản cập nhật */}
                      {isAlertActionable(selectedAlert.status) && (
                        <button
                          type="button"
                          disabled={ignoringId === selectedAlert.id}
                          onClick={() => handleIgnore(selectedAlert)}
                          className="ld-btn ld-btn-ghost ld-btn-sm"
                          title="Loại bỏ phiên bản đề xuất cập nhật này và đánh dấu bỏ qua cảnh báo"
                          style={{
                            gap: 6,
                            fontSize: 12,
                            padding: "6px 12px",
                            fontWeight: 600,
                            color: "#dc2626",
                            background: "#ffffff",
                            border: "1px solid #fca5a5",
                            cursor: ignoringId === selectedAlert.id ? "not-allowed" : "pointer",
                          }}
                        >
                          {ignoringId === selectedAlert.id ? (
                            <RefreshCw size={13} className="animate-spin" />
                          ) : (
                            <XCircle size={13} />
                          )}
                          Loại bỏ phiên bản cập nhật
                        </button>
                      )}
                    </div>
                  </div>

                  {/* Header 2 cột song song */}
                  <div
                    style={{
                      display: "grid",
                      gridTemplateColumns: "1fr 1fr",
                      borderBottom: "1px solid #e2e8f0",
                      background: "#f1f5f9",
                    }}
                  >
                    <div
                      style={{
                        padding: "8px 14px",
                        fontSize: 12,
                        fontWeight: 600,
                        color: "#334155",
                        display: "flex",
                        alignItems: "center",
                        justifyContent: "space-between",
                        borderRight: "1px solid #e2e8f0",
                      }}
                    >
                      <span style={{ display: "flex", alignItems: "center", gap: 6 }}>
                        <span style={{ width: 8, height: 8, borderRadius: "50%", background: "#ef4444" }}></span>
                        Tài liệu hiện tại (Bản cũ)
                      </span>
                      <span
                        style={{
                          fontSize: 10,
                          fontWeight: 700,
                          color: "#b91c1c",
                          background: "#fef2f2",
                          border: "1px solid #fecaca",
                          padding: "1px 8px",
                          borderRadius: 4,
                        }}
                      >
                        BỊ TRÔI DẠT / CŨ
                      </span>
                    </div>

                    <div
                      style={{
                        padding: "8px 14px",
                        fontSize: 12,
                        fontWeight: 600,
                        color: "#334155",
                        display: "flex",
                        alignItems: "center",
                        justifyContent: "space-between",
                      }}
                    >
                      <span style={{ display: "flex", alignItems: "center", gap: 6 }}>
                        <span style={{ width: 8, height: 8, borderRadius: "50%", background: "#10b981" }}></span>
                        Đề xuất viết lại của AI (Bản mới)
                      </span>
                      <span
                        style={{
                          fontSize: 10,
                          fontWeight: 700,
                          color: "#047857",
                          background: "#ecfdf5",
                          border: "1px solid #a7f3d0",
                          padding: "1px 8px",
                          borderRadius: 4,
                        }}
                      >
                        ĐỀ XUẤT CẬP NHẬT
                      </span>
                    </div>
                  </div>

                  {/* Vùng đối chiếu các dòng với 1 thanh cuộn chung, căn hàng 2 cột */}
                  <div
                    style={{
                      maxHeight: fullscreenPane === "doc" ? "100%" : 340,
                      height: fullscreenPane === "doc" ? "100%" : undefined,
                      minHeight: 72,
                      minWidth: 0,
                      overflowY: "auto",
                      overflowX: "hidden",
                      background: "#ffffff",
                      ...(fullscreenPane === "doc" ? { flex: 1 } : {}),
                    }}
                  >
                    {docDiffPairs.map((pair, idx) => {
                      const left = pair.left;
                      const right = pair.right;
                      const isDel = left.type === "delete";
                      const isLeftEmpty = left.type === "empty";
                      const isIns = right.type === "insert";
                      const isRightEmpty = right.type === "empty";
                      return (
                        <div
                          key={`doc-row-${idx}`}
                          style={{
                            display: "grid",
                            gridTemplateColumns: "minmax(0, 1fr) minmax(0, 1fr)",
                            minWidth: 0,
                          }}
                        >
                          {/* Ô trái: Tài liệu hiện tại */}
                          <div
                            style={{
                              display: "flex",
                              alignItems: "stretch",
                              minHeight: 28,
                              minWidth: 0,
                              fontSize: 12,
                              fontFamily: "var(--font-mono, 'Consolas', monospace)",
                              background: isDel ? "#fef2f2" : isLeftEmpty ? "#f8fafc" : "#ffffff",
                              borderLeft: isDel ? "3px solid #ef4444" : "3px solid transparent",
                              borderRight: "1px solid #e2e8f0",
                              color: isDel ? "#991b1b" : "#334155",
                            }}
                          >
                            <div
                              style={{
                                width: 36,
                                flexShrink: 0,
                                textAlign: "right",
                                paddingRight: 6,
                                userSelect: "none",
                                color: isDel ? "#dc2626" : "#94a3b8",
                                background: isDel ? "#fee2e2" : "#f8fafc",
                                borderRight: "1px solid #e2e8f0",
                                lineHeight: "24px",
                              }}
                            >
                              {left.lineNo !== null ? left.lineNo : ""}
                            </div>
                            <div
                              style={{
                                width: 18,
                                flexShrink: 0,
                                textAlign: "center",
                                userSelect: "none",
                                fontWeight: 700,
                                lineHeight: "24px",
                                color: isDel ? "#dc2626" : "transparent",
                              }}
                            >
                              {isDel ? "-" : " "}
                            </div>
                            <div
                              style={{
                                flex: 1,
                                minWidth: 0,
                                padding: "3px 8px",
                                whiteSpace: "pre-wrap",
                                overflowWrap: "anywhere",
                                wordBreak: "break-word",
                                lineHeight: "20px",
                              }}
                            >
                              {left.text}
                            </div>
                          </div>

                          {/* Ô phải: Đề xuất AI */}
                          <div
                            style={{
                              display: "flex",
                              alignItems: "stretch",
                              minHeight: 28,
                              minWidth: 0,
                              fontSize: 12,
                              fontFamily: "var(--font-mono, 'Consolas', monospace)",
                              background: isIns ? "#f0fdf4" : isRightEmpty ? "#f8fafc" : "#ffffff",
                              borderLeft: isIns ? "3px solid #10b981" : "3px solid transparent",
                              color: isIns ? "#166534" : "#334155",
                            }}
                          >
                            <div
                              style={{
                                width: 36,
                                flexShrink: 0,
                                textAlign: "right",
                                paddingRight: 6,
                                userSelect: "none",
                                color: isIns ? "#16a34a" : "#94a3b8",
                                background: isIns ? "#dcfce7" : "#f8fafc",
                                borderRight: "1px solid #e2e8f0",
                                lineHeight: "24px",
                              }}
                            >
                              {right.lineNo !== null ? right.lineNo : ""}
                            </div>
                            <div
                              style={{
                                width: 18,
                                flexShrink: 0,
                                textAlign: "center",
                                userSelect: "none",
                                fontWeight: 700,
                                lineHeight: "24px",
                                color: isIns ? "#16a34a" : "transparent",
                              }}
                            >
                              {isIns ? "+" : " "}
                            </div>
                            <div
                              style={{
                                flex: 1,
                                minWidth: 0,
                                padding: "3px 8px",
                                whiteSpace: "pre-wrap",
                                overflowWrap: "anywhere",
                                wordBreak: "break-word",
                                lineHeight: "20px",
                              }}
                            >
                              {right.text}
                            </div>
                          </div>
                        </div>
                      );
                    })}
                  </div>
                </div>
              </div>

              {/* PHẦN 2: ĐỐI CHIẾU THAY ĐỔI MÃ NGUỒN GIT CHUẨN GITHUB VỚI CUỘN ĐỒNG BỘ */}
              {fullscreenPane === "code" && (
                <div
                  onClick={() => setFullscreenPane(null)}
                  style={{
                    position: "fixed",
                    inset: 0,
                    background: "rgba(15, 23, 42, 0.45)",
                    zIndex: 55,
                  }}
                />
              )}
              <div
                style={
                  fullscreenPane === "code"
                    ? {
                        position: "fixed",
                        inset: 16,
                        zIndex: 60,
                        background: "#ffffff",
                        borderRadius: 12,
                        padding: 18,
                        boxShadow: "0 20px 50px rgba(0, 0, 0, 0.25)",
                        display: "flex",
                        flexDirection: "column",
                        overflow: "hidden",
                      }
                    : { marginBottom: 20 }
                }
              >
                <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 8, gap: 8, flexWrap: "wrap" }}>
                  <div style={{ display: "flex", alignItems: "center", gap: 6 }}>
                    <Code size={15} style={{ color: "#087f5b" }} />
                    <h3 style={{ fontSize: 13, fontWeight: 700, color: "#334155", margin: 0 }}>
                      Mã nguồn Git thay đổi tương ứng ({selectedAlert.codeDiff.fileName})
                    </h3>
                    <span
                      style={{
                        fontSize: 10,
                        fontWeight: 700,
                        color: "#047857",
                        background: "#ecfdf5",
                        border: "1px solid #a7f3d0",
                        padding: "1px 6px",
                        borderRadius: 4,
                      }}
                    >
                      +{codeDiffStats.added}
                    </span>
                    <span
                      style={{
                        fontSize: 10,
                        fontWeight: 700,
                        color: "#b91c1c",
                        background: "#fef2f2",
                        border: "1px solid #fecaca",
                        padding: "1px 6px",
                        borderRadius: 4,
                      }}
                    >
                      -{codeDiffStats.deleted}
                    </span>
                  </div>
                  <div style={{ display: "flex", gap: 6, alignItems: "center" }}>
                    <button
                      type="button"
                      onClick={() => copyCode(selectedAlert.codeDiff.newCode, "new")}
                      className="ld-btn ld-btn-ghost ld-btn-xs"
                      style={{ fontSize: 11, gap: 4, color: "#64748b" }}
                    >
                      {copiedCodeSide === "new" ? <Check size={12} className="text-emerald-600" /> : <FileCode size={12} />}
                      {copiedCodeSide === "new" ? "Đã chép code mới" : "Sao chép code"}
                    </button>
                    <button
                      type="button"
                      onClick={() => setFullscreenPane((p) => (p === "code" ? null : "code"))}
                      className="ld-btn ld-btn-secondary ld-btn-xs"
                      title={fullscreenPane === "code" ? "Thu nhỏ" : "Mở toàn màn hình để dễ đối chiếu"}
                      style={{
                        fontSize: 11,
                        padding: "4px 10px",
                        gap: 5,
                        background: fullscreenPane === "code" ? "#0f766e" : "#ffffff",
                        color: fullscreenPane === "code" ? "#ffffff" : "#334155",
                        border: fullscreenPane === "code" ? "1px solid #0f766e" : "1px solid #cbd5e1",
                        fontWeight: 600,
                      }}
                    >
                      {fullscreenPane === "code" ? <Minimize2 size={12} /> : <Maximize2 size={12} />}
                      {fullscreenPane === "code" ? "Thu nhỏ" : "Toàn màn hình"}
                    </button>
                  </div>
                </div>

                {/* Khung Code Diff kiểu GitHub với cuộn đồng bộ */}
                <div
                  style={{
                    border: "1px solid #e2e8f0",
                    borderRadius: 8,
                    overflow: "hidden",
                    background: "#ffffff",
                    boxShadow: "0 1px 3px rgba(0,0,0,0.02)",
                    ...(fullscreenPane === "code" ? { flex: 1, display: "flex", flexDirection: "column", minHeight: 0 } : {}),
                  }}
                >
                  <div
                    style={{
                      display: "grid",
                      gridTemplateColumns: "1fr 1fr",
                      borderBottom: "1px solid #e2e8f0",
                      background: "#f8fafc",
                    }}
                  >
                    <div
                      style={{
                        padding: "6px 12px",
                        fontSize: 11,
                        fontWeight: 700,
                        color: "#991b1b",
                        borderRight: "1px solid #e2e8f0",
                      }}
                    >
                      <span>- Code cũ trước khi thay đổi</span>
                    </div>
                    <div
                      style={{
                        padding: "6px 12px",
                        fontSize: 11,
                        fontWeight: 700,
                        color: "#166534",
                      }}
                    >
                      <span>+ Code mới cập nhật (Gây trôi dạt)</span>
                    </div>
                  </div>

                  <div
                    style={{
                      maxHeight: fullscreenPane === "code" ? "100%" : 260,
                      height: fullscreenPane === "code" ? "100%" : undefined,
                      minWidth: 0,
                      overflowY: "auto",
                      overflowX: "hidden",
                      background: "#ffffff",
                      ...(fullscreenPane === "code" ? { flex: 1 } : {}),
                    }}
                  >
                    {codeDiffPairs.map((pair, idx) => {
                      const left = pair.left;
                      const right = pair.right;
                      const isDel = left.type === "delete";
                      const isLeftEmpty = left.type === "empty";
                      const isIns = right.type === "insert";
                      const isRightEmpty = right.type === "empty";
                      return (
                        <div
                          key={`code-row-${idx}`}
                          style={{
                            display: "grid",
                            gridTemplateColumns: "minmax(0, 1fr) minmax(0, 1fr)",
                            minWidth: 0,
                          }}
                        >
                          {/* Ô trái: Code cũ */}
                          <div
                            style={{
                              display: "flex",
                              alignItems: "stretch",
                              minHeight: 24,
                              minWidth: 0,
                              fontSize: 11.5,
                              fontFamily: "var(--font-mono, 'Consolas', monospace)",
                              background: isDel ? "#fef2f2" : isLeftEmpty ? "#f8fafc" : "#ffffff",
                              borderLeft: isDel ? "3px solid #ef4444" : "3px solid transparent",
                              borderRight: "1px solid #e2e8f0",
                              color: isDel ? "#991b1b" : "#334155",
                            }}
                          >
                            <div
                              style={{
                                width: 34,
                                flexShrink: 0,
                                textAlign: "right",
                                paddingRight: 6,
                                userSelect: "none",
                                color: isDel ? "#dc2626" : "#94a3b8",
                                background: isDel ? "#fee2e2" : "#f8fafc",
                                borderRight: "1px solid #e2e8f0",
                                lineHeight: "22px",
                              }}
                            >
                              {left.lineNo !== null ? left.lineNo : ""}
                            </div>
                            <div
                              style={{
                                width: 16,
                                flexShrink: 0,
                                textAlign: "center",
                                userSelect: "none",
                                fontWeight: 700,
                                lineHeight: "22px",
                                color: isDel ? "#dc2626" : "transparent",
                              }}
                            >
                              {isDel ? "-" : " "}
                            </div>
                            <div
                              style={{
                                flex: 1,
                                minWidth: 0,
                                padding: "2px 8px",
                                whiteSpace: "pre-wrap",
                                overflowWrap: "anywhere",
                                wordBreak: "break-word",
                                lineHeight: "18px",
                              }}
                            >
                              {left.text}
                            </div>
                          </div>

                          {/* Ô phải: Code mới */}
                          <div
                            style={{
                              display: "flex",
                              alignItems: "stretch",
                              minHeight: 24,
                              minWidth: 0,
                              fontSize: 11.5,
                              fontFamily: "var(--font-mono, 'Consolas', monospace)",
                              background: isIns ? "#f0fdf4" : isRightEmpty ? "#f8fafc" : "#ffffff",
                              borderLeft: isIns ? "3px solid #10b981" : "3px solid transparent",
                              color: isIns ? "#166534" : "#334155",
                            }}
                          >
                            <div
                              style={{
                                width: 34,
                                flexShrink: 0,
                                textAlign: "right",
                                paddingRight: 6,
                                userSelect: "none",
                                color: isIns ? "#16a34a" : "#94a3b8",
                                background: isIns ? "#dcfce7" : "#f8fafc",
                                borderRight: "1px solid #e2e8f0",
                                lineHeight: "22px",
                              }}
                            >
                              {right.lineNo !== null ? right.lineNo : ""}
                            </div>
                            <div
                              style={{
                                width: 16,
                                flexShrink: 0,
                                textAlign: "center",
                                userSelect: "none",
                                fontWeight: 700,
                                lineHeight: "22px",
                                color: isIns ? "#16a34a" : "transparent",
                              }}
                            >
                              {isIns ? "+" : " "}
                            </div>
                            <div
                              style={{
                                flex: 1,
                                minWidth: 0,
                                padding: "2px 8px",
                                whiteSpace: "pre-wrap",
                                overflowWrap: "anywhere",
                                wordBreak: "break-word",
                                lineHeight: "18px",
                              }}
                            >
                              {right.text}
                            </div>
                          </div>
                        </div>
                      );
                    })}
                  </div>
                </div>
              </div>

              {/* Nút hành động bổ sung dưới chân trang chi tiết */}
              <div
                style={{
                  marginTop: 20,
                  paddingTop: 16,
                  borderTop: "1px solid #e2e8f0",
                  display: "flex",
                  justifyContent: "flex-end",
                  alignItems: "center",
                  flexWrap: "wrap",
                  gap: 10,
                }}
              >
                <div style={{ display: "flex", gap: 8 }}>
                  {isAlertActionable(selectedAlert.status) && (
                    <button
                      type="button"
                      disabled={ignoringId === selectedAlert.id}
                      onClick={() => handleIgnore(selectedAlert)}
                      className="ld-btn ld-btn-ghost ld-btn-sm"
                      style={{ fontSize: 12, color: "#64748b" }}
                    >
                      <XCircle size={13} /> Bỏ qua cảnh báo
                    </button>
                  )}

                  <button
                    type="button"
                    onClick={() => handleEdit(selectedAlert)}
                    className="ld-btn ld-btn-secondary ld-btn-sm"
                    style={{ fontSize: 12, gap: 5 }}
                  >
                    <Edit3 size={13} /> Chỉnh sửa thủ công
                  </button>

                  {isAlertActionable(selectedAlert.status) && (
                    <button
                      type="button"
                      disabled={acceptingId === selectedAlert.id}
                      onClick={() => handleAcceptFix(selectedAlert)}
                      className="ld-btn ld-btn-primary ld-btn-sm"
                      style={{
                        background: "#087f5b",
                        color: "#ffffff",
                        gap: 6,
                        fontSize: 12,
                        fontWeight: 600,
                      }}
                    >
                      <Sparkles size={14} />
                      Chấp nhận đề xuất
                    </button>
                  )}
                </div>
              </div>

              {externalSyncResult && externalSyncResult.documentId === selectedAlert.documentId && (
                <div
                  style={{
                    marginTop: 16,
                    borderRadius: 12,
                    border: "1px solid #cbd5e1",
                    background: "#ffffff",
                    padding: 16,
                  }}
                >
                  <div style={{ display: "flex", flexWrap: "wrap", alignItems: "center", justifyContent: "space-between", gap: 8, marginBottom: 10 }}>
                    <div style={{ display: "flex", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
                      <span style={{ fontSize: 13, fontWeight: 700, color: "#0f172a" }}>
                        Đề xuất chỉnh sửa từng mục ({externalSyncResult.sourceType || "Tài liệu"})
                      </span>
                      <span
                        style={{
                          fontSize: 11,
                          fontWeight: 600,
                          padding: "2px 8px",
                          borderRadius: 999,
                          background: externalSyncResult.cachedHit ? "#f1f5f9" : "#ecfdf5",
                          color: externalSyncResult.cachedHit ? "#475569" : "#047857",
                          border: "1px solid #d1fae5",
                        }}
                      >
                        {externalSyncResult.cachedHit
                          ? "Cache SHA-256 (0 token)"
                          : `Tiết kiệm ~${externalSyncResult.estimatedSavedPercent}% token (${externalSyncResult.sentSections}/${externalSyncResult.totalSections} mục)`}
                      </span>
                    </div>
                    {externalSyncResult.sourceUrl && (
                      <a
                        href={externalSyncResult.sourceUrl}
                        target="_blank"
                        rel="noopener noreferrer"
                        style={{ fontSize: 12, fontWeight: 600, color: "#0284c7", display: "inline-flex", alignItems: "center", gap: 4 }}
                      >
                        Mở tài liệu gốc <ExternalLink size={12} />
                      </a>
                    )}
                  </div>

                  <p style={{ fontSize: 12.5, color: "#334155", marginBottom: 12, lineHeight: 1.5 }}>
                    {externalSyncResult.summary}
                  </p>

                  {externalSyncResult.suggestions && externalSyncResult.suggestions.length > 0 && (
                    <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
                      {externalSyncResult.suggestions.map((s, idx) => (
                        <div
                          key={idx}
                          style={{
                            borderRadius: 10,
                            border: "1px solid #e2e8f0",
                            background: "#f8fafc",
                            padding: 12,
                          }}
                        >
                          <div style={{ display: "flex", flexWrap: "wrap", alignItems: "center", justifyContent: "space-between", gap: 8, marginBottom: 8 }}>
                            <div style={{ display: "flex", alignItems: "center", gap: 6, flexWrap: "wrap" }}>
                              <span
                                style={{
                                  fontSize: 10,
                                  fontWeight: 700,
                                  padding: "2px 7px",
                                  borderRadius: 4,
                                  background: s.action === "INSERT_AFTER" ? "#dbeafe" : s.action === "UPDATE_DIAGRAM" ? "#ffedd5" : "#dcfce7",
                                  color: s.action === "INSERT_AFTER" ? "#1d4ed8" : s.action === "UPDATE_DIAGRAM" ? "#c2410c" : "#047857",
                                }}
                              >
                                {s.action === "INSERT_AFTER" ? "THÊM MỚI" : s.action === "UPDATE_DIAGRAM" ? "CẬP NHẬT SƠ ĐỒ" : "THAY THẾ"}
                              </span>
                              <span style={{ fontSize: 12.5, fontWeight: 700, color: "#0f172a" }}>
                                Mục: {s.section}
                              </span>
                              {s.codeTrigger && (
                                <span style={{ fontSize: 11, fontFamily: "monospace", color: "#64748b" }}>
                                  ({s.codeTrigger})
                                </span>
                              )}
                            </div>
                            {s.suggestedContent && (
                              <button
                                type="button"
                                onClick={() => {
                                  navigator.clipboard.writeText(s.suggestedContent);
                                  setCopiedPatchIdx(idx);
                                  setTimeout(() => setCopiedPatchIdx(null), 2000);
                                }}
                                className="ld-btn ld-btn-secondary ld-btn-xs"
                                style={{ fontSize: 11, gap: 4 }}
                              >
                                <Check size={12} />
                                {copiedPatchIdx === idx ? "Đã chép" : "Chép đoạn mới"}
                              </button>
                            )}
                          </div>

                          {s.originalSnippet && (
                            <div style={{ marginBottom: 6, padding: "6px 10px", borderRadius: 6, background: "#fef2f2", border: "1px solid #fecaca", fontSize: 12, color: "#991b1b", whiteSpace: "pre-wrap" }}>
                              <strong>Đoạn cũ:</strong> {s.originalSnippet}
                            </div>
                          )}
                          {s.suggestedContent && (
                            <div style={{ marginBottom: 6, padding: "6px 10px", borderRadius: 6, background: "#ecfdf5", border: "1px solid #a7f3d0", fontSize: 12, color: "#065f46", whiteSpace: "pre-wrap" }}>
                              <strong>Gợi ý mới:</strong> {s.suggestedContent}
                            </div>
                          )}
                          {s.reason && (
                            <div style={{ fontSize: 11.5, color: "#475569" }}>
                              Lý do: {s.reason}
                            </div>
                          )}
                        </div>
                      ))}
                    </div>
                  )}

                  {externalSyncResult.diagrams && externalSyncResult.diagrams.length > 0 && (
                    <div style={{ marginTop: 12, paddingTop: 10, borderTop: "1px dashed #cbd5e1" }}>
                      <div style={{ fontSize: 12, fontWeight: 700, color: "#0f172a", marginBottom: 6 }}>
                        Sơ đồ SRS đã băm SHA-256 ({externalSyncResult.diagrams.length})
                      </div>
                      <div style={{ display: "flex", flexDirection: "column", gap: 6 }}>
                        {externalSyncResult.diagrams.map((d, idx) => (
                          <div key={idx} style={{ fontSize: 12, color: "#334155", background: "#f8fafc", padding: "6px 10px", borderRadius: 6, border: "1px solid #e2e8f0" }}>
                            <strong>[{d.section}] {d.altText}</strong>{" "}
                            <span style={{ fontFamily: "monospace", fontSize: 10, color: "#64748b" }}>
                              (SHA-256: {d.sha256.slice(0, 12)}... • {d.fromCache ? "Cache" : "Mới phân tích"})
                            </span>
                            <div style={{ marginTop: 2 }}>{d.summary}</div>
                          </div>
                        ))}
                      </div>
                    </div>
                  )}
                </div>
              )}
            </div>
          )}
        </div>
      </div>
    )}
    {/* Modal hiển thị chi tiết API CodeDiff / Bot Review / PR Merge Blocking */}
    {prModalState.isOpen && (
      <div
        style={{
          position: "fixed",
          inset: 0,
          background: "rgba(15, 23, 42, 0.6)",
          zIndex: 9999,
          display: "flex",
          alignItems: "center",
          justifyContent: "center",
          padding: 20,
        }}
        onClick={() => setPrModalState((prev) => ({ ...prev, isOpen: false }))}
      >
        <div
          style={{
            background: "#ffffff",
            borderRadius: 12,
            width: "100%",
            maxWidth: 850,
            maxHeight: "90vh",
            display: "flex",
            flexDirection: "column",
            boxShadow: "0 20px 25px -5px rgba(0, 0, 0, 0.2)",
            overflow: "hidden",
          }}
          onClick={(e) => e.stopPropagation()}
        >
          {/* Modal Header */}
          <div
            style={{
              padding: "16px 20px",
              borderBottom: "1px solid #e2e8f0",
              display: "flex",
              alignItems: "center",
              justifyContent: "space-between",
              background: "#f8fafc",
            }}
          >
            <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
              <GitPullRequest size={18} style={{ color: "#087f5b" }} />
              <h3 style={{ margin: 0, fontSize: 16, fontWeight: 700, color: "#0f172a" }}>
                {prModalState.title}
              </h3>
            </div>
            <button
              type="button"
              onClick={() => setPrModalState((prev) => ({ ...prev, isOpen: false }))}
              style={{
                border: "none",
                background: "transparent",
                cursor: "pointer",
                padding: 4,
                color: "#64748b",
              }}
            >
              <XCircle size={20} />
            </button>
          </div>

          {/* Modal Body */}
          <div style={{ padding: 20, overflowY: "auto", flex: 1 }}>
            {prModalState.loading ? (
              <div style={{ textAlign: "center", padding: "40px 0", color: "#64748b" }}>
                <RefreshCw size={28} className="animate-spin" style={{ margin: "0 auto 12px", color: "#087f5b" }} />
                <p style={{ fontSize: 14 }}>Đang kết nối GitHub & Phân tích hệ thống...</p>
              </div>
            ) : prModalState.data?.error ? (
              <div
                style={{
                  padding: 16,
                  borderRadius: 8,
                  background: "#fef2f2",
                  border: "1px solid #fecaca",
                  color: "#991b1b",
                  fontSize: 13,
                }}
              >
                <div style={{ fontWeight: 700, marginBottom: 4 }}>Đã xảy ra lỗi:</div>
                <div>{prModalState.data.error}</div>
              </div>
            ) : (
              <div>
                {/* 1. Kéo Git Diff */}
                {prModalState.type === "diff" && (
                  <div>
                    <div style={{ display: "flex", gap: 12, marginBottom: 16, flexWrap: "wrap" }}>
                      <span className="ld-badge" style={{ background: "#ecfdf5", color: "#047857" }}>
                        PR #{prModalState.data?.prNumber || prModalState.prNumber}
                      </span>
                      <span className="ld-badge" style={{ background: "#f1f5f9", color: "#334155" }}>
                        Nhánh: {prModalState.data?.baseBranch || "base"} ← {prModalState.data?.headBranch || "head"}
                      </span>
                      <span className="ld-badge" style={{ background: "#f0f9ff", color: "#0284c7" }}>
                        Files thay đổi: {prModalState.data?.changedFilesCount ?? (prModalState.data?.files?.length || 0)}
                      </span>
                    </div>

                    <div style={{ marginBottom: 12, fontWeight: 600, fontSize: 13, color: "#334155" }}>
                      Unified Git Diff Snippet:
                    </div>
                    <pre
                      style={{
                        background: "#0f172a",
                        color: "#f8fafc",
                        padding: 14,
                        borderRadius: 8,
                        fontSize: 12,
                        lineHeight: 1.5,
                        overflowX: "auto",
                        maxHeight: 380,
                      }}
                    >
                      {prModalState.data?.diffSnippet ||
                        prModalState.data?.diffContent ||
                        (prModalState.data?.files && JSON.stringify(prModalState.data.files, null, 2)) ||
                        "// Không có nội dung diff"}
                    </pre>
                  </div>
                )}

                {/* 2. Phân tích AST & Bắt sai lệch */}
                {prModalState.type === "ast" && (
                  <div>
                    <div style={{ display: "flex", gap: 12, marginBottom: 16, flexWrap: "wrap" }}>
                      <span className="ld-badge" style={{ background: "#ecfdf5", color: "#047857" }}>
                        Số tài liệu trôi dạt: {prModalState.data?.affectedDocsCount ?? (prModalState.data?.driftAlerts?.length || 0)}
                      </span>
                      <span className="ld-badge" style={{ background: "#f5f3ff", color: "#7c3aed" }}>
                        Trạng thái AST: {prModalState.data?.status || "Đã phân tích"}
                      </span>
                    </div>

                    <div style={{ marginBottom: 12, fontWeight: 600, fontSize: 13, color: "#334155" }}>
                      Kết quả phân tích trôi dạt AST:
                    </div>
                    <pre
                      style={{
                        background: "#f8fafc",
                        border: "1px solid #cbd5e1",
                        color: "#0f172a",
                        padding: 14,
                        borderRadius: 8,
                        fontSize: 12,
                        lineHeight: 1.5,
                        overflowX: "auto",
                        maxHeight: 380,
                      }}
                    >
                      {JSON.stringify(prModalState.data, null, 2)}
                    </pre>
                  </div>
                )}

                {/* 3. Xem trước Review Bot */}
                {prModalState.type === "preview" && (
                  <div>
                    <div style={{ marginBottom: 14, display: "flex", justifyContent: "space-between", alignItems: "center" }}>
                      <span style={{ fontSize: 13, color: "#64748b" }}>
                        Nội dung bình luận review inline GitHub (kèm khối ```suggestion vá tài liệu trực tiếp):
                      </span>
                      <button
                        type="button"
                        disabled={isPostingReview}
                        onClick={() => handlePostReviewComment(prModalState.repoId!, prModalState.prNumber!)}
                        className="ld-btn ld-btn-primary ld-btn-sm"
                        style={{ background: "#087f5b", color: "#fff", gap: 6, fontSize: 12, fontWeight: 600 }}
                      >
                        {isPostingReview ? (
                          <>
                            <RefreshCw size={13} className="animate-spin" />
                            Đang đăng lên GitHub...
                          </>
                        ) : (
                          <>
                            <ExternalLink size={13} />
                            Đăng Inline Review lên GitHub (/pulls/{prModalState.prNumber}/reviews)
                          </>
                        )}
                      </button>
                    </div>

                    <div
                      style={{
                        border: "1px solid #cbd5e1",
                        borderRadius: 8,
                        background: "#ffffff",
                        padding: 16,
                        maxHeight: 400,
                        overflowY: "auto",
                      }}
                    >
                      <pre
                        style={{
                          margin: 0,
                          fontSize: 12,
                          lineHeight: 1.6,
                          whiteSpace: "pre-wrap",
                          wordBreak: "break-word",
                          color: "#1e293b",
                          fontFamily: "ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace",
                        }}
                      >
                        {prModalState.data?.previewComment ||
                          prModalState.data?.commentBody ||
                          prModalState.data?.body ||
                          JSON.stringify(prModalState.data, null, 2)}
                      </pre>
                    </div>
                  </div>
                )}

                {/* 4. Đánh giá Chặn PR Merge Gate */}
                {prModalState.type === "blocking" && (
                  <div>
                    <div
                      style={{
                        padding: 16,
                        borderRadius: 8,
                        marginBottom: 16,
                        background: prModalState.data?.canMerge || prModalState.data?.decision === "ALLOWED" ? "#ecfdf5" : "#fef2f2",
                        border: `1px solid ${prModalState.data?.canMerge || prModalState.data?.decision === "ALLOWED" ? "#a7f3d0" : "#fecaca"}`,
                        display: "flex",
                        alignItems: "center",
                        gap: 12,
                      }}
                    >
                      {prModalState.data?.canMerge || prModalState.data?.decision === "ALLOWED" ? (
                        <CheckCircle2 size={24} style={{ color: "#047857" }} />
                      ) : (
                        <ShieldAlert size={24} style={{ color: "#dc2626" }} />
                      )}
                      <div>
                        <div
                          style={{
                            fontSize: 15,
                            fontWeight: 700,
                            color: prModalState.data?.canMerge || prModalState.data?.decision === "ALLOWED" ? "#065f46" : "#991b1b",
                          }}
                        >
                          Kết luận: {prModalState.data?.canMerge || prModalState.data?.decision === "ALLOWED" ? "CHO PHÉP HỢP NHẤT" : "CHẶN HỢP NHẤT"}
                        </div>
                        <div style={{ fontSize: 13, color: "#475569", marginTop: 2 }}>
                          {prModalState.data?.reason || prModalState.data?.message || "Đã kiểm tra chất lượng tài liệu so với mã nguồn."}
                        </div>
                      </div>
                    </div>

                    <div style={{ marginBottom: 12, fontWeight: 600, fontSize: 13, color: "#334155" }}>
                      Chi tiết đánh giá chính sách tài liệu:
                    </div>
                    <pre
                      style={{
                        background: "#f8fafc",
                        border: "1px solid #cbd5e1",
                        color: "#0f172a",
                        padding: 14,
                        borderRadius: 8,
                        fontSize: 12,
                        lineHeight: 1.5,
                        overflowX: "auto",
                        maxHeight: 280,
                      }}
                    >
                      {JSON.stringify(prModalState.data, null, 2)}
                    </pre>
                  </div>
                )}
              </div>
            )}
          </div>

          {/* Modal Footer */}
          <div
            style={{
              padding: "12px 20px",
              borderTop: "1px solid #e2e8f0",
              background: "#f8fafc",
              display: "flex",
              justifyContent: "flex-end",
            }}
          >
            <button
              type="button"
              onClick={() => setPrModalState((prev) => ({ ...prev, isOpen: false }))}
              className="ld-btn ld-btn-secondary ld-btn-sm"
              style={{ fontSize: 12, padding: "6px 14px" }}
            >
              Đóng
            </button>
          </div>
        </div>
      </div>
    )}
  </div>
</AppShell>
);
}

export default function CanhBaoSaiLechPage() {
  return (
    <Suspense
      fallback={
        <AppShell>
          <div style={{ display: "flex", justifyContent: "center", alignItems: "center", minHeight: 400 }}>
            <div style={{ textAlign: "center", color: "#64748b" }}>
              <div
                style={{
                  width: 32,
                  height: 32,
                  border: "3px solid #b8dec5",
                  borderTopColor: "#087f5b",
                  borderRadius: "50%",
                  animation: "spin 1s linear infinite",
                  margin: "0 auto 12px",
                }}
              />
              <p>Đang tải cảnh báo sai lệch...</p>
            </div>
          </div>
        </AppShell>
      }
    >
      <CanhBaoSaiLechContent />
    </Suspense>
  );
}
