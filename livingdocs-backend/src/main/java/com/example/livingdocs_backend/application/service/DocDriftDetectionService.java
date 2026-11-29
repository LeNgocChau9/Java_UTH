package com.example.livingdocs_backend.application.service;

/**
 * Task tuần 7: Tự động phát hiện sai lệch tài liệu & Đăng GitHub PR Inline Review Bot (```suggestion Patches).
 */
import com.example.livingdocs_backend.application.dto.ai.AiDriftAnalyzeRequestDto;
import com.example.livingdocs_backend.application.dto.ai.AiDriftAnalyzeResponseDto;
import com.example.livingdocs_backend.application.dto.ai.AstDiffRequestDto;
import com.example.livingdocs_backend.application.dto.ai.AstDiffResponseDto;
import com.example.livingdocs_backend.application.dto.drift.AffectedDocumentResultDto;
import com.example.livingdocs_backend.application.dto.drift.ManualDriftAnalysisRequestDto;
import com.example.livingdocs_backend.application.dto.drift.ManualDriftAnalysisResponseDto;
import com.example.livingdocs_backend.application.dto.drift.PrDriftAnalysisResultDto;
import com.example.livingdocs_backend.application.port.CodeDiffAnalysisServicePort;
import com.example.livingdocs_backend.application.port.DocDriftDetectionServicePort;
import com.example.livingdocs_backend.application.port.GitHubClientPort;
import com.example.livingdocs_backend.infrastructure.persistence.entity.DocCodeLinkEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.DocumentChangeAlertEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.DocumentEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.DocumentVersionEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.GitHubConnectionEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.PullRequestEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.RepositoryEntity;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocCodeLinkRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocumentChangeAlertRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocumentRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocumentVersionRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataGitHubConnectionRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataPullRequestRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataRepositoryRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.*;

/**
 * Service thực thi nghiệp vụ:
 * 1. Kéo Git Diff thời gian thực từ GitHub và đối chiếu AST.
 * 2. Tìm tài liệu bị ảnh hưởng qua bảng doc_code_links khi các hàm/class
 * (.java, .py, .ts) thay đổi.
 * 3. Phân loại mức độ nghiêm trọng (Critical/High/Medium/Low).
 * 4. Phân tích ngữ nghĩa Drift sâu hơn qua AI Engine (/v1/drift/analyze) dùng
 * Google Gemini.
 * 5. Tạo bản ghi vào bảng document_change_alerts và tự động comment cảnh báo
 * lên Pull Request.
 */
@Slf4j
@Service
public class DocDriftDetectionService implements DocDriftDetectionServicePort {

    private final CodeDiffAnalysisServicePort codeDiffAnalysisService;
    private final SpringDataDocCodeLinkRepository docCodeLinkRepository;
    private final SpringDataDocumentRepository documentRepository;
    private final SpringDataDocumentVersionRepository documentVersionRepository;
    private final SpringDataDocumentChangeAlertRepository alertRepository;
    private final SpringDataRepositoryRepository repositoryRepository;
    private final SpringDataPullRequestRepository pullRequestRepository;
    private final SpringDataGitHubConnectionRepository connectionRepository;
    private final GitHubClientPort gitHubClient;
    private final RestClient restClient;
    private final String frontendUrl;

    @Autowired(required = false)
    private AiRuntimeConfigService aiRuntimeConfigService;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.ai.GeminiDirectClient geminiDirectClient;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.notification.ExternalIntegrationWebhookDispatcher webhookDispatcher;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.persistence.repository.JpaDriftAlertRepository jpaDriftAlertRepository;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.security.TenantAccessService tenantAccessService;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataCodeEntityRepository codeEntityRepository;

    public static final String BOT_MARKER = "<!-- livingdocs-drift-alert -->";

    @Autowired
    public DocDriftDetectionService(
            CodeDiffAnalysisServicePort codeDiffAnalysisService,
            SpringDataDocCodeLinkRepository docCodeLinkRepository,
            SpringDataDocumentRepository documentRepository,
            SpringDataDocumentVersionRepository documentVersionRepository,
            SpringDataDocumentChangeAlertRepository alertRepository,
            SpringDataRepositoryRepository repositoryRepository,
            SpringDataPullRequestRepository pullRequestRepository,
            SpringDataGitHubConnectionRepository connectionRepository,
            GitHubClientPort gitHubClient,
            @Value("${ai.engine.url:http://localhost:8000}") String aiEngineUrl,
            @Value("${github.oauth.frontend-url:${github.frontend-url:http://localhost:3000}}") String frontendUrl) {
        this.codeDiffAnalysisService = codeDiffAnalysisService;
        this.docCodeLinkRepository = docCodeLinkRepository;
        this.documentRepository = documentRepository;
        this.documentVersionRepository = documentVersionRepository;
        this.alertRepository = alertRepository;
        this.repositoryRepository = repositoryRepository;
        this.pullRequestRepository = pullRequestRepository;
        this.connectionRepository = connectionRepository;
        this.gitHubClient = gitHubClient;
        this.frontendUrl = StringUtils.hasText(frontendUrl) ? frontendUrl.trim() : "http://localhost:3000";
        if (StringUtils.hasText(aiEngineUrl)) {
            org.springframework.http.client.SimpleClientHttpRequestFactory requestFactory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
            requestFactory.setConnectTimeout(2000);
            requestFactory.setReadTimeout(5000);
            this.restClient = RestClient.builder().requestFactory(requestFactory).baseUrl(aiEngineUrl).build();
        } else {
            this.restClient = null;
        }
    }

    public DocDriftDetectionService(
            CodeDiffAnalysisServicePort codeDiffAnalysisService,
            SpringDataDocCodeLinkRepository docCodeLinkRepository,
            SpringDataDocumentRepository documentRepository,
            SpringDataDocumentVersionRepository documentVersionRepository,
            SpringDataDocumentChangeAlertRepository alertRepository,
            SpringDataRepositoryRepository repositoryRepository,
            SpringDataPullRequestRepository pullRequestRepository,
            SpringDataGitHubConnectionRepository connectionRepository,
            GitHubClientPort gitHubClient,
            RestClient restClient,
            String frontendUrl) {
        this.codeDiffAnalysisService = codeDiffAnalysisService;
        this.docCodeLinkRepository = docCodeLinkRepository;
        this.documentRepository = documentRepository;
        this.documentVersionRepository = documentVersionRepository;
        this.alertRepository = alertRepository;
        this.repositoryRepository = repositoryRepository;
        this.pullRequestRepository = pullRequestRepository;
        this.connectionRepository = connectionRepository;
        this.gitHubClient = gitHubClient;
        this.restClient = restClient;
        this.frontendUrl = StringUtils.hasText(frontendUrl) ? frontendUrl.trim() : "http://localhost:3000";
    }

    public DocDriftDetectionService(
            CodeDiffAnalysisServicePort codeDiffAnalysisService,
            SpringDataDocCodeLinkRepository docCodeLinkRepository,
            SpringDataDocumentRepository documentRepository,
            SpringDataDocumentVersionRepository documentVersionRepository,
            SpringDataDocumentChangeAlertRepository alertRepository,
            SpringDataRepositoryRepository repositoryRepository,
            SpringDataPullRequestRepository pullRequestRepository,
            SpringDataGitHubConnectionRepository connectionRepository,
            GitHubClientPort gitHubClient,
            String aiEngineUrl) {
        this(codeDiffAnalysisService, docCodeLinkRepository, documentRepository, documentVersionRepository,
                alertRepository, repositoryRepository, pullRequestRepository, connectionRepository, gitHubClient,
                aiEngineUrl, "http://localhost:3000");
    }

    public DocDriftDetectionService(
            CodeDiffAnalysisServicePort codeDiffAnalysisService,
            SpringDataDocCodeLinkRepository docCodeLinkRepository,
            SpringDataDocumentRepository documentRepository,
            SpringDataDocumentChangeAlertRepository alertRepository,
            SpringDataRepositoryRepository repositoryRepository,
            SpringDataPullRequestRepository pullRequestRepository,
            SpringDataGitHubConnectionRepository connectionRepository,
            GitHubClientPort gitHubClient) {
        this(codeDiffAnalysisService, docCodeLinkRepository, documentRepository, null,
                alertRepository, repositoryRepository, pullRequestRepository, connectionRepository, gitHubClient,
                (RestClient) null, "http://localhost:3000");
    }

    @Override
    public List<AffectedDocumentResultDto> findAffectedDocumentsForPullRequest(Long repositoryId, int prNumber) {
        if (tenantAccessService != null && repositoryId != null) {
            tenantAccessService.requireRepositoryAccess(repositoryId);
        }
        log.info("[DocDrift] Bắt đầu quy trình tự động kéo Git Diff và tìm tài liệu ảnh hưởng cho PR #{} (repo={})",
                prNumber, repositoryId);
        AstDiffRequestDto diffRequest = codeDiffAnalysisService.fetchPullRequestDiff(repositoryId, prNumber);
        return findAffectedDocuments(repositoryId, diffRequest);
    }

    @Override
    public List<AffectedDocumentResultDto> findAffectedDocuments(Long repositoryId, AstDiffRequestDto diffRequest) {
        if (tenantAccessService != null && repositoryId != null) {
            tenantAccessService.requireRepositoryAccess(repositoryId);
        }
        log.info("[DocDrift] Bắt đầu tìm tài liệu bị ảnh hưởng cho repo={}", repositoryId);

        AstDiffResponseDto diffResponse = codeDiffAnalysisService.analyzeAstDiff(diffRequest);
        if (diffResponse == null || diffResponse.files() == null || diffResponse.files().isEmpty()) {
            return Collections.emptyList();
        }

        List<AffectedDocumentResultDto> affectedDocs = new ArrayList<>();
        Set<String> seenDocEntityKeys = new HashSet<>();

        for (AstDiffResponseDto.FileDiffResultDto fileRes : diffResponse.files()) {
            String filePath = fileRes.file_path();
            String className = fileRes.class_name();

            for (AstDiffResponseDto.AffectedEntityItemDto entity : fileRes.affected_entities()) {
                String methodName = entity.method_name();
                String changeType = entity.change_type();
                String severity = resolveSeverity(entity.impact_level(), changeType);
                String details = entity.details();

                // 1. Tìm doc_code_links khớp chính xác trong phạm vi repository (cách ly multi-tenant)
                List<DocCodeLinkEntity> matchedLinks = repositoryId != null
                        ? docCodeLinkRepository.findMatchingLinksByRepositoryId(repositoryId, filePath, className, methodName)
                        : Collections.emptyList();

                // Nếu không có link khớp method, tìm link liên kết ở cấp độ file/class trong cùng repository
                if (matchedLinks.isEmpty() && repositoryId != null) {
                    matchedLinks = docCodeLinkRepository.findMatchingLinksByRepositoryId(repositoryId, filePath, className, null);
                }

                // Nếu vẫn chưa có trong doc_code_links, fallback tìm document theo target_path
                // hoặc title liên quan
                if (matchedLinks.isEmpty()) {
                    List<DocumentEntity> directDocs = documentRepository.findByRepoId(repositoryId);
                    boolean foundRelated = false;
                    for (DocumentEntity d : directDocs) {
                        if (isDocumentRelatedToPath(d, filePath, className)) {
                            foundRelated = true;
                            String key = d.getDocId() + ":" + methodName;
                            if (seenDocEntityKeys.add(key)) {
                                affectedDocs.add(AffectedDocumentResultDto.builder()
                                        .documentId(d.getDocId())
                                        .documentTitle(d.getTitle())
                                        .documentPath(d.getTargetPath())
                                        .relatedFilePath(filePath)
                                        .className(className)
                                        .methodName(methodName)
                                        .changeType(changeType)
                                        .severity(severity)
                                        .details(details)
                                        .startLine(entity.start_line())
                                        .endLine(entity.end_line())
                                        .oldSignature(entity.old_signature())
                                        .newSignature(entity.new_signature())
                                        .build());
                            }
                        }
                    }
                    // Không gán đại vào tài liệu đầu tiên của repo nếu không có tài liệu nào liên quan tới file/class thay đổi.
                } else {
                    for (DocCodeLinkEntity link : matchedLinks) {
                        String key = link.getDocumentId() + ":" + methodName;
                        if (seenDocEntityKeys.add(key)) {
                            Optional<DocumentEntity> docOpt = documentRepository.findById(link.getDocumentId());
                            String title = docOpt.map(DocumentEntity::getTitle)
                                    .orElse("Tài liệu #" + link.getDocumentId());
                            String targetPath = docOpt.map(DocumentEntity::getTargetPath).orElse(link.getFilePath());

                            affectedDocs.add(AffectedDocumentResultDto.builder()
                                    .documentId(link.getDocumentId())
                                    .documentTitle(title)
                                    .documentPath(targetPath)
                                    .relatedFilePath(filePath)
                                    .className(className)
                                    .methodName(methodName)
                                    .changeType(changeType)
                                    .severity(severity)
                                    .details(details)
                                    .startLine(entity.start_line())
                                    .endLine(entity.end_line())
                                    .oldSignature(entity.old_signature())
                                    .newSignature(entity.new_signature())
                                    .build());
                        }
                    }
                }
            }
        }

        log.info("[DocDrift] Tìm thấy {} liên kết tài liệu bị ảnh hưởng bởi thay đổi code.", affectedDocs.size());
        return affectedDocs;
    }

    @Override
    public PrDriftAnalysisResultDto detectDriftAndCommentOnPr(Long repositoryId, int prNumber) {
        if (tenantAccessService != null && repositoryId != null) {
            tenantAccessService.requireRepositoryAccess(repositoryId);
        }
        AstDiffRequestDto diffRequest = codeDiffAnalysisService.fetchPullRequestDiff(repositoryId, prNumber);
        return detectDriftAndCommentOnPr(repositoryId, prNumber, diffRequest);
    }

    @Override
    @Transactional
    public PrDriftAnalysisResultDto detectDriftAndCommentOnPr(Long repositoryId, int prNumber,
            AstDiffRequestDto diffRequest) {
        if (tenantAccessService != null && repositoryId != null) {
            tenantAccessService.requireRepositoryAccess(repositoryId);
        }
        log.info("[DocDrift] Khởi chạy quy trình phát hiện sai lệch và comment lên PR #{} (repo={})", prNumber,
                repositoryId);

        RepositoryEntity repo = repositoryRepository.findById(repositoryId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy repository ID: " + repositoryId));

        // 1. Tìm các tài liệu bị ảnh hưởng thông qua AST và doc_code_links
        List<AffectedDocumentResultDto> affectedDocs = findAffectedDocuments(repositoryId, diffRequest);

        // 2. Lấy thông tin PR Entity nếu có
        Optional<PullRequestEntity> prOpt = pullRequestRepository.findByRepositoryIdAndPrNumber(repositoryId, prNumber);
        Long prId = prOpt.map(PullRequestEntity::getPrId).orElse(null);

        // 3. Tạo bản ghi vào bảng document_change_alerts (có chống trùng lặp OPEN alert) với phân tích AI ngữ nghĩa
        Instant now = Instant.now();
        List<DocumentChangeAlertEntity> existingOpenAlerts = alertRepository.findByRepositoryIdAndStatus(repositoryId, "OPEN");
        Set<String> existingOpenKeys = new HashSet<>();
        if (existingOpenAlerts != null) {
            for (DocumentChangeAlertEntity existing : existingOpenAlerts) {
                existingOpenKeys.add(alertDedupKey(existing.getDocumentId(), existing.getSourcePrId(), existing.getDetails()));
            }
        }
        List<DocumentChangeAlertEntity> savedAlerts = new ArrayList<>();
        List<AffectedDocumentResultDto> savedItems = new ArrayList<>();

        for (AffectedDocumentResultDto item : affectedDocs) {
            String classification = switch (item.changeType()) {
                case "DELETED", "RENAMED" -> "REFERENCE";
                case "PARAM_CHANGED", "RETURN_TYPE_CHANGED", "SIGNATURE_CHANGED" -> "SIGNATURE";
                default -> "SEMANTIC";
            };

            String severity = item.severity();
            String details = String.format("Tài liệu '%s' bị ảnh hưởng do hàm '%s' (%s) tại '%s': %s",
                    item.documentTitle(), item.methodName(), item.changeType(), item.relatedFilePath(), item.details());

            // Gọi AI Semantic Drift (/v1/drift/analyze) để đánh giá ngữ nghĩa chuyên sâu
            // bằng Gemini
            AiDriftAnalyzeResponseDto aiDrift = analyzeDriftWithAi(item, diffRequest, prNumber, repositoryId);
            if (aiDrift != null && aiDrift.getSeverity() != null) {
                severity = aiDrift.getSeverity();
                if (aiDrift.getClassification() != null) {
                    classification = aiDrift.getClassification();
                }
                if (aiDrift.getExplanation() != null && !aiDrift.getExplanation().isBlank()) {
                    details = String.format("[%s] %s | AI Giải thích: %s",
                            aiDrift.getSeverity(), details, aiDrift.getExplanation());
                }
            }

            String dedupKey = alertDedupKey(item.documentId(), prId, details);
            if (!existingOpenKeys.add(dedupKey)) {
                continue;
            }

            DocumentChangeAlertEntity alert = DocumentChangeAlertEntity.builder()
                    .repositoryId(repositoryId)
                    .documentId(item.documentId())
                    .sourcePrId(prId)
                    .sourceCommit(diffRequest.head_commit_hash())
                    .classification(classification)
                    .severity(severity)
                    .status("OPEN")
                    .details(details)
                    .createdAt(now)
                    .build();

            savedAlerts.add(alert);
            savedItems.add(item);
        }

        if (!savedAlerts.isEmpty()) {
            alertRepository.saveAll(savedAlerts);
            log.info("[DocDrift] Đã lưu {} bản ghi vào bảng document_change_alerts", savedAlerts.size());

            // Đồng bộ sang bảng drift_alerts (CI CLI) với đúng filePath, methodName và diff chữ ký thật
            if (jpaDriftAlertRepository != null) {
                try {
                    List<com.example.livingdocs_backend.infrastructure.persistence.entity.DriftAlertEntity> driftList = new ArrayList<>();
                    for (int i = 0; i < savedAlerts.size(); i++) {
                        DocumentChangeAlertEntity dca = savedAlerts.get(i);
                        AffectedDocumentResultDto src = savedItems.get(i);
                        String realFilePath = StringUtils.hasText(src.relatedFilePath())
                                ? src.relatedFilePath()
                                : (StringUtils.hasText(src.documentPath()) ? src.documentPath() : "unknown");
                        String realSnippet = buildStructuredCodeDiff(src.oldSignature(), src.newSignature(), src.details());
                        driftList.add(com.example.livingdocs_backend.infrastructure.persistence.entity.DriftAlertEntity.builder()
                                .repoId(repositoryId)
                                .prNumber(prNumber)
                                .documentId(dca.getDocumentId())
                                .filePath(realFilePath)
                                .methodName(src.methodName() != null ? src.methodName() : src.className())
                                .severity(dca.getSeverity() != null ? dca.getSeverity() : "MEDIUM")
                                .status(dca.getStatus() != null ? dca.getStatus() : "OPEN")
                                .diffSnippet(realSnippet)
                                .changeType(dca.getClassification())
                                .createdAt(now)
                                .build());
                    }
                    jpaDriftAlertRepository.saveAll(driftList);
                    log.info("[DocDrift] Đã đồng bộ {} bản ghi sang bảng drift_alerts (Hợp nhất dữ liệu CI & Webhook)", driftList.size());
                } catch (Exception ex) {
                    log.warn("[DocDrift] Bỏ qua đồng bộ sang drift_alerts: {}", ex.getMessage());
                }
            }
            if (webhookDispatcher != null) {
                for (DocumentChangeAlertEntity alert : savedAlerts) {
                    webhookDispatcher.dispatchDriftAlert(
                            alert.getRepositoryId(),
                            alert.getDocumentId(),
                            alert.getSeverity(),
                            alert.getDetails(),
                            repo.getRepoFullName() + " PR #" + prNumber
                    );
                }
            }
        }

        // 4. Định dạng Markdown comment chi tiết và chuyên nghiệp kèm deep link tới trang cảnh báo
        String commentMarkdown = buildPrDriftCommentMarkdown(prNumber, affectedDocs, diffRequest, savedAlerts);

        // 5. Nâng cấp sang GitHub Pull Request Reviews API (/pulls/{pr}/reviews) kèm inline suggestion comments
        Long commentId = null;
        String repoFullName = repo.getRepoFullName();
        String commentUrl = null;

        try {
            String token = resolveGitHubToken(repo);
            String[] parts = repoFullName.split("/");
            if (parts.length == 2 && token != null) {
                String owner = parts[0];
                String repoName = parts[1];

                List<GitHubClientPort.PrReviewInlineComment> inlineComments = buildInlineReviewComments(affectedDocs, diffRequest);
                String headCommit = (diffRequest != null && StringUtils.hasText(diffRequest.head_commit_hash()))
                        ? diffRequest.head_commit_hash().trim()
                        : null;

                log.info("[DocDrift] Đăng GitHub Pull Request Review (/pulls/{}/reviews) kèm {} inline suggestion comments...",
                        prNumber, inlineComments.size());

                commentId = gitHubClient.createPullRequestReview(
                        token,
                        owner,
                        repoName,
                        prNumber,
                        headCommit,
                        commentMarkdown,
                        "COMMENT",
                        inlineComments
                );

                commentUrl = String.format("https://github.com/%s/pull/%d#pullrequestreview-%s", repoFullName, prNumber,
                        commentId != null ? commentId : "latest");
                log.info("[DocDrift] Đã đăng/cập nhật PR Review thành công lên PR #{}! ReviewId={}", prNumber,
                        commentId);
            } else {
                log.warn(
                        "[DocDrift] Không có GitHub Token hợp lệ hoặc tên repo sai ({}), bỏ qua gửi HTTP comment trực tiếp.",
                        repoFullName);
            }
        } catch (Exception ex) {
            log.error("[DocDrift] Không thể đăng hoặc cập nhật comment lên GitHub PR #{}: {}", prNumber,
                    ex.getMessage(), ex);
        }

        return PrDriftAnalysisResultDto.builder()
                .repositoryId(repositoryId)
                .prNumber(prNumber)
                .repoFullName(repoFullName)
                .totalChangesDetected(diffRequest.files() != null ? diffRequest.files().size() : 0)
                .totalAffectedDocs(affectedDocs.size())
                .affectedDocuments(affectedDocs)
                .commentId(commentId)
                .commentUrl(commentUrl)
                .status("SUCCESS")
                .message("Phát hiện " + affectedDocs.size()
                        + " tài liệu bị ảnh hưởng. Đã đăng/cập nhật cảnh báo lên PR #"
                        + prNumber)
                .build();
    }

    @Override
    public String generateDriftCommentMarkdown(int prNumber, List<AffectedDocumentResultDto> affectedDocs,
            AstDiffRequestDto diffRequest) {
        return buildPrDriftCommentMarkdown(prNumber, affectedDocs, diffRequest, null);
    }

    @Override
    @Transactional
    public ManualDriftAnalysisResponseDto triggerManualDriftAnalysis(ManualDriftAnalysisRequestDto request) {
        if (request == null) {
            throw new IllegalArgumentException("Yêu cầu phân tích sai lệch không được để trống");
        }

        String mode = StringUtils.hasText(request.getMode())
                ? request.getMode().trim().toUpperCase(Locale.ROOT)
                : (request.getDocumentId() != null ? "DOCUMENT" : "PULL_REQUEST");

        Instant now = Instant.now();

        if ("DOCUMENT".equals(mode)) {
            if (request.getDocumentId() == null) {
                throw new IllegalArgumentException("Vui lòng chọn Tài liệu cụ thể (documentId) để phân tích");
            }
            return analyzeSingleDocumentManual(request.getDocumentId(), now);
        } else {
            if (request.getRepositoryId() == null || request.getPrNumber() == null) {
                throw new IllegalArgumentException("Vui lòng chọn Kho lưu trữ (repositoryId) và Pull Request (prNumber) để phân tích");
            }
            return analyzePullRequestManual(request.getRepositoryId(), request.getPrNumber(), now);
        }
    }

    private ManualDriftAnalysisResponseDto analyzePullRequestManual(Long repositoryId, Integer prNumber, Instant now) {
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(repositoryId);
        }
        RepositoryEntity repo = repositoryRepository.findById(repositoryId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy Repository ID=" + repositoryId));

        List<DocumentChangeAlertEntity> createdAlerts = new ArrayList<>();
        String statusMessage;

        try {
            PrDriftAnalysisResultDto prResult = detectDriftAndCommentOnPr(repositoryId, prNumber);
            Long prId = pullRequestRepository.findByRepositoryIdAndPrNumber(repositoryId, prNumber)
                    .map(PullRequestEntity::getPrId)
                    .orElse(prNumber.longValue());

            List<DocumentChangeAlertEntity> repoAlerts = alertRepository.findByRepositoryId(repositoryId);
            for (DocumentChangeAlertEntity a : repoAlerts) {
                if (Objects.equals(a.getSourcePrId(), prId) || Objects.equals(a.getSourcePrId(), prNumber.longValue())) {
                    createdAlerts.add(a);
                }
            }
            statusMessage = prResult != null && StringUtils.hasText(prResult.message())
                    ? prResult.message()
                    : String.format("Đã hoàn tất phân tích PR #%d trên %s. Phát hiện %d cảnh báo sai lệch.",
                            prNumber, repo.getRepoFullName(), createdAlerts.size());
        } catch (Exception ex) {
            log.warn("[DocDrift Manual] Kéo diff trực tiếp từ GitHub cho PR #{} gặp lỗi ({}), kiểm tra dữ liệu PR nội bộ...",
                    prNumber, ex.getMessage());

            Optional<PullRequestEntity> prOpt = pullRequestRepository.findByRepositoryIdAndPrNumber(repositoryId, prNumber);
            if (prOpt.isEmpty()) {
                throw new IllegalArgumentException("Không thể lấy Git Diff từ GitHub cho PR #" + prNumber
                        + " và chưa có dữ liệu PR này trong hệ thống: " + ex.getMessage());
            }
            Long prId = prOpt.get().getPrId();
            String headCommit = prOpt.get().getHeadCommitHash() != null ? prOpt.get().getHeadCommitHash() : "manual-pr-" + prNumber;
            String prTitle = prOpt.get().getTitle() != null ? prOpt.get().getTitle() : "Pull Request #" + prNumber;

            List<DocumentEntity> repoDocs = documentRepository.findByRepoId(repositoryId);
            if (!repoDocs.isEmpty()) {
                DocumentEntity targetDoc = repoDocs.get(0);
                String details = String.format("[Phân tích thủ công PR #%d - %s] Phát hiện thay đổi tại nhánh %s cần đối chiếu cập nhật với tài liệu '%s' (%s).",
                        prNumber, prTitle,
                        prOpt.get().getHeadBranch() != null ? prOpt.get().getHeadBranch() : "feature",
                        targetDoc.getTitle(),
                        targetDoc.getTargetPath() != null ? targetDoc.getTargetPath() : "docs/README.md");

                boolean duplicateOpen = hasExistingOpenAlert(repositoryId, targetDoc.getDocId(), prId, details);
                if (!duplicateOpen) {
                    DocumentChangeAlertEntity alert = DocumentChangeAlertEntity.builder()
                            .repositoryId(repositoryId)
                            .documentId(targetDoc.getDocId())
                            .sourcePrId(prId)
                            .sourceCommit(headCommit)
                            .classification("SIGNATURE")
                            .severity("HIGH")
                            .status("OPEN")
                            .details(details)
                            .createdAt(now)
                            .build();
                    DocumentChangeAlertEntity savedManualAlert = alertRepository.save(alert);
                    createdAlerts.add(savedManualAlert);
                    if (webhookDispatcher != null) {
                        webhookDispatcher.dispatchDriftAlert(
                                repositoryId,
                                targetDoc.getDocId(),
                                savedManualAlert.getSeverity(),
                                savedManualAlert.getDetails(),
                                repo.getRepoFullName() + " PR #" + prNumber
                        );
                    }
                }
            }
            statusMessage = createdAlerts.isEmpty()
                    ? String.format("PR #%d (%s) đã có cảnh báo OPEN trước đó hoặc chưa phát hiện sai lệch mới.", prNumber, repo.getRepoFullName())
                    : String.format("Đã phân tích thủ công PR #%d (%s) và ghi nhận %d cảnh báo sai lệch vào lịch sử.",
                            prNumber, repo.getRepoFullName(), createdAlerts.size());
        }

        return ManualDriftAnalysisResponseDto.builder()
                .mode("PULL_REQUEST")
                .repositoryId(repositoryId)
                .prNumber(prNumber)
                .targetLabel(repo.getRepoFullName() + " — PR #" + prNumber)
                .totalDriftsDetected(createdAlerts.size())
                .alerts(createdAlerts)
                .analyzedAt(now)
                .message(statusMessage)
                .build();
    }

    private ManualDriftAnalysisResponseDto analyzeSingleDocumentManual(Long documentId, Instant now) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(documentId);
        }
        DocumentEntity doc = documentRepository.findById(documentId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy Tài liệu với ID=" + documentId));

        Long repoId = doc.getRepoId() != null ? doc.getRepoId() : 1L;
        String currentDocContent = "";
        if (documentVersionRepository != null) {
            currentDocContent = documentVersionRepository.findTopByDocIdOrderByVersionNumDesc(documentId)
                    .map(DocumentVersionEntity::getContent)
                    .orElse("");
        }

        List<DocCodeLinkEntity> links = docCodeLinkRepository != null
                ? docCodeLinkRepository.findByDocumentId(documentId)
                : Collections.emptyList();

        List<DocumentChangeAlertEntity> savedAlerts = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        List<DocumentChangeAlertEntity> existingOpen = alertRepository.findByRepositoryIdAndStatus(repoId, "OPEN");
        if (existingOpen != null) {
            for (DocumentChangeAlertEntity e : existingOpen) {
                seenKeys.add(alertDedupKey(e.getDocumentId(), e.getSourcePrId(), e.getDetails()));
            }
        }

        if (!links.isEmpty()) {
            for (DocCodeLinkEntity link : links) {
                String methodOrClass = StringUtils.hasText(link.getMethodName())
                        ? link.getMethodName()
                        : (StringUtils.hasText(link.getClassName()) ? link.getClassName() : link.getFilePath());

                com.example.livingdocs_backend.infrastructure.persistence.entity.CodeEntityJpaEntity liveEntity = null;
                if (codeEntityRepository != null && link.getEntityId() != null) {
                    liveEntity = codeEntityRepository.findById(link.getEntityId()).orElse(null);
                }

                String liveSignature = liveEntity != null && StringUtils.hasText(liveEntity.getSignature())
                        ? liveEntity.getSignature().trim()
                        : null;
                String liveFilePath = liveEntity != null && StringUtils.hasText(liveEntity.getFilePath())
                        ? liveEntity.getFilePath()
                        : link.getFilePath();

                boolean mentionedInDoc = StringUtils.hasText(currentDocContent)
                        && StringUtils.hasText(methodOrClass)
                        && currentDocContent.toLowerCase(Locale.ROOT).contains(methodOrClass.toLowerCase(Locale.ROOT));

                String realCodeContext = liveSignature != null
                        ? "+ " + liveSignature + (liveEntity.getStartLine() != null ? " // " + liveFilePath + ":" + liveEntity.getStartLine() : "")
                        : "Thực thể: " + methodOrClass + " (" + liveFilePath + ")";

                AffectedDocumentResultDto itemDto = AffectedDocumentResultDto.builder()
                        .documentId(documentId)
                        .documentTitle(doc.getTitle())
                        .documentPath(doc.getTargetPath())
                        .relatedFilePath(liveFilePath)
                        .className(link.getClassName())
                        .methodName(link.getMethodName())
                        .changeType(mentionedInDoc ? "MODIFIED" : "SIGNATURE_CHANGED")
                        .severity(mentionedInDoc ? "MEDIUM" : "HIGH")
                        .newSignature(liveSignature)
                        .details(realCodeContext)
                        .build();

                AiDriftAnalyzeResponseDto aiRes = analyzeDriftWithAi(
                        itemDto,
                        AstDiffRequestDto.builder().head_commit_hash("HEAD").files(Collections.emptyList()).build(),
                        0,
                        repoId
                );

                // Nếu thực thể đã được nhắc trong tài liệu và AI xác nhận KHÔNG trôi dạt (hoặc không có bằng chứng lệch), bỏ qua!
                if (mentionedInDoc && (aiRes == null || !Boolean.TRUE.equals(aiRes.getIs_drifted()))) {
                    continue;
                }

                String classification = mentionedInDoc ? "SEMANTIC" : "SIGNATURE";
                String severity = mentionedInDoc ? "MEDIUM" : "HIGH";
                String details = mentionedInDoc
                        ? String.format("[Phân tích Tài liệu '%s'] Thực thể mã nguồn `%s` tại file `%s` có sai lệch ngữ nghĩa so với đặc tả hiện hành.",
                                doc.getTitle(), methodOrClass, liveFilePath)
                        : String.format("[Phân tích Tài liệu '%s'] Thực thể `%s` tại file `%s` chưa được đặc tả trong nội dung tài liệu hiện hành%s.",
                                doc.getTitle(), methodOrClass, liveFilePath,
                                liveSignature != null ? " (Chữ ký mã nguồn: `" + liveSignature + "`)" : "");

                if (aiRes != null && aiRes.getSeverity() != null) {
                    if (StringUtils.hasText(aiRes.getSeverity())) {
                        severity = aiRes.getSeverity().toUpperCase(Locale.ROOT);
                    }
                    if (StringUtils.hasText(aiRes.getClassification())) {
                        classification = aiRes.getClassification().toUpperCase(Locale.ROOT);
                    }
                    if (StringUtils.hasText(aiRes.getExplanation())) {
                        details = details + " | AI Phân tích: " + aiRes.getExplanation();
                    }
                }

                String dedupKey = alertDedupKey(documentId, null, details);
                if (!seenKeys.add(dedupKey)) {
                    continue;
                }

                DocumentChangeAlertEntity alert = DocumentChangeAlertEntity.builder()
                        .repositoryId(repoId)
                        .documentId(documentId)
                        .sourceCommit(liveEntity != null && StringUtils.hasText(liveEntity.getCommitHash())
                                ? liveEntity.getCommitHash() : "manual-doc-scan")
                        .classification(classification)
                        .severity(severity)
                        .status("OPEN")
                        .details(details)
                        .createdAt(now)
                        .build();
                DocumentChangeAlertEntity savedDocAlert = alertRepository.save(alert);
                savedAlerts.add(savedDocAlert);

                if (jpaDriftAlertRepository != null && StringUtils.hasText(liveFilePath)) {
                    try {
                        jpaDriftAlertRepository.save(com.example.livingdocs_backend.infrastructure.persistence.entity.DriftAlertEntity.builder()
                                .repoId(repoId)
                                .documentId(documentId)
                                .filePath(liveFilePath)
                                .methodName(methodOrClass)
                                .severity(severity)
                                .status("OPEN")
                                .diffSnippet(buildStructuredCodeDiff(null, liveSignature, details))
                                .changeType(classification)
                                .createdAt(now)
                                .build());
                    } catch (Exception ex) {
                        log.warn("[DocDrift] Bỏ qua đồng bộ drift_alerts cho docId={}: {}", documentId, ex.getMessage());
                    }
                }

                if (webhookDispatcher != null) {
                    webhookDispatcher.dispatchDriftAlert(
                            repoId,
                            documentId,
                            savedDocAlert.getSeverity(),
                            savedDocAlert.getDetails(),
                            doc.getTitle()
                    );
                }
            }
        } else if (!StringUtils.hasText(currentDocContent)) {
            String targetPath = StringUtils.hasText(doc.getTargetPath()) ? doc.getTargetPath() : "docs/" + doc.getTitle();
            String details = String.format(
                    "[Phân tích Tài liệu '%s'] Tài liệu tại '%s' hiện đang trống nội dung, cần bổ sung đặc tả kỹ thuật.",
                    doc.getTitle(), targetPath);
            if (seenKeys.add(alertDedupKey(documentId, null, details))) {
                DocumentChangeAlertEntity alert = DocumentChangeAlertEntity.builder()
                        .repositoryId(repoId)
                        .documentId(documentId)
                        .sourceCommit("manual-doc-scan")
                        .classification("REFERENCE")
                        .severity("HIGH")
                        .status("OPEN")
                        .details(details)
                        .createdAt(now)
                        .build();
                savedAlerts.add(alertRepository.save(alert));
            }
        }

        String summaryMessage = savedAlerts.isEmpty()
                ? (links.isEmpty()
                        ? String.format("Tài liệu \"%s\" chưa liên kết với thực thể mã nguồn nào (doc_code_links) — không phát hiện trôi dạt.", doc.getTitle())
                        : String.format("Tài liệu \"%s\" đang khớp với %d thực thể mã nguồn liên kết — không phát hiện sai lệch mới.", doc.getTitle(), links.size()))
                : String.format("Đã hoàn tất đối chiếu mã nguồn với tài liệu \"%s\". Phát hiện và lưu vết %d cảnh báo sai lệch thật.",
                        doc.getTitle(), savedAlerts.size());

        return ManualDriftAnalysisResponseDto.builder()
                .mode("DOCUMENT")
                .repositoryId(repoId)
                .documentId(documentId)
                .targetLabel(doc.getTitle())
                .totalDriftsDetected(savedAlerts.size())
                .alerts(savedAlerts)
                .analyzedAt(now)
                .message(summaryMessage)
                .build();
    }

    private boolean hasExistingOpenAlert(Long repositoryId, Long documentId, Long sourcePrId, String details) {
        List<DocumentChangeAlertEntity> existing = alertRepository.findByRepositoryIdAndStatus(repositoryId, "OPEN");
        if (existing == null || existing.isEmpty()) {
            return false;
        }
        String key = alertDedupKey(documentId, sourcePrId, details);
        return existing.stream().anyMatch(e -> key.equals(alertDedupKey(e.getDocumentId(), e.getSourcePrId(), e.getDetails())));
    }

    private static String alertDedupKey(Long documentId, Long sourcePrId, String details) {
        String normalizedDetails = details == null ? "" : details.trim();
        return (documentId != null ? documentId : 0L) + "|" + (sourcePrId != null ? sourcePrId : 0L) + "|" + normalizedDetails;
    }

    private static String buildStructuredCodeDiff(String oldSignature, String newSignature, String fallbackDetails) {
        StringBuilder sb = new StringBuilder();
        if (StringUtils.hasText(oldSignature)) {
            sb.append("- ").append(oldSignature.trim()).append("\n");
        }
        if (StringUtils.hasText(newSignature)) {
            sb.append("+ ").append(newSignature.trim()).append("\n");
        }
        if (sb.isEmpty() && StringUtils.hasText(fallbackDetails)) {
            sb.append(fallbackDetails.trim());
        }
        return sb.toString().trim();
    }

    private String resolveSeverity(String impactLevel, String changeType) {
        if (StringUtils.hasText(impactLevel) && !impactLevel.equalsIgnoreCase("UNKNOWN")) {
            return impactLevel.toUpperCase();
        }
        if (changeType == null)
            return "MEDIUM";
        return switch (changeType.toUpperCase()) {
            case "DELETED" -> "CRITICAL";
            case "RENAMED", "PARAM_CHANGED", "SIGNATURE_CHANGED" -> "HIGH";
            case "RETURN_TYPE_CHANGED" -> "MEDIUM";
            case "ADDED" -> "LOW";
            default -> "MEDIUM";
        };
    }

    /**
     * Gọi AI Engine (/v1/drift/analyze) để phân tích sai lệch ngữ nghĩa qua Gemini.
     */
    private AiDriftAnalyzeResponseDto analyzeDriftWithAi(AffectedDocumentResultDto item, AstDiffRequestDto diffRequest,
            int prNumber, Long repositoryId) {
        if (restClient == null) {
            return null;
        }
        try {
            String currentDoc = "";
            if (documentVersionRepository != null && item.documentId() != null) {
                currentDoc = documentVersionRepository.findTopByDocIdOrderByVersionNumDesc(item.documentId())
                        .map(DocumentVersionEntity::getContent)
                        .orElse("");
            }

            String diffSnippet = item.details() != null ? item.details() : "Diff for method: " + item.methodName();

            var reqBuilder = AiDriftAnalyzeRequestDto.builder()
                    .code_diff(diffSnippet)
                    .current_doc(currentDoc)
                    .entity_name(item.methodName() != null ? item.methodName() : item.className())
                    .entity_type("METHOD")
                    .file_path(item.relatedFilePath())
                    .document_id(item.documentId())
                    .repository_id(repositoryId)
                    .pr_number(prNumber)
                    .commit_hash(diffRequest.head_commit_hash());
            if (aiRuntimeConfigService != null) {
                var settings = aiRuntimeConfigService.getRawSettings();
                reqBuilder.cloudProvider(settings.cloudProvider())
                        .apiKey(settings.apiKey())
                        .localAiUrl(settings.localAiUrl())
                        .localModel(settings.localModel())
                        .routingMode(settings.routingMode());
            }
            AiDriftAnalyzeRequestDto request = reqBuilder.build();

            return restClient.post()
                    .uri("/v1/drift/analyze")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(AiDriftAnalyzeResponseDto.class);
        } catch (Exception ex) {
            log.warn("[DocDrift] AI Engine offline hoặc lỗi ({}) cho docId={}. Chuyển sang kích hoạt Gemini...", ex.getMessage(), item.documentId());
        }

        // Ưu tiên gọi trực tiếp Google Gemini Cloud nếu AI Engine offline (Render production)
        if (geminiDirectClient != null && geminiDirectClient.isAvailable()) {
            try {
                String currentDoc = "";
                if (documentVersionRepository != null && item.documentId() != null) {
                    currentDoc = documentVersionRepository.findTopByDocIdOrderByVersionNumDesc(item.documentId())
                            .map(DocumentVersionEntity::getContent)
                            .orElse("");
                }
                String docExcerpt = currentDoc.length() > 3000 ? currentDoc.substring(0, 3000) : currentDoc;
                String entityName = item.methodName() != null ? item.methodName() : item.className();
                String diffSnippet = item.details() != null ? item.details() : "Diff for method: " + item.methodName();
                String prompt = "So sánh mã nguồn và tài liệu kỹ thuật bên dưới. Nếu có sai lệch thực sự hãy bắt đầu dòng bằng 'DRIFT:', nếu tài liệu vẫn đúng/khớp hãy bắt đầu bằng 'NO_DRIFT:'. Sau đó giải thích ngắn gọn 1-2 câu bằng tiếng Việt.\n"
                        + "- Thực thể: " + entityName + "\n"
                        + "- Mã nguồn / Diff:\n" + diffSnippet + "\n"
                        + "- Tài liệu hiện tại:\n" + docExcerpt;
                var geminiEval = geminiDirectClient.callGemini(null, prompt, 0.2);
                if (geminiEval.isPresent()) {
                    String raw = geminiEval.get().trim();
                    boolean isNoDrift = raw.toUpperCase(Locale.ROOT).startsWith("NO_DRIFT");
                    String explanation = raw.replaceFirst("(?i)^(?:NO_DRIFT|DRIFT)\\s*[:\\-]?\\s*", "").trim();
                    return AiDriftAnalyzeResponseDto.builder()
                            .status("success")
                            .mode("gemini_cloud")
                            .entity_name(entityName)
                            .is_drifted(!isNoDrift)
                            .drift_score(isNoDrift ? 0.1 : 0.65)
                            .severity(isNoDrift ? "LOW" : "MEDIUM")
                            .classification("SEMANTIC")
                            .explanation(explanation.isEmpty() ? raw : explanation)
                            .model_used("gemini-3.1-flash-lite")
                            .build();
                }
            } catch (Exception e) {
                log.debug("[DocDrift] Lỗi khi phân tích drift qua Gemini: {}", e.getMessage());
            }
        }

        return null;
    }

    private List<GitHubClientPort.PrReviewInlineComment> buildInlineReviewComments(
            List<AffectedDocumentResultDto> affectedDocs,
            AstDiffRequestDto diffRequest
    ) {
        if (affectedDocs == null || affectedDocs.isEmpty()) {
            return Collections.emptyList();
        }

        List<GitHubClientPort.PrReviewInlineComment> list = new ArrayList<>();
        Set<String> seenPositions = new HashSet<>();

        for (AffectedDocumentResultDto item : affectedDocs) {
            String filePath = item.relatedFilePath();
            Integer line = (item.startLine() != null && item.startLine() > 0) ? item.startLine() : 1;
            String key = filePath + ":" + line;

            if (StringUtils.hasText(filePath) && seenPositions.add(key)) {
                StringBuilder body = new StringBuilder();
                body.append("⚠️ **LivingDocs Code-Review Bot**: Phát hiện sai lệch tài liệu tại phương thức `")
                        .append(item.methodName() != null ? item.methodName() : "thành phần mã nguồn")
                        .append("` (")
                        .append(item.changeType() != null ? item.changeType() : "MODIFIED")
                        .append(").\n\n");
                body.append("- **Tài liệu liên kết**: `").append(item.documentTitle() != null ? item.documentTitle() : "Tài liệu kỹ thuật").append("` (`")
                        .append(item.documentPath() != null ? item.documentPath() : "docs/").append("`)\n");
                if (StringUtils.hasText(item.details())) {
                    body.append("- **Chi tiết sai lệch**: ").append(item.details()).append("\n");
                }
                body.append("\n**Đề xuất bản vá Javadoc/Tài liệu (Nhấn Commit suggestion để áp dụng trực tiếp trên GitHub):**\n");
                body.append("```suggestion\n");
                body.append("    /**\n");
                body.append("     * ").append(item.details() != null ? item.details().replace("\n", " ") : "Cập nhật đặc tả phương thức theo tài liệu LivingDocs").append("\n");
                body.append("     * @see ").append(item.documentPath() != null ? item.documentPath() : "docs/").append("\n");
                if (StringUtils.hasText(item.newSignature())) {
                    body.append("     * ").append(item.newSignature()).append("\n");
                }
                body.append("     */\n");
                body.append("```\n");

                list.add(new GitHubClientPort.PrReviewInlineComment(
                        filePath,
                        line,
                        "RIGHT",
                        body.toString()
                ));
            }
        }

        return list;
    }

    private String buildPrDriftCommentMarkdown(int prNumber, List<AffectedDocumentResultDto> affectedDocs,
            AstDiffRequestDto diffRequest, List<DocumentChangeAlertEntity> savedAlerts) {
        StringBuilder sb = new StringBuilder();
        sb.append(BOT_MARKER).append("\n");
        sb.append("## 🚨 LivingDocs — Cảnh Báo Trôi Dạt Tài Liệu (Documentation Drift Alert)\n\n");
        sb.append(String.format("Phân tích AST tự động cho **Pull Request #%d** (Commit: `%s`):\n\n",
                prNumber, diffRequest != null && diffRequest.head_commit_hash() != null ? diffRequest.head_commit_hash()
                        : "HEAD"));

        Long firstAlertId = (savedAlerts != null && !savedAlerts.isEmpty())
                ? savedAlerts.get(0).getAlertId()
                : null;
        String defaultAlertUrl = firstAlertId != null
                ? String.format("%s/canh-bao-sai-lech?alertId=%d", frontendUrl, firstAlertId)
                : String.format("%s/canh-bao-sai-lech", frontendUrl);

        if (affectedDocs == null || affectedDocs.isEmpty()) {
            sb.append(
                    "> ✨ **Không phát hiện sự sai lệch tài liệu nào!** Các hàm được thêm mới hoặc giữ nguyên chữ ký tương thích với tài liệu hiện tại.\n\n");
            sb.append(String.format(
                    "[![LivingDocs Web App](https://img.shields.io/badge/LivingDocs-Mở_Giao_Diện_Web-10b981?style=for-the-badge&logo=googledocs&logoColor=white)](%s/canh-bao-sai-lech)\n\n",
                    frontendUrl));
            sb.append("---\n*🤖 Báo cáo được tự động cập nhật bởi **LivingDocs CI/CD Bot**.*");
            return sb.toString();
        }

        // 1. Bảng tổng hợp mức độ sai lệch
        long criticalCount = affectedDocs.stream().filter(d -> "CRITICAL".equalsIgnoreCase(d.severity())).count();
        long highCount = affectedDocs.stream().filter(d -> "HIGH".equalsIgnoreCase(d.severity())).count();
        long mediumCount = affectedDocs.stream().filter(d -> "MEDIUM".equalsIgnoreCase(d.severity())).count();
        long lowCount = affectedDocs.stream().filter(d -> "LOW".equalsIgnoreCase(d.severity())).count();

        sb.append("### 📊 Bảng tổng hợp mức độ sai lệch\n\n");
        sb.append("| Mức độ nghiêm trọng | Số lượng | Hành động bắt buộc |\n");
        sb.append("| :--- | :---: | :--- |\n");
        sb.append(String.format(
                "| 🔴 **CRITICAL** | `%d` | Hàm bị xóa hoặc đổi tên làm gãy tài liệu, cần cập nhật ngay |\n",
                criticalCount));
        sb.append(String.format("| 🟠 **HIGH** | `%d` | Chữ ký tham số hoặc kiểu trả về thay đổi |\n", highCount));
        sb.append(
                String.format("| 🟡 **MEDIUM** | `%d` | Logic nội bộ hoặc cấu trúc thay đổi đáng kể |\n", mediumCount));
        sb.append(String.format("| 🔵 **LOW** | `%d` | Hàm mới được thêm vào, bổ sung tài liệu nếu cần |\n", lowCount));
        sb.append(String.format("| 📌 **Tổng cộng** | **`%d`** | **Cần xem xét trước khi Merge PR** |\n\n",
                affectedDocs.size()));

        // 2. Danh sách tài liệu bị ảnh hưởng, tên hàm thay đổi và nút dẫn link tới
        // trang web LivingDocs
        sb.append("### 📑 Danh sách tài liệu và hàm bị ảnh hưởng\n\n");
        sb.append("| Mức độ | Tài liệu liên kết | Hàm thay đổi | Loại thay đổi | Chi tiết thay đổi | Thao tác |\n");
        sb.append("| :---: | :--- | :--- | :---: | :--- | :---: |\n");

        Map<Long, Long> docIdToAlertId = new HashMap<>();
        if (savedAlerts != null) {
            for (DocumentChangeAlertEntity alert : savedAlerts) {
                if (alert.getDocumentId() != null && alert.getAlertId() != null) {
                    docIdToAlertId.putIfAbsent(alert.getDocumentId(), alert.getAlertId());
                }
            }
        }

        for (AffectedDocumentResultDto item : affectedDocs) {
            String badge = switch (item.severity() != null ? item.severity().toUpperCase() : "MEDIUM") {
                case "CRITICAL" -> "🔴 **CRITICAL**";
                case "HIGH" -> "🟠 **HIGH**";
                case "MEDIUM" -> "🟡 **MEDIUM**";
                default -> "🔵 **LOW**";
            };

            Long matchedAlertId = item.documentId() != null ? docIdToAlertId.get(item.documentId()) : null;
            String deepLinkUrl = matchedAlertId != null
                    ? String.format("%s/canh-bao-sai-lech?alertId=%d", frontendUrl, matchedAlertId)
                    : defaultAlertUrl;

            String docTitle = item.documentTitle() != null ? item.documentTitle() : "Tài liệu liên kết";
            String docPath = item.documentPath() != null ? item.documentPath() : item.relatedFilePath();
            String docLink = String.format("[%s](%s)<br>`%s`", docTitle, deepLinkUrl, docPath);

            String actionBtn = String.format("[🔍 Xử lý sai lệch](%s)", deepLinkUrl);

            String detailsClean = item.details() != null ? item.details().replace("\n", " ") : "-";

            sb.append(String.format("| %s | %s | `%s` | `%s` | %s | %s |\n",
                    badge,
                    docLink,
                    item.methodName() != null ? item.methodName() : "-",
                    item.changeType() != null ? item.changeType() : "-",
                    detailsClean,
                    actionBtn));
        }

        // 3. Khối hướng dẫn hành động & Nút dẫn link tới LivingDocs Web
        sb.append("\n### 🛠️ Hành động đề xuất cho Developer & Reviewer:\n");
        sb.append(
                "1. ⚠️ **Reviewer:** Yêu cầu cập nhật tài liệu kỹ thuật trước khi chấp thuận **Merge** Pull Request này.\n");
        sb.append(
                "2. 🤖 **Developer:** Mở ứng dụng LivingDocs để xem đề xuất cập nhật tự động bằng AI (Auto-Update Document):\n\n");
        sb.append(String.format(
                "[![LivingDocs Web App](https://img.shields.io/badge/LivingDocs-Xử_Lý_Sai_Lệch_Ngay-2563eb?style=for-the-badge&logo=googledocs&logoColor=white)](%s)\n\n",
                defaultAlertUrl));
        sb.append(
                "---\n*🤖 Báo cáo được tự động đăng và cập nhật bởi **LivingDocs CI/CD Bot** mỗi khi PR nhận commit mới (synchronize).*");

        return sb.toString();
    }

    private boolean isDocumentRelatedToPath(DocumentEntity doc, String filePath, String className) {
        if (doc.getTargetPath() != null && doc.getTargetPath().contains(filePath)) {
            return true;
        }
        if (className != null && doc.getTitle() != null
                && doc.getTitle().toLowerCase().contains(className.toLowerCase())) {
            return true;
        }
        return false;
    }

    private String resolveGitHubToken(RepositoryEntity repo) {
        if (repo.getConnectionId() != null) {
            Optional<GitHubConnectionEntity> connOpt = connectionRepository.findById(repo.getConnectionId());
            if (connOpt.isPresent() && connOpt.get().getAccessTokenEncrypted() != null) {
                return connOpt.get().getAccessTokenEncrypted();
            }
        }
        return System.getenv("GITHUB_TOKEN");
    }
}
