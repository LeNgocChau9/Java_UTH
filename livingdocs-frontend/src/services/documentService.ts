import { apiClient } from "./apiClient";

export function saveBlob(blob: Blob, filename: string) {
  const safe = filename.replace(/[<>:"/\\|?*]+/g, "_").trim() || "tai-lieu";
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = safe;
  document.body.appendChild(link);
  link.click();
  link.remove();
  URL.revokeObjectURL(url);
}

export function downloadMarkdownFile(title: string, markdown: string) {
  const base = (title || "tai-lieu").replace(/\.md$/i, "");
  saveBlob(new Blob([markdown ?? ""], { type: "text/markdown;charset=utf-8" }), `${base}.md`);
}
import type {
  CreateDocumentPayload,
  CollectionOwnerItem,
  DocCollection,
  SaveCollectionPayload,
  DocumentDetail,
  GroundingEvidenceItem,
  DocumentItem,
  DocumentVersionItem,
  DocumentAuditLogItem,
  ChangelogItem,
  PaginatedResponse,
  IntegrityCheckResult,
  RollbackResponse,
  UpdateDocumentPayload,
  ImportExternalDocPayload,
  KnowledgeChunkPageResponse,
} from "@/types/document";

export const documentService = {
  /**
   * Lấy danh sách tài liệu, hỗ trợ lọc theo collectionId hoặc repoId
   */
  async getDocuments(params?: {
    collectionId?: number;
    repoId?: number;
    keyword?: string;
    status?: string;
    templateId?: number;
  }): Promise<DocumentItem[]> {
    const res = await apiClient.get<DocumentItem[]>("/api/documents", {
      params,
    });
    return res.data;
  },

  /**
   * Lấy chi tiết tài liệu kèm nội dung mới nhất và lịch sử các phiên bản
   */
  /**
   * L?y danh sch b?ng ch?ng xc th?c Grounding (doc_code_links) c?a ti li?u
   */
  async getDocumentCodeLinks(docId: number): Promise<GroundingEvidenceItem[]> {
    const res = await apiClient.get<GroundingEvidenceItem[]>(`/api/documents/${docId}/code-links`);
    return res.data;
  },

  async getDocumentById(docId: number): Promise<DocumentDetail> {
    const res = await apiClient.get<DocumentDetail>(`/api/documents/${docId}`);
    return res.data;
  },

  /**
   * Tạo tài liệu mới và tự động sinh phiên bản Genesis v1
   */
  async createDocument(payload: CreateDocumentPayload): Promise<DocumentItem> {
    const res = await apiClient.post<DocumentItem>("/api/documents", payload);
    return res.data;
  },

  /**
   * Nạp tài liệu từ file Word (.docx)
   */
  async importDocx(formData: FormData): Promise<DocumentItem> {
    const res = await apiClient.post<DocumentItem>("/api/documents/import/docx", formData);
    return res.data;
  },

  /**
   * Xuất tài liệu hiện có sang file Word (.docx)
   */
  async exportDocx(docId: number): Promise<Blob> {
    const res = await apiClient.get(`/api/documents/${docId}/export/docx`, {
      responseType: "blob",
      headers: {
        Accept: "application/vnd.openxmlformats-officedocument.wordprocessingml.document, application/octet-stream, */*",
      },
    });
    return res.data;
  },

  /**
   * Xuất trực tiếp nội dung Markdown sang file Word (.docx)
   */
  async exportRawDocx(payload: { title: string; markdown: string }): Promise<Blob> {
    const res = await apiClient.post("/api/documents/export/docx", payload, {
      responseType: "blob",
      headers: {
        Accept: "application/vnd.openxmlformats-officedocument.wordprocessingml.document, application/octet-stream, */*",
      },
    });
    return res.data;
  },

  async exportCollectionZip(collectionId: number): Promise<Blob> {
    const res = await apiClient.get(`/api/collections/${collectionId}/export-zip`, {
      responseType: "blob",
      headers: {
        Accept: "application/zip, application/octet-stream, */*",
      },
    });
    return res.data;
  },

  async exportRepositoryZip(repositoryId: number): Promise<Blob> {
    const res = await apiClient.get(`/api/repositories/${repositoryId}/export-docs-zip`, {
      responseType: "blob",
      headers: {
        Accept: "application/zip, application/octet-stream, */*",
      },
    });
    return res.data;
  },


  /**
   * Nạp tài liệu từ nền tảng ngoài (Google Docs, Confluence, Jira, Markdown)
   */
  async importExternalDoc(payload: ImportExternalDocPayload): Promise<DocumentItem> {
    const res = await apiClient.post<DocumentItem>("/api/documents/import/external", payload);
    return res.data;
  },

  /**
   * Cập nhật tài liệu và tự động tạo phiên bản tiếp theo v(N+1) kèm chuỗi băm
   */
  async updateDocument(
    docId: number,
    payload: UpdateDocumentPayload
  ): Promise<DocumentItem> {
    const res = await apiClient.put<DocumentItem>(
      `/api/documents/${docId}`,
      payload
    );
    return res.data;
  },

  /**
   * Xóa tài liệu
   */
  async deleteDocument(docId: number): Promise<void> {
    await apiClient.delete(`/api/documents/${docId}`);
  },

  /**
   * Lấy tài liệu liên kết chính thức duy nhất của một Repository (nếu đã khởi tạo)
   */
  async getCanonicalDocumentByRepo(
    repoId: number
  ): Promise<{ linked: boolean; document: DocumentDetail | null }> {
    const res = await apiClient.get<{ linked: boolean; document: DocumentDetail | null }>(
      `/api/documents/repo/${repoId}/canonical`
    );
    return res.data;
  },

  /**
   * Đồng bộ lại nội dung mới nhất từ Google Docs hoặc Confluence vào chính tài liệu đã liên kết
   */
  async syncExternalDocument(docId: number, apiToken?: string): Promise<DocumentItem> {
    const res = await apiClient.post<DocumentItem>(
      `/api/documents/${docId}/sync-external`,
      apiToken ? { apiToken } : {}
    );
    return res.data;
  },

  /**
   * Chuyển trạng thái tài liệu từ REJECTED về DRAFT (Mở lại bản nháp)
   */
  async reopenDraft(docId: number): Promise<DocumentItem> {
    try {
      const res = await apiClient.post<DocumentItem>(`/api/documents/${docId}/reopen-draft`);
      return res.data;
    } catch {
      // Fallback: cập nhật status thành DRAFT qua PUT /api/documents/{docId}
      const res = await apiClient.put<DocumentItem>(`/api/documents/${docId}`, {
        status: "DRAFT",
      });
      return res.data;
    }
  },

  /**
   * Xuất bản tài liệu lên GitHub repository
   */
  async publishToGitHub(
    docId: number,
    data?: { githubToken?: string; commitMessage?: string }
  ): Promise<{ status: string; message?: string; commitSha?: string; targetPath?: string }> {
    const res = await apiClient.post(`/api/documents/${docId}/publish-to-github`, data || {});
    return res.data;
  },

  /**
   * Developer gửi tài liệu lên quy trình phê duyệt
   */
  async submitForReview(docId: number): Promise<DocumentItem> {
    const res = await apiClient.post<DocumentItem>(
      `/api/documents/${docId}/submit-review`
    );
    return res.data;
  },

  /**
   * Staff duyệt hoặc từ chối tài liệu (Cấp 1)
   */
  async reviewByStaff(
    docId: number,
    payload: { decision: "APPROVE" | "REJECT"; comment?: string }
  ): Promise<DocumentItem> {
    const res = await apiClient.post<DocumentItem>(
      `/api/documents/${docId}/staff-review`,
      payload
    );
    return res.data;
  },

  /**
   * Alias tương thích cho trang Hàng đợi xem xét của Staff
   */
  async processStaffReview(
    docId: number,
    payload: { decision: "APPROVE" | "REJECT"; comment?: string }
  ): Promise<DocumentItem> {
    return this.reviewByStaff(docId, payload);
  },

  /**
   * Manager phê duyệt tài liệu (Cấp 2)
   */
  async reviewByManager(
    docId: number,
    payload: { decision: "PUBLISH" | "APPROVE" | "RETURN_STAFF" | "REJECT"; comment?: string }
  ): Promise<DocumentItem> {
    const res = await apiClient.post<DocumentItem>(
      `/api/documents/${docId}/manager-review`,
      payload
    );
    return res.data;
  },

  processManagerReview(
    docId: number,
    payload: { decision: "PUBLISH" | "APPROVE" | "RETURN_STAFF" | "REJECT"; comment?: string }
  ): Promise<DocumentItem> {
    return this.reviewByManager(docId, payload);
  },

  /**
   * Lấy nhật ký lịch sử thay đổi (Audit trail) của tài liệu
   */
  async getDocumentAuditTrail(docId: number): Promise<DocumentAuditLogItem[]> {
    const res = await apiClient.get<DocumentAuditLogItem[]>(
      `/api/documents/${docId}/audit-trail`
    );
    return res.data;
  },

  /**
   * Lấy danh sách changelog của một tài liệu cụ thể
   */
  async getDocumentChangelogs(docId: number): Promise<ChangelogItem[]> {
    const res = await apiClient.get<ChangelogItem[]>(
      `/api/documents/${docId}/changelogs`
    );
    return res.data;
  },

  /**
   * Lấy danh sách changelog toàn hệ thống có hỗ trợ lọc và phân trang
   */
  async getSystemChangelogs(params?: {
    actorRole?: string;
    repoId?: number;
    fromDate?: string;
    toDate?: string;
    page?: number;
    size?: number;
  }): Promise<PaginatedResponse<ChangelogItem>> {
    const res = await apiClient.get<PaginatedResponse<ChangelogItem>>("/api/changelogs", {
      params,
    });
    return res.data;
  },

  /**
   * Xác thực tính toàn vẹn chuỗi băm SHA-256
   */
  async verifyIntegrity(docId: number): Promise<IntegrityCheckResult> {
    const res = await apiClient.get<IntegrityCheckResult>(
      `/api/documents/${docId}/verify-integrity`
    );
    return res.data;
  },

  /**
   * Lấy danh sách toàn bộ phiên bản của tài liệu (từ mới nhất đến cũ nhất)
   */
  async getDocumentVersions(docId: number): Promise<DocumentVersionItem[]> {
    const res = await apiClient.get<DocumentVersionItem[]>(
      `/api/documents/${docId}/versions`
    );
    return res.data;
  },

  /**
   * Lấy chi tiết và nội dung của một phiên bản cụ thể
   */
  async getDocumentVersion(
    docId: number,
    versionNum: number
  ): Promise<DocumentVersionItem> {
    const res = await apiClient.get<DocumentVersionItem>(
      `/api/documents/${docId}/versions/${versionNum}`
    );
    return res.data;
  },

  /**
   * Khôi phục tài liệu về phiên bản chỉ định (tạo phiên bản mới bảo toàn chuỗi băm)
   */
  async rollbackToVersion(
    docId: number,
    payload: {
      targetVersion: number;
      reason?: string;
      actorRole?: string;
    }
  ): Promise<RollbackResponse> {
    const res = await apiClient.post<RollbackResponse>(
      `/api/documents/${docId}/rollback`,
      payload
    );
    return res.data;
  },

  /**
   * Lấy danh sách toàn bộ các bộ sưu tập tài liệu
   */
  async getCollections(): Promise<DocCollection[]> {
    const res = await apiClient.get<DocCollection[]>("/api/collections");
    return res.data;
  },

  /**
   * Lấy danh sách nhân sự (Tech Lead / Developer) để gán làm Chủ sở hữu (Owner) cho bộ sưu tập
   */
  async getCollectionOwners(): Promise<CollectionOwnerItem[]> {
    const res = await apiClient.get<CollectionOwnerItem[]>("/api/collections/owners");
    return res.data;
  },

  /**
   * Tạo bộ sưu tập mới
   */
  async createCollection(payload: SaveCollectionPayload): Promise<DocCollection> {
    const res = await apiClient.post<DocCollection>(
      "/api/collections",
      payload
    );
    return res.data;
  },

  /**
   * Cập nhật bộ sưu tập và chuyển giao quyền sở hữu (Owner)
   */
  async updateCollection(id: number, payload: SaveCollectionPayload): Promise<DocCollection> {
    const res = await apiClient.put<DocCollection>(
      `/api/collections/${id}`,
      payload
    );
    return res.data;
  },

  /**
   * Gán hoặc đồng bộ danh sách tài liệu thuộc về một bộ sưu tập
   */
  async assignDocumentsToCollection(
    collectionId: number,
    documentIds: number[],
    replaceAll = true
  ): Promise<DocCollection> {
    const res = await apiClient.post<DocCollection>(
      `/api/collections/${collectionId}/documents`,
      { documentIds, replaceAll }
    );
    return res.data;
  },

  /**
   * Gỡ một tài liệu khỏi bộ sưu tập
   */
  async removeDocumentFromCollection(collectionId: number, docId: number): Promise<DocCollection> {
    const res = await apiClient.delete<DocCollection>(
      `/api/collections/${collectionId}/documents/${docId}`
    );
    return res.data;
  },

  /**
   * Gán hoặc gỡ trực tiếp một tài liệu vào/khỏi bộ sưu tập mà không tạo phiên bản mới
   */
  async assignDocumentCollection(
    docId: number,
    collectionId: number | null
  ): Promise<DocumentDetail> {
    const res = await apiClient.put<DocumentDetail>(
      `/api/documents/${docId}/collection`,
      { collectionId }
    );
    return res.data;
  },

  /**
   * Khôi phục đồng loạt mọi tài liệu trong bộ sưu tập về mốc thời gian đã chọn.
   */
  async rollbackCollection(
    collectionId: number,
    payload: {
      beforeTimestamp?: string;
      stepsBack?: number;
      reason?: string;
      actorRole?: string;
    },
  ): Promise<{
    collectionId: number;
    collectionName: string;
    totalDocuments: number;
    rolledBackCount: number;
    skippedCount: number;
    message: string;
  }> {
    const res = await apiClient.post(`/api/collections/${collectionId}/rollback`, payload);
    return res.data;
  },

  async deleteCollection(id: number): Promise<void> {
    await apiClient.delete(`/api/collections/${id}`);
  },

  async getKnowledgeChunks(params?: {
    repoId?: number;
    docId?: number;
    keyword?: string;
    page?: number;
    size?: number;
  }): Promise<KnowledgeChunkPageResponse> {
    const res = await apiClient.get<KnowledgeChunkPageResponse>("/api/documents/chunks", {
      params,
    });
    return res.data;
  },

  async createKnowledgeChunk(payload: {
    repositoryId: number;
    documentId?: number | null;
    sourcePath?: string;
    content: string;
  }) {
    const res = await apiClient.post("/api/documents/chunks", payload);
    return res.data;
  },

  async updateKnowledgeChunk(
    chunkId: number,
    payload: { sourcePath?: string; content: string },
  ) {
    const res = await apiClient.put(`/api/documents/chunks/${chunkId}`, payload);
    return res.data;
  },

  async deleteKnowledgeChunk(chunkId: number): Promise<void> {
    await apiClient.delete(`/api/documents/chunks/${chunkId}`);
  },
};
