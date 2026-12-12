import { apiClient } from "./apiClient";

export interface CodeEntityDto {
  entityId?: number;
  repositoryId: number;
  filePath: string;
  entityType: "CLASS" | "INTERFACE" | "ENUM" | "RECORD" | "METHOD" | "CONSTRUCTOR" | string;
  className?: string;
  methodName?: string;
  signature: string;
  returnType?: string;
  parameters?: string;
  startLine: number;
  endLine: number;
  commitHash?: string;
  docStatus: "DOCUMENTED" | "UNDOCUMENTED" | "OUTDATED" | "DRIFTED" | string;
  javadoc?: string;
  annotations?: string[];
  callTargets?: string[];
  extendsClass?: string;
  implementsInterfaces?: string[];
  imports?: string[];
  createdAt?: string;
  updatedAt?: string;
}

export interface IndexFilePayload {
  repositoryId: number;
  filePath: string;
  sourceCode: string;
  commitHash?: string;
}

export interface AstExtractResponseDto {
  status: string;
  mode: string;
  file_path: string;
  commit_hash: string;
  total_entities: number;
  entities: {
    entity_type: string;
    class_name?: string;
    method_name?: string;
    signature: string;
    return_type?: string;
    parameters?: string;
    start_line: number;
    end_line: number;
    doc_status: string;
    javadoc?: string;
  }[];
}

export interface DocCoverageDto {
  repositoryId: number;
  filePath?: string | null;
  totalEntities: number;
  documentedEntities: number;
  undocumentedEntities: number;
  coveragePercentage: number;
  byEntityType: Record<string, number>;
  documentedByEntityType: Record<string, number>;
}

export interface DocumentationGapDto {
  entityId?: number;
  repositoryId: number;
  repoName?: string;
  repoFullName?: string;
  filePath: string;
  packagePath?: string;
  entityType: "CLASS" | "INTERFACE" | "METHOD" | "CONSTRUCTOR" | "ENUM" | "RECORD" | string;
  className?: string;
  methodName?: string;
  signature: string;
  returnType?: string;
  parameters?: string;
  startLine: number;
  endLine: number;
  commitHash?: string;
  docStatus: string;
  suggestedDocTitle?: string;
  suggestedTemplateType?: string;
  aiGenerateUrl?: string;
  createdAt?: string;
}

export interface DocGapSummaryDto {
  repositoryId?: number;
  repoFullName?: string;
  totalEntities: number;
  totalGaps: number;
  documentedEntities: number;
  coveragePercentage: number;
  totalClasses: number;
  totalInterfaces: number;
  totalMethods: number;
  packages: string[];
  items: DocumentationGapDto[];
}

export interface EntityDocRegeneratePayload {
  entityId?: number;
  repositoryId: number;
  documentId?: number;
  filePath: string;
  entityType: string;
  className?: string;
  methodName?: string;
  signature: string;
  returnType?: string;
  parameters?: string;
  startLine: number;
  endLine: number;
  javadoc?: string;
  sourceCode?: string;
  commitHash?: string;
  instruction?: string;
}

export interface EntityDocRegenerateResponse {
  versionId?: number;
  documentId?: number;
  documentTitle?: string;
  targetPath?: string;
  versionNumber: number;
  contentHash?: string;
  previousHash?: string;
  entityId?: number;
  repositoryId: number;
  filePath: string;
  entityType: string;
  className?: string;
  methodName?: string;
  signature: string;
  returnType?: string;
  parameters?: string;
  startLine: number;
  endLine: number;
  docStatus: string;
  status: string;
  updatedSectionMarkdown: string;
  fullMarkdown: string;
  summaryOfChanges?: string;
  mode?: string;
}

export const codeEntityService = {
  /**
   * Lấy danh sách entities theo repository ID
   */
  async getByRepository(repositoryId: number): Promise<CodeEntityDto[]> {
    const res = await apiClient.get<CodeEntityDto[]>(
      `/api/v1/code-entities/repository/${repositoryId}`
    );
    return res.data;
  },

  /**
   * Lấy danh sách entities của một file cụ thể trong repository
   */
  async getByFile(repositoryId: number, filePath: string): Promise<CodeEntityDto[]> {
    const res = await apiClient.get<CodeEntityDto[]>(
      `/api/v1/code-entities/repository/${repositoryId}/file`,
      {
        params: { filePath },
      }
    );
    return res.data;
  },

  /**
   * Tính toán tỷ lệ bao phủ tài liệu (% Coverage) của repository
   */
  async getRepositoryCoverage(repositoryId: number): Promise<DocCoverageDto> {
    const res = await apiClient.get<DocCoverageDto>(
      `/api/v1/code-entities/repository/${repositoryId}/coverage`
    );
    return res.data;
  },

  async scanRepository(repositoryId: number, branch?: string): Promise<DocCoverageDto> {
    const res = await apiClient.post<DocCoverageDto>(
      `/api/v1/code-entities/repository/${repositoryId}/scan`,
      null,
      { params: branch ? { branch } : undefined }
    );
    return res.data;
  },

  /**
   * Tính toán tỷ lệ bao phủ tài liệu (% Coverage) của một file
   */
  async getFileCoverage(repositoryId: number, filePath: string): Promise<DocCoverageDto> {
    const res = await apiClient.get<DocCoverageDto>(
      `/api/v1/code-entities/repository/${repositoryId}/file/coverage`,
      {
        params: { filePath },
      }
    );
    return res.data;
  },

  /**
   * Lập chỉ mục file Java: Gửi code sang FastAPI bóc tách và lưu vào CSDL
   */
  async indexFile(payload: IndexFilePayload): Promise<CodeEntityDto[]> {
    const res = await apiClient.post<CodeEntityDto[]>(
      "/api/v1/code-entities/index",
      payload
    );
    return res.data;
  },

  /**
   * Xem trước bóc tách AST mà không lưu vào CSDL
   */
  async previewExtract(payload: IndexFilePayload): Promise<AstExtractResponseDto> {
    const res = await apiClient.post<AstExtractResponseDto>(
      "/api/v1/code-entities/extract-preview",
      payload
    );
    return res.data;
  },

  /**
   * Lấy danh sách khoảng trống tài liệu (Documentation Gaps) chưa có tài liệu kèm bộ lọc
   */
  async getDocumentationGaps(params?: {
    repositoryId?: number;
    packagePath?: string;
    entityType?: string;
    search?: string;
  }): Promise<DocGapSummaryDto> {
    const res = await apiClient.get<DocGapSummaryDto>("/api/v1/code-entities/gaps", {
      params,
    });
    return res.data;
  },

  /**
   * Tạo lại tài liệu cục bộ cho một thực thể mã nguồn cụ thể (Method / Class) từ Cây mã nguồn.
   * Chỉ cập nhật đúng mục (section) của thực thể đó trong tài liệu tổng thể và lưu thành phiên bản nháp (DRAFT).
   */
  async regenerateEntityDoc(
    payload: EntityDocRegeneratePayload
  ): Promise<EntityDocRegenerateResponse> {
    const url = payload.entityId
      ? `/api/v1/code-entities/${payload.entityId}/regenerate-doc`
      : "/api/v1/code-entities/regenerate-doc";
    const res = await apiClient.post<EntityDocRegenerateResponse>(url, payload);
    return res.data;
  },
};
