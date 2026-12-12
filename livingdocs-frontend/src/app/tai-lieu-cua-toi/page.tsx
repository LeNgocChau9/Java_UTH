"use client";

import { useState, useEffect, useMemo, useCallback, Suspense } from "react";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { AppShell } from "@/components/AppShell";
import { useSession } from "@/hooks/useSession";
import { RepoDocGatePanel } from "@/components/shared/RepoDocGatePanel";
import { documentService, downloadMarkdownFile, saveBlob } from "@/services/documentService";
import { repoService, type RepoItem } from "@/services/repoService";
import { templateService, type DocTemplateDto } from "@/services/templateService";
import type { CollectionOwnerItem, DocCollection, DocumentDetail, DocumentItem, IntegrityCheckResult } from "@/types/document";
import {
  FileText,
  GitBranch,
  Clock,
  CheckCircle2,
  AlertTriangle,
  Edit3,
  Trash2,
  Plus,
  Folder,
  FolderPlus,
  Search,
  RefreshCw,
  ShieldCheck,
  Send,
  Layers,
  X,
  History,
  Upload,
  Globe,
  FileUp,
  ExternalLink,
  RotateCcw,
  Download,
  FileDown,
  UserCheck,
  Eye,
  EyeOff,
} from "lucide-react";

const STATUS_CONFIG: Record<
  string,
  { label: string; bg: string; color: string; border: string; icon: React.ReactNode }
> = {
  DRAFT: {
    label: "Bản nháp",
    bg: "#f1f5f9",
    color: "#475569",
    border: "#e2e8f0",
    icon: <Edit3 size={11} />,
  },
  UNDER_REVIEW_STAFF: {
    label: "Chờ Staff duyệt",
    bg: "#fffbeb",
    color: "#b45309",
    border: "#fde68a",
    icon: <Clock size={11} />,
  },
  UNDER_REVIEW_MANAGER: {
    label: "Chờ Manager duyệt",
    bg: "#fef3c7",
    color: "#92400e",
    border: "#fcd34d",
    icon: <Clock size={11} />,
  },
  APPROVED: {
    label: "Đã phê duyệt",
    bg: "#eff6ff",
    color: "#1d4ed8",
    border: "#bfdbfe",
    icon: <CheckCircle2 size={11} />,
  },
  PUBLISHED: {
    label: "Đã xuất bản",
    bg: "#ecfdf5",
    color: "#059669",
    border: "#a7f3d0",
    icon: <CheckCircle2 size={11} />,
  },
  REJECTED: {
    label: "Bị từ chối",
    bg: "#fef2f2",
    color: "#b91c1c",
    border: "#fecaca",
    icon: <AlertTriangle size={11} />,
  },
};

const STATUS_FILTERS = [
  { key: "ALL", label: "Tất cả trạng thái" },
  { key: "PUBLISHED", label: "Đã xuất bản" },
  { key: "REVIEW", label: "Đang xem xét" },
  { key: "DRAFT", label: "Bản nháp" },
  { key: "APPROVED", label: "Đã phê duyệt" },
  { key: "REJECTED", label: "Bị từ chối" },
];

function getMatchingSnippet(content: string | undefined | null, query: string): string | null {
  if (!content || !query.trim()) return null;
  const q = query.trim().toLowerCase();
  const lowerContent = content.toLowerCase();
  const idx = lowerContent.indexOf(q);
  if (idx === -1) return null;

  const start = Math.max(0, idx - 45);
  const end = Math.min(content.length, idx + q.length + 55);
  let snippet = content.slice(start, end).replace(/\r?\n|\r/g, " ");
  if (start > 0) snippet = "..." + snippet;
  if (end < content.length) snippet = snippet + "...";
  return snippet;
}

function highlightMatch(text: string | null | undefined, query: string): React.ReactNode {
  if (!text) return "";
  if (!query.trim()) return text;
  const escaped = query.trim().replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const parts = text.split(new RegExp(`(${escaped})`, "gi"));
  return parts.map((part, i) =>
    part.toLowerCase() === query.trim().toLowerCase() ? (
      <mark
        key={i}
        style={{
          background: "#fef08a",
          color: "#854d0e",
          padding: "1px 3px",
          borderRadius: 3,
          fontWeight: 600,
        }}
      >
        {part}
      </mark>
    ) : (
      part
    )
  );
}

function DocumentListPageContent() {
  const searchParams = useSearchParams();
  const router = useRouter();
  const { roles } = useSession();
  const isStaffOnly = roles.includes("STAFF") && !roles.includes("DEVELOPER") && !roles.includes("TECH_LEAD") && !roles.includes("ADMIN");
  const initialCollectionId = searchParams.get("collectionId");

  const [documents, setDocuments] = useState<DocumentItem[]>([]);
  const [collections, setCollections] = useState<DocCollection[]>([]);
  const [collectionOwners, setCollectionOwners] = useState<CollectionOwnerItem[]>([]);
  const [repos, setRepos] = useState<RepoItem[]>([]);
  const [templates, setTemplates] = useState<DocTemplateDto[]>([]);
  const [selectedCollectionId, setSelectedCollectionId] = useState<number | null>(
    initialCollectionId ? parseInt(initialCollectionId, 10) : null
  );

  const [selectedStatus, setSelectedStatus] = useState<string>("ALL");
  const [selectedTemplateId, setSelectedTemplateId] = useState<string>("ALL");
  const [searchQuery, setSearchQuery] = useState("");
  const [selectedRepoId, setSelectedRepoId] = useState<string>("ALL");

  const [loading, setLoading] = useState(true);
  const [refreshing, setRefreshing] = useState(false);
  const [toast, setToast] = useState<{ type: "success" | "error" | "info"; message: string } | null>(null);

  // Modal tạo / chỉnh sửa Bộ sưu tập & Phân quyền chủ sở hữu
  const [showCreateCollectionModal, setShowCreateCollectionModal] = useState(false);
  const [editingCollection, setEditingCollection] = useState<DocCollection | null>(null);
  const [newColName, setNewColName] = useState("");
  const [newColModuleTag, setNewColModuleTag] = useState("");
  const [newColDesc, setNewColDesc] = useState("");
  const [newColOwnerId, setNewColOwnerId] = useState<string>("");
  const [newColDocIds, setNewColDocIds] = useState<number[]>([]);
  const [colDocFilter, setColDocFilter] = useState("");
  const [creatingCol, setCreatingCol] = useState(false);
  const [assigningDocId, setAssigningDocId] = useState<number | null>(null);

  // Modal xác nhận xóa tài liệu
  const [docToDelete, setDocToDelete] = useState<DocumentItem | null>(null);
  const [deletingDoc, setDeletingDoc] = useState(false);

  // Modal xác nhận xóa Bộ sưu tập
  const [collectionToDelete, setCollectionToDelete] = useState<DocCollection | null>(null);
  const [collectionToRollback, setCollectionToRollback] = useState<DocCollection | null>(null);
  const [rollbackAt, setRollbackAt] = useState("");
  const [rollbackReason, setRollbackReason] = useState("");
  const [rollingBackCollection, setRollingBackCollection] = useState(false);
  const [deletingCol, setDeletingCol] = useState(false);

  // Modal kiểm tra tính toàn vẹn Hash Chain
  const [integrityDoc, setIntegrityDoc] = useState<{
    doc: DocumentItem;
    result: IntegrityCheckResult;
  } | null>(null);
  const [verifyingDocId, setVerifyingDocId] = useState<number | null>(null);

  // Modal 1: Upload tài liệu từ máy tính (Word .docx, Markdown .md)
  const [showUploadModal, setShowUploadModal] = useState(false);
  const [uploadFile, setUploadFile] = useState<File | null>(null);
  const [uploadRepoId, setUploadRepoId] = useState<string>("");
  const [uploadTitle, setUploadTitle] = useState("");
  const [uploadTargetPath, setUploadTargetPath] = useState("");
  const [uploading, setUploading] = useState(false);

  // Modal 2: Liên kết nguồn ngoài chuẩn (chỉ giữ Google Docs & Confluence)
  const [showMcpModal, setShowMcpModal] = useState(false);
  const [mcpPlatform, setMcpPlatform] = useState<"GOOGLE_DOCS" | "CONFLUENCE">("GOOGLE_DOCS");
  const [mcpRepoId, setMcpRepoId] = useState<string>("");
  const [mcpTitle, setMcpTitle] = useState("");
  const [mcpTargetPath, setMcpTargetPath] = useState("");
  const [mcpUrlOrId, setMcpUrlOrId] = useState("");
  const [mcpApiToken, setMcpApiToken] = useState("");
  const [showMcpToken, setShowMcpToken] = useState(false);
  const [mcpConnecting, setMcpConnecting] = useState(false);

  // Tự động mở modal MCP khi URL có ?tab=mcp
  useEffect(() => {
    if (searchParams.get("tab") === "mcp") {
      setShowMcpModal(true);
    }
  }, [searchParams]);

  // Hiển thị thông báo
  const notify = useCallback((type: "success" | "error" | "info", message: string) => {
    setToast({ type, message });
    setTimeout(() => setToast(null), 4000);
  }, []);

  // Nạp dữ liệu từ backend
  const loadData = useCallback(async () => {
    try {
      setRefreshing(true);
      const [docs, cols, owners, rps, tmpls] = await Promise.all([
        documentService.getDocuments().catch((e) => {
          console.warn("[TaiLieu] Backend chưa sẵn sàng trả về tài liệu:", e);
          return [];
        }),
        documentService.getCollections().catch(() => []),
        documentService.getCollectionOwners().catch(() => []),
        repoService.getRepositories().catch(() => []),
        templateService.getTemplates().catch(() => []),
      ]);
      const sortedDocs = [...docs].sort((a, b) => {
        const timeA = a.updatedAt ? new Date(a.updatedAt).getTime() : 0;
        const timeB = b.updatedAt ? new Date(b.updatedAt).getTime() : 0;
        return timeB - timeA;
      });
      setDocuments(sortedDocs);
      setCollections(cols);
      setCollectionOwners(owners || []);
      setRepos(rps);
      setTemplates(tmpls || []);
    } catch (err: any) {
      console.error("Lỗi nạp dữ liệu:", err);
      notify("error", "Không thể nạp dữ liệu tài liệu: " + (err.response?.data?.message || err.message));
    } finally {
      setLoading(false);
      setRefreshing(false);
    }
  }, [notify]);

  useEffect(() => {
    loadData();
  }, [loadData]);

  const linkedDocId = searchParams.get("docId");
  const [linkedPreview, setLinkedPreview] = useState<DocumentDetail | null>(null);

  useEffect(() => {
    if (!linkedDocId || loading) return;
    const id = Number(linkedDocId);
    if (!Number.isFinite(id) || id <= 0) return;
    const found = documents.find((doc) => doc.docId === id);
    if (found) {
      setSelectedCollectionId(found.collectionId ?? null);
      setSelectedStatus("ALL");
      setSelectedTemplateId("ALL");
      setSelectedRepoId("ALL");
      setSearchQuery("");
    }
    let cancelled = false;
    documentService.getDocumentById(id).then((detail) => {
      if (cancelled) return;
      setLinkedPreview(detail);
      if (detail.collectionId) setSelectedCollectionId(detail.collectionId);
    }).catch(() => {
      if (!cancelled) notify("error", "Không mở được tài liệu từ liên kết docId.");
    });
    return () => {
      cancelled = true;
    };
  }, [linkedDocId, loading, documents, notify]);

  useEffect(() => {
    if (!linkedDocId || loading) return;
    document.getElementById(`doc-row-${linkedDocId}`)?.scrollIntoView({ block: "center" });
  }, [linkedDocId, loading, documents, selectedCollectionId]);

  // Map repoId thành repoName
  const repoMap = useMemo(() => {
    const map = new Map<number, string>();
    repos.forEach((r) => map.set(r.repositoryId, r.repoFullName || r.repoName));
    return map;
  }, [repos]);

  // Map collectionId thành collectionName
  const collectionMap = useMemo(() => {
    const map = new Map<number, string>();
    collections.forEach((c) => map.set(c.id, c.name));
    return map;
  }, [collections]);

  // Map templateId thành DocTemplateDto
  const templateMap = useMemo(() => {
    const map = new Map<number, DocTemplateDto>();
    templates.forEach((t) => map.set(t.id, t));
    return map;
  }, [templates]);

  // Đếm số lượng tài liệu theo từng trạng thái phê duyệt
  const statusCounts = useMemo(() => {
    const counts: Record<string, number> = {
      ALL: documents.length,
      PUBLISHED: 0,
      REVIEW: 0,
      DRAFT: 0,
      APPROVED: 0,
      REJECTED: 0,
    };
    documents.forEach((d) => {
      if (d.status === "PUBLISHED") counts.PUBLISHED++;
      else if (d.status === "UNDER_REVIEW_STAFF" || d.status === "UNDER_REVIEW_MANAGER") counts.REVIEW++;
      else if (d.status === "DRAFT") counts.DRAFT++;
      else if (d.status === "APPROVED") counts.APPROVED++;
      else if (d.status === "REJECTED") counts.REJECTED++;
    });
    return counts;
  }, [documents]);

  // Kiểm tra có bất kỳ bộ lọc hoặc từ khóa nào đang hoạt động
  const hasActiveFilters =
    searchQuery.trim() !== "" ||
    selectedStatus !== "ALL" ||
    selectedTemplateId !== "ALL" ||
    selectedRepoId !== "ALL" ||
    selectedCollectionId !== null;

  // Đặt lại toàn bộ bộ lọc về mặc định
  const handleResetFilters = () => {
    setSearchQuery("");
    setSelectedStatus("ALL");
    setSelectedTemplateId("ALL");
    setSelectedRepoId("ALL");
    setSelectedCollectionId(null);
  };

  // Lọc tài liệu theo Collection, Status, Template, Repo và Tìm kiếm toàn văn tức thì
  const filteredDocs = useMemo(() => {
    const q = searchQuery.toLowerCase().trim();

    return documents
      .filter((doc) => {
        // 1. Lọc theo collection
      if (selectedCollectionId !== null) {
        if (doc.collectionId !== selectedCollectionId) return false;
      }

        // 2. Lọc theo trạng thái phê duyệt
      if (selectedStatus === "DRAFT" && doc.status !== "DRAFT") return false;
      if (
        selectedStatus === "REVIEW" &&
        doc.status !== "UNDER_REVIEW_STAFF" &&
        doc.status !== "UNDER_REVIEW_MANAGER"
      ) {
        return false;
      }
      if (selectedStatus === "APPROVED" && doc.status !== "APPROVED") return false;
      if (selectedStatus === "PUBLISHED" && doc.status !== "PUBLISHED") return false;
        if (selectedStatus === "REJECTED" && doc.status !== "REJECTED") return false;

        // 3. Lọc theo loại mẫu tài liệu (template)
        if (selectedTemplateId !== "ALL") {
          if (selectedTemplateId === "NONE") {
            if (doc.templateId !== null && doc.templateId !== undefined) return false;
          } else {
            const tmplIdNum = parseInt(selectedTemplateId, 10);
            if (doc.templateId !== tmplIdNum) return false;
          }
        }

        // 4. Lọc theo repo
      if (selectedRepoId !== "ALL" && doc.repoId !== parseInt(selectedRepoId, 10)) {
        return false;
      }

        // 5. Tìm kiếm toàn văn tức thì (Full-Text Search):
        // Khớp trong tiêu đề, file path, nội dung tóm tắt/markdown, nguồn hoặc tên repo
        if (q) {
          const titleMatch = doc.title ? doc.title.toLowerCase().includes(q) : false;
        const pathMatch = doc.targetPath ? doc.targetPath.toLowerCase().includes(q) : false;
          const contentMatch = doc.latestVersion?.content
            ? doc.latestVersion.content.toLowerCase().includes(q)
            : false;
          const sourceMatch = doc.sourceType ? doc.sourceType.toLowerCase().includes(q) : false;
          const repoName = repoMap.get(doc.repoId)?.toLowerCase() || "";
          const repoMatch = repoName.includes(q);

          if (!titleMatch && !pathMatch && !contentMatch && !sourceMatch && !repoMatch) {
            return false;
          }
      }

      return true;
      })
      .sort((a, b) => {
      const timeA = a.updatedAt ? new Date(a.updatedAt).getTime() : 0;
      const timeB = b.updatedAt ? new Date(b.updatedAt).getTime() : 0;
      return timeB - timeA;
    });
  }, [
    documents,
    selectedCollectionId,
    selectedStatus,
    selectedTemplateId,
    selectedRepoId,
    searchQuery,
    repoMap,
  ]);

  // Mở modal Tạo mới Bộ sưu tập
  const openCreateCollectionModal = () => {
    setEditingCollection(null);
    setNewColName("");
    setNewColModuleTag("");
    setNewColDesc("");
    setNewColOwnerId("");
    setNewColDocIds([]);
    setColDocFilter("");
    setShowCreateCollectionModal(true);
  };

  // Mở modal Chỉnh sửa Bộ sưu tập & Phân quyền chủ sở hữu
  const openEditCollectionModal = (col: DocCollection) => {
    setEditingCollection(col);
    setNewColName(col.name || "");
    setNewColModuleTag(col.moduleTag || "");
    setNewColDesc(col.description || "");
    setNewColOwnerId(col.ownerId ? String(col.ownerId) : "");
    const assignedDocIds = documents
      .filter((d) => d.collectionId === col.id)
      .map((d) => d.docId);
    setNewColDocIds(assignedDocIds);
    setColDocFilter("");
    setShowCreateCollectionModal(true);
  };

  // Xử lý tạo mới hoặc cập nhật Bộ sưu tập & Phân quyền chủ sở hữu
  const handleCreateCollection = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!newColName.trim()) {
      notify("error", "Vui lòng nhập tên bộ sưu tập!");
      return;
    }

    const selectedOwner = collectionOwners.find((o) => String(o.userId) === newColOwnerId);
    const payload = {
      name: newColName.trim(),
      moduleTag: newColModuleTag.trim() || undefined,
      description: newColDesc.trim() || undefined,
      ownerId: selectedOwner ? selectedOwner.userId : null,
      ownerName: selectedOwner ? selectedOwner.fullName : undefined,
      ownerEmail: selectedOwner ? selectedOwner.email : undefined,
      ownerRole: selectedOwner ? selectedOwner.role : undefined,
      documentIds: newColDocIds,
    };

    setCreatingCol(true);
    try {
      if (editingCollection) {
        const updated = await documentService.updateCollection(editingCollection.id, payload);
        setCollections((prev) => prev.map((c) => (c.id === updated.id ? updated : c)));
        const selectedDocSet = new Set(newColDocIds);
        setDocuments((prev) =>
          prev.map((d) => {
            if (selectedDocSet.has(d.docId)) {
              return { ...d, collectionId: updated.id };
            }
            if (d.collectionId === updated.id && !selectedDocSet.has(d.docId)) {
              return { ...d, collectionId: null };
            }
            return d;
          })
        );
        notify(
          "success",
          `Đã cập nhật bộ sưu tập "${updated.name}"${updated.ownerName ? ` (Phụ trách: ${updated.ownerName})` : ""}`
        );
      } else {
        const created = await documentService.createCollection(payload);
        setCollections((prev) => [...prev, created]);
        setSelectedCollectionId(created.id);
        if (newColDocIds.length > 0) {
          const selectedDocSet = new Set(newColDocIds);
          setDocuments((prev) =>
            prev.map((d) => (selectedDocSet.has(d.docId) ? { ...d, collectionId: created.id } : d))
          );
        }
        notify(
          "success",
          `Đã tạo bộ sưu tập "${created.name}"${created.ownerName ? ` · Phụ trách: ${created.ownerName}` : ""}`
        );
      }
      setShowCreateCollectionModal(false);
      setEditingCollection(null);
    } catch (err: any) {
      notify(
        "error",
        (editingCollection ? "Cập nhật" : "Tạo") +
          " bộ sưu tập thất bại: " +
          (err.response?.data?.message || err.message)
      );
    } finally {
      setCreatingCol(false);
    }
  };

  // Xử lý gán hoặc gỡ trực tiếp 1 tài liệu vào/khỏi Bộ sưu tập ngay từ dòng tài liệu
  const handleAssignDocToCollection = async (doc: DocumentItem, targetColId: number | null) => {
    setAssigningDocId(doc.docId);
    try {
      await documentService.assignDocumentCollection(doc.docId, targetColId);
      setDocuments((prev) =>
        prev.map((d) => (d.docId === doc.docId ? { ...d, collectionId: targetColId } : d))
      );
      const targetColName = targetColId ? collectionMap.get(targetColId) : null;
      notify(
        "success",
        targetColName
          ? `Đã gán "${doc.title}" vào bộ sưu tập "${targetColName}"`
          : `Đã gỡ "${doc.title}" khỏi bộ sưu tập`
      );
    } catch (err: any) {
      notify("error", "Cập nhật bộ sưu tập thất bại: " + (err.response?.data?.message || err.message));
    } finally {
      setAssigningDocId(null);
    }
  };

  // Xử lý Upload tài liệu từ máy tính (.docx, .md)
  const handleUploadDocument = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!uploadRepoId) {
      notify("error", "Vui lòng chọn Repository liên kết");
      return;
    }
    if (!uploadFile) {
      notify("error", "Vui lòng chọn tệp tin từ máy tính");
      return;
    }
    if (!uploadTitle.trim()) {
      notify("error", "Vui lòng nhập tiêu đề tài liệu");
      return;
    }

    try {
      setUploading(true);
      const isDocx = uploadFile.name.toLowerCase().endsWith(".docx");
      if (isDocx) {
        const formData = new FormData();
        formData.append("file", uploadFile);
        formData.append("repoId", uploadRepoId);
        formData.append("title", uploadTitle.trim());
        if (uploadTargetPath.trim()) {
          formData.append("targetPath", uploadTargetPath.trim());
        }
        const created = await documentService.importDocx(formData);
        notify("success", `Nạp thành công file Word: "${created.title}"! Đang mở không gian làm việc...`);
        setShowUploadModal(false);
        setUploadFile(null);
        setUploadTitle("");
        setUploadTargetPath("");
        router.push(`/tai-lieu-cua-toi/editor?docId=${created.docId}`);
        return;
      } else {
        const textContent = await uploadFile.text();
        const created = await documentService.importExternalDoc({
          repoId: Number(uploadRepoId),
          title: uploadTitle.trim(),
          targetPath: uploadTargetPath.trim() || `docs/${uploadFile.name}`,
          sourceType: "MARKDOWN",
          sourceUrlOrId: uploadFile.name,
          content: textContent,
        });
        notify("success", `Nạp thành công file Markdown: "${created.title}"! Đang mở không gian làm việc...`);
        setShowUploadModal(false);
        setUploadFile(null);
        setUploadTitle("");
        setUploadTargetPath("");
        router.push(`/tai-lieu-cua-toi/editor?docId=${created.docId}`);
        return;
      }
    } catch (err: any) {
      notify("error", "Upload thất bại: " + (err.response?.data?.message || err.message));
    } finally {
      setUploading(false);
    }
  };

  // Xử lý nạp tài liệu từ MCP (Google Docs, Confluence, Jira)
  const handleMcpDocument = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!mcpRepoId) {
      notify("error", "Vui lòng chọn Repository liên kết");
      return;
    }
    if (!mcpTitle.trim()) {
      notify("error", "Vui lòng nhập tiêu đề tài liệu");
      return;
    }
    if (!mcpUrlOrId.trim()) {
      notify("error", "Vui lòng nhập URL hoặc ID của nền tảng MCP");
      return;
    }

    try {
      setMcpConnecting(true);
      const created = await documentService.importExternalDoc({
        repoId: Number(mcpRepoId),
        title: mcpTitle.trim(),
        targetPath: mcpTargetPath.trim() || undefined,
        sourceType: mcpPlatform,
        sourceUrlOrId: mcpUrlOrId.trim(),
        apiToken: mcpApiToken.trim() || undefined,
      });
      notify("success", `Kết nối ngoài thành công: "${created.title}"! Đang mở không gian làm việc...`);

      setShowMcpModal(false);
      setMcpTitle("");
      setMcpTargetPath("");
      setMcpUrlOrId("");
      setMcpApiToken("");
      setShowMcpToken(false);
      router.push(`/tai-lieu-cua-toi/editor?docId=${created.docId}`);
      return;
    } catch (err: any) {
      notify("error", "Kết nối ngoài thất bại: " + (err.response?.data?.message || err.message));
    } finally {
      setMcpConnecting(false);
    }
  };

  // Xử lý Gửi review nhanh từ danh sách
  const handleQuickSubmitReview = async (doc: DocumentItem) => {
    try {
      const updated = await documentService.submitForReview(doc.docId);
      setDocuments((prev) => prev.map((d) => (d.docId === doc.docId ? updated : d)));
      notify("success", `Tài liệu "${doc.title}" đã được gửi để review (Chờ Staff duyệt)!`);
    } catch (err: any) {
      notify("error", "Gửi review thất bại: " + (err.response?.data?.message || err.message));
    }
  };

  // Xử lý Xóa tài liệu
  const handleDeleteDocument = async () => {
    if (!docToDelete) return;
    setDeletingDoc(true);
    try {
      await documentService.deleteDocument(docToDelete.docId);
      setDocuments((prev) => prev.filter((d) => d.docId !== docToDelete.docId));
      notify("success", `Đã xóa tài liệu: ${docToDelete.title}`);
      setDocToDelete(null);
    } catch (err: any) {
      notify("error", "Xóa tài liệu thất bại: " + (err.response?.data?.message || err.message));
    } finally {
      setDeletingDoc(false);
    }
  };

  // Xử lý Xóa bộ sưu tập
  const handleDeleteCollection = async () => {
    if (!collectionToDelete) return;
    setDeletingCol(true);
    try {
      await documentService.deleteCollection(collectionToDelete.id);
      setCollections((prev) => prev.filter((c) => c.id !== collectionToDelete.id));
      if (selectedCollectionId === collectionToDelete.id) {
        setSelectedCollectionId(null);
      }
      setDocuments((prev) =>
        prev.map((d) => (d.collectionId === collectionToDelete.id ? { ...d, collectionId: null } : d))
      );
      notify("success", `Đã xóa bộ sưu tập: ${collectionToDelete.name}`);
      setCollectionToDelete(null);
    } catch (err: any) {
      notify("error", "Xóa bộ sưu tập thất bại: " + (err.response?.data?.message || err.message));
    } finally {
      setDeletingCol(false);
    }
  };

  // Kiểm tra chuỗi băm Anti-Tamper
  const handleVerifyIntegrity = async (doc: DocumentItem) => {
    setVerifyingDocId(doc.docId);
    try {
      const result = await documentService.verifyIntegrity(doc.docId);
      setIntegrityDoc({ doc, result });
    } catch (err: any) {
      notify("error", "Không thể kiểm tra băm: " + (err.response?.data?.message || err.message));
    } finally {
      setVerifyingDocId(null);
    }
  };

  return (
    <AppShell>
      {/* Toast Notification */}
      {toast && (
        <div
          style={{
            position: "fixed",
            top: 20,
            right: 20,
            zIndex: 9999,
            display: "flex",
            alignItems: "center",
            gap: 10,
            padding: "12px 18px",
            borderRadius: 8,
            boxShadow: "0 4px 12px rgba(0,0,0,0.15)",
            background: toast.type === "success" ? "#065f46" : toast.type === "error" ? "#991b1b" : "#1e293b",
            color: "#ffffff",
            fontSize: 13,
            fontWeight: 500,
            animation: "fadeIn 200ms ease",
          }}
        >
          {toast.type === "success" && <CheckCircle2 size={16} />}
          {toast.type === "error" && <AlertTriangle size={16} />}
          {toast.type === "info" && <Clock size={16} />}
          <span>{toast.message}</span>
        </div>
      )}

      {linkedPreview && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            zIndex: 80,
            background: "rgba(15, 23, 42, 0.45)",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            padding: 24,
          }}
          onClick={() => setLinkedPreview(null)}
        >
          <div
            className="ld-card"
            style={{ width: "min(760px, 100%)", maxHeight: "80vh", overflow: "auto", padding: 20, background: "#fff" }}
            onClick={(event) => event.stopPropagation()}
          >
            <div style={{ display: "flex", justifyContent: "space-between", gap: 12, alignItems: "center" }}>
              <div>
                <p style={{ margin: 0, fontSize: 12, color: "#64748b" }}>Mở từ liên kết docId</p>
                <h2 style={{ margin: "4px 0 0", fontSize: 18 }}>{linkedPreview.title}</h2>
              </div>
              <button type="button" className="ld-btn ld-btn-secondary" onClick={() => setLinkedPreview(null)}>
                Đóng
              </button>
            </div>
            <pre style={{ marginTop: 16, whiteSpace: "pre-wrap", fontSize: 13, lineHeight: 1.6, color: "#1e293b" }}>
              {linkedPreview.latestVersion?.content || linkedPreview.versionHistory?.[0]?.content || "Tài liệu chưa có nội dung."}
            </pre>
            <div style={{ display: "flex", justifyContent: "flex-end", marginTop: 12 }}>
              <Link href={`/tai-lieu-cua-toi/editor?docId=${linkedPreview.docId}`} className="ld-btn ld-btn-primary">
                <Edit3 size={14} />
                <span>Mở trong Editor</span>
              </Link>
            </div>
          </div>
        </div>
      )}

      {/* Tiêu đề Trang & Nút Làm mới duy nhất ở trên */}
      <div className="ld-page-header" style={{ marginBottom: 16 }}>
        <div>
          <h1 className="ld-page-title" style={{ margin: 0 }}>Quản Lí Tài Liệu</h1>
        </div>
        <div>
          <button
            type="button"
            onClick={loadData}
            disabled={refreshing}
            className="ld-btn ld-btn-secondary"
            title="Tải lại danh sách"
          >
            <RefreshCw size={14} className={refreshing ? "animate-spin" : ""} />
            <span>Làm mới</span>
          </button>
        </div>
      </div>

      {/* Thanh công cụ hành động phía dưới Document Workspace */}
      {isStaffOnly ? (
        <div
          style={{
            display: "flex",
            gap: 10,
            flexWrap: "wrap",
            alignItems: "center",
            justifyContent: "space-between",
            marginBottom: 20,
            padding: "10px 14px",
            borderRadius: 8,
            background: "#ecfdf5",
            border: "1px solid #a7f3d0",
            fontSize: 13,
            color: "#065f46",
          }}
        >
          <span>
            🛡️ <strong>Chế độ Thẩm định &amp; Tra cứu:</strong> Bạn có quyền xem toàn bộ tài liệu, kiểm tra toàn vẹn chuỗi băm SHA-256 và đối chiếu lịch sử phiên bản.
          </span>
          <Link href="/hang-doi-xem-xet" className="ld-btn ld-btn-primary ld-btn-sm">
            <span>Mở Hàng đợi xem xét</span>
          </Link>
        </div>
      ) : (
        <div
          style={{
            display: "flex",
            gap: 10,
            flexWrap: "wrap",
            alignItems: "center",
            marginBottom: 20,
          }}
        >
          <button
            type="button"
            onClick={() => setShowUploadModal(true)}
            className="ld-btn ld-btn-primary"
            style={{ background: "#0284c7", borderColor: "#0284c7" }}
            title="Upload tài liệu (.docx, .md) từ máy tính"
          >
            <Upload size={15} />
            <span>Upload tài liệu</span>
          </button>

          <button
            type="button"
            onClick={() => setShowMcpModal(true)}
            className="ld-btn"
            style={{
              borderColor: "#6366f1",
              color: "#4338ca",
              background: "#eef2ff",
              fontWeight: 500,
              display: "inline-flex",
              alignItems: "center",
              gap: 6,
            }}
            title="Kết nối đọc tài liệu từ nguồn ngoài"
          >
            <Globe size={15} style={{ color: "#6366f1" }} />
            <span>Kết nối ngoài</span>
          </button>

          <Link href="/tai-lieu-cua-toi/editor" className="ld-btn ld-btn-primary">
            <Plus size={15} />
            <span>Soạn thủ công</span>
          </Link>
        </div>
      )}

      {/* DANH SÁCH BỘ SƯU TẬP (COLLECTIONS BAR) */}
      <div style={{ marginBottom: 20 }}>
        <div
          style={{
            display: "flex",
            justifyContent: "space-between",
            alignItems: "center",
            marginBottom: 10,
          }}
        >
          <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
            <Folder size={16} style={{ color: "var(--color-accent)" }} />
            <span style={{ fontSize: 13, fontWeight: 600, color: "var(--color-text-primary)" }}>
              BỘ SƯU TẬP
            </span>
            <span
              style={{
                fontSize: 11,
                background: "var(--color-muted)",
                color: "var(--color-text-secondary)",
                padding: "2px 8px",
                borderRadius: 12,
              }}
            >
              {collections.length} bộ sưu tập
            </span>
          </div>

          {!isStaffOnly && (
            <button
              type="button"
              onClick={openCreateCollectionModal}
              className="ld-btn ld-btn-ghost ld-btn-sm"
              style={{ color: "var(--color-accent)", fontWeight: 500 }}
            >
              <FolderPlus size={14} />
              <span>+ Tạo bộ sưu tập mới</span>
            </button>
          )}
        </div>

        {/* Thanh Cuộn Ngang Các Thẻ Bộ Sưu Tập */}
        <div
          style={{
            display: "flex",
            gap: 10,
            overflowX: "auto",
            paddingBottom: 6,
          }}
        >
          {/* Nút "Tất cả tài liệu" */}
          <div
            onClick={() => setSelectedCollectionId(null)}
            className="ld-card"
            style={{
              padding: "10px 14px",
              minWidth: 150,
              cursor: "pointer",
              border:
                selectedCollectionId === null
                  ? "2px solid var(--color-accent)"
                  : "1px solid var(--color-border)",
              background: selectedCollectionId === null ? "var(--color-accent-subtle)" : "#ffffff",
              transition: "all 150ms ease",
              flexShrink: 0,
            }}
          >
            <div style={{ display: "flex", alignItems: "center", gap: 8, marginBottom: 4 }}>
              <Layers
                size={14}
                style={{ color: selectedCollectionId === null ? "var(--color-accent)" : "#64748b" }}
              />
              <span
                style={{
                  fontSize: 13,
                  fontWeight: selectedCollectionId === null ? 600 : 500,
                  color: selectedCollectionId === null ? "var(--color-accent-dark)" : "#0f172a",
                }}
              >
                Tất cả tài liệu
              </span>
            </div>
            <p style={{ fontSize: 11, color: "var(--color-text-secondary)", margin: 0 }}>
              {documents.length} tài liệu trong hệ thống
            </p>
          </div>

          {/* Các Collection cụ thể */}
          {collections.map((col) => {
            const isSelected = selectedCollectionId === col.id;
            const count = documents.filter((d) => d.collectionId === col.id).length;
            return (
              <div
                key={col.id}
                onClick={() => setSelectedCollectionId(col.id)}
                className="ld-card"
                style={{
                  padding: "10px 14px",
                  minWidth: 230,
                  maxWidth: 310,
                  cursor: "pointer",
                  border: isSelected ? "2px solid var(--color-accent)" : "1px solid var(--color-border)",
                  background: isSelected ? "var(--color-accent-subtle)" : "#ffffff",
                  transition: "all 150ms ease",
                  flexShrink: 0,
                }}
              >
                <div
                  style={{
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    gap: 6,
                    marginBottom: 4,
                  }}
                >
                  <div style={{ display: "flex", alignItems: "center", gap: 6, minWidth: 0, flex: 1 }}>
                    <Folder
                      size={14}
                      style={{ color: isSelected ? "var(--color-accent)" : "#0284c7", flexShrink: 0 }}
                    />
                    <span
                      style={{
                        fontSize: 13,
                        fontWeight: isSelected ? 600 : 500,
                        color: isSelected ? "var(--color-accent-dark)" : "#0f172a",
                        whiteSpace: "nowrap",
                        overflow: "hidden",
                        textOverflow: "ellipsis",
                      }}
                      title={col.name}
                    >
                      {col.name}
                    </span>
                    {col.moduleTag && (
                      <span
                        style={{
                          fontSize: 10,
                          fontWeight: 600,
                          background: "#e0f2fe",
                          color: "#0369a1",
                          padding: "1px 6px",
                          borderRadius: 4,
                          flexShrink: 0,
                        }}
                      >
                        {col.moduleTag}
                      </span>
                    )}
                  </div>
                  <div style={{ display: "flex", alignItems: "center", gap: 2, flexShrink: 0 }}>
                    <button
                      type="button"
                      onClick={(e) => {
                        e.stopPropagation();
                        openEditCollectionModal(col);
                      }}
                      title="Chỉnh sửa bộ sưu tập & Phân quyền chủ sở hữu"
                      style={{
                        background: "transparent",
                        border: "none",
                        color: "#64748b",
                        cursor: "pointer",
                        padding: "2px 4px",
                        borderRadius: 4,
                        display: "inline-flex",
                        alignItems: "center",
                        justifyContent: "center",
                        lineHeight: 1,
                        transition: "all 120ms ease",
                      }}
                    >
                      <Edit3 size={12} />
                    </button>
                    <button
                      type="button"
                      onClick={(e) => {
                        e.stopPropagation();
                        setCollectionToDelete(col);
                      }}
                      title="Xóa bộ sưu tập"
                      style={{
                        background: "transparent",
                        border: "none",
                        color: "#94a3b8",
                        cursor: "pointer",
                        padding: "2px 4px",
                        borderRadius: 4,
                        display: "inline-flex",
                        alignItems: "center",
                        justifyContent: "center",
                        lineHeight: 1,
                        transition: "all 120ms ease",
                      }}
                      onMouseEnter={(e) => {
                        (e.currentTarget as HTMLElement).style.color = "#ef4444";
                        (e.currentTarget as HTMLElement).style.background = "#fee2e2";
                      }}
                      onMouseLeave={(e) => {
                        (e.currentTarget as HTMLElement).style.color = "#94a3b8";
                        (e.currentTarget as HTMLElement).style.background = "transparent";
                      }}
                    >
                      <Trash2 size={13} />
                    </button>
                  </div>
                </div>
                <p
                  style={{
                    fontSize: 11,
                    color: "var(--color-text-secondary)",
                    margin: "0 0 4px 0",
                    whiteSpace: "nowrap",
                    overflow: "hidden",
                    textOverflow: "ellipsis",
                  }}
                  title={col.description || ""}
                >
                  {count} tài liệu · {col.description || "Chưa có mô tả"}
                </p>
                <div
                  style={{
                    display: "flex",
                    alignItems: "center",
                    gap: 4,
                    fontSize: 11,
                    color: col.ownerName ? "#0f766e" : "#94a3b8",
                    fontWeight: col.ownerName ? 600 : 400,
                    whiteSpace: "nowrap",
                    overflow: "hidden",
                    textOverflow: "ellipsis",
                  }}
                  title={
                    col.ownerName
                      ? `Phụ trách: ${col.ownerName}${col.ownerEmail ? ` (${col.ownerEmail})` : ""}`
                      : "Chưa phân công người phụ trách"
                  }
                >
                  <UserCheck size={11} style={{ flexShrink: 0 }} />
                  <span style={{ overflow: "hidden", textOverflow: "ellipsis" }}>
                    Phụ trách: {col.ownerName || "Chưa phân công"}
                  </span>
                </div>
              </div>
            );
          })}
        </div>

        {/* Banner Thông tin Quản trị & Chủ sở hữu khi đang chọn 1 Bộ sưu tập */}
        {selectedCollectionId !== null && (() => {
          const activeCol = collections.find((c) => c.id === selectedCollectionId);
          if (!activeCol) return null;
          const activeCount = documents.filter((d) => d.collectionId === activeCol.id).length;
          return (
            <div
              className="ld-card"
              style={{
                marginTop: 10,
                padding: "12px 16px",
                background: "#f0fdf4",
                border: "1px solid #bbf7d0",
                display: "flex",
                alignItems: "center",
                justifyContent: "space-between",
                gap: 12,
                flexWrap: "wrap",
              }}
            >
              <div style={{ display: "flex", flexDirection: "column", gap: 4 }}>
                <div style={{ display: "flex", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
                  <Folder size={16} style={{ color: "#059669" }} />
                  <strong style={{ fontSize: 14, color: "#064e3b" }}>{activeCol.name}</strong>
                  {activeCol.moduleTag && (
                    <span
                      style={{
                        fontSize: 11,
                        fontWeight: 600,
                        background: "#dcfce7",
                        color: "#166534",
                        border: "1px solid #86efac",
                        padding: "1px 8px",
                        borderRadius: 9999,
                      }}
                    >
                      Phân hệ: {activeCol.moduleTag}
                    </span>
                  )}
                  <span
                    style={{
                      fontSize: 12,
                      fontWeight: 600,
                      background: "#ffffff",
                      color: "#0f766e",
                      border: "1px solid #99f6e4",
                      padding: "2px 10px",
                      borderRadius: 9999,
                      display: "inline-flex",
                      alignItems: "center",
                      gap: 5,
                    }}
                  >
                    <UserCheck size={12} />
                    <span>
                      Phụ trách: {activeCol.ownerName || "Chưa gán chủ sở hữu"}
                      {activeCol.ownerRole ? ` (${activeCol.ownerRole})` : ""}
                    </span>
                  </span>
                </div>
                <div style={{ fontSize: 12, color: "#166534" }}>
                  {activeCol.description || "Bộ sưu tập tài liệu theo phân hệ nghiệp vụ của dự án."} · Hiện có{" "}
                  <strong>{activeCount}</strong> tài liệu.
                </div>
              </div>
              <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
                <button
                  type="button"
                  onClick={() => {
                    setCollectionToRollback(activeCol);
                    setRollbackAt("");
                    setRollbackReason("");
                  }}
                  className="ld-btn ld-btn-secondary ld-btn-sm"
                  style={{ background: "#ffffff" }}
                >
                  <RotateCcw size={13} />
                  <span>Khôi phục về mốc thời gian</span>
                </button>
                <button
                  type="button"
                  onClick={async () => {
                    try {
                      const blob = await documentService.exportCollectionZip(activeCol.id);
                      saveBlob(blob, `${activeCol.name}-docs.zip`);
                      notify("success", "Đã tải gói ZIP các tài liệu đã duyệt.");
                    } catch (err: any) {
                      notify("error", "Không xuất được ZIP: " + (err.response?.data?.message || err.message));
                    }
                  }}
                  className="ld-btn ld-btn-secondary ld-btn-sm"
                  style={{ background: "#ffffff" }}
                  title="Tải ZIP tài liệu APPROVED và PUBLISHED, giữ nguyên thư mục"
                >
                  <Download size={13} />
                  <span>Tải ZIP đã duyệt</span>
                </button>
                <button
                  type="button"
                  onClick={() => openEditCollectionModal(activeCol)}
                  className="ld-btn ld-btn-secondary ld-btn-sm"
                  style={{ background: "#ffffff" }}
                >
                  <Edit3 size={13} />
                  <span>Chỉnh sửa & Phân quyền sở hữu</span>
                </button>
                <button
                  type="button"
                  onClick={() => setCollectionToDelete(activeCol)}
                  className="ld-btn ld-btn-ghost ld-btn-sm"
                  style={{ color: "#dc2626" }}
                >
                  <Trash2 size={13} />
                  <span>Xóa bộ sưu tập</span>
                </button>
              </div>
            </div>
          );
        })()}
      </div>

      {/* BỘ LỌC VÀ THANH TÌM KIẾM TÀI LIỆU */}
      <div
        className="ld-card"
        style={{
          padding: "16px 20px",
          marginBottom: 16,
          display: "flex",
          flexDirection: "column",
          gap: 14,
        }}
      >
        {/* Hàng 1: Ô Tìm kiếm Toàn văn tức thì */}
        <div style={{ display: "flex", gap: 10, alignItems: "center" }}>
          <div style={{ position: "relative", flex: 1 }}>
          <Search
              size={16}
            style={{
              position: "absolute",
                left: 14,
              top: "50%",
              transform: "translateY(-50%)",
                color: searchQuery ? "var(--color-accent)" : "var(--color-text-disabled)",
                transition: "color 150ms ease",
            }}
          />
          <input
            type="text"
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
              placeholder="Tìm kiếm tức thì theo từ khóa trong tiêu đề, nội dung tóm tắt hoặc đường dẫn file nguồn..."
            className="ld-input"
              style={{
                width: "100%",
                paddingLeft: 38,
                paddingRight: searchQuery ? 38 : 14,
                fontSize: 13,
                height: 40,
                borderRadius: 8,
              }}
          />
            {searchQuery && (
              <button
                type="button"
                onClick={() => setSearchQuery("")}
                style={{
                  position: "absolute",
                  right: 12,
                  top: "50%",
                  transform: "translateY(-50%)",
                  background: "transparent",
                  border: "none",
                  cursor: "pointer",
                  color: "#94a3b8",
                  padding: 4,
                  display: "inline-flex",
                  alignItems: "center",
                  justifyContent: "center",
                  borderRadius: "50%",
                }}
                title="Xóa từ khóa tìm kiếm"
              >
                <X size={14} />
              </button>
            )}
        </div>

          {hasActiveFilters && (
            <button
              type="button"
              onClick={handleResetFilters}
              className="ld-btn ld-btn-ghost ld-btn-sm"
              style={{
                display: "inline-flex",
                alignItems: "center",
                gap: 5,
                color: "#ef4444",
                whiteSpace: "nowrap",
                fontWeight: 500,
                padding: "8px 12px",
                height: 40,
                border: "1px solid #fecaca",
                borderRadius: 8,
                background: "#fef2f2",
              }}
              title="Đặt lại toàn bộ từ khóa và tiêu chí lọc"
            >
              <RotateCcw size={14} />
              <span>Đặt lại bộ lọc</span>
            </button>
          )}
        </div>

        {/* Hàng 2: Bộ lọc đa tiêu chí (Trạng thái, Loại mẫu tài liệu, Repository) */}
        <div
          style={{
            display: "flex",
            flexWrap: "wrap",
            gap: 12,
            alignItems: "center",
            justifyContent: "space-between",
          }}
        >
          {/* Lọc Trạng thái phê duyệt (Pills / Tabs kèm số lượng thực tế) */}
          <div style={{ display: "flex", gap: 6, flexWrap: "wrap", alignItems: "center" }}>
            <span style={{ fontSize: 12, fontWeight: 600, color: "var(--color-text-secondary)", marginRight: 2 }}>
              Trạng thái:
            </span>
            {STATUS_FILTERS.map((f) => {
              const isSelected = selectedStatus === f.key;
              const count = statusCounts[f.key as keyof typeof statusCounts] ?? 0;
              return (
            <button
              key={f.key}
              type="button"
              onClick={() => setSelectedStatus(f.key)}
              style={{
                    padding: "5px 10px",
                fontSize: 12,
                borderRadius: 6,
                    border: isSelected ? "1px solid var(--color-accent)" : "1px solid var(--color-border)",
                    background: isSelected ? "var(--color-accent-subtle)" : "#ffffff",
                    color: isSelected ? "var(--color-accent-dark)" : "var(--color-text-secondary)",
                    fontWeight: isSelected ? 600 : 400,
                cursor: "pointer",
                    display: "inline-flex",
                    alignItems: "center",
                    gap: 6,
                transition: "all 120ms ease",
              }}
            >
                  <span>{f.label}</span>
                  <span
                    style={{
                      fontSize: 10,
                      fontWeight: 600,
                      padding: "1px 5px",
                      borderRadius: 10,
                      background: isSelected ? "var(--color-accent)" : "#f1f5f9",
                      color: isSelected ? "#ffffff" : "#64748b",
                    }}
                  >
                    {count}
                  </span>
            </button>
              );
            })}
          </div>

          {/* Cụm Dropdown: Loại mẫu tài liệu (Template) & Kho lưu trữ (Repo) */}
          <div style={{ display: "flex", gap: 10, alignItems: "center", flexWrap: "wrap" }}>
            {/* Lọc Loại mẫu tài liệu */}
            <div style={{ minWidth: 210 }}>
              <select
                value={selectedTemplateId}
                onChange={(e) => setSelectedTemplateId(e.target.value)}
                className="ld-select"
                style={{ padding: "6px 10px", fontSize: 12, width: "100%", height: 34 }}
                title="Lọc theo loại mẫu tài liệu"
              >
                <option value="ALL">Tất cả mẫu tài liệu</option>
                <option value="NONE">Tự do (Không dùng template)</option>
                {templates.map((t) => (
                  <option key={t.id} value={String(t.id)}>
                    Mẫu: {t.name} ({t.type})
                  </option>
                ))}
              </select>
        </div>

        {/* Lọc Repo */}
            <div style={{ minWidth: 170 }}>
          <select
            value={selectedRepoId}
            onChange={(e) => setSelectedRepoId(e.target.value)}
            className="ld-select"
                style={{ padding: "6px 10px", fontSize: 12, width: "100%", height: 34 }}
                title="Lọc theo kho lưu trữ GitHub"
          >
            <option value="ALL">Tất cả Repository</option>
            {repos.map((r) => (
              <option key={r.repositoryId} value={r.repositoryId}>
                {r.repoFullName || r.repoName}
              </option>
            ))}
            </select>
            {selectedRepoId !== "ALL" && (
              <button
                type="button"
                onClick={async () => {
                  try {
                    const blob = await documentService.exportRepositoryZip(Number(selectedRepoId));
                    const repo = repos.find((item) => String(item.repositoryId) === selectedRepoId);
                    saveBlob(blob, `${repo?.repoName || "repository"}-docs.zip`);
                    notify("success", "Đã tải ZIP tài liệu đã duyệt của kho.");
                  } catch (err: any) {
                    notify("error", "Không xuất được ZIP kho: " + (err.response?.data?.message || err.message));
                  }
                }}
                className="ld-btn ld-btn-secondary ld-btn-sm"
                style={{ marginTop: 6, width: "100%" }}
                title="Tải ZIP tài liệu đã duyệt của kho đang lọc, kèm mục lục và OpenAPI Markdown"
              >
                <Download size={13} />
                <span>ZIP kho</span>
              </button>
            )}
            </div>
          </div>
        </div>

        {/* Hàng 3: Thống kê kết quả tìm kiếm thời gian thực */}
        <div
          style={{
            display: "flex",
            justifyContent: "space-between",
            alignItems: "center",
            paddingTop: 8,
            borderTop: "1px dashed var(--color-border)",
            fontSize: 12,
            color: "var(--color-text-secondary)",
          }}
        >
          <div>
            <span>Tìm thấy </span>
            <strong style={{ color: "var(--color-accent-dark)" }}>{filteredDocs.length}</strong>
            <span> / {documents.length} tài liệu</span>
            {searchQuery.trim() && (
              <span style={{ marginLeft: 8, color: "var(--color-text-primary)" }}>
                khớp từ khóa <em>&ldquo;{searchQuery.trim()}&rdquo;</em>
              </span>
            )}
            {selectedTemplateId !== "ALL" && (
              <span style={{ marginLeft: 8, color: "#6d28d9" }}>
                · Mẫu: {selectedTemplateId === "NONE" ? "Tự do" : templateMap.get(parseInt(selectedTemplateId, 10))?.name || selectedTemplateId}
              </span>
            )}
          </div>
        </div>
      </div>

      {/* DANH SÁCH BẢNG TÀI LIỆU */}
      <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
        {loading ? (
          <div className="ld-card" style={{ textAlign: "center", padding: "60px 0" }}>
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
            <p style={{ color: "var(--color-text-secondary)", fontSize: 13 }}>Đang tải danh sách tài liệu...</p>
          </div>
        ) : filteredDocs.length === 0 ? (
          selectedRepoId !== "ALL" && !documents.some((d) => String(d.repoId) === selectedRepoId) ? (
            <RepoDocGatePanel
              repoId={Number(selectedRepoId)}
              repoLabel={repoMap.get(Number(selectedRepoId))}
              compact
              onLinked={(created) => {
                notify("success", `Đã gắn tài liệu chính "${created.title}" cho Repository.`);
                router.push(`/workspace?docId=${created.docId}`);
              }}
            />
          ) : (
            <div
              className="ld-card"
              style={{
                textAlign: "center",
                padding: "60px 20px",
                color: "var(--color-text-secondary)",
              }}
            >
              <FileText size={48} style={{ color: "var(--color-text-disabled)", margin: "0 auto 16px" }} />
              <h3 style={{ fontSize: 16, fontWeight: 600, color: "var(--color-text-primary)", marginBottom: 6 }}>
                Không tìm thấy tài liệu phù hợp
              </h3>
              <p style={{ fontSize: 13, maxWidth: 420, margin: "0 auto 18px" }}>
                {selectedCollectionId !== null
                  ? "Bộ sưu tập này hiện chưa có tài liệu nào."
                  : "Không có tài liệu nào khớp với điều kiện tìm kiếm và bộ lọc hiện tại."}
              </p>
              <Link href="/workspace" className="ld-btn ld-btn-primary">
                <Plus size={15} />
                <span>Mở Workspace theo Repository</span>
              </Link>
            </div>
          )
        ) : (
          filteredDocs.map((doc) => {
            const statusMeta = STATUS_CONFIG[doc.status] || STATUS_CONFIG.DRAFT;
            const repoName = repoMap.get(doc.repoId) || `Repo #${doc.repoId}`;
            const colName = doc.collectionId ? collectionMap.get(doc.collectionId) : null;

            return (
              <div
                key={doc.docId}
                id={`doc-row-${doc.docId}`}
                className="ld-card"
                style={{
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "space-between",
                  gap: 16,
                  padding: "16px 20px",
                  transition: "border-color 150ms, box-shadow 150ms",
                  outline: linkedDocId === String(doc.docId) ? "2px solid #0f766e" : undefined,
                }}
              >
                {/* Thông tin chính của Tài liệu */}
                <div style={{ flex: 1, minWidth: 0 }}>
                  <div style={{ display: "flex", alignItems: "center", gap: 10, flexWrap: "wrap", marginBottom: 6 }}>
                    <Link
                      href={`/tai-lieu-cua-toi/editor?docId=${doc.docId}`}
                      style={{
                        fontSize: 15,
                        fontWeight: 600,
                        color: "var(--color-text-primary)",
                        transition: "color 150ms",
                      }}
                      onMouseEnter={(e) => (e.currentTarget.style.color = "var(--color-accent)")}
                      onMouseLeave={(e) => (e.currentTarget.style.color = "var(--color-text-primary)")}
                    >
                      {highlightMatch(doc.title, searchQuery)}
                    </Link>

                    {/* Huy hiệu Trạng thái */}
                    <span
                      className="ld-badge"
                      style={{
                        background: statusMeta.bg,
                        color: statusMeta.color,
                        border: `1px solid ${statusMeta.border}`,
                        display: "inline-flex",
                        alignItems: "center",
                        gap: 4,
                      }}
                    >
                      {statusMeta.icon}
                      {statusMeta.label}
                    </span>

                    {doc.isFrozen && (
                      <span
                        className="ld-badge"
                        style={{
                          background: "#f1f5f9",
                          color: "#475569",
                          border: "1px solid #cbd5e1",
                          display: "inline-flex",
                          alignItems: "center",
                          gap: 4,
                          fontWeight: 600,
                        }}
                        title="Kho GitHub cũ của nhóm đã hủy liên kết, tài liệu chỉ được xem lịch sử"
                      >
                        Đã đóng băng
                      </span>
                    )}

                    {/* Huy hiệu Loại mẫu tài liệu (Template) */}
                    {doc.templateId && templateMap.get(doc.templateId) && (
                      <span
                        className="ld-badge"
                        style={{
                          fontSize: 11,
                          fontWeight: 500,
                          background: "#f5f3ff",
                          color: "#6d28d9",
                          border: "1px solid #ddd6fe",
                          padding: "2px 8px",
                          borderRadius: 4,
                          display: "inline-flex",
                          alignItems: "center",
                          gap: 4,
                        }}
                        title={`Mẫu tài liệu: ${templateMap.get(doc.templateId)?.name}`}
                      >
                        <Layers size={11} />
                        <span>{templateMap.get(doc.templateId)?.name}</span>
                      </span>
                    )}

                    {/* Huy hiệu Phiên bản */}
                    <span
                      style={{
                        fontSize: 11,
                        fontFamily: "var(--font-mono)",
                        background: "#f1f5f9",
                        color: "#334155",
                        padding: "2px 6px",
                        borderRadius: 4,
                        fontWeight: 600,
                      }}
                    >
                      v{doc.currentVersion}
                    </span>

                    {/* Huy hiệu AI Agent tự động cập nhật */}
                    {(doc.latestVersion?.actorRole === "AI_AGENT" ||
                      doc.latestVersion?.actorRole === "AI" ||
                      doc.latestVersion?.triggerType === "AUTO_DRIFT_AI_REWRITE") && (
                      <span
                        className="ld-badge"
                        style={{
                          fontSize: 11,
                          fontWeight: 600,
                          background: "#f5f3ff",
                          color: "#7c3aed",
                          border: "1px solid #ddd6fe",
                          padding: "2px 8px",
                          borderRadius: 4,
                          display: "inline-flex",
                          alignItems: "center",
                        }}
                      >
                        Agent tự cập nhật
                      </span>
                    )}

                    {/* Huy hiệu Nguồn tài liệu (Word, GDocs, Confluence, Jira) */}
                    {doc.sourceType && doc.sourceType !== "MANUAL" && (
                      <span
                        className="ld-badge"
                        style={{
                          fontSize: 11,
                          fontWeight: 500,
                          background:
                            doc.sourceType === "DOCX" ? "#eff6ff" :
                            doc.sourceType === "GOOGLE_DOCS" ? "#ecfdf5" :
                            doc.sourceType === "CONFLUENCE" ? "#f0f9ff" :
                            doc.sourceType === "JIRA" ? "#fff7ed" : "#f8fafc",
                          color:
                            doc.sourceType === "DOCX" ? "#1e40af" :
                            doc.sourceType === "GOOGLE_DOCS" ? "#047857" :
                            doc.sourceType === "CONFLUENCE" ? "#0369a1" :
                            doc.sourceType === "JIRA" ? "#c2410c" : "#475569",
                          border:
                            doc.sourceType === "DOCX" ? "1px solid #bfdbfe" :
                            doc.sourceType === "GOOGLE_DOCS" ? "1px solid #a7f3d0" :
                            doc.sourceType === "CONFLUENCE" ? "1px solid #bae6fd" :
                            doc.sourceType === "JIRA" ? "1px solid #fed7aa" : "1px solid #e2e8f0",
                          padding: "2px 8px",
                          borderRadius: 4,
                          display: "inline-flex",
                          alignItems: "center",
                          gap: 4,
                        }}
                      >
                        {doc.sourceType === "DOCX" && "Word (.docx)"}
                        {doc.sourceType === "GOOGLE_DOCS" && "Google Docs"}
                        {doc.sourceType === "CONFLUENCE" && "Confluence"}
                        {doc.sourceType === "JIRA" && "Jira"}
                        {doc.sourceType === "MARKDOWN" && "Markdown"}
                      </span>
                    )}

                    {/* Huy hiệu Collection */}
                    {colName && (
                      <span
                        style={{
                          fontSize: 11,
                          background: "#eff6ff",
                          color: "#1d4ed8",
                          border: "1px solid #bfdbfe",
                          padding: "2px 8px",
                          borderRadius: 9999,
                          display: "inline-flex",
                          alignItems: "center",
                          gap: 4,
                        }}
                      >
                        <Folder size={11} />
                        {colName}
                      </span>
                    )}
                  </div>

                  {/* Chi tiết phụ: File path, Repo, Ngày tạo & cập nhật */}
                  <div
                    style={{
                      display: "flex",
                      alignItems: "center",
                      gap: 16,
                      fontSize: 12,
                      color: "var(--color-text-secondary)",
                      flexWrap: "wrap",
                    }}
                  >
                    <span style={{ display: "flex", alignItems: "center", gap: 4 }}>
                      <GitBranch size={13} style={{ color: "#64748b" }} />
                      {repoName}
                    </span>

                    {(doc.sourceType === "GOOGLE_DOCS" || doc.sourceType === "CONFLUENCE") && doc.sourceUrl ? (
                      <a
                        href={doc.sourceUrl}
                        target="_blank"
                        rel="noopener noreferrer"
                        onClick={(e) => e.stopPropagation()}
                        title={doc.sourceUrl}
                        style={{
                          display: "inline-flex",
                          alignItems: "center",
                          gap: 4,
                          color: "#087f5b",
                          background: "#ecfdf5",
                          padding: "1px 7px",
                          borderRadius: 4,
                          border: "1px solid #a7f3d0",
                          fontWeight: 600,
                          textDecoration: "none",
                        }}
                      >
                        <ExternalLink size={11} />
                        {doc.sourceType === "CONFLUENCE" ? "Nguồn Confluence" : "Nguồn Google Docs"}
                      </a>
                    ) : doc.targetPath ? (
                      <span
                        style={{
                          fontFamily: "var(--font-mono)",
                          color: "#475569",
                          background: "#f8fafc",
                          padding: "1px 6px",
                          borderRadius: 4,
                          border: "1px solid #e2e8f0",
                        }}
                      >
                        {highlightMatch(doc.targetPath, searchQuery)}
                      </span>
                    ) : null}

                    <span style={{ color: "var(--color-text-disabled)" }}>
                      Cập nhật: {new Date(doc.updatedAt).toLocaleString("vi-VN")}
                    </span>

                    {/* Hash SHA-256 preview */}
                    {doc.latestVersion?.hash && (
                      <button
                        type="button"
                        onClick={() => handleVerifyIntegrity(doc)}
                        style={{
                          background: "transparent",
                          border: "none",
                          padding: 0,
                          cursor: "pointer",
                          color: "#087f5b",
                          display: "inline-flex",
                          alignItems: "center",
                          gap: 3,
                          fontSize: 11,
                          fontFamily: "var(--font-mono)",
                        }}
                        title="Kiểm tra toàn vẹn chuỗi băm SHA-256"
                      >
                        <ShieldCheck size={13} />
                        <span>
                          {verifyingDocId === doc.docId
                            ? "Đang xác minh..."
                            : `Hash: ${doc.latestVersion.hash.substring(0, 8)}...`}
                        </span>
                      </button>
                    )}
                  </div>

                  {/* Trích đoạn nội dung khớp từ khóa tìm kiếm toàn văn */}
                  {searchQuery.trim() && (() => {
                    const snippet = getMatchingSnippet(doc.latestVersion?.content, searchQuery);
                    if (!snippet) return null;
                    return (
                      <div
                        style={{
                          marginTop: 8,
                          padding: "6px 12px",
                          background: "#fefce8",
                          border: "1px solid #fef08a",
                          borderRadius: 6,
                          fontSize: 12,
                          color: "#854d0e",
                          display: "flex",
                          alignItems: "center",
                          gap: 6,
                        }}
                      >
                        <Search size={12} style={{ color: "#ca8a04", flexShrink: 0 }} />
                        <span style={{ fontWeight: 600, flexShrink: 0 }}>Khớp nội dung:</span>
                        <span style={{ fontStyle: "italic", overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                          {highlightMatch(snippet, searchQuery)}
                        </span>
                      </div>
                    );
                  })()}
                </div>

                {/* Các nút Hành động Nhanh */}
                <div style={{ display: "flex", alignItems: "center", gap: 6, flexShrink: 0, flexWrap: "wrap" }}>
                  {/* Chọn nhanh Bộ sưu tập cho tài liệu (ẩn với STAFF read-only) */}
                  {!isStaffOnly && (
                    <select
                      value={doc.collectionId ?? ""}
                      disabled={assigningDocId === doc.docId}
                      onChange={(e) =>
                        handleAssignDocToCollection(
                          doc,
                          e.target.value ? parseInt(e.target.value, 10) : null
                        )
                      }
                      className="ld-select"
                      style={{
                        padding: "4px 8px",
                        fontSize: 11,
                        height: 30,
                        maxWidth: 165,
                        borderRadius: 6,
                      }}
                      title="Gán hoặc chuyển tài liệu vào Bộ sưu tập"
                    >
                      <option value="">-- Gán bộ sưu tập --</option>
                      {collections.map((c) => (
                        <option key={c.id} value={c.id}>
                          📁 {c.name}
                        </option>
                      ))}
                    </select>
                  )}

                  {/* Nút Gửi review nhanh nếu đang DRAFT */}
                  {!isStaffOnly && doc.status === "DRAFT" && !doc.isFrozen && (
                    <button
                      type="button"
                      onClick={() => handleQuickSubmitReview(doc)}
                      className="ld-btn ld-btn-ghost ld-btn-sm"
                      style={{ color: "#087f5b", fontWeight: 500 }}
                      title="Gửi tài liệu này để review ngay"
                    >
                      <Send size={13} />
                      <span>Gửi review</span>
                    </button>
                  )}

                  {/* Nút Xem Lịch sử & So sánh Diff */}
                  <Link
                    href={`/tai-lieu-cua-toi/lich-su?docId=${doc.docId}`}
                    className="ld-btn ld-btn-ghost ld-btn-sm"
                    style={{ color: "var(--color-accent)", fontWeight: 500 }}
                    title="Xem toàn bộ lịch sử các phiên bản và màn hình so sánh Diff song song"
                  >
                    <History size={13} />
                    <span>Lịch sử & Diff</span>
                  </Link>

                  {/* Nút Xem / Soạn thảo */}
                  {isStaffOnly ? (
                    <Link
                      href={doc.status === "UNDER_REVIEW_STAFF" ? `/hang-doi-xem-xet?docId=${doc.docId}` : `/tai-lieu-cua-toi/editor?docId=${doc.docId}`}
                      className="ld-btn ld-btn-secondary ld-btn-sm"
                      title={doc.status === "UNDER_REVIEW_STAFF" ? "Mở trong Hàng đợi thẩm định" : "Xem chi tiết tài liệu"}
                    >
                      <FileText size={13} />
                      <span>{doc.status === "UNDER_REVIEW_STAFF" ? "Thẩm định" : "Xem chi tiết"}</span>
                    </Link>
                  ) : (
                    <>
                      <Link
                        href={`/tai-lieu-cua-toi/editor?docId=${doc.docId}`}
                        className="ld-btn ld-btn-secondary ld-btn-sm"
                        title={doc.isFrozen ? "Xem nội dung tài liệu đã đóng băng" : "Mở trình soạn thảo"}
                      >
                        <Edit3 size={13} />
                        <span>{doc.isFrozen ? "Chỉ xem" : "Soạn thảo"}</span>
                      </Link>

                      {/* Nút Xóa (Chỉ cho phép xóa khi chưa PUBLISHED và chưa đóng băng) */}
                      {doc.status !== "PUBLISHED" && !doc.isFrozen && (
                        <button
                          type="button"
                          onClick={() => setDocToDelete(doc)}
                          className="ld-btn ld-btn-ghost ld-btn-sm"
                          style={{ color: "#ef4444" }}
                          title="Xóa tài liệu"
                        >
                          <Trash2 size={14} />
                        </button>
                      )}
                    </>
                  )}
                  <button
                    type="button"
                    className="ld-btn ld-btn-ghost ld-btn-sm"
                    title="Tải Markdown"
                    onClick={async () => {
                      try {
                        let markdown = doc.latestVersion?.content;
                        if (!markdown) {
                          const detail = await documentService.getDocumentById(doc.docId);
                          markdown = detail.latestVersion?.content || detail.versionHistory?.[0]?.content || "";
                        }
                        downloadMarkdownFile(doc.title, markdown);
                      } catch (err: any) {
                        notify("error", "Không tải được Markdown: " + (err.response?.data?.message || err.message));
                      }
                    }}
                  >
                    <Download size={13} />
                    <span>.md</span>
                  </button>
                  <button
                    type="button"
                    className="ld-btn ld-btn-ghost ld-btn-sm"
                    title="Xuất Word (.docx)"
                    onClick={async () => {
                      try {
                        const blob = await documentService.exportDocx(doc.docId);
                        saveBlob(blob, `${doc.title}.docx`);
                      } catch (err: any) {
                        let msg = err.message;
                        if (err.response?.data instanceof Blob) {
                          try {
                            const text = await err.response.data.text();
                            const parsed = JSON.parse(text);
                            if (parsed.message) msg = parsed.message;
                          } catch {}
                        } else if (err.response?.data?.message) {
                          msg = err.response.data.message;
                        }
                        notify("error", "Không xuất được Word: " + msg);
                      }
                    }}
                  >
                    <FileDown size={13} />
                    <span>Word</span>
                  </button>
                </div>
              </div>
            );
          })
        )}
      </div>

      {/* MODAL 1: UPLOAD TÀI LIỆU (WORD .DOCX, MARKDOWN .MD) */}
      {showUploadModal && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(15, 23, 42, 0.6)",
            backdropFilter: "blur(3px)",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            zIndex: 9999,
            padding: 16,
          }}
        >
          <div
            className="ld-card"
            style={{
              maxWidth: 580,
              width: "100%",
              maxHeight: "90vh",
              overflowY: "auto",
              padding: 24,
              boxShadow: "0 20px 25px -5px rgba(0, 0, 0, 0.1), 0 10px 10px -5px rgba(0, 0, 0, 0.04)",
            }}
          >
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                marginBottom: 16,
                borderBottom: "1px solid var(--color-border)",
                paddingBottom: 12,
              }}
            >
              <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                <div
                  style={{
                    width: 38,
                    height: 38,
                    borderRadius: 8,
                    background: "#e0f2fe",
                    color: "#0284c7",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "center",
                  }}
                >
                  <Upload size={20} />
                </div>
                <div>
                  <h3 style={{ fontSize: 16, fontWeight: 700, color: "var(--color-text-primary)", margin: 0 }}>
                    Upload tài liệu
                  </h3>
                  <p style={{ fontSize: 12, color: "var(--color-text-secondary)", margin: 0 }}>
                    Hỗ trợ file Microsoft Word (.docx) và Markdown (.md)
                  </p>
                </div>
              </div>

              <button
                type="button"
                onClick={() => setShowUploadModal(false)}
                className="ld-btn ld-btn-ghost ld-btn-sm"
              >
                <X size={16} />
              </button>
            </div>

            <form onSubmit={handleUploadDocument}>
              {/* Chọn Repository */}
              <div style={{ marginBottom: 16 }}>
                <label
                  style={{
                    display: "block",
                    fontSize: 12,
                    fontWeight: 600,
                    marginBottom: 6,
                    color: "var(--color-text-primary)",
                  }}
                >
                  Repository liên kết <span style={{ color: "#ef4444" }}>*</span>
                </label>
                <select
                  required
                  value={uploadRepoId}
                  onChange={(e) => setUploadRepoId(e.target.value)}
                  className="ld-select"
                  style={{ width: "100%", padding: "8px 12px", fontSize: 13 }}
                >
                  <option value="">-- Chọn repository liên kết --</option>
                  {repos.map((r) => (
                    <option key={r.repositoryId} value={r.repositoryId}>
                      {r.repoFullName || r.repoName}
                    </option>
                  ))}
                </select>
              </div>

              {/* Khu vực chọn file */}
              <div style={{ marginBottom: 16 }}>
                <label
                  style={{
                    display: "block",
                    fontSize: 12,
                    fontWeight: 600,
                    marginBottom: 6,
                    color: "var(--color-text-primary)",
                  }}
                >
                  Chọn tệp tin (.docx, .md) <span style={{ color: "#ef4444" }}>*</span>
                </label>
                <div
                  style={{
                    border: "2px dashed #93c5fd",
                    background: "#f0f9ff",
                    borderRadius: 8,
                    padding: "24px 16px",
                    textAlign: "center",
                    cursor: "pointer",
                  }}
                  onClick={() => document.getElementById("file-upload-input")?.click()}
                >
                  <input
                    id="file-upload-input"
                    type="file"
                    accept=".docx,.md"
                    style={{ display: "none" }}
                    onChange={(e) => {
                      const file = e.target.files?.[0];
                      if (file) {
                        if (file.size > 100 * 1024 * 1024) {
                          notify("error", "Dung lượng tệp tin vượt quá giới hạn 100 MB!");
                          return;
                        }
                        setUploadFile(file);
                        const baseName = file.name.replace(/\.[^/.]+$/, "");
                        if (!uploadTitle) {
                          setUploadTitle(baseName);
                        }
                        if (!uploadTargetPath) {
                          setUploadTargetPath(`docs/${baseName}.md`);
                        }
                      }
                    }}
                  />
                  <FileUp size={32} style={{ color: "#0284c7", margin: "0 auto 8px" }} />
                  <p style={{ fontSize: 13, fontWeight: 600, color: "#0369a1", margin: 0 }}>
                    {uploadFile ? uploadFile.name : "Nhấn để chọn tệp .docx hoặc .md từ máy tính"}
                  </p>
                  <p style={{ fontSize: 11, color: "#64748b", marginTop: 4 }}>
                    {uploadFile
                      ? `Dung lượng: ${(uploadFile.size / (1024 * 1024)).toFixed(2)} MB (Dung lượng tối đa: 100 MB)`
                      : "Hỗ trợ định dạng Microsoft Word (.docx) và Markdown (.md). Dung lượng tối đa: 100 MB."}
                  </p>
                </div>
              </div>

              {/* Tiêu đề */}
              <div style={{ marginBottom: 16 }}>
                <label
                  style={{
                    display: "block",
                    fontSize: 12,
                    fontWeight: 600,
                    marginBottom: 6,
                    color: "var(--color-text-primary)",
                  }}
                >
                  Tiêu đề tài liệu <span style={{ color: "#ef4444" }}>*</span>
                </label>
                <input
                  type="text"
                  required
                  value={uploadTitle}
                  onChange={(e) => setUploadTitle(e.target.value)}
                  placeholder="Ví dụ: Tài liệu Kiến trúc Hệ thống"
                  className="ld-input"
                  style={{ width: "100%", padding: "8px 12px", fontSize: 13 }}
                />
              </div>

              {/* Đường dẫn đích */}
              <div style={{ marginBottom: 20 }}>
                <label
                  style={{
                    display: "block",
                    fontSize: 12,
                    fontWeight: 600,
                    marginBottom: 6,
                    color: "var(--color-text-primary)",
                  }}
                >
                  Đường dẫn lưu file trong Repo (targetPath)
                </label>
                <input
                  type="text"
                  value={uploadTargetPath}
                  onChange={(e) => setUploadTargetPath(e.target.value)}
                  placeholder="Ví dụ: docs/architecture.md"
                  className="ld-input"
                  style={{ width: "100%", padding: "8px 12px", fontSize: 13, fontFamily: "var(--font-mono)" }}
                />
              </div>

              <div style={{ display: "flex", justifyContent: "flex-end", gap: 10 }}>
                <button
                  type="button"
                  onClick={() => setShowUploadModal(false)}
                  className="ld-btn ld-btn-secondary"
                  disabled={uploading}
                >
                  Hủy bỏ
                </button>
                <button
                  type="submit"
                  disabled={uploading}
                  className="ld-btn ld-btn-primary"
                  style={{ background: "#0284c7", borderColor: "#0284c7" }}
                >
                  {uploading ? (
                    <>
                      <RefreshCw size={14} className="animate-spin" />
                      <span>Đang tải lên...</span>
                    </>
                  ) : (
                    <>
                      <Upload size={14} />
                      <span>Upload tài liệu</span>
                    </>
                  )}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* MODAL 2: KẾT NỐI MCP (GOOGLE DOCS, CONFLUENCE, JIRA) */}
      {showMcpModal && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(15, 23, 42, 0.6)",
            backdropFilter: "blur(3px)",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            zIndex: 9999,
            padding: 16,
          }}
        >
          <div
            className="ld-card"
            style={{
              maxWidth: 620,
              width: "100%",
              maxHeight: "90vh",
              overflowY: "auto",
              padding: 24,
              boxShadow: "0 20px 25px -5px rgba(0, 0, 0, 0.1), 0 10px 10px -5px rgba(0, 0, 0, 0.04)",
            }}
          >
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                marginBottom: 16,
                borderBottom: "1px solid var(--color-border)",
                paddingBottom: 12,
              }}
            >
              <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                <div
                  style={{
                    width: 38,
                    height: 38,
                    borderRadius: 8,
                    background: "#f5f3ff",
                    color: "#6366f1",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "center",
                  }}
                >
                  <Globe size={20} />
                </div>
                <div>
                  <h3 style={{ fontSize: 16, fontWeight: 700, color: "var(--color-text-primary)", margin: 0 }}>
                    Kết nối ngoài
                  </h3>
                </div>
              </div>

              <button
                type="button"
                onClick={() => setShowMcpModal(false)}
                className="ld-btn ld-btn-ghost ld-btn-sm"
              >
                <X size={16} />
              </button>
            </div>

            {/* Platform selector */}
            <div
              style={{
                display: "flex",
                gap: 8,
                padding: 4,
                background: "var(--color-muted)",
                borderRadius: 8,
                marginBottom: 20,
              }}
            >
              {[
                { key: "GOOGLE_DOCS", label: "Google Docs", icon: <Globe size={14} /> },
                { key: "CONFLUENCE", label: "Confluence", icon: <ExternalLink size={14} /> },
              ].map((tab) => {
                const active = mcpPlatform === tab.key;
                return (
                  <button
                    key={tab.key}
                    type="button"
                    onClick={() => {
                      setMcpPlatform(tab.key as "GOOGLE_DOCS" | "CONFLUENCE");
                      if (!mcpTitle.trim() || mcpTitle === "Google Docs Tài liệu" || mcpTitle === "Confluence Wiki") {
                        setMcpTitle(tab.key === "GOOGLE_DOCS" ? "Google Docs Tài liệu" : "Confluence Wiki");
                      }
                    }}
                    style={{
                      flex: 1,
                      display: "flex",
                      alignItems: "center",
                      justifyContent: "center",
                      gap: 6,
                      padding: "8px 12px",
                      fontSize: 12,
                      fontWeight: active ? 600 : 500,
                      borderRadius: 6,
                      border: "none",
                      background: active ? "#ffffff" : "transparent",
                      color: active ? "#4f46e5" : "var(--color-text-secondary)",
                      boxShadow: active ? "0 1px 3px rgba(0,0,0,0.1)" : "none",
                      cursor: "pointer",
                      transition: "all 150ms ease",
                    }}
                  >
                    {tab.icon}
                    <span>{tab.label}</span>
                  </button>
                );
              })}
            </div>

            <form onSubmit={handleMcpDocument}>
              {/* Repository */}
              <div style={{ marginBottom: 16 }}>
                <label
                  style={{
                    display: "block",
                    fontSize: 12,
                    fontWeight: 600,
                    marginBottom: 6,
                    color: "var(--color-text-primary)",
                  }}
                >
                  Repository liên kết <span style={{ color: "#ef4444" }}>*</span>
                </label>
                <select
                  required
                  value={mcpRepoId}
                  onChange={(e) => setMcpRepoId(e.target.value)}
                  className="ld-select"
                  style={{ width: "100%", padding: "8px 12px", fontSize: 13 }}
                >
                  <option value="">-- Chọn repository chưa có tài liệu --</option>
                  {repos.map((r) => {
                    const alreadyLinked = documents.some((d) => d.repoId === r.repositoryId);
                    return (
                      <option key={r.repositoryId} value={r.repositoryId} disabled={alreadyLinked}>
                        {r.repoFullName || r.repoName}{alreadyLinked ? " (Đã liên kết tài liệu)" : ""}
                      </option>
                    );
                  })}
                </select>
              </div>

              {/* URL hoặc ID theo nền tảng */}
              <div style={{ marginBottom: 16 }}>
                <label
                  style={{
                    display: "block",
                    fontSize: 12,
                    fontWeight: 600,
                    marginBottom: 6,
                    color: "var(--color-text-primary)",
                  }}
                >
                  {mcpPlatform === "GOOGLE_DOCS"
                    ? "Google Doc URL công khai hoặc Document ID"
                    : "Confluence Page URL hoặc REST Content ID"}
                  <span style={{ color: "#ef4444" }}> *</span>
                </label>
                <input
                  type="text"
                  required
                  value={mcpUrlOrId}
                  onChange={(e) => setMcpUrlOrId(e.target.value)}
                  placeholder={
                    mcpPlatform === "GOOGLE_DOCS"
                      ? "https://docs.google.com/document/d/.../edit hoặc Doc ID"
                      : "https://your-domain.atlassian.net/wiki/spaces/.../pages/12345"
                  }
                  className="ld-input"
                  style={{ width: "100%", padding: "8px 12px", fontSize: 13 }}
                />
              </div>

              {/* API Token cho Confluence Private */}
              {mcpPlatform === "CONFLUENCE" && (
                <div style={{ marginBottom: 16 }}>
                  <label
                    style={{
                      display: "block",
                      fontSize: 12,
                      fontWeight: 600,
                      marginBottom: 6,
                      color: "var(--color-text-primary)",
                    }}
                  >
                    Confluence API Token (bỏ trống nếu trang Public)
                  </label>
                  <div style={{ position: "relative", display: "flex", alignItems: "center" }}>
                    <input
                      type={showMcpToken ? "text" : "password"}
                      value={mcpApiToken}
                      onChange={(e) => setMcpApiToken(e.target.value)}
                      placeholder="email_atlassian:api_token hoặc Personal Access Token"
                      className="ld-input"
                      style={{ width: "100%", padding: "8px 36px 8px 12px", fontSize: 13 }}
                    />
                    <button
                      type="button"
                      onClick={() => setShowMcpToken((v) => !v)}
                      title={showMcpToken ? "Ẩn token" : "Hiện token"}
                      style={{
                        position: "absolute",
                        right: 8,
                        border: "none",
                        background: "transparent",
                        color: "#64748b",
                        cursor: "pointer",
                        display: "grid",
                        placeItems: "center",
                        padding: 4,
                      }}
                    >
                      {showMcpToken ? <EyeOff size={15} /> : <Eye size={15} />}
                    </button>
                  </div>
                  <p style={{ fontSize: 11, color: "#64748b", marginTop: 4 }}>
                    {mcpPlatform === "CONFLUENCE"
                      ? "Atlassian Cloud nhập dạng email:api_token. Token được lưu an toàn để tự động đối chiếu khi có commit mới."
                      : "Token được lưu an toàn để các lần đồng bộ sau tự động dùng lại."}
                  </p>
                </div>
              )}

              {/* Tiêu đề */}
              <div style={{ marginBottom: 16 }}>
                <label
                  style={{
                    display: "block",
                    fontSize: 12,
                    fontWeight: 600,
                    marginBottom: 6,
                    color: "var(--color-text-primary)",
                  }}
                >
                  Tiêu đề tài liệu <span style={{ color: "#ef4444" }}>*</span>
                </label>
                <input
                  type="text"
                  required
                  value={mcpTitle}
                  onChange={(e) => setMcpTitle(e.target.value)}
                  placeholder="Tiêu đề tài liệu sau khi đồng bộ"
                  className="ld-input"
                  style={{ width: "100%", padding: "8px 12px", fontSize: 13 }}
                />
              </div>

              {/* Đường dẫn đích */}
              <div style={{ marginBottom: 20 }}>
                <label
                  style={{
                    display: "block",
                    fontSize: 12,
                    fontWeight: 600,
                    marginBottom: 6,
                    color: "var(--color-text-primary)",
                  }}
                >
                  Đường dẫn lưu file trong Repo (targetPath)
                </label>
                <input
                  type="text"
                  value={mcpTargetPath}
                  onChange={(e) => setMcpTargetPath(e.target.value)}
                  placeholder={`docs/${mcpPlatform.toLowerCase()}-doc.md`}
                  className="ld-input"
                  style={{ width: "100%", padding: "8px 12px", fontSize: 13, fontFamily: "var(--font-mono)" }}
                />
              </div>

              <div style={{ display: "flex", justifyContent: "flex-end", gap: 10 }}>
                <button
                  type="button"
                  onClick={() => setShowMcpModal(false)}
                  className="ld-btn ld-btn-secondary"
                  disabled={mcpConnecting}
                >
                  Hủy bỏ
                </button>
                <button
                  type="submit"
                  disabled={mcpConnecting}
                  className="ld-btn ld-btn-primary"
                  style={{ background: "#4f46e5", borderColor: "#4f46e5" }}
                >
                  {mcpConnecting ? (
                    <>
                      <RefreshCw size={14} className="animate-spin" />
                      <span>Đang đồng bộ...</span>
                    </>
                  ) : (
                    <>
                      <Globe size={14} />
                      <span>Đồng bộ tài liệu</span>
                    </>
                  )}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* MODAL TẠO / CHỈNH SỬA BỘ SƯU TẬP & PHÂN QUYỀN CHỦ SỞ HỮU */}
      {showCreateCollectionModal && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(15, 23, 42, 0.5)",
            backdropFilter: "blur(2px)",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            zIndex: 9999,
            padding: 16,
          }}
        >
          <div
            className="ld-card"
            style={{
              maxWidth: 560,
              width: "100%",
              maxHeight: "90vh",
              overflowY: "auto",
              padding: 24,
              boxShadow: "0 20px 25px -5px rgba(0, 0, 0, 0.2)",
            }}
          >
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                marginBottom: 16,
              }}
            >
              <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                <FolderPlus size={20} style={{ color: "var(--color-accent)" }} />
                <div>
                  <h3 style={{ fontSize: 16, fontWeight: 600, color: "var(--color-text-primary)", margin: 0 }}>
                    {editingCollection
                      ? "Chỉnh sửa Bộ sưu tập & Phân quyền sở hữu"
                      : "Tạo bộ sưu tập tài liệu mới"}
                  </h3>
                  <p style={{ fontSize: 12, color: "var(--color-text-secondary)", margin: 0 }}>
                    Tổ chức tài liệu theo phân hệ nghiệp vụ và chỉ định Tech Lead / Developer phụ trách chính
                  </p>
                </div>
              </div>
              <button
                type="button"
                onClick={() => {
                  setShowCreateCollectionModal(false);
                  setEditingCollection(null);
                }}
                className="ld-btn ld-btn-ghost ld-btn-sm"
              >
                <X size={16} />
              </button>
            </div>

            <form onSubmit={handleCreateCollection}>
              <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 12, marginBottom: 14 }}>
                <div>
                  <label
                    style={{
                      display: "block",
                      fontSize: 12,
                      fontWeight: 600,
                      color: "var(--color-text-secondary)",
                      marginBottom: 4,
                    }}
                  >
                    Tên bộ sưu tập <span style={{ color: "#ef4444" }}>*</span>
                  </label>
                  <input
                    type="text"
                    value={newColName}
                    onChange={(e) => setNewColName(e.target.value)}
                    placeholder="Ví dụ: Phân hệ Xác thực & Bảo mật"
                    className="ld-input"
                    required
                  />
                </div>
                <div>
                  <label
                    style={{
                      display: "block",
                      fontSize: 12,
                      fontWeight: 600,
                      color: "var(--color-text-secondary)",
                      marginBottom: 4,
                    }}
                  >
                    Phân hệ nghiệp vụ
                  </label>
                  <input
                    type="text"
                    value={newColModuleTag}
                    onChange={(e) => setNewColModuleTag(e.target.value)}
                    placeholder="Ví dụ: Auth & Security, Payment..."
                    className="ld-input"
                  />
                </div>
              </div>

              <div style={{ marginBottom: 14 }}>
                <label
                  style={{
                    display: "block",
                    fontSize: 12,
                    fontWeight: 600,
                    color: "var(--color-text-secondary)",
                    marginBottom: 4,
                  }}
                >
                  Chủ sở hữu phụ trách chính
                </label>
                <select
                  value={newColOwnerId}
                  onChange={(e) => setNewColOwnerId(e.target.value)}
                  className="ld-select"
                  style={{ width: "100%", padding: "8px 12px", fontSize: 13 }}
                >
                  <option value="">-- Chưa chỉ định người phụ trách --</option>
                  {collectionOwners.map((owner) => (
                    <option key={owner.userId} value={String(owner.userId)}>
                      {owner.fullName} ({owner.roleLabel || owner.role}) — {owner.email}
                    </option>
                  ))}
                </select>
              </div>

              <div style={{ marginBottom: 14 }}>
                <label
                  style={{
                    display: "block",
                    fontSize: 12,
                    fontWeight: 600,
                    color: "var(--color-text-secondary)",
                    marginBottom: 4,
                  }}
                >
                  Mô tả bộ sưu tập
                </label>
                <textarea
                  value={newColDesc}
                  onChange={(e) => setNewColDesc(e.target.value)}
                  placeholder="Mô tả nội dung hoặc mục đích của bộ sưu tập tài liệu này..."
                  className="ld-input"
                  style={{ minHeight: 68, resize: "vertical" }}
                />
              </div>

              {/* Chọn / Gán tài liệu thuộc Bộ sưu tập */}
              <div style={{ marginBottom: 20 }}>
                <div
                  style={{
                    display: "flex",
                    justifyContent: "space-between",
                    alignItems: "center",
                    marginBottom: 6,
                  }}
                >
                  <label
                    style={{
                      fontSize: 12,
                      fontWeight: 600,
                      color: "var(--color-text-secondary)",
                    }}
                  >
                    Tài liệu thuộc bộ sưu tập ({newColDocIds.length} đã chọn)
                  </label>
                  <input
                    type="text"
                    value={colDocFilter}
                    onChange={(e) => setColDocFilter(e.target.value)}
                    placeholder="Lọc nhanh tài liệu..."
                    className="ld-input"
                    style={{ width: 180, padding: "4px 8px", fontSize: 11, height: 26 }}
                  />
                </div>
                <div
                  style={{
                    maxHeight: 160,
                    overflowY: "auto",
                    border: "1px solid var(--color-border)",
                    borderRadius: 6,
                    padding: 8,
                    background: "#f8fafc",
                    display: "flex",
                    flexDirection: "column",
                    gap: 4,
                  }}
                >
                  {documents.length === 0 ? (
                    <span style={{ fontSize: 12, color: "#94a3b8", textAlign: "center", padding: 8 }}>
                      Chưa có tài liệu nào trong hệ thống.
                    </span>
                  ) : (
                    documents
                      .filter(
                        (d) =>
                          !colDocFilter.trim() ||
                          d.title.toLowerCase().includes(colDocFilter.trim().toLowerCase()) ||
                          (d.targetPath || "").toLowerCase().includes(colDocFilter.trim().toLowerCase())
                      )
                      .map((d) => {
                        const checked = newColDocIds.includes(d.docId);
                        return (
                          <label
                            key={d.docId}
                            style={{
                              display: "flex",
                              alignItems: "center",
                              gap: 8,
                              fontSize: 12,
                              padding: "4px 6px",
                              borderRadius: 4,
                              background: checked ? "#eff6ff" : "transparent",
                              cursor: "pointer",
                            }}
                          >
                            <input
                              type="checkbox"
                              checked={checked}
                              onChange={(e) => {
                                if (e.target.checked) {
                                  setNewColDocIds((prev) => [...prev, d.docId]);
                                } else {
                                  setNewColDocIds((prev) => prev.filter((id) => id !== d.docId));
                                }
                              }}
                            />
                            <span style={{ fontWeight: checked ? 600 : 400, color: "#0f172a", flex: 1 }}>
                              {d.title}
                            </span>
                            {d.targetPath && (
                              <span style={{ fontSize: 11, color: "#64748b", fontFamily: "var(--font-mono)" }}>
                                {d.targetPath}
                              </span>
                            )}
                          </label>
                        );
                      })
                  )}
                </div>
              </div>

              <div style={{ display: "flex", justifyContent: "flex-end", gap: 10 }}>
                <button
                  type="button"
                  onClick={() => {
                    setShowCreateCollectionModal(false);
                    setEditingCollection(null);
                  }}
                  className="ld-btn ld-btn-secondary"
                >
                  Hủy bỏ
                </button>
                <button
                  type="submit"
                  disabled={creatingCol}
                  className="ld-btn ld-btn-primary"
                >
                  <Plus size={14} />
                  <span>
                    {creatingCol
                      ? "Đang lưu..."
                      : editingCollection
                      ? "Lưu thay đổi"
                      : "Tạo bộ sưu tập"}
                  </span>
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* MODAL XÁC NHẬN XÓA TÀI LIỆU */}
      {docToDelete && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(15, 23, 42, 0.5)",
            backdropFilter: "blur(2px)",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            zIndex: 9999,
            padding: 16,
          }}
        >
          <div
            className="ld-card"
            style={{
              maxWidth: 420,
              width: "100%",
              padding: 24,
            }}
          >
            <div style={{ display: "flex", alignItems: "center", gap: 12, marginBottom: 14 }}>
              <div
                style={{
                  width: 36,
                  height: 36,
                  borderRadius: 18,
                  background: "#fef2f2",
                  color: "#ef4444",
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "center",
                  flexShrink: 0,
                }}
              >
                <Trash2 size={18} />
              </div>
              <h3 style={{ fontSize: 16, fontWeight: 600, color: "var(--color-text-primary)", margin: 0 }}>
                Xóa tài liệu này?
              </h3>
            </div>

            <p style={{ fontSize: 13, color: "var(--color-text-secondary)", lineHeight: 1.5, marginBottom: 20 }}>
              Bạn có chắc chắn muốn xóa tài liệu <strong>&ldquo;{docToDelete.title}&rdquo;</strong>? Hành động này sẽ
              xóa toàn bộ lịch sử các phiên bản liên quan.
            </p>

            <div style={{ display: "flex", justifyContent: "flex-end", gap: 10 }}>
              <button
                type="button"
                onClick={() => setDocToDelete(null)}
                className="ld-btn ld-btn-secondary"
              >
                Hủy bỏ
              </button>
              <button
                type="button"
                onClick={handleDeleteDocument}
                disabled={deletingDoc}
                className="ld-btn ld-btn-danger"
              >
                {deletingDoc ? "Đang xóa..." : "Xác nhận xóa"}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* MODAL XÁC NHẬN XÓA BỘ SƯU TẬP */}
      {collectionToRollback && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-slate-900/50 p-4">
          <div className="w-full max-w-md rounded-lg bg-white p-6 shadow-xl">
            <h3 className="text-base font-bold text-slate-900">Khôi phục bộ sưu tập</h3>
            <p className="mt-2 text-sm text-slate-600">
              Toàn bộ tài liệu trong <strong>{collectionToRollback.name}</strong> sẽ được đưa về phiên bản mới nhất tạo trước mốc đã chọn.
            </p>
            <label className="mt-4 block text-xs font-semibold text-slate-700">
              Mốc thời gian
              <input
                type="datetime-local"
                value={rollbackAt}
                onChange={(e) => setRollbackAt(e.target.value)}
                className="mt-1 w-full rounded border border-slate-300 px-3 py-2 text-sm"
              />
            </label>
            <label className="mt-3 block text-xs font-semibold text-slate-700">
              Lý do
              <input
                type="text"
                value={rollbackReason}
                onChange={(e) => setRollbackReason(e.target.value)}
                placeholder="Ví dụ: hoàn tác đợt cập nhật lỗi"
                className="mt-1 w-full rounded border border-slate-300 px-3 py-2 text-sm"
              />
            </label>
            <div className="mt-5 flex justify-end gap-2">
              <button
                type="button"
                onClick={() => setCollectionToRollback(null)}
                className="rounded px-4 py-2 text-xs font-semibold text-slate-600 hover:bg-slate-100"
              >
                Hủy
              </button>
              <button
                type="button"
                disabled={rollingBackCollection || !rollbackAt}
                onClick={async () => {
                  setRollingBackCollection(true);
                  try {
                    const result = await documentService.rollbackCollection(collectionToRollback.id, {
                      beforeTimestamp: new Date(rollbackAt).toISOString(),
                      reason: rollbackReason.trim() || undefined,
                      actorRole: "DEVELOPER",
                    });
                    setCollectionToRollback(null);
                    await loadData();
                    notify(
                      "success",
                      result.message || `Đã khôi phục ${result.rolledBackCount}/${result.totalDocuments} tài liệu.`,
                    );
                  } catch (err) {
                    const apiMessage = typeof err === "object" && err !== null && "response" in err
                      ? (err as { response?: { data?: { message?: string } } }).response?.data?.message
                      : undefined;
                    notify("error", apiMessage || "Không khôi phục được bộ sưu tập.");
                  } finally {
                    setRollingBackCollection(false);
                  }
                }}
                className="rounded bg-emerald-700 px-4 py-2 text-xs font-semibold text-white disabled:opacity-60"
              >
                {rollingBackCollection ? "Đang khôi phục..." : "Khôi phục cả bộ"}
              </button>
            </div>
          </div>
        </div>
      )}

      {collectionToDelete && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(15, 23, 42, 0.5)",
            backdropFilter: "blur(2px)",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            zIndex: 9999,
            padding: 16,
          }}
          onClick={() => setCollectionToDelete(null)}
        >
          <div
            className="ld-card"
            style={{
              maxWidth: 440,
              width: "100%",
              padding: 24,
            }}
            onClick={(e) => e.stopPropagation()}
          >
            <div style={{ display: "flex", alignItems: "center", gap: 12, marginBottom: 14 }}>
              <div
                style={{
                  width: 36,
                  height: 36,
                  borderRadius: 18,
                  background: "#fef2f2",
                  color: "#ef4444",
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "center",
                  flexShrink: 0,
                }}
              >
                <Trash2 size={18} />
              </div>
              <h3 style={{ fontSize: 16, fontWeight: 600, color: "var(--color-text-primary)", margin: 0 }}>
                Xóa bộ sưu tập này?
              </h3>
            </div>

            <p style={{ fontSize: 13, color: "var(--color-text-secondary)", lineHeight: 1.5, marginBottom: 20 }}>
              Bạn có chắc chắn muốn xóa bộ sưu tập <strong>&ldquo;{collectionToDelete.name}&rdquo;</strong>?
              Các tài liệu bên trong sẽ <strong>không bị xóa</strong> mà chỉ được chuyển về danh sách &ldquo;Tất cả tài liệu&rdquo;.
            </p>

            <div style={{ display: "flex", justifyContent: "flex-end", gap: 10 }}>
              <button
                type="button"
                onClick={() => setCollectionToDelete(null)}
                className="ld-btn ld-btn-secondary"
              >
                Hủy bỏ
              </button>
              <button
                type="button"
                onClick={handleDeleteCollection}
                disabled={deletingCol}
                className="ld-btn ld-btn-danger"
              >
                {deletingCol ? "Đang xóa..." : "Xác nhận xóa"}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* MODAL KẾT QUẢ XÁC MINH CHUỖI BĂM SHA-256 */}
      {integrityDoc && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(15, 23, 42, 0.5)",
            backdropFilter: "blur(2px)",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            zIndex: 9999,
            padding: 16,
          }}
        >
          <div
            className="ld-card"
            style={{
              maxWidth: 500,
              width: "100%",
              padding: 24,
            }}
          >
            <div style={{ display: "flex", alignItems: "center", gap: 12, marginBottom: 16 }}>
              <div
                style={{
                  width: 40,
                  height: 40,
                  borderRadius: 20,
                  background: integrityDoc.result.valid ? "#ecfdf5" : "#fef2f2",
                  color: integrityDoc.result.valid ? "#059669" : "#dc2626",
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "center",
                  flexShrink: 0,
                }}
              >
                <ShieldCheck size={22} />
              </div>
              <div>
                <h3 style={{ fontSize: 16, fontWeight: 600, color: "var(--color-text-primary)", margin: 0 }}>
                  Xác minh toàn vẹn chuỗi băm SHA-256
                </h3>
                <p style={{ fontSize: 12, color: "var(--color-text-secondary)", margin: 0 }}>
                  {integrityDoc.doc.title}
                </p>
              </div>
            </div>

            <div
              style={{
                fontSize: 13,
                lineHeight: 1.6,
                padding: "12px 16px",
                borderRadius: 6,
                background: integrityDoc.result.valid ? "#f0fdf4" : "#fef2f2",
                border: integrityDoc.result.valid ? "1px solid #bbf7d0" : "1px solid #fecaca",
                color: integrityDoc.result.valid ? "#166534" : "#991b1b",
                marginBottom: 16,
              }}
            >
              <p style={{ fontWeight: 600, margin: "0 0 4px 0" }}>
                {integrityDoc.result.valid
                  ? "✓ Toàn bộ chuỗi băm hoàn toàn hợp lệ"
                  : "✗ Phát hiện bất thường trong chuỗi băm"}
              </p>
              <p style={{ margin: 0 }}>{integrityDoc.result.message}</p>
              <p style={{ fontSize: 12, marginTop: 6, color: "var(--color-text-secondary)" }}>
                Tổng số phiên bản đã kiểm tra: {integrityDoc.result.totalVersions}
              </p>
            </div>

            {integrityDoc.result.issues && integrityDoc.result.issues.length > 0 && (
              <div
                style={{
                  maxHeight: 120,
                  overflowY: "auto",
                  background: "#fff1f2",
                  padding: 10,
                  borderRadius: 6,
                  fontSize: 12,
                  color: "#9f1239",
                  marginBottom: 16,
                }}
              >
                <ul style={{ margin: 0, paddingLeft: 16 }}>
                  {integrityDoc.result.issues.map((iss: string, idx: number) => (
                    <li key={idx}>{iss}</li>
                  ))}
                </ul>
              </div>
            )}

            <div style={{ display: "flex", justifyContent: "flex-end" }}>
              <button
                type="button"
                onClick={() => setIntegrityDoc(null)}
                className="ld-btn ld-btn-primary"
              >
                Đóng
              </button>
            </div>
          </div>
        </div>
      )}

    </AppShell>
  );
}

export default function DocumentListPage() {
  return (
    <Suspense
      fallback={
        <AppShell>
          <div style={{ padding: 40, textAlign: "center" }}>Đang tải danh sách tài liệu...</div>
        </AppShell>
      }
    >
      <DocumentListPageContent />
    </Suspense>
  );
}
