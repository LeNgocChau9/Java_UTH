package com.example.livingdocs_backend.application.service;

/**
 * Task tuần 7: Quản lý tài liệu và lịch sử phiên bản tài liệu đồng bộ trôi dạt.
 */
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.example.livingdocs_backend.application.dto.ChangelogResponse;
import com.example.livingdocs_backend.application.dto.CreateDocumentRequest;
import com.example.livingdocs_backend.application.dto.DocumentAuditLogResponse;
import com.example.livingdocs_backend.application.dto.DocumentDetailResponse;
import com.example.livingdocs_backend.application.dto.DocumentResponse;
import com.example.livingdocs_backend.application.dto.DocumentVersionResponse;
import com.example.livingdocs_backend.application.dto.ImportExternalDocRequest;
import com.example.livingdocs_backend.application.dto.IntegrityCheckResponse;
import com.example.livingdocs_backend.application.dto.ManagerReviewDecisionRequest;
import com.example.livingdocs_backend.application.dto.PublishToGitHubRequest;
import com.example.livingdocs_backend.application.dto.PublishToGitHubResponse;
import com.example.livingdocs_backend.application.dto.RegenerateEntityDocRequest;
import com.example.livingdocs_backend.application.dto.RegenerateEntityDocResponse;
import com.example.livingdocs_backend.application.dto.RollbackResponse;
import com.example.livingdocs_backend.application.dto.StaffReviewDecisionRequest;
import com.example.livingdocs_backend.application.dto.UpdateDocumentRequest;
import com.example.livingdocs_backend.application.dto.ai.DocRewriteRequestDto;
import com.example.livingdocs_backend.application.dto.ai.DocRewriteResponseDto;
import com.example.livingdocs_backend.application.dto.github.GitHubPublishResultDto;
import com.example.livingdocs_backend.application.port.AuditServicePort;
import com.example.livingdocs_backend.application.port.DocumentServicePort;
import com.example.livingdocs_backend.application.port.GitHubClientPort;
import com.example.livingdocs_backend.domain.exception.DocumentNotFoundException;
import com.example.livingdocs_backend.domain.exception.DocumentVersionNotFoundException;
import com.example.livingdocs_backend.domain.model.ActorRole;
import com.example.livingdocs_backend.domain.model.AuditAction;
import com.example.livingdocs_backend.domain.model.Document;
import com.example.livingdocs_backend.domain.model.DocumentStateMachine;
import com.example.livingdocs_backend.domain.model.DocumentStatus;
import com.example.livingdocs_backend.domain.model.DocumentVersion;
import com.example.livingdocs_backend.domain.repository.DocumentRepositoryPort;
import com.example.livingdocs_backend.domain.repository.DocumentVersionRepositoryPort;
import com.example.livingdocs_backend.domain.util.HashUtils;
import com.example.livingdocs_backend.infrastructure.parser.DocxToMarkdownParser;
import com.example.livingdocs_backend.infrastructure.persistence.entity.CodeEntityJpaEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.DocCodeLinkEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.RepositoryEntity;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataCodeEntityRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocCodeLinkRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataGitHubConnectionRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataRepositoryRepository;
import com.example.livingdocs_backend.infrastructure.security.TenantAccessService;

import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
public class DocumentServiceImpl implements DocumentServicePort {

    private final DocumentRepositoryPort documentRepositoryPort;
    private final DocumentVersionRepositoryPort documentVersionRepositoryPort;
    private final AuditServicePort auditServicePort;
    private final com.example.livingdocs_backend.application.port.ChangelogServicePort changelogServicePort;
    private final SpringDataRepositoryRepository repositoryRepository;
    private final SpringDataGitHubConnectionRepository gitHubConnectionRepository;
    private final GitHubClientPort gitHubClient;
    private final TemplateStructureCheck templateStructureCheck;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SpringDataCodeEntityRepository codeEntityRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SpringDataDocCodeLinkRepository docCodeLinkRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocCollectionRepository collectionRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RestClient restClient;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.ai.GeminiDirectClient geminiDirectClient;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AiRuntimeConfigService aiRuntimeConfigService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.notification.ExternalIntegrationWebhookDispatcher webhookDispatcher;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ExternalDocumentFetchService externalDocumentFetchService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ExternalIntegrationService externalIntegrationService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TenantAccessService tenantAccessService;

    @org.springframework.beans.factory.annotation.Value("${ai.engine.url:http://localhost:8000}")
    private String aiEngineUrl;

    @org.springframework.beans.factory.annotation.Autowired
    public DocumentServiceImpl(
            DocumentRepositoryPort documentRepositoryPort,
            DocumentVersionRepositoryPort documentVersionRepositoryPort,
            AuditServicePort auditServicePort,
            com.example.livingdocs_backend.application.port.ChangelogServicePort changelogServicePort,
            SpringDataRepositoryRepository repositoryRepository,
            SpringDataGitHubConnectionRepository gitHubConnectionRepository,
            GitHubClientPort gitHubClient,
            TemplateStructureCheck templateStructureCheck) {
        this.documentRepositoryPort = documentRepositoryPort;
        this.documentVersionRepositoryPort = documentVersionRepositoryPort;
        this.auditServicePort = auditServicePort;
        this.changelogServicePort = changelogServicePort;
        this.repositoryRepository = repositoryRepository;
        this.gitHubConnectionRepository = gitHubConnectionRepository;
        this.gitHubClient = gitHubClient;
        this.templateStructureCheck = templateStructureCheck;
    }

    @Override
    @Transactional
    public DocumentResponse createDocument(CreateDocumentRequest request, Long actorId, String actorRole) {
        if (tenantAccessService != null) {
            if (request.getRepoId() != null) {
                tenantAccessService.requireRepositoryAccess(request.getRepoId());
            } else {
                tenantAccessService.resolveWriteWorkspaceId(null);
            }
            if (request.getCollectionId() != null) {
                tenantAccessService.requireCollectionAccess(request.getCollectionId());
            }
        }
        ensureRepoCanInitializeCanonicalDoc(request.getRepoId());

        ActorRole role = resolveActorRole(request.getActorRole(), actorRole);
        String triggerType = (request.getTriggerType() != null && !request.getTriggerType().isBlank())
                ? request.getTriggerType()
                : "MANUAL_CREATE";

        // 1. Tạo bản ghi Document khởi tạo (version 1, trạng thái DRAFT)
        Document newDoc = Document.builder()
                .repoId(request.getRepoId())
                .collectionId(request.getCollectionId())
                .title(request.getTitle())
                .targetPath(request.getTargetPath())
                .templateId(request.getTemplateId())
                .sourceType("MANUAL")
                .status(DocumentStatus.DRAFT)
                .currentVersion(1)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        Document savedDoc = documentRepositoryPort.save(newDoc);

        // 2. Tính toán mã băm (Genesis Hash) cho phiên bản 1
        String prevHash = HashUtils.GENESIS_HASH;
        String hash = HashUtils.calculateVersionHash(
                prevHash,
                1,
                request.getContent(),
                role.name(),
                triggerType);

        // 3. Tự động tạo bản ghi document_versions v1
        DocumentVersion version1 = DocumentVersion.builder()
                .docId(savedDoc.getDocId())
                .versionNum(1)
                .content(request.getContent())
                .actorRole(role)
                .triggerType(triggerType)
                .prevHash(prevHash)
                .hash(hash)
                .createdAt(Instant.now())
                .build();
        DocumentVersion savedVersion1 = documentVersionRepositoryPort.save(version1);

        log.info("Đã tạo mới tài liệu ID: {} kèm phiên bản v1 (Hash: {})", savedDoc.getDocId(), hash);

        // 4. Ghi nhận Audit Log
        if (auditServicePort != null) {
            String pathInfo = savedDoc.getTargetPath() != null ? " (Đường dẫn: " + savedDoc.getTargetPath() + ")" : "";
            auditServicePort.recordDocumentAction(
                    actorId,
                    savedDoc.getDocId(),
                    AuditAction.DOCUMENT_CREATED,
                    "Khởi tạo tài liệu v1: \"" + savedDoc.getTitle() + "\"" + pathInfo);
        }

        // 5. Tự động ghi nhận Changelog
        if (changelogServicePort != null) {
            changelogServicePort.logChange(
                    savedDoc.getDocId(),
                    savedVersion1.getVersionId(),
                    actorId,
                    role.name(),
                    "Khởi tạo tài liệu v1: \"" + savedDoc.getTitle() + "\"");
        }

        // 6. Tự động cắt chunk tri thức RAG ngay khi khởi tạo tài liệu
        indexDocumentChunks(savedDoc, request.getContent());

        return toDocumentResponse(savedDoc, savedVersion1);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<DocumentDetailResponse> getCanonicalDocumentForRepo(Long repoId) {
        if (repoId == null) {
            return Optional.empty();
        }
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(repoId);
        }
        List<Document> docs = documentRepositoryPort.findByRepoId(repoId);
        if (docs == null || docs.isEmpty()) {
            return Optional.empty();
        }
        return docs.stream()
                .filter(d -> !Boolean.TRUE.equals(d.getIsFrozen()))
                .findFirst()
                .map(d -> getDocumentById(d.getDocId()));
    }

    @Override
    @Transactional
    public DocumentResponse syncLinkedExternalDocument(Long docId, String apiToken, Long actorId, String actorRole) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        Document document = documentRepositoryPort.findById(docId)
                .orElseThrow(() -> new DocumentNotFoundException(docId));
        assertNotFrozen(document);

        String sourceType = document.getSourceType() != null ? document.getSourceType().toUpperCase().trim() : "";
        String sourceUrl = document.getSourceUrl();
        if ((!"GOOGLE_DOCS".equals(sourceType) && !"CONFLUENCE".equals(sourceType))
                || sourceUrl == null || sourceUrl.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Tài liệu này không liên kết với Google Docs hoặc Confluence."
            );
        }

        if (apiToken != null && !apiToken.isBlank()
                && externalIntegrationService != null
                && "CONFLUENCE".equals(sourceType)
                && document.getRepoId() != null) {
            try {
                Long wsId = tenantAccessService != null
                        ? tenantAccessService.requireRepositoryAccess(document.getRepoId())
                        : null;
                var updateReq = new com.example.livingdocs_backend.application.dto.integration.UpdateExternalIntegrationRequest();
                updateReq.setEnabled(true);
                updateReq.setApiToken(apiToken.trim());
                externalIntegrationService.upsertIntegration(sourceType, updateReq, actorId, wsId);
            } catch (Exception ignored) {}
        }

        ExternalDocumentFetchService fetcher = this.externalDocumentFetchService != null
                ? this.externalDocumentFetchService
                : new ExternalDocumentFetchService(new com.fasterxml.jackson.databind.ObjectMapper(), null);
        String latestContent = fetcher.fetchContent(sourceType, sourceUrl, apiToken);
        if (latestContent == null || latestContent.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Không lấy được nội dung mới từ nguồn " + sourceType);
        }

        UpdateDocumentRequest updateReq = UpdateDocumentRequest.builder()
                .content(latestContent)
                .actorRole(actorRole)
                .triggerType("SYNC_" + sourceType)
                .build();
        DocumentResponse updated = updateDocument(docId, updateReq, actorId, actorRole);
        autoLinkDocumentWithCode(docId, document.getRepoId(), latestContent);
        return updated;
    }

    private void assertNotFrozen(Document document) {
        if (document != null && Boolean.TRUE.equals(document.getIsFrozen())) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Tài liệu đã bị đóng băng do kho GitHub cũ của nhóm đã hủy liên kết."
            );
        }
    }

    private void ensureRepoCanInitializeCanonicalDoc(Long repoId) {
        if (repoId == null) return;
        List<Document> existingDocs = documentRepositoryPort.findByRepoId(repoId);
        if (existingDocs != null) {
            Document existing = existingDocs.stream()
                    .filter(d -> !Boolean.TRUE.equals(d.getIsFrozen()))
                    .findFirst()
                    .orElse(null);
            if (existing != null) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Kho lưu trữ này đã liên kết tài liệu chính \"" + existing.getTitle()
                                + "\" (#" + existing.getDocId()
                                + "). Chỉ được thao tác trực tiếp trên tài liệu đã liên kết (chỉ Admin/Manager xóa mới có thể liên kết lại)."
                );
            }
        }
    }

    @Override
    @Transactional
    public DocumentResponse updateDocument(Long docId, UpdateDocumentRequest request, Long actorId, String actorRole) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
            if (request != null && request.getCollectionId() != null) {
                tenantAccessService.requireCollectionAccess(request.getCollectionId());
            }
        }
        Document document = documentRepositoryPort.findById(docId)
                .orElseThrow(() -> new DocumentNotFoundException(docId));
        assertNotFrozen(document);

        DocumentStatus currentStatus = document.getStatus() != null ? document.getStatus() : DocumentStatus.DRAFT;

        // 1. Chặn việc tự ý đổi raw status trái phép qua PUT /api/documents/{docId}
        if (request != null && request.getStatus() != null && request.getStatus() != currentStatus) {
            throw new com.example.livingdocs_backend.domain.exception.InvalidDocumentStatusTransitionException(
                    currentStatus, request.getStatus());
        }

        // Theo quy trình 1 Repo <-> 1 Tài liệu chính: sửa tài liệu đã PUBLISHED sẽ tạo phiên bản nháp mới v(N+1) trên chính docId này
        if (currentStatus == DocumentStatus.PUBLISHED) {
            document.setStatus(DocumentStatus.DRAFT);
        }

        ActorRole role = resolveActorRole(request.getActorRole(), actorRole);
        String triggerType = (request.getTriggerType() != null && !request.getTriggerType().isBlank())
                ? request.getTriggerType()
                : "MANUAL_UPDATE";

        // Lấy phiên bản mới nhất hiện tại để kế thừa chuỗi băm prev_hash và nội dung cũ
        // nếu cần
        DocumentVersion latestVersion = documentVersionRepositoryPort.findLatestByDocId(docId).orElse(null);
        String prevHash = (latestVersion != null && latestVersion.getHash() != null)
                ? latestVersion.getHash()
                : HashUtils.GENESIS_HASH;

        int nextVersionNum = document.getCurrentVersion() != null ? document.getCurrentVersion() + 1 : 2;

        String contentToSave = (request.getContent() != null && !request.getContent().isBlank())
                ? request.getContent()
                : (latestVersion != null && latestVersion.getContent() != null ? latestVersion.getContent() : "");

        // Tính toán hash cho phiên bản mới
        String newHash = HashUtils.calculateVersionHash(
                prevHash,
                nextVersionNum,
                contentToSave,
                role.name(),
                triggerType);

        // Tự động tạo bản ghi document_versions mới
        DocumentVersion nextVersion = DocumentVersion.builder()
                .docId(docId)
                .versionNum(nextVersionNum)
                .content(contentToSave)
                .actorRole(role)
                .triggerType(triggerType)
                .prevHash(prevHash)
                .hash(newHash)
                .createdAt(Instant.now())
                .build();
        DocumentVersion savedVersion = documentVersionRepositoryPort.save(nextVersion);

        // Cập nhật thông tin Document cha (giữ nguyên trạng thái hợp lệ hiện tại, không cho phép tự ý đổi raw status)
        if (request.getTitle() != null && !request.getTitle().isBlank()) {
            document.setTitle(request.getTitle());
        }
        if (request.getTargetPath() != null) {
            document.setTargetPath(request.getTargetPath());
        }
        if (request.getCollectionId() != null) {
            document.setCollectionId(request.getCollectionId());
        }
        document.setCurrentVersion(nextVersionNum);
        document.setUpdatedAt(Instant.now());
        Document updatedDoc = documentRepositoryPort.save(document);

        log.info("Đã cập nhật tài liệu ID: {} lên phiên bản v{} (Hash: {}, PrevHash: {})",
                docId, nextVersionNum, newHash, prevHash);

        // Ghi nhận Audit Log
        if (auditServicePort != null) {
            StringBuilder detailBuilder = new StringBuilder();
            detailBuilder.append("Cập nhật tài liệu lên phiên bản v").append(nextVersionNum);
            detailBuilder.append(" (Tiêu đề: \"").append(updatedDoc.getTitle()).append("\")");
            if (request.getStatus() != null) {
                detailBuilder.append(" [Trạng thái: ").append(updatedDoc.getStatus()).append("]");
            }
            auditServicePort.recordDocumentAction(
                    actorId,
                    docId,
                    AuditAction.DOCUMENT_UPDATED,
                    detailBuilder.toString());
        }

        // Tự động ghi nhận Changelog
        if (changelogServicePort != null) {
            String summary = "Cập nhật tài liệu lên phiên bản v" + nextVersionNum + " (Tiêu đề: \""
                    + updatedDoc.getTitle() + "\")";
            changelogServicePort.logChange(
                    docId,
                    savedVersion.getVersionId(),
                    actorId,
                    role.name(),
                    summary);
        }

        // Tự động cắt lại chunk tri thức RAG mỗi khi nội dung tài liệu được cập nhật
        indexDocumentChunks(updatedDoc, contentToSave);

        return toDocumentResponse(updatedDoc, savedVersion);
    }

    @Override
    @Transactional(readOnly = true)
    public DocumentDetailResponse getDocumentById(Long docId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        Document document = documentRepositoryPort.findById(docId)
                .orElseThrow(() -> new DocumentNotFoundException(docId));

        DocumentVersion latestVersion = documentVersionRepositoryPort.findLatestByDocId(docId).orElse(null);
        List<DocumentVersionResponse> history = documentVersionRepositoryPort
                .findAllByDocIdOrderByVersionNumDesc(docId)
                .stream()
                .map(this::toVersionResponse)
                .collect(Collectors.toList());

        return DocumentDetailResponse.builder()
                .docId(document.getDocId())
                .collectionId(document.getCollectionId())
                .repoId(document.getRepoId())
                .title(document.getTitle())
                .targetPath(document.getTargetPath())
                .status(document.getStatus())
                .currentVersion(document.getCurrentVersion())
                .latestVersion(latestVersion != null ? toVersionResponse(latestVersion) : null)
                .versionHistory(history)
                .createdAt(document.getCreatedAt())
                .updatedAt(document.getUpdatedAt())
                .templateId(document.getTemplateId())
                .sourceType(document.getSourceType() != null ? document.getSourceType() : "MANUAL")
                .sourceUrl(document.getSourceUrl())
                .structureWarning(structureWarning(document, latestVersion))
                .missingHeadings(missingHeadings(document, latestVersion))
                .isFrozen(Boolean.TRUE.equals(document.getIsFrozen()))
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DocumentResponse> listDocuments(Long repoId, Long collectionId) {
        return searchDocuments(repoId, collectionId, null, null, null);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DocumentResponse> searchDocuments(Long repoId, Long collectionId, String keyword, String status, Long templateId) {
        Long workspaceId = null;
        if (tenantAccessService != null) {
            if (repoId != null) {
                tenantAccessService.requireRepositoryAccess(repoId);
            }
            if (collectionId != null) {
                tenantAccessService.requireCollectionAccess(collectionId);
            }
            TenantAccessService.TenantScope scope = tenantAccessService.currentScope();
            if (scope.unassigned()) {
                return Collections.emptyList();
            }
            workspaceId = tenantAccessService.resolveReadWorkspaceId(null);
        }
        if (jdbcTemplate != null) {
            try {
                return executeSqlHybridSearch(repoId, collectionId, keyword, status, templateId, workspaceId);
            } catch (Exception ex) {
                log.warn("[SearchDocuments] SQL Hybrid Search không thực thi được (fallback sang tìm kiếm an toàn): {}", ex.getMessage());
            }
        }
        try {
            return fallbackSearch(repoId, collectionId, keyword, status, templateId, workspaceId);
        } catch (Exception ex) {
            log.error("[SearchDocuments] Fallback search không thực thi được: {}", ex.getMessage(), ex);
            return Collections.emptyList();
        }
    }

    private List<DocumentResponse> executeSqlHybridSearch(Long repoId, Long collectionId, String keyword, String status, Long templateId, Long workspaceId) {
        String kw = (keyword != null && !keyword.isBlank()) ? keyword.trim() : null;
        String st = (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) ? status.trim().toUpperCase() : null;
        boolean isUnderReviewFilter = "UNDER_REVIEW".equals(st) || "REVIEW".equals(st);

        if (kw != null) {
            String queryVector = null;
            try {
                Map<String, Object> embReq = new HashMap<>();
                embReq.put("text", kw);
                if (aiRuntimeConfigService != null) {
                    aiRuntimeConfigService.applyRuntimeSettings(embReq);
                }
                Map<String, Object> embResp = getEffectiveRestClient().post()
                        .uri("/v1/embeddings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(embReq)
                        .retrieve()
                        .body(Map.class);
                if (embResp != null && embResp.get("embedding") instanceof List<?> vList) {
                    queryVector = formatVector(vList);
                }
            } catch (Exception ex) {
                log.debug("[SearchDocuments] Không thể tạo vector cho từ khóa '{}': {}", kw, ex.getMessage());
            }

            if (queryVector != null) {
                try {
                    return executeVectorFtsQuery(repoId, collectionId, kw, st, isUnderReviewFilter, templateId, queryVector, workspaceId);
                } catch (Exception ex) {
                    log.debug("[SearchDocuments] Truy vấn Vector FTS thất bại, thử lại với FTS thuần: {}", ex.getMessage());
                }
            }
            return executePureFtsQuery(repoId, collectionId, kw, st, isUnderReviewFilter, templateId, workspaceId);
        } else {
            return executeFilteredQuery(repoId, collectionId, st, isUnderReviewFilter, templateId, workspaceId);
        }
    }

    private List<DocumentResponse> executeVectorFtsQuery(Long repoId, Long collectionId, String kw, String st, boolean isUnderReviewFilter, Long templateId, String queryVector, Long workspaceId) {
        String statusClause = "";
        if (isUnderReviewFilter) {
            statusClause = " AND (d.status IN ('UNDER_REVIEW_STAFF', 'UNDER_REVIEW_MANAGER')) ";
        } else if (st != null) {
            statusClause = " AND d.status = ? ";
        }

        String templateClause = "";
        if (templateId != null) {
            if (templateId == 0L) {
                templateClause = " AND d.template_id IS NULL ";
            } else {
                templateClause = " AND d.template_id = ? ";
            }
        }

        String sql = """
            WITH fts AS (
                SELECT d.doc_id,
                       ts_rank_cd(to_tsvector('simple', COALESCE(d.title, '') || ' ' || COALESCE(v.content, '')), 
                                  plainto_tsquery('simple', ?)) AS fts_score,
                       ts_headline('simple', COALESCE(v.content, ''), plainto_tsquery('simple', ?), 
                                   'StartSel=<mark>, StopSel=</mark>, MaxWords=35, MinWords=15') AS fts_snippet
                FROM documents d
                JOIN repositories r ON r.repository_id = d.repo_id
                JOIN document_versions v ON v.doc_id = d.doc_id AND v.version_num = d.current_version
                WHERE (CAST(? AS bigint) IS NULL OR r.workspace_id = CAST(? AS bigint))
                  AND (CAST(? AS bigint) IS NULL OR d.repo_id = CAST(? AS bigint))
                  AND (CAST(? AS bigint) IS NULL OR d.collection_id = CAST(? AS bigint))
                  """ + statusClause + templateClause + """
                  AND (to_tsvector('simple', COALESCE(d.title, '') || ' ' || COALESCE(v.content, '')) @@ plainto_tsquery('simple', ?)
                       OR d.title ILIKE ?
                       OR d.target_path ILIKE ?)
            ),
            vec AS (
                SELECT kc.document_id AS doc_id,
                       MAX(1 - (kc.embedding <=> ?::vector)) AS vec_score,
                       (ARRAY_AGG(kc.content ORDER BY (kc.embedding <=> ?::vector) ASC))[1] AS vec_snippet
                FROM knowledge_chunks kc
                JOIN repositories r ON r.repository_id = kc.repository_id
                WHERE (CAST(? AS bigint) IS NULL OR r.workspace_id = CAST(? AS bigint))
                  AND (CAST(? AS bigint) IS NULL OR kc.repository_id = CAST(? AS bigint))
                  AND kc.embedding IS NOT NULL
                  AND kc.document_id IS NOT NULL
                GROUP BY kc.document_id
            )
            SELECT d.doc_id, d.collection_id, d.repo_id, d.title, d.target_path, d.status, d.current_version,
                   d.created_at, d.updated_at, d.template_id, d.source_type, d.source_url,
                   COALESCE(d.is_frozen, FALSE) AS is_frozen,
                   v.version_id, v.version_num, v.content, v.hash, v.created_at AS version_created_at,
                   COALESCE(fts.fts_snippet, SUBSTRING(COALESCE(vec.vec_snippet, v.content) FROM 1 FOR 200)) AS snippet,
                   COALESCE(vec.vec_score, 0.0) * 0.6 + COALESCE(fts.fts_score, 0.0) * 0.4 AS combined_score
            FROM documents d
            JOIN repositories r ON r.repository_id = d.repo_id
            JOIN document_versions v ON v.doc_id = d.doc_id AND v.version_num = d.current_version
            LEFT JOIN fts ON fts.doc_id = d.doc_id
            LEFT JOIN vec ON vec.doc_id = d.doc_id
            WHERE (fts.doc_id IS NOT NULL OR vec.doc_id IS NOT NULL)
              AND (CAST(? AS bigint) IS NULL OR r.workspace_id = CAST(? AS bigint))
              AND (CAST(? AS bigint) IS NULL OR d.repo_id = CAST(? AS bigint))
              AND (CAST(? AS bigint) IS NULL OR d.collection_id = CAST(? AS bigint))
              """ + statusClause + templateClause + """
            ORDER BY combined_score DESC
            LIMIT 100
        """;

        List<Object> params = new ArrayList<>();
        params.add(kw);
        params.add(kw);
        params.add(workspaceId);
        params.add(workspaceId);
        params.add(repoId);
        params.add(repoId);
        params.add(collectionId);
        params.add(collectionId);
        if (!isUnderReviewFilter && st != null) params.add(st);
        if (templateId != null && templateId != 0L) params.add(templateId);
        params.add(kw);
        params.add("%" + kw + "%");
        params.add("%" + kw + "%");

        params.add(queryVector);
        params.add(queryVector);
        params.add(workspaceId);
        params.add(workspaceId);
        params.add(repoId);
        params.add(repoId);

        params.add(workspaceId);
        params.add(workspaceId);
        params.add(repoId);
        params.add(repoId);
        params.add(collectionId);
        params.add(collectionId);
        if (!isUnderReviewFilter && st != null) params.add(st);
        if (templateId != null && templateId != 0L) params.add(templateId);

        return jdbcTemplate.query(sql, this::mapDocumentResponseRow, params.toArray());
    }

    private List<DocumentResponse> executePureFtsQuery(Long repoId, Long collectionId, String kw, String st, boolean isUnderReviewFilter, Long templateId, Long workspaceId) {
        String statusClause = "";
        if (isUnderReviewFilter) {
            statusClause = " AND (d.status IN ('UNDER_REVIEW_STAFF', 'UNDER_REVIEW_MANAGER')) ";
        } else if (st != null) {
            statusClause = " AND d.status = ? ";
        }

        String templateClause = "";
        if (templateId != null) {
            if (templateId == 0L) {
                templateClause = " AND d.template_id IS NULL ";
            } else {
                templateClause = " AND d.template_id = ? ";
            }
        }

        String sql = """
            SELECT d.doc_id, d.collection_id, d.repo_id, d.title, d.target_path, d.status, d.current_version,
                   d.created_at, d.updated_at, d.template_id, d.source_type, d.source_url,
                   COALESCE(d.is_frozen, FALSE) AS is_frozen,
                   v.version_id, v.version_num, v.content, v.hash, v.created_at AS version_created_at,
                   ts_headline('simple', COALESCE(v.content, ''), plainto_tsquery('simple', ?), 
                               'StartSel=<mark>, StopSel=</mark>, MaxWords=35, MinWords=15') AS snippet,
                   ts_rank_cd(to_tsvector('simple', COALESCE(d.title, '') || ' ' || COALESCE(v.content, '')), 
                              plainto_tsquery('simple', ?)) AS combined_score
            FROM documents d
            JOIN repositories r ON r.repository_id = d.repo_id
            JOIN document_versions v ON v.doc_id = d.doc_id AND v.version_num = d.current_version
            WHERE (CAST(? AS bigint) IS NULL OR r.workspace_id = CAST(? AS bigint))
              AND (CAST(? AS bigint) IS NULL OR d.repo_id = CAST(? AS bigint))
              AND (CAST(? AS bigint) IS NULL OR d.collection_id = CAST(? AS bigint))
              """ + statusClause + templateClause + """
              AND (to_tsvector('simple', COALESCE(d.title, '') || ' ' || COALESCE(v.content, '')) @@ plainto_tsquery('simple', ?)
                   OR d.title ILIKE ?
                   OR d.target_path ILIKE ?)
            ORDER BY combined_score DESC
            LIMIT 100
        """;

        List<Object> params = new ArrayList<>();
        params.add(kw);
        params.add(kw);
        params.add(workspaceId);
        params.add(workspaceId);
        params.add(repoId);
        params.add(repoId);
        params.add(collectionId);
        params.add(collectionId);
        if (!isUnderReviewFilter && st != null) params.add(st);
        if (templateId != null && templateId != 0L) params.add(templateId);
        params.add(kw);
        params.add("%" + kw + "%");
        params.add("%" + kw + "%");

        return jdbcTemplate.query(sql, this::mapDocumentResponseRow, params.toArray());
    }

    private List<DocumentResponse> executeFilteredQuery(Long repoId, Long collectionId, String st, boolean isUnderReviewFilter, Long templateId, Long workspaceId) {
        String statusClause = "";
        if (isUnderReviewFilter) {
            statusClause = " AND (d.status IN ('UNDER_REVIEW_STAFF', 'UNDER_REVIEW_MANAGER')) ";
        } else if (st != null) {
            statusClause = " AND d.status = ? ";
        }

        String templateClause = "";
        if (templateId != null) {
            if (templateId == 0L) {
                templateClause = " AND d.template_id IS NULL ";
            } else {
                templateClause = " AND d.template_id = ? ";
            }
        }

        String sql = """
            SELECT d.doc_id, d.collection_id, d.repo_id, d.title, d.target_path, d.status, d.current_version,
                   d.created_at, d.updated_at, d.template_id, d.source_type, d.source_url,
                   COALESCE(d.is_frozen, FALSE) AS is_frozen,
                   v.version_id, v.version_num, v.content, v.hash, v.created_at AS version_created_at,
                   SUBSTRING(COALESCE(v.content, '') FROM 1 FOR 200) AS snippet,
                   1.0 AS combined_score
            FROM documents d
            JOIN repositories r ON r.repository_id = d.repo_id
            JOIN document_versions v ON v.doc_id = d.doc_id AND v.version_num = d.current_version
            WHERE (CAST(? AS bigint) IS NULL OR r.workspace_id = CAST(? AS bigint))
              AND (CAST(? AS bigint) IS NULL OR d.repo_id = CAST(? AS bigint))
              AND (CAST(? AS bigint) IS NULL OR d.collection_id = CAST(? AS bigint))
              """ + statusClause + templateClause + """
            ORDER BY d.updated_at DESC
            LIMIT 100
        """;

        List<Object> params = new ArrayList<>();
        params.add(workspaceId);
        params.add(workspaceId);
        params.add(repoId);
        params.add(repoId);
        params.add(collectionId);
        params.add(collectionId);
        if (!isUnderReviewFilter && st != null) params.add(st);
        if (templateId != null && templateId != 0L) params.add(templateId);

        return jdbcTemplate.query(sql, this::mapDocumentResponseRow, params.toArray());
    }

    private DocumentResponse mapDocumentResponseRow(ResultSet rs, int rowNum) throws SQLException {
        Long docId = rs.getLong("doc_id");
        Long collectionId = rs.getObject("collection_id") != null ? rs.getLong("collection_id") : null;
        Long repoId = rs.getObject("repo_id") != null ? rs.getLong("repo_id") : null;
        String title = rs.getString("title");
        String targetPath = rs.getString("target_path");
        String statusStr = rs.getString("status");
        int currentVersion = rs.getInt("current_version");
        Instant createdAt = rs.getTimestamp("created_at") != null ? rs.getTimestamp("created_at").toInstant() : null;
        Instant updatedAt = rs.getTimestamp("updated_at") != null ? rs.getTimestamp("updated_at").toInstant() : null;
        Long templateId = rs.getObject("template_id") != null ? rs.getLong("template_id") : null;
        String sourceType = rs.getString("source_type");
        String sourceUrl = rs.getString("source_url");
        boolean isFrozen = rs.getBoolean("is_frozen");
        String snippet = rs.getString("snippet");
        double combinedScore = rs.getDouble("combined_score");

        DocumentStatus status;
        try {
            status = statusStr != null ? DocumentStatus.valueOf(statusStr.toUpperCase()) : DocumentStatus.DRAFT;
        } catch (Exception e) {
            status = DocumentStatus.DRAFT;
        }

        DocumentVersionResponse versionResponse = null;
        long versionId = rs.getLong("version_id");
        if (versionId > 0) {
            versionResponse = DocumentVersionResponse.builder()
                    .versionId(versionId)
                    .docId(docId)
                    .versionNum(rs.getInt("version_num"))
                    .content(rs.getString("content"))
                    .hash(rs.getString("hash"))
                    .createdAt(rs.getTimestamp("version_created_at") != null ? rs.getTimestamp("version_created_at").toInstant() : null)
                    .build();
        }

        return DocumentResponse.builder()
                .docId(docId)
                .collectionId(collectionId)
                .repoId(repoId)
                .title(title)
                .targetPath(targetPath)
                .status(status)
                .currentVersion(currentVersion)
                .createdAt(createdAt)
                .updatedAt(updatedAt)
                .templateId(templateId)
                .sourceType(sourceType)
                .sourceUrl(sourceUrl)
                .snippet(snippet)
                .similarityScore(combinedScore)
                .isFrozen(isFrozen)
                .latestVersion(versionResponse)
                .build();
    }

    private List<DocumentResponse> fallbackSearch(Long repoId, Long collectionId, String keyword, String status, Long templateId, Long workspaceId) {
        List<Document> docs;
        if (repoId != null && collectionId != null) {
            docs = documentRepositoryPort.findByRepoIdAndCollectionId(repoId, collectionId);
        } else if (repoId != null) {
            docs = documentRepositoryPort.findByRepoId(repoId);
        } else if (collectionId != null) {
            docs = documentRepositoryPort.findByCollectionId(collectionId);
        } else if (workspaceId != null) {
            docs = documentRepositoryPort.findByWorkspaceId(workspaceId);
        } else {
            docs = documentRepositoryPort.findAll();
        }

        String kw = (keyword != null && !keyword.isBlank()) ? keyword.trim().toLowerCase() : null;
        String st = (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) ? status.trim().toUpperCase() : null;

        return docs.stream()
                .filter(doc -> {
                    if (st != null) {
                        if ("UNDER_REVIEW".equals(st) || "REVIEW".equals(st)) {
                            if (doc.getStatus() != DocumentStatus.UNDER_REVIEW_STAFF &&
                                doc.getStatus() != DocumentStatus.UNDER_REVIEW_MANAGER) {
                                return false;
                            }
                        } else {
                            if (doc.getStatus() == null || !doc.getStatus().name().equalsIgnoreCase(st)) {
                                return false;
                            }
                        }
                    }
                    if (templateId != null) {
                        if (templateId == 0L) {
                            if (doc.getTemplateId() != null) return false;
                        } else if (!templateId.equals(doc.getTemplateId())) {
                            return false;
                        }
                    }
                    return true;
                })
                .map(doc -> {
                    DocumentVersion latest = documentVersionRepositoryPort.findLatestByDocId(doc.getDocId()).orElse(null);
                    DocumentResponse resp = toDocumentResponse(doc, latest);
                    if (latest != null && latest.getContent() != null) {
                        String content = latest.getContent();
                        if (kw != null && content.toLowerCase().contains(kw)) {
                            int idx = content.toLowerCase().indexOf(kw);
                            int start = Math.max(0, idx - 40);
                            int end = Math.min(content.length(), idx + kw.length() + 60);
                            resp.setSnippet("..." + content.substring(start, end) + "...");
                            resp.setSimilarityScore(0.85);
                        } else {
                            resp.setSnippet(content.length() > 150 ? content.substring(0, 150) + "..." : content);
                            resp.setSimilarityScore(0.5);
                        }
                    }
                    return resp;
                })
                .filter(resp -> {
                    if (kw == null) return true;
                    boolean titleMatch = resp.getTitle() != null && resp.getTitle().toLowerCase().contains(kw);
                    boolean pathMatch = resp.getTargetPath() != null && resp.getTargetPath().toLowerCase().contains(kw);
                    boolean contentMatch = resp.getLatestVersion() != null &&
                            resp.getLatestVersion().getContent() != null &&
                            resp.getLatestVersion().getContent().toLowerCase().contains(kw);
                    return titleMatch || pathMatch || contentMatch;
                })
                .limit(100)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional
    public void deleteDocument(Long docId, Long actorId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        Document document = documentRepositoryPort.findById(docId)
                .orElseThrow(() -> new DocumentNotFoundException(docId));
        assertNotFrozen(document);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean isAdminOrManager = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()) || "ROLE_MANAGER".equals(a.getAuthority()));

        if (document.getStatus() == DocumentStatus.PUBLISHED && !isAdminOrManager) {
            throw new com.example.livingdocs_backend.domain.exception.InvalidDocumentStatusTransitionException(
                    "Chỉ Quản trị viên (ADMIN) hoặc Quản lý (MANAGER) mới có quyền xóa tài liệu đã xuất bản.");
        }

        // Gỡ liên kết phụ thuộc ở các bảng liên quan trước khi xóa phiên bản và tài liệu
        if (jdbcTemplate != null) {
            if (tableExists("review_comments") && tableExists("reviews")) {
                jdbcTemplate.update(
                        "DELETE FROM review_comments WHERE doc_id = ? OR review_id IN (SELECT review_id FROM reviews WHERE doc_id = ?)",
                        docId, docId);
            }
            for (var ref : Map.of(
                    "reviews", "doc_id",
                    "doc_code_links", "document_id",
                    "changelogs", "document_id",
                    "document_change_alerts", "document_id",
                    "drift_alerts", "document_id",
                    "knowledge_chunks", "document_id").entrySet()) {
                if (tableExists(ref.getKey())) {
                    jdbcTemplate.update("DELETE FROM " + ref.getKey() + " WHERE " + ref.getValue() + " = ?", docId);
                }
            }
            if (tableExists("chat_message_queue")) {
                jdbcTemplate.update("UPDATE chat_message_queue SET doc_id = NULL WHERE doc_id = ?", docId);
            }
        }

        // Xóa các phiên bản liên kết
        documentVersionRepositoryPort.deleteAllByDocId(docId);
        // Xóa tài liệu
        documentRepositoryPort.deleteById(docId);

        // Ghi nhận Audit Log
        if (auditServicePort != null) {
            auditServicePort.recordDocumentDeletion(actorId, docId);
        }

        log.info("Đã xóa tài liệu ID: {} bởi actor: {}", docId, actorId);
    }

    private boolean tableExists(String tableName) {
        Boolean exists = jdbcTemplate.queryForObject(
                "SELECT to_regclass(?) IS NOT NULL",
                Boolean.class,
                "public." + tableName
        );
        return Boolean.TRUE.equals(exists);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DocumentVersionResponse> getDocumentVersions(Long docId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        if (!documentRepositoryPort.existsById(docId)) {
            throw new DocumentNotFoundException(docId);
        }
        return documentVersionRepositoryPort.findAllByDocIdOrderByVersionNumDesc(docId)
                .stream()
                .map(this::toVersionResponse)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public DocumentVersionResponse getDocumentVersion(Long docId, Integer versionNum) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        if (!documentRepositoryPort.existsById(docId)) {
            throw new DocumentNotFoundException(docId);
        }
        DocumentVersion version = documentVersionRepositoryPort.findByDocIdAndVersionNum(docId, versionNum)
                .orElseThrow(() -> new DocumentVersionNotFoundException(docId, versionNum));

        return toVersionResponse(version);
    }

    @Override
    @Transactional
    public DocumentResponse submitForReview(Long docId, Long actorId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        Document document = documentRepositoryPort.findById(docId)
                .orElseThrow(() -> new DocumentNotFoundException(docId));
        assertNotFrozen(document);

        DocumentStatus currentStatus = document.getStatus() != null ? document.getStatus() : DocumentStatus.DRAFT;
        DocumentStatus nextStatus = DocumentStateMachine.transition(currentStatus, DocumentStatus.UNDER_REVIEW_STAFF);

        document.setStatus(nextStatus);
        document.setUpdatedAt(Instant.now());
        Document saved = documentRepositoryPort.save(document);

        DocumentVersion latest = documentVersionRepositoryPort.findLatestByDocId(docId).orElse(null);
        log.info("Tài liệu ID: {} đã được chuyển trạng thái sang {} bởi actor: {}", docId, nextStatus, actorId);

        if (auditServicePort != null) {
            auditServicePort.recordDocumentAction(actorId, docId, AuditAction.DOCUMENT_SUBMITTED,
                    "Tác giả đã gửi tài liệu sang trạng thái UNDER_REVIEW_STAFF để Staff xem xét");
        }

        if (webhookDispatcher != null) {
            webhookDispatcher.dispatchReviewSubmitted(saved.getDocId(), saved.getTitle(), actorId, nextStatus.name());
        }

        return toDocumentResponse(saved, latest);
    }

    @Override
    @Transactional
    public DocumentResponse processStaffReview(Long docId, StaffReviewDecisionRequest request, Long actorId) {
        return processStaffReview(docId, request, actorId, "STAFF");
    }

    @Override
    @Transactional
    public DocumentResponse processStaffReview(Long docId, StaffReviewDecisionRequest request, Long actorId,
            String actorRole) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        Document document = documentRepositoryPort.findById(docId)
                .orElseThrow(() -> new DocumentNotFoundException(docId));
        assertNotFrozen(document);

        DocumentStatus currentStatus = document.getStatus() != null ? document.getStatus()
                : DocumentStatus.UNDER_REVIEW_STAFF;
        String decisionStr = request != null && request.getDecision() != null
                ? request.getDecision().trim().toUpperCase()
                : "APPROVE";

        boolean isOneTier = false;
        String path = (document.getTargetPath() != null ? document.getTargetPath() : "").toLowerCase();
        String title = (document.getTitle() != null ? document.getTitle() : "").toLowerCase();
        if (path.contains("api") || title.contains("api") || path.contains("readme") || title.contains("readme")
                || path.contains("guide") || path.contains("manual") || path.contains("release")) {
            isOneTier = true;
        }

        DocumentStatus targetStatus;
        if ("REJECT".equals(decisionStr) || "REJECTED".equals(decisionStr)) {
            targetStatus = DocumentStatus.REJECTED;
        } else if (isOneTier) {
            targetStatus = DocumentStatus.PUBLISHED;
        } else {
            targetStatus = DocumentStatus.UNDER_REVIEW_MANAGER;
        }

        // Chuyển đổi trạng thái kèm kiểm tra nghiêm ngặt quyền hạn (Chỉ STAFF hoặc
        // MANAGER mới được duyệt cấp 1)
        DocumentStatus nextStatus = DocumentStateMachine.transition(currentStatus, targetStatus,
                actorRole != null ? actorRole : "STAFF");

        document.setStatus(nextStatus);
        document.setUpdatedAt(Instant.now());
        Document saved = documentRepositoryPort.save(document);

        DocumentVersion latest = documentVersionRepositoryPort.findLatestByDocId(docId).orElse(null);
        String comment = request != null && request.getComment() != null ? request.getComment().trim() : "";
        log.info(
                "Duyệt cấp 1: Actor {} (vai trò: {}) đã xem xét tài liệu ID: {} -> Quyết định: {}, Trạng thái mới: {}, Ghi chú: {}",
                actorId, actorRole, docId, decisionStr, nextStatus, comment);

        if (auditServicePort != null) {
            AuditAction action = (nextStatus == DocumentStatus.REJECTED) ? AuditAction.DOCUMENT_REJECTED
                    : (nextStatus == DocumentStatus.PUBLISHED ? AuditAction.DOCUMENT_PUBLISHED : AuditAction.DOCUMENT_STAFF_REVIEWED);
            String detailMsg = (nextStatus == DocumentStatus.REJECTED)
                    ? "Staff đã từ chối tài liệu. Lý do: " + (comment.isEmpty() ? "Không có lý do chi tiết" : comment)
                    : (nextStatus == DocumentStatus.PUBLISHED
                            ? "Staff đã phê duyệt xuất bản trực tiếp theo chính sách 1 cấp (PUBLISHED). " + (comment.isEmpty() ? "" : "Ghi chú: " + comment)
                            : "Staff đã phê duyệt tài liệu và chuyển Manager duyệt cấp 2. Nhận xét: "
                            + (comment.isEmpty() ? "Tài liệu đạt chuẩn chất lượng." : comment));
            if (nextStatus == DocumentStatus.PUBLISHED) {
                auditServicePort.recordDocumentApproval(actorId, docId);
            }
            auditServicePort.recordDocumentAction(actorId, docId, action, detailMsg);
        }

        // Tự động ghi nhận Changelog khi Staff duyệt/từ chối
        if (changelogServicePort != null) {
            String summary = (nextStatus == DocumentStatus.REJECTED)
                    ? "Staff đã từ chối tài liệu. Lý do: " + (comment.isEmpty() ? "Không có lý do chi tiết" : comment)
                    : (nextStatus == DocumentStatus.PUBLISHED
                            ? "Staff đã phê duyệt xuất bản trực tiếp theo chính sách 1 cấp (PUBLISHED). " + (comment.isEmpty() ? "" : "Ghi chú: " + comment)
                            : "Staff đã phê duyệt tài liệu cấp 1 (chuyển sang Manager). "
                            + (comment.isEmpty() ? "" : "Ghi chú: " + comment));
            changelogServicePort.logChange(
                    docId,
                    latest != null ? latest.getVersionId() : null,
                    actorId,
                    actorRole != null ? actorRole : "STAFF",
                    summary.trim());
        }

        if (webhookDispatcher != null) {
            if (nextStatus == DocumentStatus.PUBLISHED) {
                webhookDispatcher.dispatchDocumentPublished(saved.getDocId(), saved.getTitle(), actorId, null, comment);
            } else if (nextStatus == DocumentStatus.REJECTED) {
                webhookDispatcher.dispatchReviewRejected(saved.getDocId(), saved.getTitle(), actorId,
                        actorRole != null ? actorRole : "STAFF", comment, false);
            }
        }

        return toDocumentResponse(saved, latest);
    }

    @Override
    @Transactional
    public DocumentResponse processManagerReview(Long docId, ManagerReviewDecisionRequest request, Long actorId) {
        return processManagerReview(docId, request, actorId, "MANAGER");
    }

    @Override
    @Transactional
    public DocumentResponse processManagerReview(Long docId, ManagerReviewDecisionRequest request, Long actorId,
            String actorRole) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        Document document = documentRepositoryPort.findById(docId)
                .orElseThrow(() -> new DocumentNotFoundException(docId));
        assertNotFrozen(document);

        DocumentStatus currentStatus = document.getStatus() != null ? document.getStatus()
                : DocumentStatus.UNDER_REVIEW_MANAGER;
        String decisionStr = request != null && request.getDecision() != null
                ? request.getDecision().trim().toUpperCase()
                : "APPROVE";
        String comment = request != null && request.getComment() != null ? request.getComment().trim() : "";

        DocumentStatus targetStatus;
        if ("RETURN_STAFF".equals(decisionStr) || "RETURN".equals(decisionStr)) {
            targetStatus = DocumentStatus.UNDER_REVIEW_STAFF;
        } else if ("REJECT".equals(decisionStr) || "REJECTED".equals(decisionStr)) {
            targetStatus = DocumentStatus.REJECTED;
        } else {
            targetStatus = DocumentStatus.PUBLISHED;
        }

        // Chuyển đổi trạng thái kèm kiểm tra nghiêm ngặt quyền hạn (Chỉ MANAGER mới
        // được duyệt cấp 2)
        DocumentStatus nextStatus = DocumentStateMachine.transition(currentStatus, targetStatus,
                actorRole != null ? actorRole : "MANAGER");

        document.setStatus(nextStatus);
        document.setUpdatedAt(Instant.now());
        Document saved = documentRepositoryPort.save(document);

        DocumentVersion latest = documentVersionRepositoryPort.findLatestByDocId(docId).orElse(null);
        log.info(
                "Duyệt cấp 2: Manager {} (vai trò: {}) đã quyết định tài liệu ID: {} -> Quyết định: {}, Trạng thái mới: {}, Ghi chú: {}",
                actorId, actorRole, docId, decisionStr, nextStatus, comment);

        // Chỉ đẩy GitHub khi xuất bản và Manager không tắt tùy chọn commit.
        // commitToGithub null giữ hành vi cũ: luôn đẩy.
        boolean commitRequested = request == null || request.getCommitToGithub() == null
                || Boolean.TRUE.equals(request.getCommitToGithub());
        String gitCommitSha = null;
        if (nextStatus == DocumentStatus.PUBLISHED && latest != null && commitRequested) {
            try {
                gitCommitSha = pushCommitToGitHub(saved, latest, actorId, actorRole);
            } catch (RuntimeException ex) {
                log.warn("Không đẩy được file lên GitHub cho docId {}: {}", docId, ex.getMessage());
            }
        }

        // Tự động băm nhỏ và tạo vector index cho tài liệu PUBLISHED (R2)
        if (nextStatus == DocumentStatus.PUBLISHED && latest != null && latest.getContent() != null) {
            indexDocumentChunks(saved, latest.getContent());
        }

        if (webhookDispatcher != null) {
            if (nextStatus == DocumentStatus.PUBLISHED) {
                webhookDispatcher.dispatchDocumentPublished(saved.getDocId(), saved.getTitle(), actorId, gitCommitSha, comment);
            } else if (nextStatus == DocumentStatus.REJECTED) {
                webhookDispatcher.dispatchReviewRejected(saved.getDocId(), saved.getTitle(), actorId,
                        actorRole != null ? actorRole : "MANAGER", comment, false);
            } else if (nextStatus == DocumentStatus.UNDER_REVIEW_STAFF) {
                webhookDispatcher.dispatchReviewRejected(saved.getDocId(), saved.getTitle(), actorId,
                        actorRole != null ? actorRole : "MANAGER", comment, true);
            }
        }

        // Ghi nhận Audit Trail
        if (auditServicePort != null) {
            AuditAction action;
            String detailMsg;
            if (nextStatus == DocumentStatus.PUBLISHED) {
                action = AuditAction.DOCUMENT_PUBLISHED;
                detailMsg = "Manager đã phê duyệt xuất bản (PUBLISHED)."
                        + (gitCommitSha != null ? " Commit SHA: " + gitCommitSha + "." : "")
                        + (!comment.isEmpty() ? " Ghi chú: " + comment : "");
                auditServicePort.recordDocumentApproval(actorId, docId);
            } else if (nextStatus == DocumentStatus.UNDER_REVIEW_STAFF) {
                action = AuditAction.DOCUMENT_RETURNED_STAFF;
                detailMsg = "Manager yêu cầu xem xét lại (Trả lại Staff). Lý do: "
                        + (!comment.isEmpty() ? comment : "Cần rà soát và hiệu chỉnh lại.");
            } else {
                action = AuditAction.DOCUMENT_REJECTED;
                detailMsg = "Manager đã từ chối tài liệu. Lý do: "
                        + (!comment.isEmpty() ? comment : "Tài liệu không đạt chuẩn xuất bản.");
            }
            auditServicePort.recordDocumentAction(actorId, docId, action, detailMsg);
        }

        // Tự động ghi nhận Changelog khi Manager phê duyệt/từ chối/trả lại
        if (changelogServicePort != null) {
            String summary;
            if (nextStatus == DocumentStatus.PUBLISHED) {
                summary = "Manager đã phê duyệt xuất bản (PUBLISHED)."
                        + (gitCommitSha != null ? " Commit SHA: " + gitCommitSha + "." : "")
                        + (!comment.isEmpty() ? " Ghi chú: " + comment : "");
            } else if (nextStatus == DocumentStatus.UNDER_REVIEW_STAFF) {
                summary = "Manager yêu cầu xem xét lại (Trả lại Staff). Lý do: "
                        + (!comment.isEmpty() ? comment : "Cần rà soát lại.");
            } else {
                summary = "Manager đã từ chối tài liệu. Lý do: "
                        + (!comment.isEmpty() ? comment : "Không đạt chuẩn xuất bản.");
            }
            changelogServicePort.logChange(
                    docId,
                    latest != null ? latest.getVersionId() : null,
                    actorId,
                    actorRole != null ? actorRole : "MANAGER",
                    summary.trim());
        }

        return toDocumentResponse(saved, latest);
    }

    @Override
    @Transactional(readOnly = true)
    public IntegrityCheckResponse verifyIntegrity(Long docId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        if (!documentRepositoryPort.existsById(docId)) {
            throw new DocumentNotFoundException(docId);
        }

        List<DocumentVersion> versions = documentVersionRepositoryPort.findAllByDocIdOrderByVersionNumAsc(docId);
        if (versions.isEmpty()) {
            return IntegrityCheckResponse.builder()
                    .docId(docId)
                    .totalVersions(0)
                    .valid(true)
                    .message("Tài liệu chưa có phiên bản nào để kiểm tra.")
                    .issues(List.of())
                    .chainDetails(List.of())
                    .build();
        }

        List<String> issues = new ArrayList<>();
        List<IntegrityCheckResponse.VersionIntegrityDetail> chainDetails = new ArrayList<>();
        String expectedPrevHash = HashUtils.GENESIS_HASH;

        for (int i = 0; i < versions.size(); i++) {
            DocumentVersion v = versions.get(i);
            int expectedVersionNum = i + 1;
            boolean versionNumValid = (v.getVersionNum() != null && v.getVersionNum() == expectedVersionNum);

            // 1. Kiểm tra số thứ tự phiên bản liên tục
            if (!versionNumValid) {
                issues.add("Phiên bản thứ " + (i + 1) + " có version_num là " + v.getVersionNum() + " (mong đợi: "
                        + expectedVersionNum + ")");
            }

            // 2. Kiểm tra liên kết chuỗi băm: prev_hash của bản hiện tại phải khớp với hash
            // của bản trước
            boolean chainValid = expectedPrevHash.equalsIgnoreCase(v.getPrevHash());
            if (!chainValid) {
                issues.add("Phiên bản v" + v.getVersionNum() + " bị đứt gãy chuỗi băm: prev_hash (" + v.getPrevHash()
                        + ") không khớp hash phiên bản trước (" + expectedPrevHash + ")");
            }

            // 3. Tính toán lại mã băm SHA-256 từ nội dung thực tế để phát hiện can thiệp
            // trực tiếp vào DB
            String roleName = v.getActorRole() != null ? v.getActorRole().name() : "DEV";
            String computedHash = HashUtils.calculateVersionHash(
                    v.getPrevHash(),
                    v.getVersionNum(),
                    v.getContent(),
                    roleName,
                    v.getTriggerType());

            boolean contentValid = computedHash.equalsIgnoreCase(v.getHash());
            if (!contentValid) {
                issues.add("Phiên bản v" + v.getVersionNum() + " có nội dung bị chỉnh sửa trái phép! Mã băm lưu trữ: "
                        + v.getHash() + ", mã băm tính lại: " + computedHash);
            }

            String status = "VALID";
            if (!contentValid && !chainValid) {
                status = "INVALID";
            } else if (!contentValid) {
                status = "CONTENT_TAMPERED";
            } else if (!chainValid) {
                status = "CHAIN_BROKEN";
            }

            chainDetails.add(IntegrityCheckResponse.VersionIntegrityDetail.builder()
                    .versionNum(v.getVersionNum())
                    .storedHash(v.getHash())
                    .computedHash(computedHash)
                    .prevHash(v.getPrevHash())
                    .expectedPrevHash(expectedPrevHash)
                    .contentValid(contentValid)
                    .chainValid(chainValid)
                    .status(status)
                    .build());

            // Cập nhật expectedPrevHash cho vòng lặp kế tiếp
            expectedPrevHash = v.getHash();
        }

        boolean isValid = issues.isEmpty();
        String message = isValid
                ? "Chuỗi băm toàn vẹn: Toàn bộ " + versions.size()
                        + " phiên bản khớp tuyệt đối mã băm SHA-256 và không có dấu hiệu can thiệp trái phép."
                : "Phát hiện bất thường: Chuỗi băm bị đứt gãy hoặc nội dung đã bị can thiệp ngoài luồng ("
                        + issues.size() + " lỗi)!";

        return IntegrityCheckResponse.builder()
                .docId(docId)
                .totalVersions(versions.size())
                .valid(isValid)
                .message(message)
                .issues(issues)
                .chainDetails(chainDetails)
                .build();
    }

    @Override
    @Transactional
    public RollbackResponse rollbackToVersion(Long docId, Integer targetVersion, String reason, Long actorId,
            String actorRole) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        if (targetVersion == null || targetVersion < 1) {
            throw new IllegalArgumentException("Phiên bản mục tiêu để khôi phục không hợp lệ: " + targetVersion);
        }

        Document document = documentRepositoryPort.findById(docId)
                .orElseThrow(() -> new DocumentNotFoundException(docId));
        assertNotFrozen(document);

        // 1. Tìm phiên bản mục tiêu cần khôi phục
        DocumentVersion targetVersionEntity = documentVersionRepositoryPort
                .findByDocIdAndVersionNum(docId, targetVersion)
                .orElseThrow(() -> new DocumentVersionNotFoundException(docId, targetVersion));

        // 2. Lấy hash của phiên bản mới nhất hiện tại để kế thừa prev_hash
        String prevHash = documentVersionRepositoryPort.findLatestByDocId(docId)
                .map(DocumentVersion::getHash)
                .orElse(HashUtils.GENESIS_HASH);

        int nextVersionNum = document.getCurrentVersion() != null ? document.getCurrentVersion() + 1
                : targetVersion + 1;

        ActorRole role = resolveActorRole(actorRole, null);
        String triggerType = "ROLLBACK_TO_V" + targetVersion;

        // 3. Tính toán mã băm mới cho phiên bản rollback
        String newHash = HashUtils.calculateVersionHash(
                prevHash,
                nextVersionNum,
                targetVersionEntity.getContent(),
                role.name(),
                triggerType);

        // 4. Lưu bản ghi DocumentVersion mới (Bảo toàn tính bất biến - không xóa lịch
        // sử)
        DocumentVersion newVersion = DocumentVersion.builder()
                .docId(docId)
                .versionNum(nextVersionNum)
                .content(targetVersionEntity.getContent())
                .actorRole(role)
                .triggerType(triggerType)
                .prevHash(prevHash)
                .hash(newHash)
                .commitHash(targetVersionEntity.getCommitHash())
                .commitUrl(targetVersionEntity.getCommitUrl())
                .createdAt(Instant.now())
                .build();
        DocumentVersion savedVersion = documentVersionRepositoryPort.save(newVersion);

        // 5. Cập nhật current_version của Document
        document.setCurrentVersion(nextVersionNum);
        document.setUpdatedAt(Instant.now());
        documentRepositoryPort.save(document);

        log.info(
                "Đã khôi phục tài liệu ID: {} về phiên bản v{} -> Tạo phiên bản mới v{} (Hash: {}, PrevHash: {}) bởi actor: {}",
                docId, targetVersion, nextVersionNum, newHash, prevHash, actorId);

        String msgReason = (reason != null && !reason.isBlank()) ? " (Lý do: " + reason + ")" : "";

        // Ghi nhận Audit Log
        if (auditServicePort != null) {
            auditServicePort.recordDocumentAction(
                    actorId,
                    docId,
                    AuditAction.DOCUMENT_ROLLBACK,
                    "Khôi phục tài liệu về phiên bản v" + targetVersion + " -> Tạo phiên bản mới v" + nextVersionNum
                            + msgReason);
        }

        // Tự động ghi nhận Changelog khi Khôi phục (Rollback)
        if (changelogServicePort != null) {
            changelogServicePort.recordRollback(
                    docId,
                    savedVersion.getVersionId(),
                    actorId,
                    role.name(),
                    targetVersion,
                    nextVersionNum,
                    reason,
                    targetVersionEntity.getCommitHash());
        }

        String message = "Đã khôi phục thành công tài liệu về nội dung của phiên bản v" + targetVersion
                + ", tạo phiên bản mới v" + nextVersionNum + " để bảo đảm toàn vẹn chuỗi băm lịch sử" + msgReason + ".";

        return RollbackResponse.builder()
                .docId(docId)
                .targetVersion(targetVersion)
                .newVersion(nextVersionNum)
                .message(message)
                .version(toVersionResponse(savedVersion))
                .build();
    }

    @Override
    @Transactional
    public RollbackResponse rollbackByVersionId(Long docId, Long versionId, String reason, Long actorId, String actorRole) {
        if (tenantAccessService != null && docId != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        if (versionId == null || versionId <= 0) {
            throw new IllegalArgumentException("ID phiên bản (versionId) cần khôi phục không hợp lệ: " + versionId);
        }

        DocumentVersion targetVersionEntity = documentVersionRepositoryPort.findById(versionId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy phiên bản với versionId: " + versionId));

        if (docId != null && !docId.equals(targetVersionEntity.getDocId())) {
            throw new IllegalArgumentException(
                    "Phiên bản versionId=" + versionId + " không thuộc về tài liệu docId=" + docId);
        }

        Long resolvedDocId = docId != null ? docId : targetVersionEntity.getDocId();
        return rollbackToVersion(resolvedDocId, targetVersionEntity.getVersionNum(), reason, actorId, actorRole);
    }

    @Override
    @Transactional
    public com.example.livingdocs_backend.application.dto.CollectionRollbackResponse rollbackCollection(
            Long collectionId,
            com.example.livingdocs_backend.application.dto.CollectionRollbackRequest request,
            Long actorId,
            String actorRole) {
        if (tenantAccessService != null) {
            tenantAccessService.requireCollectionAccess(collectionId);
        }
        if (collectionId == null || collectionId <= 0) {
            throw new IllegalArgumentException("collectionId phải là số nguyên dương hợp lệ");
        }

        String collectionName = "Collection #" + collectionId;
        if (collectionRepository != null) {
            var collectionOpt = collectionRepository.findById(collectionId);
            if (collectionOpt.isEmpty()) {
                throw new IllegalArgumentException("Không tìm thấy bộ sưu tập với ID: " + collectionId);
            }
            collectionName = collectionOpt.get().getName();
        }

        List<Document> docsInCollection = documentRepositoryPort.findByCollectionId(collectionId);
        List<RollbackResponse> rolledBackDocs = new ArrayList<>();
        List<String> skippedDocs = new ArrayList<>();

        String reason = (request != null && request.getReason() != null && !request.getReason().isBlank())
                ? request.getReason().trim()
                : "Khôi phục hàng loạt bộ sưu tập '" + collectionName + "' về phiên bản an toàn trước đó";

        String roleToUse = (request != null && request.getActorRole() != null && !request.getActorRole().isBlank())
                ? request.getActorRole()
                : (actorRole != null ? actorRole : "MANAGER");

        for (Document doc : docsInCollection) {
            Long docId = doc.getDocId();
            int currentVer = doc.getCurrentVersion() != null ? doc.getCurrentVersion() : 1;

            Integer targetVer = resolveTargetVersionForCollectionDoc(doc, request);

            if (targetVer == null || targetVer < 1 || targetVer >= currentVer) {
                skippedDocs.add(String.format("Tài liệu #%d ('%s') đang ở v%d - không có phiên bản trước phù hợp để hoàn tác",
                        docId, doc.getTitle(), currentVer));
                continue;
            }

            try {
                RollbackResponse rb = rollbackToVersion(docId, targetVer, reason, actorId, roleToUse);
                rolledBackDocs.add(rb);
            } catch (Exception ex) {
                log.warn("Không thể khôi phục tài liệu #{} trong bộ sưu tập #{}: {}", docId, collectionId, ex.getMessage());
                skippedDocs.add(String.format("Tài liệu #%d ('%s') bỏ qua: %s", docId, doc.getTitle(), ex.getMessage()));
            }
        }

        // Ghi nhận một dòng nhật ký kiểm toán tổng hợp cho thao tác hoàn tác cả bộ sưu tập
        if (auditServicePort != null) {
            String auditDetail = String.format(
                    "Khôi phục hàng loạt bộ sưu tập '%s' (ID: %d): Hoàn tác thành công %d/%d tài liệu (Bỏ qua: %d). Lý do: %s",
                    collectionName, collectionId, rolledBackDocs.size(), docsInCollection.size(), skippedDocs.size(), reason);
            auditServicePort.recordSecurityAction(
                    actorId,
                    AuditAction.COLLECTION_ROLLBACK,
                    "COLLECTION",
                    collectionId.toString(),
                    auditDetail);
        }

        String summaryMsg = String.format(
                "Đã hoàn tác hàng loạt bộ sưu tập '%s': Khôi phục thành công %d/%d tài liệu về phiên bản an toàn trước đó.",
                collectionName, rolledBackDocs.size(), docsInCollection.size());

        return com.example.livingdocs_backend.application.dto.CollectionRollbackResponse.builder()
                .collectionId(collectionId)
                .collectionName(collectionName)
                .totalDocuments(docsInCollection.size())
                .rolledBackCount(rolledBackDocs.size())
                .skippedCount(skippedDocs.size())
                .rolledBackAt(Instant.now())
                .message(summaryMsg)
                .rolledBackDocuments(rolledBackDocs)
                .skippedDocuments(skippedDocs)
                .build();
    }

    private Integer resolveTargetVersionForCollectionDoc(
            Document doc,
            com.example.livingdocs_backend.application.dto.CollectionRollbackRequest request) {
        Long docId = doc.getDocId();
        int currentVer = doc.getCurrentVersion() != null ? doc.getCurrentVersion() : 1;

        if (request != null) {
            // 1. Kiểm tra map tùy chỉnh từng tài liệu
            if (request.getDocumentTargetVersions() != null && request.getDocumentTargetVersions().containsKey(docId)) {
                return request.getDocumentTargetVersions().get(docId);
            }

            // 2. Kiểm tra mốc thời gian an toàn (beforeTimestamp)
            if (request.getBeforeTimestamp() != null) {
                Instant cutoff = request.getBeforeTimestamp();
                List<DocumentVersion> versions = documentVersionRepositoryPort.findAllByDocIdOrderByVersionNumDesc(docId);
                for (DocumentVersion v : versions) {
                    if (v.getCreatedAt() != null && !v.getCreatedAt().isAfter(cutoff) && v.getVersionNum() < currentVer) {
                        return v.getVersionNum();
                    }
                }
                return null;
            }

            // 3. Kiểm tra targetVersion cố định
            if (request.getTargetVersion() != null && request.getTargetVersion() > 0) {
                return request.getTargetVersion();
            }

            // 4. Kiểm tra stepsBack (lùi N bước)
            if (request.getStepsBack() != null && request.getStepsBack() > 0) {
                return currentVer - request.getStepsBack();
            }
        }

        // Mặc định: lùi 1 phiên bản về phiên bản liền kề trước đó (currentVersion - 1)
        return currentVer - 1;
    }

    @Override
    @Transactional
    public PublishToGitHubResponse publishToGitHub(Long docId, PublishToGitHubRequest request, Long actorId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        // 1. Kiểm tra tài liệu tồn tại
        Document document = documentRepositoryPort.findById(docId)
                .orElseThrow(() -> new DocumentNotFoundException(docId));
        assertNotFrozen(document);

        // 2. Chuyển trạng thái sang PUBLISHED tuân thủ máy trạng thái
        // (DocumentStateMachine)
        // Yêu cầu tài liệu phải ở trạng thái APPROVED
        DocumentStatus currentStatus = document.getStatus() != null ? document.getStatus() : DocumentStatus.DRAFT;
        DocumentStatus nextStatus = DocumentStateMachine.transition(currentStatus, DocumentStatus.PUBLISHED);

        // 3. Lấy thông tin phiên bản mới nhất cần xuất bản
        DocumentVersion latestVersion = documentVersionRepositoryPort.findLatestByDocId(docId)
                .orElseThrow(() -> new DocumentVersionNotFoundException(docId, document.getCurrentVersion()));

        // 4. Lấy thông tin repository để xác định owner, repo, default_branch
        RepositoryEntity repository = repositoryRepository.findById(document.getRepoId())
                .orElseThrow(() -> new IllegalArgumentException(
                        "Không tìm thấy thông tin repository với repoId: " + document.getRepoId()));

        String repoFullName = repository.getRepoFullName();
        if (!StringUtils.hasText(repoFullName) || !repoFullName.contains("/")) {
            throw new IllegalArgumentException("Định dạng tên repository không hợp lệ: " + repoFullName);
        }
        String[] parts = repoFullName.split("/", 2);
        String owner = parts[0].trim();
        String repo = parts[1].trim();

        // 5. Xác định đường dẫn file Markdown (targetPath)
        String targetPath = document.getTargetPath();
        if (!StringUtils.hasText(targetPath)) {
            // Mặc định: docs/api/{Title-slug}.md
            String sanitizedTitle = document.getTitle() != null
                    ? document.getTitle().replaceAll("[^a-zA-Z0-9_.-]", "_")
                    : "document";
            targetPath = "docs/api/" + sanitizedTitle + ".md";
        }
        // Chuẩn hóa bỏ dấu / ở đầu nếu có
        if (targetPath.startsWith("/")) {
            targetPath = targetPath.substring(1);
        }

        // 6. Commit message
        String commitMessage = (request != null && StringUtils.hasText(request.getCommitMessage()))
                ? request.getCommitMessage().trim()
                : "docs: publish " + document.getTitle() + " (v" + latestVersion.getVersionNum() + ")";

        // 7. Token người dùng: Nếu request có token thì dùng token trong request, nếu
        // không lấy token đã lưu trong repository connection
        String token = request != null ? request.getGithubToken() : null;
        if (!StringUtils.hasText(token)) {
            token = resolveGitHubToken(repository);
        }

        boolean isMock = !StringUtils.hasText(token) || "mock".equalsIgnoreCase(token.trim());

        String commitSha;
        String commitUrl;
        LocalDateTime publishedAt = LocalDateTime.now();

        if (isMock) {
            String content = latestVersion.getContent() != null ? latestVersion.getContent() : "";
            String fullHash = HashUtils.sha256(content + "-" + System.currentTimeMillis());
            commitSha = fullHash.length() >= 40 ? fullHash.substring(0, 40) : fullHash;
            commitUrl = "https://github.com/" + owner + "/" + repo + "/commit/" + commitSha;
            log.info("[MockExport] Xuất bản tài liệu mô phỏng docId={} không gọi remote GitHub | commitSha={}", docId, commitSha);
        } else {
            // 8. Lấy SHA của file hiện tại trên GitHub (nếu file đã tồn tại thì cần SHA để update)
            String currentSha = gitHubClient.getCurrentFileSha(token, owner, repo, targetPath);

            // 9. Gọi GitHub Contents API (PUT /repos/{owner}/{repo}/contents/{path})
            GitHubPublishResultDto publishResult = gitHubClient.putFileContent(
                    token,
                    owner,
                    repo,
                    targetPath,
                    latestVersion.getContent() != null ? latestVersion.getContent() : "",
                    commitMessage,
                    currentSha);
            commitSha = publishResult.getCommitSha();
            commitUrl = publishResult.getCommitUrl();
        }

        // 10. Ghi nhận commit hash, commit link và publishedAt vào bảng document_versions
        latestVersion.setCommitHash(commitSha);
        latestVersion.setCommitUrl(commitUrl);
        latestVersion.setPublishedAt(publishedAt);
        documentVersionRepositoryPort.save(latestVersion);

        // 11. Cập nhật trạng thái Document sang PUBLISHED
        document.setStatus(nextStatus);
        document.setTargetPath(targetPath);
        document.setUpdatedAt(Instant.now());
        documentRepositoryPort.save(document);

        // 12. Ghi nhận audit log
        auditServicePort.recordDocumentApproval(actorId, docId);

        // Tự động băm nhỏ và tạo vector index cho tài liệu PUBLISHED (R2)
        indexDocumentChunks(document, latestVersion.getContent());

        log.info("Manager (actor: {}) đã xuất bản thành công tài liệu ID: {} lên GitHub {}/{} tại '{}' | Commit: {}",
                actorId, docId, owner, repo, targetPath, commitSha);

        return PublishToGitHubResponse.builder()
                .docId(docId)
                .title(document.getTitle())
                .githubPath(targetPath)
                .commitHash(commitSha)
                .commitUrl(commitUrl)
                .publishedVersion(latestVersion.getVersionNum())
                .publishedAt(publishedAt)
                .message(isMock ? "Tài liệu đã được xuất bản thành công (Chế độ mô phỏng / Mock export)."
                                : "Tài liệu đã được xuất bản thành công lên GitHub.")
                .build();
    }

    private ActorRole resolveActorRole(String requestRole, String tokenRole) {
        if (requestRole != null && !requestRole.isBlank()) {
            return ActorRole.fromString(requestRole);
        }
        if (tokenRole != null && !tokenRole.isBlank()) {
            return ActorRole.fromString(tokenRole);
        }
        return ActorRole.DEV;
    }

    private DocumentResponse toDocumentResponse(Document doc, DocumentVersion version) {
        return DocumentResponse.builder()
                .docId(doc.getDocId())
                .collectionId(doc.getCollectionId())
                .repoId(doc.getRepoId())
                .title(doc.getTitle())
                .targetPath(doc.getTargetPath())
                .status(doc.getStatus())
                .currentVersion(doc.getCurrentVersion())
                .latestVersion(version != null ? toVersionResponse(version) : null)
                .createdAt(doc.getCreatedAt())
                .updatedAt(doc.getUpdatedAt())
                .templateId(doc.getTemplateId())
                .sourceType(doc.getSourceType() != null ? doc.getSourceType() : "MANUAL")
                .sourceUrl(doc.getSourceUrl())
                .structureWarning(structureWarning(doc, version))
                .missingHeadings(missingHeadings(doc, version))
                .isFrozen(Boolean.TRUE.equals(doc.getIsFrozen()))
                .build();
    }

    private boolean structureWarning(Document doc, DocumentVersion version) {
        if (doc.getTemplateId() == null || templateStructureCheck == null) {
            return false;
        }
        String content = version != null ? version.getContent() : "";
        return templateStructureCheck.check(doc.getTemplateId(), content).isWarning();
    }

    private java.util.List<String> missingHeadings(Document doc, DocumentVersion version) {
        if (doc.getTemplateId() == null || templateStructureCheck == null) {
            return java.util.List.of();
        }
        String content = version != null ? version.getContent() : "";
        return templateStructureCheck.check(doc.getTemplateId(), content).getMissingHeadings();
    }

    private DocumentVersionResponse toVersionResponse(DocumentVersion v) {
        return DocumentVersionResponse.builder()
                .versionId(v.getVersionId())
                .docId(v.getDocId())
                .versionNum(v.getVersionNum())
                .content(v.getContent())
                .actorRole(v.getActorRole() != null ? v.getActorRole().name() : "DEV")
                .triggerType(v.getTriggerType())
                .hash(v.getHash())
                .prevHash(v.getPrevHash())
                .createdAt(v.getCreatedAt())
                .commitHash(v.getCommitHash())
                .commitUrl(v.getCommitUrl())
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DocumentAuditLogResponse> getDocumentAuditLogs(Long docId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        if (!documentRepositoryPort.existsById(docId)) {
            throw new DocumentNotFoundException(docId);
        }
        if (auditServicePort == null) {
            return List.of();
        }
        return auditServicePort.getAuditLogsForResource("DOCUMENT", docId.toString())
                .stream()
                .map(log -> DocumentAuditLogResponse.builder()
                        .logId(log.getLogId())
                        .actorId(log.getActorId())
                        .action(log.getAction())
                        .resourceType(log.getResourceType())
                        .resourceId(log.getResourceId())
                        .detail(log.getDetail())
                        .ipAddress(log.getIpAddress())
                        .createdAt(log.getCreatedAt())
                        .build())
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ChangelogResponse> getDocumentChangelogs(Long docId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        if (!documentRepositoryPort.existsById(docId)) {
            throw new DocumentNotFoundException(docId);
        }
        if (changelogServicePort == null) {
            return List.of();
        }
        return changelogServicePort.getChangelogsByDocument(docId);
    }

    @Override
    public String commitMarkdownToDefaultBranch(Long docId) {
        return commitMarkdownToDefaultBranch(docId, null, null);
    }

    @Override
    public String commitMarkdownToDefaultBranch(Long docId, Long actorId, String approverLabel) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        Document doc = documentRepositoryPort.findById(docId)
                .orElseThrow(() -> new DocumentNotFoundException(docId));
        DocumentVersion latest = documentVersionRepositoryPort.findLatestByDocId(docId)
                .orElseThrow(() -> new DocumentVersionNotFoundException(docId, doc.getCurrentVersion()));
        String sha = pushCommitToGitHub(doc, latest, actorId, approverLabel);
        if (!StringUtils.hasText(sha)) {
            throw new IllegalArgumentException(
                    "Không tạo được commit .md trên branch mặc định. Kiểm tra GitHub token và repository.");
        }
        latest.setCommitHash(sha);
        documentVersionRepositoryPort.save(latest);
        return sha;
    }

    /**
     * Kích hoạt xuất bản: Đẩy commit tài liệu Markdown lên GitHub repository.
     */
    private String pushCommitToGitHub(Document doc, DocumentVersion version, Long actorId, String approverLabel) {
        if (doc == null || doc.getRepoId() == null || gitHubClient == null) {
            return null;
        }

        var repoOpt = repositoryRepository.findById(doc.getRepoId());
        if (repoOpt.isEmpty()) {
            throw new IllegalArgumentException("Không tìm thấy repository để cam kết tài liệu.");
        }

        RepositoryEntity repo = repoOpt.get();
        String token = resolveWriteToken(repo, actorId);
        if (!StringUtils.hasText(token)) {
            throw new IllegalArgumentException(
                    "Tài khoản phê duyệt chưa liên kết GitHub có quyền ghi kho. Liên kết lại GitHub rồi cam kết tiếp.");
        }

        String[] ownerAndRepo = parseOwnerAndRepo(repo.getRepoFullName());
        String owner = ownerAndRepo[0];
        String repoName = ownerAndRepo[1];

        String filePath = StringUtils.hasText(doc.getTargetPath()) ? doc.getTargetPath()
                : "docs/" + (doc.getTitle() != null ? doc.getTitle() : "document").replaceAll("[^a-zA-Z0-9-_]", "_") + ".md";
        if (filePath.startsWith("/")) {
            filePath = filePath.substring(1);
        }
        String branch = StringUtils.hasText(repo.getDefaultBranch()) ? repo.getDefaultBranch() : "main";
        String approver = StringUtils.hasText(approverLabel) ? approverLabel.trim() : "Quản lý";
        String versionCode = version.getVersionId() != null
                ? String.valueOf(version.getVersionId())
                : "v" + version.getVersionNum();
        String commitMessage = "docs: phê duyệt " + doc.getTitle()
                + " bởi " + approver
                + " (phiên bản v" + version.getVersionNum() + ", mã " + versionCode + ")";

        log.info("Bắt đầu đẩy commit xuất bản tài liệu [{}] lên GitHub repository {}/{} path {} branch {}",
                doc.getTitle(), owner, repoName, filePath, branch);

        String commitSha = gitHubClient.createOrUpdateFile(
                token, owner, repoName, filePath, version.getContent(), commitMessage, branch);
        if (!StringUtils.hasText(commitSha)) {
            throw new IllegalArgumentException("GitHub không trả về mã commit cho file " + filePath + ".");
        }
        if (!StringUtils.hasText(doc.getTargetPath())) {
            doc.setTargetPath(filePath);
            documentRepositoryPort.save(doc);
        }
        log.info("Đã xuất bản thành công tài liệu [{}] lên GitHub, Commit SHA: {}", doc.getTitle(), commitSha);
        return commitSha;
    }

    private String resolveWriteToken(RepositoryEntity repo, Long actorId) {
        if (actorId != null && repo.getWorkspaceId() != null) {
            String actorToken = usableGitHubToken(
                    gitHubConnectionRepository.findByWorkspaceIdAndUserId(repo.getWorkspaceId(), actorId));
            if (actorToken != null) {
                return actorToken;
            }
        }
        return resolveGitHubToken(repo);
    }

    private String usableGitHubToken(java.util.Optional<com.example.livingdocs_backend.infrastructure.persistence.entity.GitHubConnectionEntity> conn) {
        if (conn.isEmpty() || !StringUtils.hasText(conn.get().getAccessTokenEncrypted())) {
            return null;
        }
        String token = conn.get().getAccessTokenEncrypted().trim();
        if ("DUMMY_TOKEN".equals(token) || token.startsWith("enc:v1:") || "placeholder".equalsIgnoreCase(token)) {
            return null;
        }
        return token;
    }

    private String resolveGitHubToken(RepositoryEntity repo) {
        if (repo.getConnectionId() != null) {
            var conn = gitHubConnectionRepository.findById(repo.getConnectionId());
            if (conn.isPresent() && StringUtils.hasText(conn.get().getAccessTokenEncrypted())
                    && !"DUMMY_TOKEN".equals(conn.get().getAccessTokenEncrypted())) {
                return conn.get().getAccessTokenEncrypted();
            }
        }
        var wsConn = gitHubConnectionRepository.findFirstByWorkspaceIdOrderByCreatedAtDesc(repo.getWorkspaceId());
        if (wsConn.isPresent() && StringUtils.hasText(wsConn.get().getAccessTokenEncrypted())
                && !"DUMMY_TOKEN".equals(wsConn.get().getAccessTokenEncrypted())) {
            return wsConn.get().getAccessTokenEncrypted();
        }
        return null;
    }

    private String[] parseOwnerAndRepo(String repoFullName) {
        String[] parts = repoFullName.split("/", 2);
        if (parts.length < 2) {
            return new String[] { repoFullName, repoFullName };
        }
        return new String[] { parts[0].trim(), parts[1].trim() };
    }

    @Override
    @Transactional
    public RegenerateEntityDocResponse regenerateEntityDoc(Long docId, RegenerateEntityDocRequest request, Long actorId,
            String actorRole) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        Document document = documentRepositoryPort.findById(docId)
                .orElseThrow(() -> new DocumentNotFoundException(docId));

        DocumentVersion latestVersion = documentVersionRepositoryPort.findLatestByDocId(docId)
                .orElseThrow(() -> new DocumentVersionNotFoundException(docId, document.getCurrentVersion()));

        String currentDocContent = latestVersion.getContent() != null ? latestVersion.getContent() : "";

        // 1. Xác định thực thể mã nguồn (qua entityId hoặc signature hoặc docCodeLink)
        CodeEntityJpaEntity targetEntity = null;
        if (request.getEntityId() != null && codeEntityRepository != null) {
            targetEntity = codeEntityRepository.findById(request.getEntityId()).orElse(null);
            if (targetEntity != null && tenantAccessService != null && targetEntity.getRepositoryId() != null) {
                tenantAccessService.requireRepositoryAccess(targetEntity.getRepositoryId());
            }
        }

        if (targetEntity == null && StringUtils.hasText(request.getSignature()) && codeEntityRepository != null
                && document.getRepoId() != null) {
            var repoEntities = codeEntityRepository.findByRepositoryId(document.getRepoId());
            for (CodeEntityJpaEntity ce : repoEntities) {
                if (ce.getSignature() != null && ce.getSignature().contains(request.getSignature())) {
                    targetEntity = ce;
                    break;
                }
            }
        }

        String entityName = targetEntity != null
                ? (targetEntity.getMethodName() != null ? targetEntity.getMethodName() : targetEntity.getClassName())
                : null;
        String entitySig = targetEntity != null ? targetEntity.getSignature()
                : (StringUtils.hasText(request.getSignature()) ? request.getSignature() : "Unknown Entity");
        String filePath = targetEntity != null ? targetEntity.getFilePath()
                : (document.getTargetPath() != null ? document.getTargetPath() : "UnknownPath");

        // 2. Trích xuất mã nguồn hàm/lớp
        String sourceSnippet = request.getUpdatedSourceCode();
        if (!StringUtils.hasText(sourceSnippet)) {
            // Lấy từ file qua GitHub nếu có thông tin vị trí startLine, endLine
            if (targetEntity != null && targetEntity.getStartLine() != null && targetEntity.getEndLine() != null
                    && document.getRepoId() != null) {
                var repoOpt = repositoryRepository.findById(document.getRepoId());
                if (repoOpt.isPresent() && gitHubClient != null) {
                    RepositoryEntity repo = repoOpt.get();
                    String token = resolveGitHubToken(repo);
                    if (StringUtils.hasText(token)) {
                        String[] parts = parseOwnerAndRepo(repo.getRepoFullName());
                        String branch = StringUtils.hasText(repo.getDefaultBranch()) ? repo.getDefaultBranch() : "main";
                        try {
                            String fullFileContent = gitHubClient.getFileContent(token, parts[0], parts[1],
                                    targetEntity.getFilePath(), branch);
                            if (StringUtils.hasText(fullFileContent)) {
                                String[] lines = fullFileContent.split("\r?\n");
                                int start = Math.max(0, targetEntity.getStartLine() - 1);
                                int end = Math.min(lines.length, targetEntity.getEndLine());
                                StringBuilder sb = new StringBuilder();
                                for (int i = start; i < end; i++) {
                                    sb.append(lines[i]).append("\n");
                                }
                                sourceSnippet = sb.toString();
                            }
                        } catch (Exception ex) {
                            log.debug("Không thể lấy mã nguồn chi tiết từ GitHub: {}", ex.getMessage());
                        }
                    }
                }
            }
        }

        if (!StringUtils.hasText(sourceSnippet)) {
            sourceSnippet = StringUtils.hasText(entitySig) ? entitySig
                    : "// Thực thể: " + (entityName != null ? entityName : "Hàm/Lớp");
        }

        // 3. Gọi AI Engine (/v1/docs/rewrite-suggestion) viết lại mô tả của
        // hàm đó
        DocRewriteResponseDto aiResponse = callAiEngineRewriteForEntity(currentDocContent, sourceSnippet,
                entityName != null ? entityName : entitySig, filePath, request.getInstruction());

        String updatedFullDoc = aiResponse != null && StringUtils.hasText(aiResponse.getUpdated_doc())
                ? aiResponse.getUpdated_doc()
                : currentDocContent;

        String summary = aiResponse != null && StringUtils.hasText(aiResponse.getSummary_of_changes())
                ? aiResponse.getSummary_of_changes()
                : "Cập nhật lại tài liệu cho thực thể: " + entitySig;

        // Trích xuất đoạn tài liệu riêng của entity (từ section diffs
        // hoặc tổng hợp)
        String entityDoc = null;
        if (aiResponse != null && aiResponse.getSection_diffs() != null && !aiResponse.getSection_diffs().isEmpty()) {
            entityDoc = aiResponse.getSection_diffs().get(0).getNew_content();
        }
        if (!StringUtils.hasText(entityDoc)) {
            entityDoc = summary;
        }

        // 4. Tạo phiên bản mới v(N+1) bảo toàn Hash Chain (ActorRole: DEV
        // hoặc từ actor)
        ActorRole role = resolveActorRole(null, actorRole);
        int nextVersionNum = (document.getCurrentVersion() != null ? document.getCurrentVersion() : 1) + 1;
        String prevHash = (latestVersion.getHash() != null) ? latestVersion.getHash() : HashUtils.GENESIS_HASH;
        String newHash = HashUtils.calculateVersionHash(prevHash, nextVersionNum, updatedFullDoc, role.name(),
                "REGENERATE_ENTITY");

        DocumentVersion newVersion = DocumentVersion.builder()
                .docId(docId)
                .versionNum(nextVersionNum)
                .content(updatedFullDoc)
                .actorRole(role)
                .triggerType("REGENERATE_ENTITY")
                .hash(newHash)
                .prevHash(prevHash)
                .createdAt(Instant.now())
                .build();

        DocumentVersion savedVersion = documentVersionRepositoryPort.save(newVersion);

        // Cập nhật Document tổng thể
        document.setCurrentVersion(nextVersionNum);
        document.setUpdatedAt(Instant.now());
        documentRepositoryPort.save(document);

        // 5. Ghi Changelog & Audit Log
        if (changelogServicePort != null) {
            try {
                changelogServicePort.logChange(docId, savedVersion.getVersionId(), actorId, role.name(),
                        "Tạo lại tài liệu thực thể [" + entitySig + "]: " + summary);
            } catch (Exception ex) {
                log.warn("Không thể ghi changelog cho regenerateEntity: {}", ex.getMessage());
            }
        }
        if (auditServicePort != null && actorId != null) {
            try {
                auditServicePort.recordDocumentAction(actorId, docId, AuditAction.DOCUMENT_UPDATED,
                        "Cập nhật lại tài liệu theo thực thể: " + entitySig);
            } catch (Exception ex) {
                log.warn("Không thể ghi audit log: {}", ex.getMessage());
            }
        }

        log.info(
                "[RegenerateEntityDoc] Hoàn tất cập nhật tài liệu docId={} cho entity '{}', Version mới={}",
                docId, entitySig, nextVersionNum);

        return RegenerateEntityDocResponse.builder()
                .documentId(docId)
                .versionNum(nextVersionNum)
                .versionHash(newHash)
                .entityId(targetEntity != null ? targetEntity.getEntityId() : request.getEntityId())
                .signature(entitySig)
                .summaryOfChanges(summary)
                .entityDocumentation(entityDoc)
                .fullUpdatedContent(updatedFullDoc)
                .status("SUCCESS")
                .build();
    }

    private DocRewriteResponseDto callAiEngineRewriteForEntity(String currentDoc, String sourceCode, String entityName,
            String filePath, String customInstruction) {
        String instruction = StringUtils.hasText(customInstruction)
                ? customInstruction
                : "Cập nhật và viết lại mô tả kỹ thuật cho thực thể mã nguồn [" + entityName
                        + "] dựa trên code mới. Bảo đảm văn phong chuẩn, cập nhật chính xác phần mô tả của hàm/lớp này và giữ nguyên các phần tài liệu khác.";

        DocRewriteRequestDto requestDto = DocRewriteRequestDto.builder()
                .current_doc(currentDoc)
                .code_diff(sourceCode)
                .entity_name(entityName)
                .file_path(filePath)
                .instruction(instruction)
                .build();

        if (restClient != null) {
            try {
                return restClient.post()
                        .uri("/v1/docs/rewrite-suggestion")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(requestDto)
                        .retrieve()
                        .body(DocRewriteResponseDto.class);
            } catch (Exception ex) {
                log.warn(
                        "[RegenerateEntityDoc] Không thể gọi AI Engine (/v1/docs/rewrite-suggestion): {}. Sử dụng cập nhật dự phòng.",
                        ex.getMessage());
            }
        }

        // Dự phòng thông minh nếu không có kết nối tới AI Engine
        String updated = currentDoc;
        String sectionSnippet = "\n\n### Thực thể: `" + entityName
                + "`\n- **Mô tả:** Cập nhật lại tài liệu theo mã nguồn mới.\n- **Mã nguồn:**\n```\n"
                + sourceCode + "\n```\n";
        if (updated.contains(entityName)) {
            updated = updated.replaceFirst(java.util.regex.Pattern.quote(entityName) + ".*",
                    entityName + " (Đã cập nhật theo mã nguồn mới)");
        } else {
            updated = updated + sectionSnippet;
        }

        return DocRewriteResponseDto.builder()
                .updated_doc(updated)
                .summary_of_changes("Tự động cập nhật mô tả hàm/lớp " + entityName)
                .model_used("fallback-local")
                .build();
    }

    @Override
    @Transactional
    public DocumentResponse importDocxDocument(MultipartFile file, Long repoId, String title, String targetPath, Long actorId, String actorRole) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Vui lòng tải lên tệp tin Word (.docx) hợp lệ");
        }
        if (repoId == null) {
            throw new IllegalArgumentException("repoId không được để trống");
        }
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(repoId);
        }
        ensureRepoCanInitializeCanonicalDoc(repoId);

        String fileName = file.getOriginalFilename();
        String docTitle = (title != null && !title.isBlank())
                ? title.trim()
                : (fileName != null ? fileName.replaceFirst("\\.[^.]+$", "") : "Tài liệu Word Import");

        String docPath = (targetPath != null && !targetPath.isBlank())
                ? targetPath.trim()
                : "docs/" + (fileName != null ? fileName.replaceFirst("\\.[^.]+$", ".md") : "imported-doc.md");

        String markdownContent;
        try {
            markdownContent = DocxToMarkdownParser.parseDocxToMarkdown(file.getInputStream());
        } catch (Exception e) {
            log.error("Lỗi parse file .docx: {}", e.getMessage(), e);
            throw new IllegalArgumentException("Lỗi phân giải tệp tin Word: " + e.getMessage(), e);
        }

        ActorRole role = resolveActorRole(null, actorRole);
        String triggerType = "IMPORT_DOCX";

        Document newDoc = Document.builder()
                .repoId(repoId)
                .title(docTitle)
                .targetPath(docPath)
                .sourceType("DOCX")
                .sourceUrl(fileName)
                .status(DocumentStatus.DRAFT)
                .currentVersion(1)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        Document savedDoc = documentRepositoryPort.save(newDoc);

        String prevHash = HashUtils.GENESIS_HASH;
        String hash = HashUtils.calculateVersionHash(prevHash, 1, markdownContent, role.name(), triggerType);

        DocumentVersion version1 = DocumentVersion.builder()
                .docId(savedDoc.getDocId())
                .versionNum(1)
                .content(markdownContent)
                .actorRole(role)
                .triggerType(triggerType)
                .prevHash(prevHash)
                .hash(hash)
                .createdAt(Instant.now())
                .build();
        DocumentVersion savedVersion1 = documentVersionRepositoryPort.save(version1);

        autoLinkDocumentWithCode(savedDoc.getDocId(), repoId, markdownContent);
        indexDocumentChunks(savedDoc, markdownContent);

        if (auditServicePort != null) {
            auditServicePort.recordDocumentAction(
                    actorId,
                    savedDoc.getDocId(),
                    AuditAction.DOCUMENT_CREATED,
                    "Nạp tài liệu từ file Word (.docx): \"" + savedDoc.getTitle() + "\"");
        }

        if (changelogServicePort != null) {
            changelogServicePort.logChange(
                    savedDoc.getDocId(),
                    savedVersion1.getVersionId(),
                    actorId,
                    role.name(),
                    "Khởi tạo từ tệp Word (.docx): \"" + savedDoc.getTitle() + "\"");
        }

        return toDocumentResponse(savedDoc, savedVersion1);
    }

    @Override
    @Transactional
    public DocumentResponse importExternalDocument(ImportExternalDocRequest request, Long actorId, String actorRole) {
        if (request == null) {
            throw new IllegalArgumentException("Thông tin nạp tài liệu không được để trống");
        }
        if (request.getRepoId() == null) {
            throw new IllegalArgumentException("repoId không được để trống");
        }
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(request.getRepoId());
        }
        ensureRepoCanInitializeCanonicalDoc(request.getRepoId());

        if (request.getTitle() == null || request.getTitle().isBlank()) {
            throw new IllegalArgumentException("Tiêu đề tài liệu không được để trống");
        }

        String sourceType = (request.getSourceType() != null && !request.getSourceType().isBlank())
                ? request.getSourceType().toUpperCase().trim()
                : "";
        if (!"GOOGLE_DOCS".equals(sourceType) && !"CONFLUENCE".equals(sourceType)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Chỉ hỗ trợ liên kết nguồn ngoài từ Google Docs (GOOGLE_DOCS) hoặc Confluence (CONFLUENCE)."
            );
        }

        String targetPath = (request.getTargetPath() != null && !request.getTargetPath().isBlank())
                ? request.getTargetPath().trim()
                : "docs/" + sourceType.toLowerCase() + "-doc-" + System.currentTimeMillis() + ".md";

        String content = request.getContent() != null ? request.getContent() : "";
        if (content.isBlank() && request.getSourceUrlOrId() != null && !request.getSourceUrlOrId().isBlank()) {
            ExternalDocumentFetchService fetcher = this.externalDocumentFetchService != null
                    ? this.externalDocumentFetchService
                    : new ExternalDocumentFetchService(new com.fasterxml.jackson.databind.ObjectMapper(), null);
            content = fetcher.fetchContent(sourceType, request.getSourceUrlOrId(), request.getApiToken());

            // Lưu token Confluence/Notion vào external_integrations để các lần commit sau tự đồng bộ lại được
            if (request.getApiToken() != null && !request.getApiToken().isBlank()
                    && externalIntegrationService != null
                    && ("CONFLUENCE".equals(sourceType) || "NOTION".equals(sourceType))) {
                try {
                    Long wsId = tenantAccessService != null
                            ? tenantAccessService.requireRepositoryAccess(request.getRepoId())
                            : null;
                    var updateReq = new com.example.livingdocs_backend.application.dto.integration.UpdateExternalIntegrationRequest();
                    updateReq.setEnabled(true);
                    updateReq.setApiToken(request.getApiToken().trim());
                    externalIntegrationService.upsertIntegration(sourceType, updateReq, actorId, wsId);
                } catch (Exception ignored) {}
            }
        }
        if (content.isBlank()) {
            throw new IllegalArgumentException("Không có nội dung hoặc nguồn URL hợp lệ để đồng bộ tài liệu");
        }

        ActorRole role = resolveActorRole(null, actorRole);
        String triggerType = "IMPORT_" + sourceType;

        Document newDoc = Document.builder()
                .repoId(request.getRepoId())
                .title(request.getTitle().trim())
                .targetPath(targetPath)
                .templateId(request.getTemplateId())
                .sourceType(sourceType)
                .sourceUrl(request.getSourceUrlOrId())
                .status(DocumentStatus.DRAFT)
                .currentVersion(1)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        Document savedDoc = documentRepositoryPort.save(newDoc);

        String prevHash = HashUtils.GENESIS_HASH;
        String hash = HashUtils.calculateVersionHash(prevHash, 1, content, role.name(), triggerType);

        DocumentVersion version1 = DocumentVersion.builder()
                .docId(savedDoc.getDocId())
                .versionNum(1)
                .content(content)
                .actorRole(role)
                .triggerType(triggerType)
                .prevHash(prevHash)
                .hash(hash)
                .createdAt(Instant.now())
                .build();
        DocumentVersion savedVersion1 = documentVersionRepositoryPort.save(version1);

        autoLinkDocumentWithCode(savedDoc.getDocId(), request.getRepoId(), content);
        indexDocumentChunks(savedDoc, content);

        if (auditServicePort != null) {
            auditServicePort.recordDocumentAction(
                    actorId,
                    savedDoc.getDocId(),
                    AuditAction.DOCUMENT_CREATED,
                    "Nạp tài liệu từ nguồn ngoài (" + sourceType + "): \"" + savedDoc.getTitle() + "\"");
        }

        if (changelogServicePort != null) {
            changelogServicePort.logChange(
                    savedDoc.getDocId(),
                    savedVersion1.getVersionId(),
                    actorId,
                    role.name(),
                    "Khởi tạo từ " + sourceType + ": \"" + savedDoc.getTitle() + "\"");
        }

        return toDocumentResponse(savedDoc, savedVersion1);
    }

    private void autoLinkDocumentWithCode(Long docId, Long repoId, String content) {
        if (docId == null || repoId == null || content == null || content.isBlank() || codeEntityRepository == null || docCodeLinkRepository == null) {
            return;
        }

        try {
            List<CodeEntityJpaEntity> entities = codeEntityRepository.findByRepositoryId(repoId);
            if (entities == null || entities.isEmpty()) {
                return;
            }

            List<DocCodeLinkEntity> linksToSave = new ArrayList<>();
            List<CodeEntityJpaEntity> documentedEntities = new ArrayList<>();
            Set<String> seenKeys = new HashSet<>();

            for (CodeEntityJpaEntity entity : entities) {
                String className = entity.getClassName();
                String methodName = entity.getMethodName();
                String filePath = entity.getFilePath();

                boolean matched = false;

                if (methodName != null && !methodName.isBlank() && content.contains(methodName)) {
                    matched = true;
                } else if (className != null && !className.isBlank() && content.contains(className)) {
                    matched = true;
                }

                if (matched) {
                    String key = docId + ":" + (filePath != null ? filePath : "") + ":" + (className != null ? className : "") + ":" + (methodName != null ? methodName : "");
                    if (seenKeys.add(key)) {
                        DocCodeLinkEntity link = DocCodeLinkEntity.builder()
                                .documentId(docId)
                                .entityId(entity.getEntityId())
                                .filePath(filePath != null ? filePath : "")
                                .className(className)
                                .methodName(methodName)
                                .createdAt(Instant.now())
                                .build();
                        linksToSave.add(link);
                    }
                    if (!"DOCUMENTED".equalsIgnoreCase(entity.getDocStatus())) {
                        entity.setDocStatus("DOCUMENTED");
                        documentedEntities.add(entity);
                    }
                }
            }

            if (!linksToSave.isEmpty()) {
                docCodeLinkRepository.saveAll(linksToSave);
                if (!documentedEntities.isEmpty()) {
                    codeEntityRepository.saveAll(documentedEntities);
                }
                log.info("Tự động liên kết Grounding thành công {} thực thể code cho tài liệu ID: {}", linksToSave.size(), docId);
            }
        } catch (Exception e) {
            log.warn("Lỗi khi tự động liên kết tài liệu với code entities: {}", e.getMessage());
        }
    }

    @Override
    @Transactional
    public DocumentResponse reopenDraft(Long docId, Long actorId, String actorRole) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        Document document = documentRepositoryPort.findById(docId)
                .orElseThrow(() -> new DocumentNotFoundException(docId));

        DocumentStatus currentStatus = document.getStatus() != null ? document.getStatus() : DocumentStatus.REJECTED;
        DocumentStatus nextStatus = DocumentStateMachine.transition(currentStatus, DocumentStatus.DRAFT,
                actorRole != null ? actorRole : "DEVELOPER");

        document.setStatus(nextStatus);
        document.setUpdatedAt(Instant.now());
        Document saved = documentRepositoryPort.save(document);

        if (auditServicePort != null) {
            try {
                auditServicePort.recordDocumentAction(actorId, docId, AuditAction.DOCUMENT_UPDATED, "Tác giả mở lại bản nháp sau khi bị từ chối");
            } catch (Exception e) {
                log.debug("Không thể ghi audit log khi mở lại bản nháp: {}", e.getMessage());
            }
        }

        DocumentVersion latest = documentVersionRepositoryPort.findLatestByDocId(docId).orElse(null);
        return toDocumentResponse(saved, latest);
    }

    @Override
    @Transactional
    public int reindexRepository(Long repoId) {
        if (tenantAccessService != null && repoId != null) {
            tenantAccessService.requireRepositoryAccess(repoId);
        }
        if (repoId == null || jdbcTemplate == null) {
            return 0;
        }
        int totalIndexed = 0;
        // 1. Lập chỉ mục toàn bộ tài liệu đang hoạt động (kể cả DRAFT, bỏ qua tài liệu đã đóng băng)
        List<Document> activeDocs;
        try {
            activeDocs = documentRepositoryPort.findByRepoId(repoId).stream()
                    .filter(d -> !Boolean.TRUE.equals(d.getIsFrozen()))
                    .toList();
        } catch (Exception ex) {
            activeDocs = Collections.emptyList();
        }

        for (Document doc : activeDocs) {
            var latest = documentVersionRepositoryPort.findLatestByDocId(doc.getDocId()).orElse(null);
            if (latest != null && StringUtils.hasText(latest.getContent())) {
                indexDocumentChunks(doc, latest.getContent());
                totalIndexed++;
            }
        }

        // 2. Lập chỉ mục các thực thể code AST (code_entities)
        try {
            jdbcTemplate.update("DELETE FROM knowledge_chunks WHERE repository_id = ? AND document_id IS NULL", repoId);
            String sql = "SELECT file_path, signature, parameters, doc_status, commit_hash FROM code_entities WHERE repository_id = ?";
            List<Map<String, Object>> entities = jdbcTemplate.queryForList(sql, repoId);

            for (Map<String, Object> ent : entities) {
                String filePath = (String) ent.get("file_path");
                String signature = (String) ent.get("signature");
                String params = (String) ent.get("parameters");
                String commitHash = (String) ent.get("commit_hash");

                String entityContent = (signature != null ? signature : "")
                        + (StringUtils.hasText(params) ? "\nTham số: " + params : "");
                if (entityContent.isBlank()) continue;

                String vectorStr = generateEmbeddingVector(entityContent);

                try {
                    if (vectorStr != null) {
                        jdbcTemplate.update("""
                            INSERT INTO knowledge_chunks (repository_id, document_id, source_path, content, commit_hash, embedding, created_at)
                            VALUES (?, NULL, ?, ?, ?, ?::vector, CURRENT_TIMESTAMP)
                        """, repoId, filePath, entityContent, commitHash != null ? commitHash : "head", vectorStr);
                    } else {
                        jdbcTemplate.update("""
                            INSERT INTO knowledge_chunks (repository_id, document_id, source_path, content, commit_hash, embedding, created_at)
                            VALUES (?, NULL, ?, ?, ?, NULL, CURRENT_TIMESTAMP)
                        """, repoId, filePath, entityContent, commitHash != null ? commitHash : "head");
                    }
                    totalIndexed++;
                } catch (Exception ex) {
                    try {
                        jdbcTemplate.update("""
                            INSERT INTO knowledge_chunks (repository_id, document_id, source_path, content, commit_hash, created_at)
                            VALUES (?, NULL, ?, ?, ?, CURRENT_TIMESTAMP)
                        """, repoId, filePath, entityContent, commitHash != null ? commitHash : "head");
                        totalIndexed++;
                    } catch (Exception ignored) {}
                }
            }
        } catch (Exception ex) {
            log.warn("[ReindexRepo] Bỏ qua lập chỉ mục code_entities cho repoId={}: {}", repoId, ex.getMessage());
        }

        log.info("[ReindexRepo] Hoàn thành tái lập chỉ mục cho repoId={}, tổng số items: {}", repoId, totalIndexed);
        return totalIndexed;
    }

    public void indexDocumentChunks(Document document, String markdownContent) {
        if (document == null || !StringUtils.hasText(markdownContent) || jdbcTemplate == null) {
            return;
        }
        if (Boolean.TRUE.equals(document.getIsFrozen())) {
            return;
        }
        try {
            Long docId = document.getDocId();
            Long repoId = document.getRepoId();
            String targetPath = document.getTargetPath() != null ? document.getTargetPath() : "docs/document.md";
            String normalizedContent = normalizeDocumentTextForChunking(markdownContent);
            if (!StringUtils.hasText(normalizedContent)) {
                return;
            }

            // 1. Phân đoạn RAG qua AI Engine (/v1/rag/chunk)
            List<Map<String, Object>> chunks = new ArrayList<>();
            boolean aiEngineResponded = false;
            try {
                Map<String, Object> chunkReq = new HashMap<>();
                chunkReq.put("content", normalizedContent);
                chunkReq.put("content_type", "MARKDOWN");
                chunkReq.put("source_path", targetPath);
                chunkReq.put("max_chunk_size", 1000);

                Map<String, Object> chunkResp = getEffectiveRestClient().post()
                        .uri("/v1/rag/chunk")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(chunkReq)
                        .retrieve()
                        .body(Map.class);

                if (chunkResp != null && chunkResp.get("chunks") instanceof List<?> list) {
                    aiEngineResponded = true;
                    for (Object item : list) {
                        if (item instanceof Map<?, ?> m) {
                            String itemContent = m.get("content") != null ? String.valueOf(m.get("content")) : "";
                            if (!StringUtils.hasText(itemContent)) {
                                continue;
                            }
                            if (itemContent.length() > 1200) {
                                chunks.addAll(splitFallbackChunks(itemContent, targetPath, 1000));
                            } else {
                                Map<String, Object> c = new HashMap<>();
                                c.put("title", m.get("title"));
                                c.put("content", itemContent.trim());
                                c.put("source_path", targetPath);
                                chunks.add(c);
                            }
                        }
                    }
                }
            } catch (Exception ex) {
                log.warn("[RAG-Chunk] AI Engine /v1/rag/chunk không phản hồi, dùng bộ phân đoạn dự phòng: {}", ex.getMessage());
            }

            // Fallback thông minh theo đề mục (# hoặc 1. / 2.) và đoạn văn (~1000 ký tự) khi AI Engine ngủ/chưa tách
            if (chunks.isEmpty()) {
                chunks.addAll(splitFallbackChunks(normalizedContent, targetPath, 1000));
            }

            // 2. Xóa các chunks cũ của tài liệu này để tránh trùng lặp
            try {
                jdbcTemplate.update("DELETE FROM knowledge_chunks WHERE document_id = ?", docId);
            } catch (Exception ex) {
                log.debug("Bỏ qua DELETE knowledge_chunks: {}", ex.getMessage());
            }

            // 3. Tạo vector embeddings và lưu vào knowledge_chunks
            for (Map<String, Object> chunk : chunks) {
                String text = (String) chunk.get("content");
                if (!StringUtils.hasText(text)) continue;

                String vectorStr = generateEmbeddingVector(text, aiEngineResponded);

                try {
                    if (vectorStr != null) {
                        jdbcTemplate.update("""
                            INSERT INTO knowledge_chunks (repository_id, document_id, source_path, content, commit_hash, embedding, created_at)
                            VALUES (?, ?, ?, ?, ?, ?::vector, CURRENT_TIMESTAMP)
                        """, repoId, docId, targetPath, text, "head", vectorStr);
                    } else {
                        jdbcTemplate.update("""
                            INSERT INTO knowledge_chunks (repository_id, document_id, source_path, content, commit_hash, embedding, created_at)
                            VALUES (?, ?, ?, ?, ?, NULL, CURRENT_TIMESTAMP)
                        """, repoId, docId, targetPath, text, "head");
                    }
                } catch (Exception ex) {
                    try {
                        jdbcTemplate.update("""
                            INSERT INTO knowledge_chunks (repository_id, document_id, source_path, content, commit_hash, created_at)
                            VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
                        """, repoId, docId, targetPath, text, "head");
                    } catch (Exception ignored) {}
                }
            }
            log.info("[RAG-Index] Đã lập chỉ mục {} chunks cho tài liệu ID: {}", chunks.size(), docId);
        } catch (Exception e) {
            log.warn("[RAG-Index] Lỗi trong quá trình lập chỉ mục vector cho docId={}: {}", document.getDocId(), e.getMessage());
        }
    }

    private String normalizeDocumentTextForChunking(String raw) {
        if (!StringUtils.hasText(raw)) return "";
        String text = raw.replace("\r\n", "\n").replace('\r', '\n');
        if (text.matches("(?s).*<(?:p|div|h[1-6]|li|br|tr|td)\\b[^>]*>.*")) {
            text = text
                    .replaceAll("(?i)<br\\s*/?>", "\n")
                    .replaceAll("(?i)</(?:p|div|h[1-6]|li|tr|blockquote)>", "\n\n")
                    .replaceAll("(?i)</t[dh]>", " | ")
                    .replaceAll("<[^>]+>", " ")
                    .replace("&nbsp;", " ")
                    .replace("&amp;", "&")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">");
        }
        return text.replaceAll("\n{3,}", "\n\n").trim();
    }

    private List<Map<String, Object>> splitFallbackChunks(String text, String targetPath, int maxLen) {
        List<Map<String, Object>> result = new ArrayList<>();
        String[] sections = text.split("(?m)(?=^#{1,6}\\s+)|(?m)(?=^(?:\\d+(?:\\.\\d+)*\\.?\\s+\\S|CHƯƠNG\\s+\\d+|PHẦN\\s+\\d+))");
        for (String sec : sections) {
            String trimmed = sec.trim();
            if (!StringUtils.hasText(trimmed)) continue;
            if (trimmed.length() <= maxLen) {
                addChunkItem(result, trimmed, targetPath);
                continue;
            }
            String[] paragraphs = trimmed.split("\\n\\s*\\n+");
            if (paragraphs.length == 1) {
                paragraphs = trimmed.split("\\n");
            }
            StringBuilder current = new StringBuilder();
            for (String para : paragraphs) {
                String p = para.trim();
                if (!StringUtils.hasText(p)) continue;
                if (current.length() > 0 && current.length() + p.length() + 2 > maxLen) {
                    addChunkItem(result, current.toString().trim(), targetPath);
                    current.setLength(0);
                }
                if (p.length() > maxLen) {
                    int idx = 0;
                    while (idx < p.length()) {
                        int end = Math.min(idx + maxLen, p.length());
                        if (end < p.length()) {
                            int space = p.lastIndexOf(' ', end);
                            if (space > idx + maxLen / 2) {
                                end = space;
                            }
                        }
                        addChunkItem(result, p.substring(idx, end).trim(), targetPath);
                        idx = end + (end < p.length() && p.charAt(end) == ' ' ? 1 : 0);
                    }
                } else {
                    if (current.length() > 0) current.append("\n\n");
                    current.append(p);
                }
            }
            if (current.length() > 0) {
                addChunkItem(result, current.toString().trim(), targetPath);
            }
        }
        return result;
    }

    private void addChunkItem(List<Map<String, Object>> list, String content, String targetPath) {
        if (!StringUtils.hasText(content)) return;
        String title = content.lines().findFirst().orElse(targetPath).replaceAll("^#+\\s*", "");
        Map<String, Object> c = new HashMap<>();
        c.put("title", title);
        c.put("content", content);
        c.put("source_path", targetPath);
        list.add(c);
    }

    private RestClient getEffectiveRestClient() {
        if (restClient != null) {
            return restClient;
        }
        return RestClient.builder()
                .baseUrl(aiEngineUrl != null ? aiEngineUrl : "http://localhost:8000")
                .requestFactory(new org.springframework.http.client.SimpleClientHttpRequestFactory())
                .build();
    }

    private String formatVector(List<?> list) {
        if (list == null || list.isEmpty()) return null;
        return "[" + list.stream().map(Object::toString).collect(Collectors.joining(",")) + "]";
    }

    @Override
    public com.example.livingdocs_backend.application.dto.document.KnowledgeChunkPageResponse listKnowledgeChunks(
            Long repoId, Long docId, String keyword, int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(50, Math.max(1, size));

        Long workspaceId = null;
        if (tenantAccessService != null) {
            if (repoId != null) {
                tenantAccessService.requireRepositoryAccess(repoId);
            }
            if (docId != null) {
                tenantAccessService.requireDocumentAccess(docId);
            }
            TenantAccessService.TenantScope scope = tenantAccessService.currentScope();
            if (scope.unassigned()) {
                return new com.example.livingdocs_backend.application.dto.document.KnowledgeChunkPageResponse(
                        Collections.emptyList(), 0L, safePage, safeSize, 0L, 0L, Collections.emptyMap());
            }
            workspaceId = tenantAccessService.resolveReadWorkspaceId(null);
        }

        if (jdbcTemplate == null) {
            return new com.example.livingdocs_backend.application.dto.document.KnowledgeChunkPageResponse(
                    Collections.emptyList(), 0L, safePage, safeSize, 0L, 0L, Collections.emptyMap());
        }

        String kw = StringUtils.hasText(keyword) ? keyword.trim() : null;
        String baseCte = """
                WITH ranked AS (
                    SELECT kc.chunk_id,
                           kc.repository_id,
                           r.repo_name,
                           kc.document_id,
                           COALESCE(d.title, kc.source_path) AS document_title,
                           kc.source_path,
                           kc.content,
                           LENGTH(kc.content) AS char_count,
                           kc.commit_hash,
                           (kc.embedding IS NOT NULL) AS indexed,
                           kc.created_at,
                           ROW_NUMBER() OVER (
                               PARTITION BY kc.repository_id, COALESCE(kc.document_id, -1)
                               ORDER BY kc.chunk_id ASC
                           ) AS chunk_index
                    FROM knowledge_chunks kc
                    JOIN repositories r ON r.repository_id = kc.repository_id
                    LEFT JOIN documents d ON d.doc_id = kc.document_id
                    WHERE (CAST(? AS bigint) IS NULL OR r.workspace_id = CAST(? AS bigint))
                      AND (CAST(? AS bigint) IS NULL OR kc.repository_id = CAST(? AS bigint))
                      AND (CAST(? AS bigint) IS NULL OR kc.document_id = CAST(? AS bigint))
                )
                """;
        String filterClause = """
                WHERE (CAST(? AS text) IS NULL
                       OR content ILIKE ('%' || CAST(? AS text) || '%')
                       OR source_path ILIKE ('%' || CAST(? AS text) || '%')
                       OR COALESCE(document_title, '') ILIKE ('%' || CAST(? AS text) || '%'))
                """;

        try {
            Map<Long, Long> repoChunkCounts = new HashMap<>();
            jdbcTemplate.query(
                    """
                    SELECT kc.repository_id, COUNT(*) AS cnt
                    FROM knowledge_chunks kc
                    JOIN repositories r ON r.repository_id = kc.repository_id
                    WHERE (CAST(? AS bigint) IS NULL OR r.workspace_id = CAST(? AS bigint))
                    GROUP BY kc.repository_id
                    """,
                    rs -> {
                        repoChunkCounts.put(rs.getLong("repository_id"), rs.getLong("cnt"));
                    },
                    workspaceId, workspaceId);

            Map<String, Object> counts = jdbcTemplate.queryForMap(
                    baseCte + "SELECT COUNT(*) AS total_items, COUNT(*) FILTER (WHERE indexed) AS indexed_count FROM ranked " + filterClause,
                    workspaceId, workspaceId, repoId, repoId, docId, docId, kw, kw, kw, kw);
            long totalItems = ((Number) counts.getOrDefault("total_items", 0L)).longValue();
            long indexedCount = ((Number) counts.getOrDefault("indexed_count", 0L)).longValue();
            long totalPages = totalItems == 0 ? 0L : (long) Math.ceil((double) totalItems / safeSize);

            if (totalItems == 0) {
                return new com.example.livingdocs_backend.application.dto.document.KnowledgeChunkPageResponse(
                        Collections.emptyList(), 0L, safePage, safeSize, 0L, 0L, repoChunkCounts);
            }

            List<com.example.livingdocs_backend.application.dto.document.KnowledgeChunkPageResponse.KnowledgeChunkItem> items =
                    jdbcTemplate.query(
                            baseCte + "SELECT chunk_id, repository_id, repo_name, document_id, document_title, source_path, content, char_count, chunk_index, commit_hash, indexed, created_at FROM ranked "
                                    + filterClause + " ORDER BY document_id ASC NULLS LAST, chunk_id ASC LIMIT ? OFFSET ?",
                            (rs, rowNum) -> {
                                Long rawDocId = rs.getObject("document_id") != null ? rs.getLong("document_id") : null;
                                java.time.OffsetDateTime createdAt = null;
                                try {
                                    createdAt = rs.getObject("created_at", java.time.OffsetDateTime.class);
                                } catch (Exception ignored) {}
                                return new com.example.livingdocs_backend.application.dto.document.KnowledgeChunkPageResponse.KnowledgeChunkItem(
                                        rs.getLong("chunk_id"),
                                        rs.getLong("repository_id"),
                                        rs.getString("repo_name"),
                                        rawDocId,
                                        rs.getString("document_title"),
                                        rs.getString("source_path"),
                                        rs.getString("content"),
                                        rs.getInt("char_count"),
                                        rs.getInt("chunk_index"),
                                        rs.getString("commit_hash"),
                                        rs.getBoolean("indexed"),
                                        createdAt
                                );
                            },
                            workspaceId, workspaceId, repoId, repoId, docId, docId,
                            kw, kw, kw, kw,
                            safeSize, safePage * safeSize);

            return new com.example.livingdocs_backend.application.dto.document.KnowledgeChunkPageResponse(
                    items, totalItems, safePage, safeSize, totalPages, indexedCount, repoChunkCounts);
        } catch (Exception ex) {
            log.warn("[KnowledgeChunks] Không thể truy vấn danh sách chunks: {}", ex.getMessage());
            return new com.example.livingdocs_backend.application.dto.document.KnowledgeChunkPageResponse(
                    Collections.emptyList(), 0L, safePage, safeSize, 0L, 0L, Collections.emptyMap());
        }
    }

    @Override
    public com.example.livingdocs_backend.application.dto.document.KnowledgeChunkPageResponse.KnowledgeChunkItem createKnowledgeChunk(
            Long repoId, Long docId, String sourcePath, String content) {
        if (!StringUtils.hasText(content)) {
            throw new IllegalArgumentException("Nội dung chunk không được để trống.");
        }
        String cleanContent = content.trim();
        Long effectiveRepoId = repoId;

        if (docId != null) {
            if (tenantAccessService != null) {
                tenantAccessService.requireDocumentAccess(docId);
            }
            if (effectiveRepoId == null && jdbcTemplate != null) {
                effectiveRepoId = jdbcTemplate.queryForObject(
                        "SELECT repo_id FROM documents WHERE doc_id = ?", Long.class, docId);
            }
        }
        if (effectiveRepoId == null) {
            throw new IllegalArgumentException("Vui lòng chọn kho lưu trữ cho chunk.");
        }
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(effectiveRepoId);
        }

        String cleanSource = StringUtils.hasText(sourcePath) ? sourcePath.trim() : "manual-note";
        if (!StringUtils.hasText(sourcePath) && docId != null && jdbcTemplate != null) {
            try {
                String docPath = jdbcTemplate.queryForObject(
                        "SELECT COALESCE(NULLIF(target_path, ''), title) FROM documents WHERE doc_id = ?",
                        String.class, docId);
                if (StringUtils.hasText(docPath)) {
                    cleanSource = docPath;
                }
            } catch (Exception ignored) {}
        }

        String vectorStr = generateEmbeddingVector(cleanContent);

        Long newChunkId;
        if (vectorStr != null) {
            newChunkId = jdbcTemplate.queryForObject("""
                INSERT INTO knowledge_chunks (repository_id, document_id, source_path, content, commit_hash, embedding, created_at)
                VALUES (?, ?, ?, ?, 'manual', ?::vector, CURRENT_TIMESTAMP)
                RETURNING chunk_id
                """, Long.class, effectiveRepoId, docId, cleanSource, cleanContent, vectorStr);
        } else {
            newChunkId = jdbcTemplate.queryForObject("""
                INSERT INTO knowledge_chunks (repository_id, document_id, source_path, content, commit_hash, embedding, created_at)
                VALUES (?, ?, ?, ?, 'manual', NULL, CURRENT_TIMESTAMP)
                RETURNING chunk_id
                """, Long.class, effectiveRepoId, docId, cleanSource, cleanContent);
        }

        return new com.example.livingdocs_backend.application.dto.document.KnowledgeChunkPageResponse.KnowledgeChunkItem(
                newChunkId,
                effectiveRepoId,
                null,
                docId,
                null,
                cleanSource,
                cleanContent,
                cleanContent.length(),
                1,
                "manual",
                vectorStr != null,
                java.time.OffsetDateTime.now()
        );
    }

    @Override
    public com.example.livingdocs_backend.application.dto.document.KnowledgeChunkPageResponse.KnowledgeChunkItem updateKnowledgeChunk(
            Long chunkId, String sourcePath, String content) {
        if (chunkId == null) {
            throw new IllegalArgumentException("Thiếu chunkId.");
        }
        if (!StringUtils.hasText(content)) {
            throw new IllegalArgumentException("Nội dung chunk không được để trống.");
        }
        if (jdbcTemplate == null) {
            throw new IllegalStateException("JdbcTemplate không khả dụng.");
        }
        Map<String, Object> existing;
        try {
            existing = jdbcTemplate.queryForMap(
                    "SELECT chunk_id, repository_id, document_id, source_path, commit_hash FROM knowledge_chunks WHERE chunk_id = ?",
                    chunkId);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Không tìm thấy chunk #" + chunkId);
        }

        Long repoId = ((Number) existing.get("repository_id")).longValue();
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(repoId);
        }
        Long docId = existing.get("document_id") instanceof Number n ? n.longValue() : null;
        String cleanContent = content.trim();
        String cleanSource = StringUtils.hasText(sourcePath)
                ? sourcePath.trim()
                : String.valueOf(existing.getOrDefault("source_path", "manual-note"));
        String commitHash = existing.get("commit_hash") != null ? String.valueOf(existing.get("commit_hash")) : "manual";

        String vectorStr = generateEmbeddingVector(cleanContent);
        if (vectorStr != null) {
            jdbcTemplate.update(
                    "UPDATE knowledge_chunks SET source_path = ?, content = ?, embedding = ?::vector WHERE chunk_id = ?",
                    cleanSource, cleanContent, vectorStr, chunkId);
        } else {
            jdbcTemplate.update(
                    "UPDATE knowledge_chunks SET source_path = ?, content = ?, embedding = NULL WHERE chunk_id = ?",
                    cleanSource, cleanContent, chunkId);
        }

        return new com.example.livingdocs_backend.application.dto.document.KnowledgeChunkPageResponse.KnowledgeChunkItem(
                chunkId,
                repoId,
                null,
                docId,
                null,
                cleanSource,
                cleanContent,
                cleanContent.length(),
                1,
                commitHash,
                vectorStr != null,
                java.time.OffsetDateTime.now()
        );
    }

    @Override
    public void deleteKnowledgeChunk(Long chunkId) {
        if (chunkId == null || jdbcTemplate == null) {
            return;
        }
        Long repoId;
        try {
            repoId = jdbcTemplate.queryForObject(
                    "SELECT repository_id FROM knowledge_chunks WHERE chunk_id = ?", Long.class, chunkId);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Không tìm thấy chunk #" + chunkId);
        }
        if (tenantAccessService != null && repoId != null) {
            tenantAccessService.requireRepositoryAccess(repoId);
        }
        jdbcTemplate.update("DELETE FROM knowledge_chunks WHERE chunk_id = ?", chunkId);
    }

    private String generateEmbeddingVector(String text) {
        return generateEmbeddingVector(text, true);
    }

    @SuppressWarnings("unchecked")
    private String generateEmbeddingVector(String text, boolean tryAiEngine) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        if (tryAiEngine) {
            try {
                Map<String, Object> embReq = new HashMap<>();
                embReq.put("text", text);
                if (aiRuntimeConfigService != null) {
                    aiRuntimeConfigService.applyRuntimeSettings(embReq);
                }
                Map<String, Object> embResp = getEffectiveRestClient().post()
                        .uri("/v1/embeddings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(embReq)
                        .retrieve()
                        .body(Map.class);
                if (embResp != null && embResp.get("embedding") instanceof List<?> vList) {
                    return formatVector(vList);
                }
            } catch (Exception ex) {
                log.debug("[RAG-Embedding] AI Engine /v1/embeddings không khả dụng, thử Gemini trực tiếp: {}", ex.getMessage());
            }
        }
        if (geminiDirectClient != null) {
            Long wsId = tenantAccessService != null ? tenantAccessService.resolveReadWorkspaceId(null) : null;
            return geminiDirectClient.embedText(text, wsId)
                    .map(this::formatVector)
                    .orElse(null);
        }
        return null;
    }
}
