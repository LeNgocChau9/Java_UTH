package com.example.livingdocs_backend.application.service;

import com.example.livingdocs_backend.application.dto.DriftAlertActionRequest;
import com.example.livingdocs_backend.application.dto.DriftAlertNotificationDto;
import com.example.livingdocs_backend.application.dto.DriftAlertResponse;
import com.example.livingdocs_backend.application.dto.DriftAlertSummaryResponse;
import com.example.livingdocs_backend.application.port.AuditServicePort;
import com.example.livingdocs_backend.domain.model.AuditAction;
import com.example.livingdocs_backend.infrastructure.persistence.entity.CodeEntityJpaEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.DocCodeLinkEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.DocumentChangeAlertEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.DocumentEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.DocumentVersionEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.DriftAlertEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.PullRequestEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.RepositoryEntity;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataCodeEntityRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocCodeLinkRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocumentChangeAlertRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocumentRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocumentVersionRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataPullRequestRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataRepositoryRepository;
import com.example.livingdocs_backend.infrastructure.security.TenantAccessService;
import com.example.livingdocs_backend.infrastructure.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class DriftAlertService {

    static final Set<String> HANDLER_ROLES = Set.of("MANAGER", "TECH_LEAD", "ADMIN", "DEVELOPER", "STAFF");
    static final Set<String> SEVERITIES = Set.of("LOW", "MEDIUM", "HIGH", "CRITICAL");
    private static final String OPEN = "OPEN";
    private static final String PENDING = "PENDING";

    private final SpringDataDocumentChangeAlertRepository alertRepository;
    private final SpringDataDocumentRepository documentRepository;
    private final AuditServicePort auditServicePort;

    private static final Pattern FILE_PATH_PATTERN = Pattern.compile("(?:tại\\s+['`]([^'`]+)['`]|tại file\\s+['`]([^'`]+)['`]|File:\\s*([^\\s\\n]+)|\\(([^()]*\\.[a-zA-Z0-9]{1,8})\\))");
    private static final Pattern METHOD_NAME_PATTERN = Pattern.compile("(?:hàm\\s+['`]([^'`]+)['`]|Thực thể mã nguồn\\s+['`]([^'`]+)['`]|thực thể\\s+['`]([^'`]+)['`]|Phương thức:\\s*([^\\s\\n]+))");
    private static final int MAX_DOC_CONTENT_CHARS = 6000;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.persistence.repository.JpaDriftAlertRepository jpaDriftAlertRepository;

    @Autowired(required = false)
    private TenantAccessService tenantAccessService;

    @Autowired(required = false)
    private SpringDataRepositoryRepository repositoryRepository;

    @Autowired(required = false)
    private SpringDataPullRequestRepository pullRequestRepository;

    @Autowired(required = false)
    private SpringDataDocCodeLinkRepository docCodeLinkRepository;

    @Autowired(required = false)
    private SpringDataDocumentVersionRepository documentVersionRepository;

    @Autowired(required = false)
    private SpringDataCodeEntityRepository codeEntityRepository;

    @Autowired(required = false)
    private com.example.livingdocs_backend.application.port.GitHubClientPort gitHubClient;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataGitHubConnectionRepository connectionRepository;

    @Autowired(required = false)
    private com.example.livingdocs_backend.application.port.AutoDraftServicePort autoDraftServicePort;

    @Transactional(readOnly = true)
    public List<DocumentChangeAlertEntity> findAll(Long repositoryId, String status) {
        TenantAccessService.TenantScope scope = currentScope();
        if (scope.unassigned()) {
            return Collections.emptyList();
        }
        if (repositoryId != null) {
            if (tenantAccessService != null) {
                tenantAccessService.requireRepositoryAccess(repositoryId);
            }
            if (status != null && !status.isBlank()) {
                return alertRepository.findByRepositoryIdAndStatus(repositoryId, status.toUpperCase());
            }
            return alertRepository.findByRepositoryId(repositoryId);
        }
        if (scope.hasTenantFilter()) {
            if (status != null && !status.isBlank()) {
                return alertRepository.findByWorkspaceIdAndStatusIgnoreCase(scope.workspaceId(), status.trim());
            }
            return alertRepository.findByWorkspaceId(scope.workspaceId());
        }
        if (status != null && !status.isBlank()) {
            return alertRepository.findByStatusIgnoreCase(status.trim());
        }
        return alertRepository.findAll();
    }

    /**
     * Trả về danh sách cảnh báo trôi dạt kèm dữ liệu thật từ documents, document_versions,
     * repositories, pull_requests, doc_code_links, code_entities và drift_alerts để UI không phải hardcode dữ liệu giả.
     * Không bọc 1 @Transactional duy nhất để mỗi truy vấn bổ sung chạy độc lập (lỗi schema ở bảng phụ không làm hỏng giao dịch PostgreSQL).
     */
    public List<Map<String, Object>> findAllEnriched(Long repositoryId, String status) {
        List<DocumentChangeAlertEntity> rawAlerts = findAll(repositoryId, status);
        if (rawAlerts == null || rawAlerts.isEmpty()) {
            return Collections.emptyList();
        }

        List<DocumentChangeAlertEntity> sorted = rawAlerts.stream()
                .sorted((a, b) -> {
                    Instant t1 = a.getCreatedAt() != null ? a.getCreatedAt() : Instant.EPOCH;
                    Instant t2 = b.getCreatedAt() != null ? b.getCreatedAt() : Instant.EPOCH;
                    int cmp = t2.compareTo(t1);
                    if (cmp != 0) return cmp;
                    Long id1 = a.getAlertId() != null ? a.getAlertId() : 0L;
                    Long id2 = b.getAlertId() != null ? b.getAlertId() : 0L;
                    return id2.compareTo(id1);
                })
                .toList();

        Set<Long> docIds = new HashSet<>();
        Set<Long> repoIds = new HashSet<>();
        Set<Long> prIds = new HashSet<>();
        Set<Long> draftVersionIds = new HashSet<>();
        for (DocumentChangeAlertEntity a : sorted) {
            if (a.getDocumentId() != null) docIds.add(a.getDocumentId());
            if (a.getRepositoryId() != null) repoIds.add(a.getRepositoryId());
            if (a.getSourcePrId() != null) prIds.add(a.getSourcePrId());
            if (a.getDraftVersionId() != null) draftVersionIds.add(a.getDraftVersionId());
        }

        Map<Long, DocumentEntity> docById = new HashMap<>();
        if (documentRepository != null && !docIds.isEmpty()) {
            try {
                documentRepository.findAllById(docIds).forEach(d -> docById.put(d.getDocId(), d));
            } catch (Exception ex) {
                log.warn("[DriftAlertService] Bỏ qua enrich documents: {}", ex.getMessage());
            }
        }

        Map<Long, RepositoryEntity> repoById = new HashMap<>();
        if (repositoryRepository != null && !repoIds.isEmpty()) {
            try {
                repositoryRepository.findAllById(repoIds).forEach(r -> repoById.put(r.getRepositoryId(), r));
            } catch (Exception ex) {
                log.warn("[DriftAlertService] Bỏ qua enrich repositories: {}", ex.getMessage());
            }
        }

        Map<Long, PullRequestEntity> prById = new HashMap<>();
        if (pullRequestRepository != null && !prIds.isEmpty()) {
            try {
                pullRequestRepository.findAllById(prIds).forEach(p -> prById.put(p.getPrId(), p));
            } catch (Exception ex) {
                log.warn("[DriftAlertService] Bỏ qua enrich pull_requests: {}", ex.getMessage());
            }
        }

        Map<Long, List<DocumentVersionEntity>> versionsByDocId = new HashMap<>();
        Map<Long, DocumentVersionEntity> draftVersionById = new HashMap<>();
        if (documentVersionRepository != null) {
            try {
                for (Long docId : docIds) {
                    List<DocumentVersionEntity> vers = documentVersionRepository.findByDocIdOrderByVersionNumDesc(docId);
                    if (vers != null && !vers.isEmpty()) {
                        versionsByDocId.put(docId, vers);
                    }
                }
                if (!draftVersionIds.isEmpty()) {
                    documentVersionRepository.findAllById(draftVersionIds)
                            .forEach(v -> draftVersionById.put(v.getVersionId(), v));
                }
            } catch (Exception ex) {
                log.warn("[DriftAlertService] Bỏ qua enrich document_versions: {}", ex.getMessage());
            }
        }

        Map<Long, List<DocCodeLinkEntity>> linksByDocId = new HashMap<>();
        Set<Long> linkedEntityIds = new HashSet<>();
        if (docCodeLinkRepository != null) {
            try {
                for (Long docId : docIds) {
                    List<DocCodeLinkEntity> links = docCodeLinkRepository.findByDocumentId(docId);
                    if (links != null && !links.isEmpty()) {
                        linksByDocId.put(docId, links);
                        for (DocCodeLinkEntity l : links) {
                            if (l.getEntityId() != null) linkedEntityIds.add(l.getEntityId());
                        }
                    }
                }
            } catch (Exception ex) {
                log.warn("[DriftAlertService] Bỏ qua enrich doc_code_links: {}", ex.getMessage());
            }
        }

        Map<Long, CodeEntityJpaEntity> entityById = new HashMap<>();
        if (codeEntityRepository != null && !linkedEntityIds.isEmpty()) {
            try {
                codeEntityRepository.findAllById(linkedEntityIds).forEach(e -> entityById.put(e.getEntityId(), e));
            } catch (Exception ex) {
                log.warn("[DriftAlertService] Bỏ qua enrich code_entities: {}", ex.getMessage());
            }
        }

        Map<Long, List<DriftAlertEntity>> ciAlertsByRepoId = new HashMap<>();
        if (jpaDriftAlertRepository != null) {
            try {
                for (Long rId : repoIds) {
                    List<DriftAlertEntity> list = jpaDriftAlertRepository.findByRepoId(rId);
                    if (list != null && !list.isEmpty()) {
                        ciAlertsByRepoId.put(rId, list);
                    }
                }
            } catch (Exception ex) {
                log.warn("[DriftAlertService] Bỏ qua enrich drift_alerts: {}", ex.getMessage());
            }
        }

        return sorted.stream().map(a -> {
            DocumentEntity doc = a.getDocumentId() != null ? docById.get(a.getDocumentId()) : null;
            RepositoryEntity repo = a.getRepositoryId() != null ? repoById.get(a.getRepositoryId()) : null;
            PullRequestEntity pr = a.getSourcePrId() != null ? prById.get(a.getSourcePrId()) : null;
            List<DocCodeLinkEntity> docLinks = a.getDocumentId() != null
                    ? linksByDocId.getOrDefault(a.getDocumentId(), Collections.emptyList())
                    : Collections.emptyList();

            DriftAlertEntity matchedCi = findMatchingCiAlert(a, ciAlertsByRepoId.get(a.getRepositoryId()), pr);
            String parsedFile = extractFirstGroup(FILE_PATH_PATTERN, a.getDetails());
            String parsedMethod = extractFirstGroup(METHOD_NAME_PATTERN, a.getDetails());

            String filePath = firstRealText(
                    matchedCi != null && !"src/main/java".equals(matchedCi.getFilePath()) ? matchedCi.getFilePath() : null,
                    parsedFile,
                    docLinks.stream().map(DocCodeLinkEntity::getFilePath).filter(s -> s != null && !s.isBlank()).findFirst().orElse(null),
                    doc != null ? doc.getTargetPath() : null
            );

            String methodName = firstRealText(
                    matchedCi != null ? matchedCi.getMethodName() : null,
                    parsedMethod,
                    docLinks.stream()
                            .map(l -> l.getMethodName() != null && !l.getMethodName().isBlank() ? l.getMethodName() : l.getClassName())
                            .filter(s -> s != null && !s.isBlank())
                            .findFirst()
                            .orElse(null)
            );

            String diffSnippet = null;
            if (matchedCi != null && matchedCi.getDiffSnippet() != null && !matchedCi.getDiffSnippet().isBlank()
                    && !matchedCi.getDiffSnippet().equals(a.getDetails())) {
                diffSnippet = matchedCi.getDiffSnippet();
            }
            if (diffSnippet == null && a.getSourceCommit() != null && !a.getSourceCommit().isBlank()
                    && repo != null && gitHubClient != null) {
                diffSnippet = fetchCommitPatchPreview(repo, a.getSourceCommit());
                if (diffSnippet != null && (filePath == null || filePath.isBlank() || (doc != null && filePath.equals(doc.getTargetPath())))) {
                    String firstChanged = extractFirstGroup(FILE_PATH_PATTERN, diffSnippet);
                    if (firstChanged != null) {
                        filePath = firstChanged;
                    }
                }
            }
            if (diffSnippet == null) {
                StringBuilder sigBuilder = new StringBuilder();
                for (DocCodeLinkEntity link : docLinks) {
                    if (link.getEntityId() != null) {
                        CodeEntityJpaEntity ce = entityById.get(link.getEntityId());
                        if (ce != null && ce.getSignature() != null && !ce.getSignature().isBlank()) {
                            if (!sigBuilder.isEmpty()) sigBuilder.append("\n");
                            sigBuilder.append("// ").append(ce.getFilePath() != null ? ce.getFilePath() : "")
                                    .append(ce.getStartLine() != null ? ":" + ce.getStartLine() : "")
                                    .append("\n+ ").append(ce.getSignature());
                        }
                    }
                }
                if (!sigBuilder.isEmpty()) {
                    diffSnippet = sigBuilder.toString();
                }
            }

            String aiExplanation = extractAiExplanation(a.getDetails());

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("alertId", a.getAlertId());
            row.put("documentId", a.getDocumentId());
            row.put("repositoryId", a.getRepositoryId());
            row.put("classification", a.getClassification());
            row.put("severity", a.getSeverity());
            row.put("status", a.getStatus());
            row.put("sourceCommit", a.getSourceCommit());
            row.put("sourcePrId", a.getSourcePrId());
            row.put("details", a.getDetails());
            row.put("draftVersionId", a.getDraftVersionId());
            row.put("createdAt", a.getCreatedAt());
            row.put("resolvedAt", a.getResolvedAt());

            row.put("documentTitle", doc != null ? doc.getTitle() : null);
            row.put("documentPath", doc != null ? doc.getTargetPath() : null);
            row.put("documentSourceType", doc != null ? doc.getSourceType() : null);
            row.put("documentSourceUrl", doc != null ? doc.getSourceUrl() : null);
            row.put("repoFullName", repo != null ? repo.getRepoFullName() : null);
            row.put("filePath", filePath);
            row.put("methodName", methodName);
            row.put("diffSnippet", diffSnippet);
            row.put("aiExplanation", aiExplanation);
            DocumentVersionEntity draftVer = a.getDraftVersionId() != null
                    ? draftVersionById.get(a.getDraftVersionId())
                    : null;
            String baseDocContent = resolveBaseContentForAlert(
                    doc,
                    a.getDocumentId() != null ? versionsByDocId.get(a.getDocumentId()) : null,
                    draftVer);
            String draftDocContent = draftVer != null
                    ? truncate(draftVer.getContent(), MAX_DOC_CONTENT_CHARS)
                    : null;
            row.put("currentDocContent", baseDocContent);
            row.put("draftDocContent", draftDocContent);

            if (pr != null) {
                row.put("prNumber", pr.getPrNumber());
                row.put("prTitle", pr.getTitle());
                row.put("prBranch", pr.getHeadBranch());
                row.put("prAuthor", pr.getAuthorUsername());
            } else if (matchedCi != null && matchedCi.getPrNumber() != null) {
                row.put("prNumber", matchedCi.getPrNumber());
            }

            return row;
        }).toList();
    }

    private static String resolveBaseContentForAlert(
            DocumentEntity doc,
            List<DocumentVersionEntity> versionsDesc,
            DocumentVersionEntity draftVer) {
        if (versionsDesc == null || versionsDesc.isEmpty()) {
            return null;
        }
        Integer draftVerNum = draftVer != null ? draftVer.getVersionNum() : null;
        if (draftVerNum != null) {
            // Ưu tiên bản gốc trước bản nháp AI (tránh lấy nhầm chính bản nháp AI hoặc bản AI trước đó làm bản cũ)
            for (DocumentVersionEntity v : versionsDesc) {
                if (v.getVersionNum() != null && v.getVersionNum() < draftVerNum
                        && !"AUTO_DRIFT_AI_REWRITE".equalsIgnoreCase(v.getTriggerType())) {
                    return truncate(v.getContent(), MAX_DOC_CONTENT_CHARS);
                }
            }
            for (DocumentVersionEntity v : versionsDesc) {
                if (v.getVersionNum() != null && v.getVersionNum() < draftVerNum) {
                    return truncate(v.getContent(), MAX_DOC_CONTENT_CHARS);
                }
            }
        }
        Integer activeVerNum = doc != null ? doc.getCurrentVersion() : null;
        if (activeVerNum != null) {
            for (DocumentVersionEntity v : versionsDesc) {
                if (activeVerNum.equals(v.getVersionNum())
                        && !"AUTO_DRIFT_AI_REWRITE".equalsIgnoreCase(v.getTriggerType())) {
                    return truncate(v.getContent(), MAX_DOC_CONTENT_CHARS);
                }
            }
        }
        for (DocumentVersionEntity v : versionsDesc) {
            if (!"AUTO_DRIFT_AI_REWRITE".equalsIgnoreCase(v.getTriggerType())) {
                return truncate(v.getContent(), MAX_DOC_CONTENT_CHARS);
            }
        }
        return truncate(versionsDesc.get(0).getContent(), MAX_DOC_CONTENT_CHARS);
    }

    private static DriftAlertEntity findMatchingCiAlert(
            DocumentChangeAlertEntity alert,
            List<DriftAlertEntity> candidates,
            PullRequestEntity pr) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        Integer targetPr = pr != null ? pr.getPrNumber() : (alert.getSourcePrId() != null ? alert.getSourcePrId().intValue() : null);
        // Ưu tiên khớp chính xác theo draftVersionId nếu có
        if (alert.getDraftVersionId() != null) {
            for (DriftAlertEntity da : candidates) {
                if (alert.getDraftVersionId().equals(da.getDraftVersionId())) {
                    return da;
                }
            }
        }
        DriftAlertEntity fallbackMatch = null;
        for (DriftAlertEntity da : candidates) {
            boolean sameDoc = alert.getDocumentId() != null && Objects.equals(alert.getDocumentId(), da.getDocumentId());
            boolean samePr = targetPr != null && Objects.equals(targetPr, da.getPrNumber());
            if (sameDoc && (targetPr == null || samePr)) {
                fallbackMatch = da;
            }
        }
        return fallbackMatch;
    }

    private String fetchCommitPatchPreview(RepositoryEntity repo, String commitSha) {
        try {
            String[] parts = repo.getRepoFullName() != null ? repo.getRepoFullName().split("/", 2) : new String[0];
            if (parts.length != 2) return null;
            String token = null;
            if (connectionRepository != null && repo.getConnectionId() != null) {
                token = connectionRepository.findById(repo.getConnectionId())
                        .map(c -> c.getAccessTokenEncrypted())
                        .orElse(null);
            }
            if (token == null || token.isBlank()) return null;
            var files = gitHubClient.getCommitFiles(token, parts[0].trim(), parts[1].trim(), commitSha);
            if (files == null || files.isEmpty()) return null;
            StringBuilder sb = new StringBuilder();
            for (var f : files) {
                if (!sb.isEmpty()) sb.append("\n");
                sb.append("// File: ").append(f.filename()).append(" (").append(f.status()).append(")\n");
                if (f.patch() != null && !f.patch().isBlank()) {
                    sb.append(f.patch());
                }
                if (sb.length() > 6000) break;
            }
            return sb.isEmpty() ? null : sb.toString();
        } catch (Exception ex) {
            log.debug("[DriftAlertService] Không lấy được commit patch {}: {}", commitSha, ex.getMessage());
            return null;
        }
    }

    private static String extractFirstGroup(Pattern pattern, String text) {
        if (text == null || text.isBlank()) return null;
        Matcher m = pattern.matcher(text);
        if (m.find()) {
            for (int i = 1; i <= m.groupCount(); i++) {
                String g = m.group(i);
                if (g != null && !g.isBlank()) return g.trim();
            }
        }
        return null;
    }

    private static String extractAiExplanation(String details) {
        if (details == null || details.isBlank()) return null;
        for (String marker : List.of("| AI Giải thích:", "| AI Phân tích:")) {
            int idx = details.indexOf(marker);
            if (idx >= 0) {
                String part = details.substring(idx + marker.length()).trim();
                if (!part.isBlank()) return part;
            }
        }
        return null;
    }

    private static String firstRealText(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v.trim();
        }
        return null;
    }

    private static String truncate(String text, int maxLen) {
        if (text == null || text.length() <= maxLen) return text;
        return text.substring(0, maxLen) + "\n... (đã rút gọn)";
    }

    @Transactional(readOnly = true)
    public DriftAlertSummaryResponse getNotificationSummary(Long repositoryId) {
        TenantAccessService.TenantScope scope = currentScope();
        if (scope.unassigned()) {
            return DriftAlertSummaryResponse.builder()
                    .pendingCount(0L)
                    .recentAlerts(Collections.emptyList())
                    .build();
        }
        List<String> pendingStatuses = List.of(PENDING, OPEN);
        long count;
        List<DocumentChangeAlertEntity> alertEntities;

        if (repositoryId != null) {
            if (tenantAccessService != null) {
                tenantAccessService.requireRepositoryAccess(repositoryId);
            }
            List<DocumentChangeAlertEntity> list = alertRepository.findByRepositoryId(repositoryId).stream()
                    .filter(a -> a.getStatus() != null && pendingStatuses.contains(a.getStatus().toUpperCase(Locale.ROOT)))
                    .sorted((a, b) -> {
                        Instant t1 = a.getCreatedAt() != null ? a.getCreatedAt() : Instant.EPOCH;
                        Instant t2 = b.getCreatedAt() != null ? b.getCreatedAt() : Instant.EPOCH;
                        return t2.compareTo(t1);
                    })
                    .toList();
            count = list.size();
            alertEntities = list.stream().limit(10).toList();
        } else if (scope.hasTenantFilter()) {
            count = alertRepository.countByWorkspaceIdAndStatusInIgnoreCase(scope.workspaceId(), pendingStatuses);
            alertEntities = alertRepository.findTop10ByWorkspaceIdAndStatusInIgnoreCaseOrderByCreatedAtDesc(
                    scope.workspaceId(), pendingStatuses);
        } else {
            count = alertRepository.countByStatusInIgnoreCase(pendingStatuses);
            alertEntities = alertRepository.findTop10ByStatusInIgnoreCaseOrderByCreatedAtDesc(pendingStatuses);
        }

        List<DriftAlertNotificationDto> recent = alertEntities.stream().map(a -> {
            String docTitle = null;
            if (a.getDocumentId() != null && documentRepository != null) {
                docTitle = documentRepository.findById(a.getDocumentId())
                        .map(DocumentEntity::getTitle)
                        .orElse(null);
            }
            String commitShort = a.getSourceCommit() != null && a.getSourceCommit().length() > 7
                    ? a.getSourceCommit().substring(0, 7)
                    : a.getSourceCommit();
            String details = a.getDetails();
            if (details == null || details.isBlank()) {
                if (a.getSourcePrId() != null) {
                    details = "Phát hiện sai lệch tại Pull Request #" + a.getSourcePrId();
                } else if (commitShort != null) {
                    details = "Phát hiện sai lệch tại commit " + commitShort;
                } else {
                    details = "Phát hiện trôi dạt mã nguồn so với tài liệu hiện tại";
                }
            }

            String suggestionUrl = "/canh-bao-sai-lech?alertId=" + a.getAlertId();
            if (a.getDocumentId() != null) {
                suggestionUrl = "/canh-bao-sai-lech?alertId=" + a.getAlertId() + "&docId=" + a.getDocumentId();
            }

            return DriftAlertNotificationDto.builder()
                    .alertId(a.getAlertId())
                    .repositoryId(a.getRepositoryId())
                    .documentId(a.getDocumentId())
                    .documentTitle(docTitle)
                    .severity(a.getSeverity() != null ? a.getSeverity().toUpperCase(Locale.ROOT) : "MEDIUM")
                    .classification(a.getClassification() != null ? a.getClassification() : "SEMANTIC")
                    .status(a.getStatus() != null ? a.getStatus().toUpperCase(Locale.ROOT) : PENDING)
                    .sourceCommit(commitShort)
                    .sourcePrId(a.getSourcePrId())
                    .details(details)
                    .createdAt(a.getCreatedAt())
                    .suggestionUrl(suggestionUrl)
                    .build();
        }).toList();

        return DriftAlertSummaryResponse.builder()
                .pendingCount(count)
                .recentAlerts(recent)
                .build();
    }

    public Map<String, Object> batchApprove(Long repositoryId, List<Long> alertIds, UserPrincipal actor) {
        requireHandler(actor);
        boolean canDirectAccept = actor.getRoles() != null && actor.getRoles().stream()
                .map(DriftAlertService::roleName)
                .anyMatch(r -> Set.of("STAFF", "MANAGER", "TECH_LEAD", "ADMIN").contains(r));

        List<DocumentChangeAlertEntity> candidates = findAll(repositoryId, null).stream()
                .filter(a -> OPEN.equalsIgnoreCase(a.getStatus()) || PENDING.equalsIgnoreCase(a.getStatus()))
                .filter(a -> alertIds == null || alertIds.isEmpty() || alertIds.contains(a.getAlertId()))
                .sorted((a, b) -> {
                    Instant t1 = a.getCreatedAt() != null ? a.getCreatedAt() : Instant.EPOCH;
                    Instant t2 = b.getCreatedAt() != null ? b.getCreatedAt() : Instant.EPOCH;
                    return t1.compareTo(t2);
                })
                .toList();

        int processedCount = 0;
        int externalSyncedCount = 0;
        int missingConfigCount = 0;
        int failedCount = 0;
        List<Map<String, Object>> results = new java.util.ArrayList<>();

        for (DocumentChangeAlertEntity alert : candidates) {
            Long aid = alert.getAlertId();
            Map<String, Object> itemResult = new LinkedHashMap<>();
            itemResult.put("alertId", aid);
            itemResult.put("documentId", alert.getDocumentId());
            try {
                if (alert.getDraftVersionId() == null && autoDraftServicePort != null) {
                    var draft = autoDraftServicePort.generateDraftFromAlert(aid, actor);
                    itemResult.put("versionId", draft.getVersionId());
                } else {
                    itemResult.put("versionId", alert.getDraftVersionId());
                }

                if (canDirectAccept && autoDraftServicePort != null) {
                    var accepted = autoDraftServicePort.acceptDraft(aid, actor);
                    itemResult.put("status", "RESOLVED");
                    itemResult.put("externalSynced", Boolean.TRUE.equals(accepted.getExternalSynced()));
                    itemResult.put("externalSyncStatus", accepted.getExternalSyncStatus());
                    itemResult.put("externalSyncMessage", accepted.getExternalSyncMessage());
                    if (Boolean.TRUE.equals(accepted.getExternalSynced())) {
                        externalSyncedCount++;
                    } else if (ExternalDocWriteBackService.STATUS_MISSING_WRITE_CONFIG.equals(accepted.getExternalSyncStatus())) {
                        missingConfigCount++;
                    }
                } else {
                    DriftAlertActionRequest resolveReq = new DriftAlertActionRequest();
                    resolveReq.setAction("RESOLVE");
                    resolveReq.setComment("Đã tạo bản nháp hàng loạt và đẩy vào Hàng đợi duyệt");
                    handle(aid, resolveReq, actor);
                    itemResult.put("status", "RESOLVED");
                    itemResult.put("externalSynced", false);
                    itemResult.put("externalSyncStatus", "QUEUED_FOR_REVIEW");
                    itemResult.put("externalSyncMessage", "Đã tạo bản nháp và chuyển sang Hàng đợi duyệt.");
                }
                processedCount++;
            } catch (Exception ex) {
                failedCount++;
                itemResult.put("status", "FAILED");
                itemResult.put("error", ex.getMessage());
                log.warn("[DriftAlertService] Lỗi duyệt hàng loạt alert #{}: {}", aid, ex.getMessage());
            }
            results.add(itemResult);
        }

        String summaryMsg;
        if (candidates.isEmpty()) {
            summaryMsg = "Không có cảnh báo đang chờ xử lý nào.";
        } else if (!canDirectAccept) {
            summaryMsg = String.format("Đã tạo bản nháp cho %d cảnh báo và đẩy vào Hàng đợi duyệt theo phân quyền.", processedCount);
        } else {
            summaryMsg = String.format(
                    "Đã duyệt xong %d/%d cảnh báo (%d tài liệu đồng bộ ra ngoài thành công%s).",
                    processedCount,
                    candidates.size(),
                    externalSyncedCount,
                    missingConfigCount > 0 ? ", " + missingConfigCount + " chưa cấu hình quyền ghi ngoài" : ""
            );
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("total", candidates.size());
        response.put("processedCount", processedCount);
        response.put("externalSyncedCount", externalSyncedCount);
        response.put("missingConfigCount", missingConfigCount);
        response.put("failedCount", failedCount);
        response.put("directAccepted", canDirectAccept);
        response.put("message", summaryMsg);
        response.put("results", results);
        return response;
    }

    @Transactional
    public DriftAlertResponse handle(Long alertId, DriftAlertActionRequest request, UserPrincipal actor) {
        requireHandler(actor);
        if (tenantAccessService != null) {
            tenantAccessService.requireAlertAccess(alertId);
        }
        DocumentChangeAlertEntity alert = alertRepository.findById(alertId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy cảnh báo drift " + alertId));
        if (!OPEN.equalsIgnoreCase(alert.getStatus()) && !PENDING.equalsIgnoreCase(alert.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Cảnh báo đang ở trạng thái " + alert.getStatus() + " và không thể xử lý thêm");
        }

        String action = normalize(request.getAction());
        String previousSeverity = alert.getSeverity();
        AuditAction auditAction = switch (action) {
            case "IGNORE", "DISMISS" -> close(alert, "IGNORED", AuditAction.DRIFT_ALERT_IGNORED);
            case "RESOLVE" -> close(alert, "RESOLVED", AuditAction.DRIFT_ALERT_RESOLVED);
            case "ACCEPT" -> close(alert, "ACCEPTED", AuditAction.DRIFT_ALERT_ACCEPTED);
            case "CHANGE_SEVERITY" -> changeSeverity(alert, request.getSeverity());
            default -> throw new IllegalArgumentException(
                    "action không hợp lệ. Dùng IGNORE, RESOLVE, ACCEPT hoặc CHANGE_SEVERITY");
        };

        DocumentChangeAlertEntity saved = alertRepository.save(alert);
        auditServicePort.recordSecurityAction(
                actor.getUserId(),
                auditAction,
                "DRIFT_ALERT",
                String.valueOf(saved.getAlertId()),
                detail(saved, previousSeverity, request.getComment())
        );
        if (jpaDriftAlertRepository != null && saved.getRepositoryId() != null) {
            Runnable syncCiAlerts = () -> {
                try {
                    List<DriftAlertEntity> driftList = jpaDriftAlertRepository.findByRepoId(saved.getRepositoryId());
                    for (var da : driftList) {
                        if (saved.getDocumentId() != null && saved.getDocumentId().equals(da.getDocumentId())) {
                            da.setStatus(saved.getStatus());
                            da.setResolvedAt(saved.getResolvedAt());
                            jpaDriftAlertRepository.save(da);
                        }
                    }
                } catch (Exception ex) {
                    log.warn("[DriftAlertService] Bỏ qua đồng bộ trạng thái sang drift_alerts: {}", ex.getMessage());
                }
            };
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        syncCiAlerts.run();
                    }
                });
            } else {
                syncCiAlerts.run();
            }
        }
        return toResponse(saved);
    }

    private static AuditAction close(DocumentChangeAlertEntity alert, String status, AuditAction auditAction) {
        alert.setStatus(status);
        alert.setResolvedAt(Instant.now());
        return auditAction;
    }

    private static AuditAction changeSeverity(DocumentChangeAlertEntity alert, String severity) {
        String next = normalize(severity);
        if (!SEVERITIES.contains(next)) {
            throw new IllegalArgumentException("severity phải là LOW, MEDIUM, HIGH hoặc CRITICAL");
        }
        if (next.equalsIgnoreCase(alert.getSeverity())) {
            throw new IllegalArgumentException("Mức độ nghiêm trọng không thay đổi");
        }
        alert.setSeverity(next);
        return AuditAction.DRIFT_ALERT_SEVERITY_CHANGED;
    }

    private static void requireHandler(UserPrincipal actor) {
        if (actor == null || actor.getUserId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Yêu cầu đăng nhập để xử lý cảnh báo drift");
        }
        boolean allowed = actor.getRoles() != null && actor.getRoles().stream()
                .map(DriftAlertService::roleName)
                .anyMatch(HANDLER_ROLES::contains);
        if (!allowed) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Chỉ Manager, Tech Lead hoặc Admin được đóng cảnh báo hoặc đổi mức độ nghiêm trọng");
        }
    }

    private static String detail(DocumentChangeAlertEntity alert, String previousSeverity, String comment) {
        StringBuilder detail = new StringBuilder();
        detail.append("documentId=").append(alert.getDocumentId());
        detail.append("; status=").append(alert.getStatus());
        detail.append("; severity=").append(alert.getSeverity());
        if (previousSeverity != null && !previousSeverity.equalsIgnoreCase(alert.getSeverity())) {
            detail.append("; previousSeverity=").append(previousSeverity);
        }
        if (comment != null && !comment.isBlank()) {
            detail.append("; comment=").append(comment.trim());
        }
        return detail.toString();
    }

    private static String roleName(String value) {
        String clean = normalize(value);
        return clean.startsWith("ROLE_") ? clean.substring(5) : clean;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private TenantAccessService.TenantScope currentScope() {
        return tenantAccessService != null
                ? tenantAccessService.currentScope()
                : new TenantAccessService.TenantScope(true, false, false, null, false, null);
    }

    private static DriftAlertResponse toResponse(DocumentChangeAlertEntity alert) {
        return DriftAlertResponse.builder()
                .alertId(alert.getAlertId())
                .documentId(alert.getDocumentId())
                .repositoryId(alert.getRepositoryId())
                .classification(alert.getClassification())
                .severity(alert.getSeverity())
                .status(alert.getStatus())
                .resolvedAt(alert.getResolvedAt())
                .build();
    }
}
