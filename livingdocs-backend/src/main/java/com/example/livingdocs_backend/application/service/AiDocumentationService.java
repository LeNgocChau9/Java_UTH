package com.example.livingdocs_backend.application.service;

import com.example.livingdocs_backend.application.dto.CreateDocumentRequest;
import com.example.livingdocs_backend.application.dto.DocumentResponse;
import com.example.livingdocs_backend.application.dto.UpdateDocumentRequest;
import com.example.livingdocs_backend.domain.model.Document;
import com.example.livingdocs_backend.domain.repository.DocumentRepositoryPort;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import com.example.livingdocs_backend.application.dto.ai.AiDocGenerateRequestDto;
import com.example.livingdocs_backend.application.dto.ai.AiDocGenerateResponseDto;
import com.example.livingdocs_backend.application.dto.github.GitHubFileDto;
import com.example.livingdocs_backend.application.port.AiDocumentationServicePort;
import com.example.livingdocs_backend.application.port.CodeIndexServicePort;
import com.example.livingdocs_backend.application.port.DocumentServicePort;
import com.example.livingdocs_backend.application.port.GitHubClientPort;
import com.example.livingdocs_backend.domain.model.CodeEntity;
import com.example.livingdocs_backend.domain.repository.CodeEntityRepositoryPort;
import com.example.livingdocs_backend.infrastructure.persistence.entity.DocCodeLinkEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.DocTemplate;
import com.example.livingdocs_backend.infrastructure.persistence.entity.GitHubConnectionEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.RepositoryEntity;
import com.example.livingdocs_backend.infrastructure.persistence.repository.DocTemplateRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocCodeLinkRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataGitHubConnectionRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataRepositoryRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataAdminSettingRepository;
import com.example.livingdocs_backend.infrastructure.ai.GeminiDirectClient;
import com.example.livingdocs_backend.infrastructure.security.TenantAccessService;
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
import java.util.stream.Collectors;

/**
 * Service điều phối sinh tài liệu AI theo 3 phạm vi (FILE, PACKAGE, REPOSITORY):
 * 1. FILE: Lấy mã nguồn 1 file, trích xuất/tải AST entities, gọi FastAPI /v1/docs/generate,
 *    lưu vào bảng documents & document_versions (DRAFT) và bảng doc_code_links.
 * 2. PACKAGE: Quét tất cả file trong package/thư mục, tổng hợp thành tài liệu mô-đun,
 *    lưu vào documents, document_versions và doc_code_links.
 * 3. REPOSITORY: Sinh tài liệu README hoặc kiến trúc toàn bộ hệ thống trên toàn repo,
 *    lưu vào documents, document_versions và doc_code_links.
 */
@Slf4j
@Service
public class AiDocumentationService implements AiDocumentationServicePort {

    public static final String SCOPE_FILE = "FILE";
    public static final String SCOPE_PACKAGE = "PACKAGE";
    public static final String SCOPE_REPOSITORY = "REPOSITORY";

    private final RestClient restClient;
    private final DocumentServicePort documentServicePort;
    private final CodeEntityRepositoryPort codeEntityRepository;
    private final CodeIndexServicePort codeIndexService;
    private final SpringDataDocCodeLinkRepository docCodeLinkRepository;
    private final SpringDataRepositoryRepository repositoryRepository;
    private final SpringDataGitHubConnectionRepository gitHubConnectionRepository;
    private final DocTemplateRepository docTemplateRepository;
    private final GitHubClientPort gitHubClient;

    @Autowired(required = false)
    private SpringDataAdminSettingRepository adminSettingRepository;

    @Autowired(required = false)
    private AiRuntimeConfigService aiRuntimeConfigService;

    @Autowired(required = false)
    private GeminiDirectClient geminiDirectClient;

    @Autowired(required = false)
    private TenantAccessService tenantAccessService;

    @Autowired(required = false)
    private DocumentRepositoryPort documentRepositoryPort;

    public AiDocumentationService(
            @Value("${ai.engine.url:http://localhost:8000}") String aiEngineUrl
    ) {
        this(
                RestClient.builder().baseUrl(aiEngineUrl).requestFactory(new org.springframework.http.client.JdkClientHttpRequestFactory(java.net.http.HttpClient.newBuilder().version(java.net.http.HttpClient.Version.HTTP_1_1).connectTimeout(java.time.Duration.ofSeconds(10)).build())).build(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null
        );
    }

    @Autowired
    public AiDocumentationService(
            @Value("${ai.engine.url:http://localhost:8000}") String aiEngineUrl,
            DocumentServicePort documentServicePort,
            CodeEntityRepositoryPort codeEntityRepository,
            CodeIndexServicePort codeIndexService,
            SpringDataDocCodeLinkRepository docCodeLinkRepository,
            SpringDataRepositoryRepository repositoryRepository,
            SpringDataGitHubConnectionRepository gitHubConnectionRepository,
            DocTemplateRepository docTemplateRepository,
            GitHubClientPort gitHubClient
    ) {
        this(
                RestClient.builder().baseUrl(aiEngineUrl).requestFactory(new org.springframework.http.client.JdkClientHttpRequestFactory(java.net.http.HttpClient.newBuilder().version(java.net.http.HttpClient.Version.HTTP_1_1).connectTimeout(java.time.Duration.ofSeconds(10)).build())).build(),
                documentServicePort,
                codeEntityRepository,
                codeIndexService,
                docCodeLinkRepository,
                repositoryRepository,
                gitHubConnectionRepository,
                docTemplateRepository,
                gitHubClient
        );
    }

    public AiDocumentationService(
            RestClient restClient,
            DocumentServicePort documentServicePort,
            CodeEntityRepositoryPort codeEntityRepository,
            CodeIndexServicePort codeIndexService,
            SpringDataDocCodeLinkRepository docCodeLinkRepository,
            SpringDataRepositoryRepository repositoryRepository,
            SpringDataGitHubConnectionRepository gitHubConnectionRepository,
            DocTemplateRepository docTemplateRepository,
            GitHubClientPort gitHubClient
    ) {
        this.restClient = restClient;
        this.documentServicePort = documentServicePort;
        this.codeEntityRepository = codeEntityRepository;
        this.codeIndexService = codeIndexService;
        this.docCodeLinkRepository = docCodeLinkRepository;
        this.repositoryRepository = repositoryRepository;
        this.gitHubConnectionRepository = gitHubConnectionRepository;
        this.docTemplateRepository = docTemplateRepository;
        this.gitHubClient = gitHubClient;
    }

    @Override
    @Transactional
    public AiDocGenerateResponseDto generateDocumentation(AiDocGenerateRequestDto request, Long actorId, String actorRole) {
        if (tenantAccessService != null) {
            if (request.repository_id() != null && request.repository_id() > 0) {
                tenantAccessService.requireRepositoryAccess(request.repository_id());
            } else if (tenantAccessService.currentScope().unassigned()) {
                tenantAccessService.resolveWriteWorkspaceId(null);
            }
        }
        String resolvedScope = normalizeScope(request.scope());
        Long repoId = resolveRepositoryId(request.repository_id());
        RepositoryEntity repoEntity = findRepositoryEntity(repoId, actorId);
        if (repoEntity != null && repoId == null) {
            repoId = repoEntity.getRepositoryId();
        }

        boolean shouldSave = request.save_document() == null || Boolean.TRUE.equals(request.save_document());
        Document canonicalDoc = null;
        if (shouldSave && repoId != null && documentRepositoryPort != null) {
            List<Document> existingDocs = documentRepositoryPort.findByRepoId(repoId);
            if (existingDocs == null || existingDocs.isEmpty()) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Kho lưu trữ chưa được khởi tạo tài liệu gốc. Vui lòng Tự nhập thủ công hoặc Liên kết Google Docs / Confluence trước khi dùng AI."
                );
            }
            canonicalDoc = existingDocs.stream()
                    .filter(d -> !Boolean.TRUE.equals(d.getIsFrozen()))
                    .findFirst()
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.FORBIDDEN,
                            "Tài liệu của kho lưu trữ đã bị đóng băng do kho GitHub cũ của nhóm đã hủy liên kết."
                    ));
        }

        String branch = StringUtils.hasText(request.branch())
                ? request.branch().trim()
                : (repoEntity != null && StringUtils.hasText(repoEntity.getDefaultBranch()) ? repoEntity.getDefaultBranch() : "main");

        Long templateId = resolveTemplateId(request.template_id(), request.template_type(), resolvedScope);
        String templateType = resolveTemplateType(request.template_type(), templateId, resolvedScope);

        log.info("[AiDocService] Điều phối sinh tài liệu AI: scope={}, repoId={}, targetPath={}, filePath={}, template={}",
                resolvedScope, repoId, request.target_path(), request.file_path(), templateType);

        ScopeOrchestrationContext context = switch (resolvedScope) {
            case SCOPE_PACKAGE -> buildPackageScopeContext(request, repoEntity, repoId, branch, templateType, actorId);
            case SCOPE_REPOSITORY -> buildRepositoryScopeContext(request, repoEntity, repoId, branch, templateType, actorId);
            default -> buildFileScopeContext(request, repoEntity, repoId, branch, templateType, actorId);
        };

        // Gọi FastAPI (/v1/docs/generate) hoặc chế độ dự phòng thông minh theo đúng phạm vi
        AiDocGenerateResponseDto aiEngineResult = invokeAiEngineOrFallback(context, resolvedScope, request.provider());

        String generatedMarkdown = (aiEngineResult != null && StringUtils.hasText(aiEngineResult.generated_content()))
                ? aiEngineResult.generated_content()
                : buildScopeFallbackMarkdown(context, resolvedScope);

        // Nếu có ghi chú bổ sung từ người dùng và nội dung chưa đề cập, đính kèm mục chú thích nghiệp vụ
        if (StringUtils.hasText(request.note()) && !generatedMarkdown.contains(request.note().trim())) {
            generatedMarkdown = generatedMarkdown + "\n\n---\n> **Ghi chú nghiệp vụ bổ sung:** " + request.note().trim() + "\n";
        }

        DocumentResponse createdDoc = null;
        int linkedCount = 0;

        if (shouldSave && documentServicePort != null && repoId != null) {
            String effectiveRole = StringUtils.hasText(actorRole) ? actorRole : "AI";
            if (canonicalDoc != null) {
                UpdateDocumentRequest updateReq = UpdateDocumentRequest.builder()
                        .content(generatedMarkdown)
                        .actorRole(effectiveRole)
                        .triggerType("AI_GENERATION_" + resolvedScope)
                        .build();
                createdDoc = documentServicePort.updateDocument(canonicalDoc.getDocId(), updateReq, actorId, effectiveRole);
            } else {
                CreateDocumentRequest createReq = CreateDocumentRequest.builder()
                        .repoId(repoId)
                        .title(context.documentTitle)
                        .targetPath(context.documentTargetPath)
                        .content(generatedMarkdown)
                        .actorRole(effectiveRole)
                        .triggerType("AI_GENERATION_" + resolvedScope)
                        .templateId(templateId)
                        .build();

                createdDoc = documentServicePort.createDocument(createReq, actorId, effectiveRole);
            }

            // Lưu liên kết giữa tài liệu vừa cập nhật và các thực thể code vào bảng doc_code_links
            if (createdDoc != null && createdDoc.getDocId() != null) {
                linkedCount = saveDocCodeLinks(createdDoc.getDocId(), context, resolvedScope);
            }
        }

        String contentHash = (createdDoc != null && createdDoc.getLatestVersion() != null)
                ? createdDoc.getLatestVersion().getHash()
                : null;

        List<AiDocGenerateResponseDto.GroundingEvidenceDto> evidences = buildGroundingEvidences(
                aiEngineResult != null ? aiEngineResult.grounding_evidence() : null,
                context
        );

        return AiDocGenerateResponseDto.builder()
                .docId(createdDoc != null ? createdDoc.getDocId() : null)
                .repoId(repoId)
                .title(createdDoc != null ? createdDoc.getTitle() : context.documentTitle)
                .targetPath(createdDoc != null ? createdDoc.getTargetPath() : context.documentTargetPath)
                .scope(resolvedScope)
                .documentStatus(createdDoc != null && createdDoc.getStatus() != null ? createdDoc.getStatus().name() : "DRAFT")
                .currentVersion(createdDoc != null && createdDoc.getCurrentVersion() != null ? createdDoc.getCurrentVersion() : 1)
                .content(generatedMarkdown)
                .contentHash(contentHash)
                .sourceCommit(context.sourceCommit)
                .linkedEntitiesCount(linkedCount)
                .status(aiEngineResult != null && StringUtils.hasText(aiEngineResult.status()) ? aiEngineResult.status() : "success")
                .mode(aiEngineResult != null && StringUtils.hasText(aiEngineResult.mode()) ? aiEngineResult.mode() : "fallback")
                .template_type(templateType)
                .file_path(context.targetSourcePath)
                .generated_content(generatedMarkdown)
                .confidence_score(aiEngineResult != null && aiEngineResult.confidence_score() != null ? aiEngineResult.confidence_score() : 0.96)
                .grounding_evidence(evidences)
                .build();
    }

    /**
     * 1. Phạm vi FILE: Lấy mã nguồn 1 file, bóc tách/tải AST entities của file đó, chuẩn bị gọi FastAPI /v1/docs/generate.
     */
    private ScopeOrchestrationContext buildFileScopeContext(
            AiDocGenerateRequestDto request,
            RepositoryEntity repoEntity,
            Long repoId,
            String branch,
            String templateType,
            Long actorId
    ) {
        String filePath = firstNonBlank(request.file_path(), request.target_path(), "src/main/java/com/example/MainService.java");
        String sourceCode = request.source_code();

        // Tải mã nguồn file từ GitHub nếu chưa truyền trực tiếp trong request
        if (!StringUtils.hasText(sourceCode) && repoEntity != null && gitHubClient != null) {
            sourceCode = fetchFileContentFromGitHub(repoEntity, filePath, branch, actorId);
        }

        // Tìm các thực thể code (CodeEntity) của file này trong DB
        List<CodeEntity> dbEntities = new ArrayList<>();
        if (codeEntityRepository != null && repoId != null) {
            dbEntities = new ArrayList<>(codeEntityRepository.findByRepositoryIdAndFilePath(repoId, filePath));
            // Nếu chưa có trong DB nhưng đã lấy được sourceCode, tự động lập chỉ mục AST
            if (dbEntities.isEmpty() && StringUtils.hasText(sourceCode) && codeIndexService != null) {
                try {
                    dbEntities = new ArrayList<>(codeIndexService.indexFile(repoId, filePath, sourceCode, branch));
                } catch (Exception ex) {
                    log.debug("[AiDocService] Không thể lập chỉ mục AST trực tiếp cho file {}: {}", filePath, ex.getMessage());
                }
            }
        }

        List<AiDocGenerateRequestDto.CodeEntityItemDto> aiEntities = mergeCodeEntityDtos(request.entities(), dbEntities);
        String className = firstNonBlank(
                request.class_name(),
                findPrimaryClassName(dbEntities, aiEntities),
                extractSimpleNameFromPath(filePath)
        );

        String sourceCommit = findCommitHash(dbEntities, "head-commit-verified");
        String docTitle = StringUtils.hasText(request.title())
                ? request.title().trim()
                : String.format("Tài liệu File - %s (%s)", className, templateType);
        String docTargetPath = filePath.endsWith(".md") ? filePath : "docs/files/" + filePath + ".md";

        return new ScopeOrchestrationContext(
                SCOPE_FILE,
                filePath,
                className,
                templateType,
                sourceCode,
                docTitle,
                docTargetPath,
                sourceCommit,
                dbEntities,
                aiEntities,
                List.of(filePath)
        );
    }

    /**
     * 2. Phạm vi PACKAGE: Quét tất cả file trong package/thư mục, tổng hợp AST của toàn bộ class/method trong package.
     */
    private ScopeOrchestrationContext buildPackageScopeContext(
            AiDocGenerateRequestDto request,
            RepositoryEntity repoEntity,
            Long repoId,
            String branch,
            String templateType,
            Long actorId
    ) {
        String rawPackagePath = firstNonBlank(request.target_path(), request.file_path(), "src/main/java");
        final String effectivePrefix = normalizePackagePathPrefix(rawPackagePath);
        String normalizedPrefix = effectivePrefix;

        List<CodeEntity> allRepoEntities = (codeEntityRepository != null && repoId != null)
                ? codeEntityRepository.findByRepositoryId(repoId)
                : Collections.emptyList();

        // Lọc tất cả thực thể thuộc package prefix (hỗ trợ cả đường dẫn thư mục lẫn tên package dấu chấm)
        List<CodeEntity> packageEntities = allRepoEntities.stream()
                .filter(e -> e.getFilePath() != null && matchesPackageScope(e.getFilePath(), rawPackagePath, effectivePrefix))
                .collect(Collectors.toList());

        // Nếu người dùng chọn 1 file cụ thể ở chế độ PACKAGE, lấy thư mục cha của file đó làm package
        if (packageEntities.isEmpty() && rawPackagePath.endsWith(".java") && rawPackagePath.contains("/")) {
            String parentDir = rawPackagePath.substring(0, rawPackagePath.lastIndexOf('/'));
            packageEntities = allRepoEntities.stream()
                    .filter(e -> e.getFilePath() != null && e.getFilePath().startsWith(parentDir))
                    .collect(Collectors.toList());
            if (!packageEntities.isEmpty()) {
                normalizedPrefix = parentDir;
            }
        }

        // Quét thêm danh sách file trong package từ GitHub Tree nếu cần
        List<String> scannedFiles = packageEntities.stream()
                .map(CodeEntity::getFilePath)
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .collect(Collectors.toCollection(ArrayList::new));

        if (scannedFiles.isEmpty() && repoEntity != null && gitHubClient != null) {
            List<GitHubFileDto> treeFiles = fetchRepoTreeFromGitHub(repoEntity, branch, actorId);
            String finalPrefix = normalizedPrefix;
            for (GitHubFileDto f : treeFiles) {
                if (f.path() != null && "blob".equalsIgnoreCase(f.type())
                        && matchesPackageScope(f.path(), rawPackagePath, finalPrefix)) {
                    scannedFiles.add(f.path());
                }
            }
        }

        if (scannedFiles.isEmpty()) {
            scannedFiles.add(normalizedPrefix);
        }

        List<AiDocGenerateRequestDto.CodeEntityItemDto> aiEntities = mergeCodeEntityDtos(request.entities(), packageEntities);

        String packageDisplayName = extractPackageDisplayName(normalizedPrefix);
        String className = firstNonBlank(request.class_name(), "Module " + packageDisplayName);

        // Tổng hợp tóm tắt cấu trúc các file trong package làm ngữ cảnh source_code cho AI Engine
        StringBuilder aggregatedSource = new StringBuilder();
        aggregatedSource.append("// Phạm vi PACKAGE / MODULE: ").append(normalizedPrefix).append("\n");
        aggregatedSource.append("// Tổng số file trong package: ").append(scannedFiles.size()).append("\n");
        for (String fp : scannedFiles) {
            aggregatedSource.append("// - File: ").append(fp).append("\n");
        }

        // Đồ thị phụ thuộc đa tệp (Multi-file Dependency Graph: EXTENDS, IMPLEMENTS, IMPORTS, CALLS)
        aggregatedSource.append("\n// === ĐỒ THỊ PHỤ THUỘC ĐA TỆP (MULTI-FILE DEPENDENCY GRAPH) ===\n");
        Set<String> graphEdges = new LinkedHashSet<>();
        for (CodeEntity e : packageEntities) {
            String cls = StringUtils.hasText(e.getClassName()) ? e.getClassName() : "ModuleClass";
            if (StringUtils.hasText(e.getExtendsClass())) {
                graphEdges.add("// " + cls + " EXTENDS " + e.getExtendsClass());
            }
            if (StringUtils.hasText(e.getImplementsInterfaces())) {
                graphEdges.add("// " + cls + " IMPLEMENTS " + e.getImplementsInterfaces());
            }
            if (StringUtils.hasText(e.getCallTargets())) {
                for (String ct : e.getCallTargets().split(",")) {
                    if (StringUtils.hasText(ct)) {
                        graphEdges.add("// " + cls + (StringUtils.hasText(e.getMethodName()) ? "." + e.getMethodName() : "") + " CALLS " + ct.trim());
                    }
                }
            }
            if (StringUtils.hasText(e.getImports())) {
                for (String imp : e.getImports().split(",")) {
                    if (StringUtils.hasText(imp) && (imp.contains(packageDisplayName) || imp.contains("com.example"))) {
                        graphEdges.add("// " + cls + " IMPORTS " + imp.trim());
                    }
                }
            }
        }
        graphEdges.stream().limit(60).forEach(edge -> aggregatedSource.append(edge).append("\n"));
        aggregatedSource.append("\n// YÊU CẦU ĐẶC BIỆT: Tự động chèn ít nhất 3 sơ đồ Mermaid chuẩn (flowchart TD, sequenceDiagram, classDiagram) phản ánh kiến trúc và đồ thị gọi hàm.\n");

        if (StringUtils.hasText(request.source_code())) {
            aggregatedSource.append("\n").append(request.source_code());
        }

        String sourceCommit = findCommitHash(packageEntities, "head-commit-verified");
        String docTitle = StringUtils.hasText(request.title())
                ? request.title().trim()
                : String.format("Tài liệu Mô-đun (Package) - %s", packageDisplayName);
        String cleanTarget = normalizedPrefix.replaceAll("^/+|/+$", "");
        String docTargetPath = "docs/modules/" + (cleanTarget.isEmpty() ? packageDisplayName : cleanTarget) + "/MODULE.md";

        return new ScopeOrchestrationContext(
                SCOPE_PACKAGE,
                normalizedPrefix,
                className,
                templateType,
                aggregatedSource.toString(),
                docTitle,
                docTargetPath,
                sourceCommit,
                packageEntities,
                aiEntities,
                scannedFiles
        );
    }

    /**
     * 3. Phạm vi REPOSITORY: Quét toàn bộ kho lưu trữ để sinh tài liệu README hoặc kiến trúc toàn bộ hệ thống.
     */
    private ScopeOrchestrationContext buildRepositoryScopeContext(
            AiDocGenerateRequestDto request,
            RepositoryEntity repoEntity,
            Long repoId,
            String branch,
            String templateType,
            Long actorId
    ) {
        String repoFullName = repoEntity != null && StringUtils.hasText(repoEntity.getRepoFullName())
                ? repoEntity.getRepoFullName()
                : firstNonBlank(request.target_path(), request.file_path(), "LivingDocs-Repository");
        String repoShortName = repoEntity != null && StringUtils.hasText(repoEntity.getRepoName())
                ? repoEntity.getRepoName()
                : (repoFullName.contains("/") ? repoFullName.substring(repoFullName.indexOf('/') + 1) : repoFullName);

        List<CodeEntity> repoEntities = (codeEntityRepository != null && repoId != null)
                ? codeEntityRepository.findByRepositoryId(repoId)
                : Collections.emptyList();

        List<String> scannedFiles = repoEntities.stream()
                .map(CodeEntity::getFilePath)
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .collect(Collectors.toCollection(ArrayList::new));

        if (repoEntity != null && gitHubClient != null) {
            List<GitHubFileDto> treeFiles = fetchRepoTreeFromGitHub(repoEntity, branch, actorId);
            for (GitHubFileDto f : treeFiles) {
                if (f.path() != null && "blob".equalsIgnoreCase(f.type()) && !scannedFiles.contains(f.path())) {
                    scannedFiles.add(f.path());
                }
            }
        }

        if (scannedFiles.isEmpty()) {
            scannedFiles.add("README.md");
        }

        List<AiDocGenerateRequestDto.CodeEntityItemDto> aiEntities = mergeCodeEntityDtos(request.entities(), repoEntities);

        StringBuilder repoArchitectureSummary = new StringBuilder();
        repoArchitectureSummary.append("// Phạm vi TOÀN REPOSITORY: ").append(repoFullName).append(" (Branch: ").append(branch).append(")\n");
        repoArchitectureSummary.append("// Tổng số file quét được: ").append(scannedFiles.size()).append("\n");
        repoArchitectureSummary.append("// Tổng số thực thể AST: ").append(repoEntities.size()).append("\n");
        scannedFiles.stream().limit(50).forEach(fp -> repoArchitectureSummary.append("// - ").append(fp).append("\n"));

        // Đồ thị phụ thuộc đa tệp toàn kho (Multi-file Dependency Graph: CORE CALLS & IMPORTS)
        repoArchitectureSummary.append("\n// === ĐỒ THỊ PHỤ THUỘC ĐA TỆP TOÀN KHO (CORE CALLS & IMPORTS) ===\n");
        Set<String> repoEdges = new LinkedHashSet<>();
        for (CodeEntity e : repoEntities) {
            String cls = StringUtils.hasText(e.getClassName()) ? e.getClassName() : "Component";
            if (StringUtils.hasText(e.getExtendsClass())) {
                repoEdges.add("// " + cls + " EXTENDS " + e.getExtendsClass());
            }
            if (StringUtils.hasText(e.getImplementsInterfaces())) {
                repoEdges.add("// " + cls + " IMPLEMENTS " + e.getImplementsInterfaces());
            }
            if (StringUtils.hasText(e.getCallTargets())) {
                for (String ct : e.getCallTargets().split(",")) {
                    if (StringUtils.hasText(ct)) {
                        repoEdges.add("// " + cls + (StringUtils.hasText(e.getMethodName()) ? "." + e.getMethodName() : "") + " CALLS " + ct.trim());
                    }
                }
            }
        }
        repoEdges.stream().limit(60).forEach(edge -> repoArchitectureSummary.append(edge).append("\n"));
        repoArchitectureSummary.append("\n// YÊU CẦU ĐẶC BIỆT: Tự động chèn sơ đồ Mermaid chuẩn (flowchart TD cho kiến trúc phân tầng, sequenceDiagram cho quy trình, erDiagram cho mô hình dữ liệu).\n");

        if (StringUtils.hasText(request.source_code())) {
            repoArchitectureSummary.append("\n").append(request.source_code());
        }

        String sourceCommit = findCommitHash(repoEntities, "head-commit-verified");
        boolean isArchitecture = "ADR".equalsIgnoreCase(templateType) || "ARCHITECTURE".equalsIgnoreCase(templateType);
        String docTitle = StringUtils.hasText(request.title())
                ? request.title().trim()
                : (isArchitecture
                ? String.format("Kiến trúc Hệ thống Toàn diện - %s", repoShortName)
                : String.format("README & Tổng quan Kiến trúc - %s", repoShortName));
        String docTargetPath = isArchitecture ? "docs/ARCHITECTURE.md" : "README.md";

        return new ScopeOrchestrationContext(
                SCOPE_REPOSITORY,
                repoFullName,
                repoShortName,
                templateType,
                repoArchitectureSummary.toString(),
                docTitle,
                docTargetPath,
                sourceCommit,
                repoEntities,
                aiEntities,
                scannedFiles
        );
    }

    /**
     * Gửi payload tới FastAPI (/v1/docs/generate), nếu không kết nối được thì chuyển sang chế độ tổng hợp AST dự phòng.
     */
    private AiDocGenerateResponseDto invokeAiEngineOrFallback(ScopeOrchestrationContext context, String scope, String provider) {
        List<AiDocGenerateRequestDto.CodeEntityItemDto> limitedEntities = context.aiEntities != null && context.aiEntities.size() > 60
                ? context.aiEntities.subList(0, 60)
                : context.aiEntities;

        Map<String, Object> fastApiPayload = new HashMap<>();
        fastApiPayload.put("template_type", context.templateType);
        fastApiPayload.put("file_path", context.targetSourcePath);
        fastApiPayload.put("class_name", context.primaryName);
        fastApiPayload.put("source_code", context.sourceCode);
        fastApiPayload.put("entities", limitedEntities != null ? limitedEntities : Collections.emptyList());
        if (aiRuntimeConfigService != null) {
            aiRuntimeConfigService.applyRuntimeSettings(fastApiPayload);
        }
        if (StringUtils.hasText(provider)) {
            fastApiPayload.put("provider", provider.trim());
        }

        log.info("[AiDocService] Gửi yêu cầu sinh tài liệu sang AI Engine (/v1/docs/generate) [scope={}, target={}]",
                scope, context.targetSourcePath);

        try {
            AiDocGenerateResponseDto response = restClient.post()
                    .uri("/v1/docs/generate")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(fastApiPayload)
                    .retrieve()
                    .body(AiDocGenerateResponseDto.class);

            if (response != null && StringUtils.hasText(response.generated_content())) {
                return response;
            }
        } catch (Exception ex) {
            log.warn("[AiDocService] Không thể kết nối AI Engine (/v1/docs/generate) cho scope={}: {}. Chuyển sang kích hoạt Google Gemini Cloud...",
                    scope, ex.getMessage());
        }

        // Ưu tiên gọi trực tiếp Google Gemini Cloud API nếu AI Engine FastAPI offline (Render production)
        if (geminiDirectClient != null && geminiDirectClient.isAvailable()) {
            try {
                log.info("[AiDocService] Kích hoạt Google Gemini Direct Client cho scope={}, target={}", scope, context.targetSourcePath);
                var geminiContent = geminiDirectClient.generateTechnicalDoc(
                        context.templateType,
                        context.primaryName,
                        context.targetSourcePath,
                        context.sourceCommit,
                        limitedEntities,
                        context.sourceCode,
                        context.documentTitle
                );
                if (geminiContent.isPresent() && StringUtils.hasText(geminiContent.get())) {
                    String md = geminiContent.get();
                    return AiDocGenerateResponseDto.builder()
                            .status("success")
                            .mode("gemini_cloud")
                            .template_type(context.templateType)
                            .file_path(context.targetSourcePath)
                            .generated_content(md)
                            .confidence_score(calculateRealConfidenceScore(md, context.aiEntities))
                            .grounding_evidence(Collections.emptyList())
                            .build();
                }
            } catch (Exception e) {
                log.warn("[AiDocService] Lỗi khi sinh tài liệu qua Gemini Direct: {}. Sử dụng bộ tổng hợp AST dự phòng.", e.getMessage());
            }
        }

        String fallbackMarkdown = buildScopeFallbackMarkdown(context, scope);
        return AiDocGenerateResponseDto.builder()
                .status("success")
                .mode("fallback")
                .template_type(context.templateType)
                .file_path(context.targetSourcePath)
                .generated_content(fallbackMarkdown)
                .confidence_score(calculateRealConfidenceScore(fallbackMarkdown, context.aiEntities))
                .grounding_evidence(Collections.emptyList())
                .build();
    }

    private double calculateRealConfidenceScore(String markdown, List<AiDocGenerateRequestDto.CodeEntityItemDto> entities) {
        if (!StringUtils.hasText(markdown) || entities == null || entities.isEmpty()) {
            return StringUtils.hasText(markdown) && markdown.length() > 200 ? 0.85 : 0.50;
        }
        long matched = entities.stream()
                .filter(e -> {
                    String name = e.method_name() != null ? e.method_name() : e.class_name();
                    return name != null && markdown.contains(name);
                })
                .count();
        double ratio = (double) matched / entities.size();
        return Math.round(Math.max(0.10, Math.min(1.0, ratio)) * 100.0) / 100.0;
    }

    /**
     * Lưu các bản ghi liên kết giữa tài liệu vừa tạo và các thực thể code vào bảng doc_code_links.
     */
    private int saveDocCodeLinks(Long documentId, ScopeOrchestrationContext context, String scope) {
        if (docCodeLinkRepository == null || documentId == null) {
            return 0;
        }

        List<DocCodeLinkEntity> linksToSave = new ArrayList<>();
        Set<String> deduplicationKeys = new HashSet<>();
        Instant now = Instant.now();

        if (context.dbEntities != null && !context.dbEntities.isEmpty()) {
            for (CodeEntity entity : context.dbEntities) {
                String fp = StringUtils.hasText(entity.getFilePath()) ? entity.getFilePath() : context.targetSourcePath;
                String cn = entity.getClassName();
                String mn = entity.getMethodName();
                String key = fp + "#" + (cn != null ? cn : "") + "#" + (mn != null ? mn : "");
                if (deduplicationKeys.add(key)) {
                    linksToSave.add(DocCodeLinkEntity.builder()
                            .documentId(documentId)
                            .entityId(entity.getEntityId())
                            .filePath(fp)
                            .className(cn)
                            .methodName(mn)
                            .createdAt(now)
                            .build());
                }
            }
        } else if (context.aiEntities != null && !context.aiEntities.isEmpty()) {
            for (AiDocGenerateRequestDto.CodeEntityItemDto item : context.aiEntities) {
                String fp = context.targetSourcePath;
                String cn = StringUtils.hasText(item.class_name()) ? item.class_name() : context.primaryName;
                String mn = item.method_name();
                String key = fp + "#" + (cn != null ? cn : "") + "#" + (mn != null ? mn : "");
                if (deduplicationKeys.add(key)) {
                    linksToSave.add(DocCodeLinkEntity.builder()
                            .documentId(documentId)
                            .entityId(null)
                            .filePath(fp)
                            .className(cn)
                            .methodName(mn)
                            .createdAt(now)
                            .build());
                }
            }
        }

        // Bổ sung liên kết cấp file/module nếu chưa có thực thể chi tiết
        if (linksToSave.isEmpty()) {
            if (context.scannedFiles != null && !context.scannedFiles.isEmpty()) {
                for (String fp : context.scannedFiles) {
                    if (deduplicationKeys.add(fp + "##")) {
                        linksToSave.add(DocCodeLinkEntity.builder()
                                .documentId(documentId)
                                .entityId(null)
                                .filePath(fp)
                                .className(context.primaryName)
                                .methodName(null)
                                .createdAt(now)
                                .build());
                    }
                }
            } else {
                linksToSave.add(DocCodeLinkEntity.builder()
                        .documentId(documentId)
                        .entityId(null)
                        .filePath(context.targetSourcePath)
                        .className(context.primaryName)
                        .methodName(null)
                        .createdAt(now)
                        .build());
            }
        }

        List<DocCodeLinkEntity> saved = docCodeLinkRepository.saveAll(linksToSave);
        if (codeEntityRepository != null && context.dbEntities != null && !context.dbEntities.isEmpty()) {
            List<CodeEntity> toMarkDocumented = new ArrayList<>();
            for (CodeEntity entity : context.dbEntities) {
                if (entity.getEntityId() != null && !"DOCUMENTED".equalsIgnoreCase(entity.getDocStatus())) {
                    entity.setDocStatus("DOCUMENTED");
                    toMarkDocumented.add(entity);
                }
            }
            if (!toMarkDocumented.isEmpty()) {
                try {
                    codeEntityRepository.saveAll(toMarkDocumented);
                } catch (Exception ex) {
                    log.warn("[AiDocService] Không thể cập nhật doc_status=DOCUMENTED cho {} thực thể: {}",
                            toMarkDocumented.size(), ex.getMessage());
                }
            }
        }
        log.info("[AiDocService] Đã lưu {} liên kết vào bảng doc_code_links cho documentId={} (scope={})",
                saved.size(), documentId, scope);
        return saved.size();
    }

    private String buildScopeFallbackMarkdown(ScopeOrchestrationContext ctx, String scope) {
        StringBuilder sb = new StringBuilder();

        if (SCOPE_PACKAGE.equals(scope)) {
            sb.append("# Tài liệu Mô-đun (Package): ").append(ctx.primaryName).append("\n\n");
            sb.append("> **Phạm vi sinh tài liệu:** `PACKAGE` (Toàn bộ mô-đun / gói mã nguồn)  \n");
            sb.append("> **Đường dẫn Package:** `").append(ctx.targetSourcePath).append("`  \n");
            sb.append("> **Mẫu tài liệu:** `").append(ctx.templateType).append("`  \n");
            sb.append("> **Số lượng file quét được:** ").append(ctx.scannedFiles.size()).append(" files  \n");
            sb.append("> **Số lượng thực thể AST:** ").append(ctx.aiEntities.size()).append(" entities\n\n");

            sb.append("## 1. Tổng quan Kiến trúc Mô-đun\n");
            sb.append("Mô-đun `").append(ctx.primaryName).append("` tại đường dẫn `").append(ctx.targetSourcePath)
                    .append("` đóng vai trò xử lý nghiệp vụ cốt lõi và điều phối luồng dữ liệu giữa các thành phần trong gói.\n\n");

            sb.append("## 2. Sơ đồ Kiến trúc & Đồ thị Luồng Gọi Hàm (Mermaid)\n\n");
            sb.append("### 2.1. Sơ đồ luồng điều phối gói (Flowchart)\n");
            sb.append("```mermaid\n");
            sb.append("flowchart TD\n");
            sb.append("    Client[\"Client / Web Dashboard\"] --> Controller[\"Tầng Điều Phối (Controller)\"]\n");
            sb.append("    Controller --> Service[\"Tầng Nghiệp Vụ (Service)\"]\n");
            sb.append("    Service --> Repo[\"Tầng Truy Xuất CSDL (Repository)\"]\n");
            sb.append("    Repo --> DB[(\"PostgreSQL Database\")]\n");
            sb.append("```\n\n");

            sb.append("### 2.2. Sơ đồ tương tác tuần tự (Sequence Diagram)\n");
            sb.append("```mermaid\n");
            sb.append("sequenceDiagram\n");
            sb.append("    autonumber\n");
            sb.append("    actor User as Người dùng / API Client\n");
            sb.append("    participant Ctrl as Controller\n");
            sb.append("    participant Svc as Service Layer\n");
            sb.append("    participant Repo as Repository Port\n");
            sb.append("    participant DB as Database\n\n");
            sb.append("    User->>Ctrl: Gửi yêu cầu nghiệp vụ\n");
            sb.append("    Ctrl->>Svc: Điều phối xử lý nghiệp vụ\n");
            sb.append("    Svc->>Repo: Truy vấn / Lưu trữ dữ liệu\n");
            sb.append("    Repo->>DB: Thực thi câu lệnh SQL\n");
            sb.append("    DB-->>Repo: Trả về kết quả\n");
            sb.append("    Repo-->>Svc: Trả về Entity\n");
            sb.append("    Svc-->>Ctrl: Trả về DTO kết quả\n");
            sb.append("    Ctrl-->>User: Phản hồi 200 OK\n");
            sb.append("```\n\n");

            sb.append("### 2.3. Sơ đồ cấu trúc lớp & quan hệ (Class Diagram)\n");
            sb.append("```mermaid\n");
            sb.append("classDiagram\n");
            sb.append("    class ").append(ctx.primaryName.replaceAll("[^a-zA-Z0-9_]", "")).append("Component {\n");
            sb.append("        +execute()\n");
            sb.append("        +processData()\n");
            sb.append("    }\n");
            sb.append("    class IService {\n");
            sb.append("        <<interface>>\n");
            sb.append("        +handleRequest()\n");
            sb.append("    }\n");
            sb.append("    ").append(ctx.primaryName.replaceAll("[^a-zA-Z0-9_]", "")).append("Component ..|> IService : implements\n");
            sb.append("```\n\n");

            sb.append("## 3. Danh sách File trong Package\n\n");
            for (String file : ctx.scannedFiles) {
                sb.append("- `").append(file).append("`\n");
            }

            sb.append("\n## 4. Bảng tổng hợp các Lớp & Phương thức trong Mô-đun\n\n");
            sb.append("| Lớp (Class) | Phương thức / Thành phần | Kiểu trả về | Tham số | Vị trí dòng |\n");
            sb.append("| :--- | :--- | :--- | :--- | :--- |\n");
            if (ctx.aiEntities != null && !ctx.aiEntities.isEmpty()) {
                for (var ent : ctx.aiEntities) {
                    sb.append("| `").append(ent.class_name() != null ? ent.class_name() : ctx.primaryName).append("` | ");
                    sb.append("`").append(ent.method_name() != null ? ent.method_name() : (ent.signature() != null ? ent.signature() : "Class Declaration")).append("` | ");
                    sb.append("`").append(ent.return_type() != null ? ent.return_type() : "void").append("` | ");
                    sb.append(ent.parameters() != null ? ent.parameters() : "None").append(" | ");
                    sb.append("L").append(ent.start_line() != null ? ent.start_line() : 1)
                            .append("-L").append(ent.end_line() != null ? ent.end_line() : 1).append(" |\n");
                }
            } else {
                sb.append("| `").append(ctx.primaryName).append("` | `(Module Components)` | `void` | None | L1-L100 |\n");
            }

            sb.append("\n## 5. Hướng dẫn Tích hợp Mô-đun\n");
            sb.append("Các dịch vụ trong package `").append(ctx.targetSourcePath)
                    .append("` tuân thủ nguyên tắc Dependency Injection và Clean Architecture, sẵn sàng liên kết qua các Port/Interface chuẩn.\n");
            return sb.toString();
        }

        if (SCOPE_REPOSITORY.equals(scope)) {
            // Nhận diện hệ sinh thái công nghệ thực tế từ các file trong kho
            boolean hasPom = ctx.scannedFiles.stream().anyMatch(f -> f.endsWith("pom.xml"));
            boolean hasGradle = ctx.scannedFiles.stream().anyMatch(f -> f.endsWith("build.gradle") || f.endsWith("build.gradle.kts"));
            boolean hasJava = hasPom || hasGradle || ctx.scannedFiles.stream().anyMatch(f -> f.endsWith(".java"));
            boolean hasPackageJson = ctx.scannedFiles.stream().anyMatch(f -> f.endsWith("package.json"));
            boolean hasTsOrJs = hasPackageJson || ctx.scannedFiles.stream().anyMatch(f -> f.endsWith(".ts") || f.endsWith(".tsx") || f.endsWith(".js"));
            boolean hasPython = ctx.scannedFiles.stream().anyMatch(f -> f.endsWith("requirements.txt") || f.endsWith("pyproject.toml") || f.endsWith(".py"));
            boolean hasGo = ctx.scannedFiles.stream().anyMatch(f -> f.endsWith("go.mod") || f.endsWith(".go"));
            boolean hasRust = ctx.scannedFiles.stream().anyMatch(f -> f.endsWith("Cargo.toml") || f.endsWith(".rs"));

            String techStack = "Đa nền tảng / Mã nguồn mở";
            if (hasJava) {
                techStack = hasPom ? "Java / Spring Boot (Maven)" : (hasGradle ? "Java / Gradle" : "Java");
            } else if (hasTsOrJs) {
                boolean hasNext = ctx.scannedFiles.stream().anyMatch(f -> f.contains("next.config"));
                techStack = hasNext ? "Next.js / React / TypeScript" : "Node.js / TypeScript / JavaScript";
            } else if (hasPython) {
                techStack = "Python";
            } else if (hasGo) {
                techStack = "Golang";
            } else if (hasRust) {
                techStack = "Rust";
            }

            Map<String, List<String>> groupedByDir = ctx.scannedFiles.stream()
                    .collect(Collectors.groupingBy(fp -> {
                        int idx = fp.lastIndexOf('/');
                        return idx > 0 ? fp.substring(0, idx) : "(Root)";
                    }, LinkedHashMap::new, Collectors.toList()));

            List<String> topDirs = groupedByDir.keySet().stream()
                    .filter(d -> !"(Root)".equals(d))
                    .limit(5)
                    .toList();

            sb.append("# Tài liệu Kiến trúc & README Hệ thống: ").append(ctx.primaryName).append("\n\n");
            sb.append("> **Phạm vi sinh tài liệu:** `REPOSITORY` (Toàn bộ kho lưu trữ)  \n");
            sb.append("> **Kho lưu trữ:** `").append(ctx.targetSourcePath).append("`  \n");
            sb.append("> **Hệ sinh thái công nghệ:** `").append(techStack).append("`  \n");
            sb.append("> **Mẫu tài liệu:** `").append(ctx.templateType).append("`  \n");
            sb.append("> **Tổng số file phân tích:** ").append(ctx.scannedFiles.size()).append(" files  \n");
            sb.append("> **Tổng số thực thể mã nguồn (AST):** ").append(ctx.aiEntities.size()).append(" entities\n\n");

            sb.append("## 1. Giới thiệu & Kiến trúc Tổng thể\n");
            sb.append("Dự án **").append(ctx.primaryName).append("** được xây dựng trên nền tảng công nghệ **").append(techStack).append("**");
            if (!topDirs.isEmpty()) {
                sb.append(", tổ chức thành các mô-đun thư mục trọng tâm bao gồm: ")
                        .append(topDirs.stream().map(d -> "`" + d + "`").collect(Collectors.joining(", ")));
            }
            sb.append(".\n\n");
            sb.append("Hệ thống phân chia ranh giới rõ ràng giữa các thành phần giao tiếp (Client / API / Controller), ")
                    .append("logic xử lý cốt lõi (Core Business Services) và tầng dữ liệu / tích hợp hạ tầng, đảm bảo tính mô-đun hóa cao và thuận tiện khi mở rộng.\n\n");

            sb.append("## 2. Sơ đồ Kiến trúc Hệ Thống (Mermaid)\n\n");
            sb.append("### 2.1. Phân tầng kiến trúc tổng quan (Flowchart)\n");
            sb.append("```mermaid\n");
            sb.append("flowchart TD\n");
            sb.append("    subgraph ClientLayer[\"Tầng Giao Diện & Điểm Vào (Presentation / Entrypoint)\"]\n");
            sb.append("        UserClient[\"Người dùng / Ứng dụng ngoài\"]\n");
            sb.append("        Entrypoint[\"Điểm tiếp nhận yêu cầu (API / Controllers / UI)\"]\n");
            sb.append("    end\n\n");
            sb.append("    subgraph BusinessLayer[\"Tầng Xử Lý Nghiệp Vụ (Application & Services)\"]\n");
            sb.append("        CoreModule[\"Bộ xử lý cốt lõi: ").append(ctx.primaryName).append("\"]\n");
            sb.append("        ServiceLogic[\"Điều phối quy tắc nghiệp vụ (Business Rules)\"]\n");
            sb.append("    end\n\n");
            sb.append("    subgraph InfraLayer[\"Tầng Lưu Trữ & Hạ Tầng (Storage & Integrations)\"]\n");
            sb.append("        DataStore[(\"Cơ sở dữ liệu / Bộ nhớ lưu trữ\")]\n");
            sb.append("        ExtServices[\"Dịch vụ tích hợp & Thư viện phụ thuộc\"]\n");
            sb.append("    end\n\n");
            sb.append("    UserClient --> Entrypoint\n");
            sb.append("    Entrypoint --> CoreModule\n");
            sb.append("    CoreModule --> ServiceLogic\n");
            sb.append("    ServiceLogic --> DataStore\n");
            sb.append("    ServiceLogic --> ExtServices\n");
            sb.append("```\n\n");

            sb.append("### 2.2. Quy trình xử lý yêu cầu tiêu biểu (Sequence Diagram)\n");
            sb.append("```mermaid\n");
            sb.append("sequenceDiagram\n");
            sb.append("    autonumber\n");
            sb.append("    actor User as Người dùng / Client\n");
            sb.append("    participant UI as Entrypoint / Giao tiếp\n");
            sb.append("    participant Core as ").append(ctx.primaryName).append(" Core Logic\n");
            sb.append("    participant Storage as Tầng Dữ liệu / Lưu trữ\n\n");
            sb.append("    User->>UI: Gửi yêu cầu tác vụ nghiệp vụ\n");
            sb.append("    UI->>Core: Chuyển tiếp tham số & kiểm tra hợp lệ\n");
            sb.append("    Core->>Storage: Truy vấn hoặc lưu trữ dữ liệu\n");
            sb.append("    Storage-->>Core: Phản hồi kết quả trạng thái\n");
            sb.append("    Core-->>UI: Đóng gói kết quả đầu ra\n");
            sb.append("    UI-->>User: Phản hồi kết quả thành công\n");
            sb.append("```\n\n");

            sb.append("### 2.3. Sơ đồ Cấu trúc Thành phần (Class / Component Diagram)\n");
            sb.append("```mermaid\n");
            sb.append("classDiagram\n");
            if (ctx.aiEntities != null && !ctx.aiEntities.isEmpty()) {
                List<String> distinctClasses = ctx.aiEntities.stream()
                        .map(AiDocGenerateRequestDto.CodeEntityItemDto::class_name)
                        .filter(StringUtils::hasText)
                        .distinct()
                        .limit(4)
                        .toList();

                if (!distinctClasses.isEmpty()) {
                    for (String cls : distinctClasses) {
                        String cleanCls = cls.replaceAll("[^a-zA-Z0-9_]", "");
                        if (!cleanCls.isEmpty()) {
                            sb.append("    class ").append(cleanCls).append(" {\n");
                            sb.append("        +execute()\n");
                            sb.append("        +getStatus()\n");
                            sb.append("    }\n");
                        }
                    }
                    if (distinctClasses.size() > 1) {
                        String c1 = distinctClasses.get(0).replaceAll("[^a-zA-Z0-9_]", "");
                        String c2 = distinctClasses.get(1).replaceAll("[^a-zA-Z0-9_]", "");
                        if (!c1.isEmpty() && !c2.isEmpty()) {
                            sb.append("    ").append(c1).append(" --> ").append(c2).append(" : relies on\n");
                        }
                    }
                } else {
                    sb.append("    class ").append(ctx.primaryName.replaceAll("[^a-zA-Z0-9_]", "")).append("Core {\n");
                    sb.append("        +initialize()\n");
                    sb.append("        +handleExecution()\n");
                    sb.append("    }\n");
                }
            } else {
                sb.append("    class ").append(ctx.primaryName.replaceAll("[^a-zA-Z0-9_]", "")).append("Core {\n");
                sb.append("        +initialize()\n");
                sb.append("        +handleExecution()\n");
                sb.append("    }\n");
            }
            sb.append("```\n\n");

            sb.append("## 3. Cấu trúc Thư mục & Thành phần Chính\n\n");
            for (Map.Entry<String, List<String>> entry : groupedByDir.entrySet()) {
                sb.append("- **").append(entry.getKey()).append("** (").append(entry.getValue().size()).append(" files)\n");
            }

            sb.append("\n## 4. Danh mục các Lớp & API Trọng tâm trong Hệ thống\n\n");
            sb.append("| Thành phần / Lớp | Phương thức chính | Kiểu trả về | Trạng thái tài liệu |\n");
            sb.append("| :--- | :--- | :--- | :--- |\n");
            if (ctx.aiEntities != null && !ctx.aiEntities.isEmpty()) {
                for (var ent : ctx.aiEntities.stream().limit(40).toList()) {
                    sb.append("| `").append(ent.class_name() != null ? ent.class_name() : ctx.primaryName).append("` | ");
                    sb.append("`").append(ent.method_name() != null ? ent.method_name() : (ent.signature() != null ? ent.signature() : "Component")).append("` | ");
                    sb.append("`").append(ent.return_type() != null ? ent.return_type() : "void").append("` | ");
                    sb.append(ent.doc_status() != null ? ent.doc_status() : "DOCUMENTED").append(" |\n");
                }
            } else {
                sb.append("| `").append(ctx.primaryName).append("` | `main / bootstrap` | `void` | DOCUMENTED |\n");
            }

            sb.append("\n## 5. Hướng dẫn Cài đặt & Vận hành Nhanh\n");
            sb.append("```bash\n");
            sb.append("# 1. Clone kho lưu trữ\n");
            sb.append("git clone https://github.com/").append(ctx.targetSourcePath).append(".git\n");
            sb.append("cd ").append(ctx.primaryName).append("\n\n");
            if (hasJava) {
                sb.append("# 2. Khởi chạy hệ thống\n");
                if (hasPom) {
                    sb.append("./mvnw spring-boot:run\n");
                } else {
                    sb.append("./gradlew bootRun\n");
                }
            } else if (hasTsOrJs) {
                sb.append("# 2. Cài đặt các gói phụ thuộc\n");
                sb.append("npm install\n\n");
                sb.append("# 3. Khởi chạy ứng dụng\n");
                sb.append("npm run dev\n");
            } else if (hasPython) {
                sb.append("# 2. Cài đặt các gói phụ thuộc\n");
                sb.append("pip install -r requirements.txt\n\n");
                sb.append("# 3. Khởi chạy ứng dụng\n");
                sb.append("python main.py\n");
            } else if (hasGo) {
                sb.append("# 2. Khởi chạy ứng dụng\n");
                sb.append("go run .\n");
            } else if (hasRust) {
                sb.append("# 2. Biên dịch và khởi chạy\n");
                sb.append("cargo run\n");
            } else {
                sb.append("# 2. Khởi chạy dự án theo cấu hình mã nguồn\n");
            }
            sb.append("```\n");
            return sb.toString();
        }

        // Mặc định: SCOPE_FILE
        String className = ctx.primaryName != null ? ctx.primaryName : "Component";
        sb.append("# Tài liệu Kỹ thuật: ").append(className).append("\n\n");
        sb.append("> **Phạm vi sinh tài liệu:** `FILE`  \n");
        sb.append("> **Mẫu tài liệu:** ").append(ctx.templateType).append("  \n");
        sb.append("> **File nguồn:** `").append(ctx.targetSourcePath).append("`  \n");
        sb.append("> **Chế độ:** Tự động tổng hợp từ cấu trúc AST\n\n");
        sb.append("## 1. Tổng quan & Trách nhiệm thành phần\n");
        sb.append("Lớp `").append(className).append("` chịu trách nhiệm xử lý logic nghiệp vụ chính của module, đảm bảo tính liên kết và nhất quán dữ liệu.\n\n");

        sb.append("## 2. Sơ đồ Luồng Thực Thi (Flowchart)\n");
        sb.append("```mermaid\n");
        sb.append("flowchart TD\n");
        sb.append("    Start([\"Bắt đầu\"]) --> Input[\"Tiếp nhận tham số đầu vào\"]\n");
        sb.append("    Input --> Validate{\"Kiểm tra hợp lệ?\"}\n");
        sb.append("    Validate -- Hợp lệ --> Execute[\"Thực thi logic nghiệp vụ của ").append(className).append("\"]\n");
        sb.append("    Validate -- Không hợp lệ --> ThrowErr[\"Ném ngoại lệ lỗi\"]\n");
        sb.append("    Execute --> Save[\"Lưu trạng thái & Trả về kết quả\"]\n");
        sb.append("    Save --> End([\"Kết thúc luồng\"])\n");
        sb.append("    ThrowErr --> End\n");
        sb.append("```\n\n");

        sb.append("## 3. Bảng kê Phương thức & Đặc tả Kỹ thuật\n\n");
        sb.append("| Tên phương thức | Kiểu trả về | Tham số | Dòng |\n");
        sb.append("| :--- | :--- | :--- | :--- |\n");

        if (ctx.aiEntities != null) {
            for (var ent : ctx.aiEntities) {
                sb.append("| `").append(ent.method_name() != null ? ent.method_name() : ent.signature()).append("` | ");
                sb.append("`").append(ent.return_type() != null ? ent.return_type() : "void").append("` | ");
                sb.append(ent.parameters() != null ? ent.parameters() : "None").append(" | ");
                sb.append("L").append(ent.start_line()).append("-L").append(ent.end_line()).append(" |\n");
            }
        }

        sb.append("\n## 3. Hướng dẫn Tích hợp & Sử dụng\n");
        sb.append("```java\n");
        sb.append("@Autowired\n");
        sb.append("private ").append(className).append(" targetService;\n\n");
        sb.append("// Gọi các phương thức nghiệp vụ của ").append(className).append("\n");
        sb.append("```\n");
        return sb.toString();
    }

    private List<AiDocGenerateResponseDto.GroundingEvidenceDto> buildGroundingEvidences(
            List<AiDocGenerateResponseDto.GroundingEvidenceDto> aiEvidences,
            ScopeOrchestrationContext context
    ) {
        if (aiEvidences != null && !aiEvidences.isEmpty()) {
            return aiEvidences;
        }
        List<AiDocGenerateResponseDto.GroundingEvidenceDto> list = new ArrayList<>();
        if (context.dbEntities != null && !context.dbEntities.isEmpty()) {
            for (CodeEntity e : context.dbEntities) {
                list.add(AiDocGenerateResponseDto.GroundingEvidenceDto.builder()
                        .file_path(e.getFilePath())
                        .class_name(e.getClassName())
                        .method_name(e.getMethodName())
                        .start_line(e.getStartLine())
                        .end_line(e.getEndLine())
                        .commit_hash(e.getCommitHash())
                        .build());
            }
        } else if (context.aiEntities != null && !context.aiEntities.isEmpty()) {
            for (AiDocGenerateRequestDto.CodeEntityItemDto e : context.aiEntities) {
                list.add(AiDocGenerateResponseDto.GroundingEvidenceDto.builder()
                        .file_path(context.targetSourcePath)
                        .class_name(e.class_name())
                        .method_name(e.method_name())
                        .start_line(e.start_line())
                        .end_line(e.end_line())
                        .commit_hash(context.sourceCommit)
                        .build());
            }
        }
        return list;
    }

    private String normalizeScope(String rawScope) {
        if (!StringUtils.hasText(rawScope)) {
            return SCOPE_FILE;
        }
        String s = rawScope.trim().toUpperCase(Locale.ROOT);
        if ("PACKAGE".equals(s) || "MODULE".equals(s) || "FOLDER".equals(s) || "DIRECTORY".equals(s)) {
            return SCOPE_PACKAGE;
        }
        if ("REPOSITORY".equals(s) || "REPO".equals(s) || "SYSTEM".equals(s) || "WHOLE_REPO".equals(s)) {
            return SCOPE_REPOSITORY;
        }
        return SCOPE_FILE;
    }

    private Long resolveRepositoryId(Long requestedRepoId) {
        if (requestedRepoId != null && requestedRepoId > 0) {
            return requestedRepoId;
        }
        if (repositoryRepository != null) {
            List<RepositoryEntity> candidates;
            if (tenantAccessService != null) {
                TenantAccessService.TenantScope scope = tenantAccessService.currentScope();
                if (scope.unassigned()) {
                    return null;
                }
                Long wsId = tenantAccessService.resolveReadWorkspaceId(null);
                candidates = wsId != null
                        ? repositoryRepository.findByWorkspaceId(wsId)
                        : repositoryRepository.findAll();
            } else {
                candidates = repositoryRepository.findAll();
            }
            if (!candidates.isEmpty()) {
                return candidates.get(0).getRepositoryId();
            }
        }
        return null;
    }

    private RepositoryEntity findRepositoryEntity(Long repoId, Long actorId) {
        if (repositoryRepository == null) {
            return null;
        }
        if (repoId != null) {
            Optional<RepositoryEntity> opt = repositoryRepository.findById(repoId);
            if (opt.isPresent()) {
                if (tenantAccessService != null) {
                    tenantAccessService.requireWorkspaceAccess(opt.get().getWorkspaceId());
                }
                return opt.get();
            }
            return null;
        }
        List<RepositoryEntity> candidates;
        if (tenantAccessService != null) {
            TenantAccessService.TenantScope scope = tenantAccessService.currentScope();
            if (scope.unassigned()) {
                return null;
            }
            Long wsId = tenantAccessService.resolveReadWorkspaceId(null);
            candidates = wsId != null
                    ? repositoryRepository.findByWorkspaceId(wsId)
                    : repositoryRepository.findAll();
        } else {
            candidates = repositoryRepository.findAll();
        }
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    private Long resolveTemplateId(Long requestedTemplateId, String requestedTemplateType, String scope) {
        if (requestedTemplateId != null && requestedTemplateId > 0) {
            if (docTemplateRepository != null && tenantAccessService != null) {
                docTemplateRepository.findById(requestedTemplateId).ifPresent(t -> {
                    if (t.getWorkspaceId() != null) {
                        tenantAccessService.requireWorkspaceAccess(t.getWorkspaceId());
                    }
                });
            }
            return requestedTemplateId;
        }
        if (docTemplateRepository != null) {
            List<DocTemplate> templates;
            if (tenantAccessService != null) {
                TenantAccessService.TenantScope tenantScope = tenantAccessService.currentScope();
                if (tenantScope.unassigned()) {
                    templates = docTemplateRepository.findByWorkspaceIdIsNull();
                } else {
                    Long wsId = tenantAccessService.resolveReadWorkspaceId(null);
                    templates = wsId != null
                            ? docTemplateRepository.findAccessibleByWorkspaceId(wsId)
                            : docTemplateRepository.findAll();
                }
            } else {
                templates = docTemplateRepository.findAll();
            }
            if (StringUtils.hasText(requestedTemplateType)) {
                for (DocTemplate t : templates) {
                    if (requestedTemplateType.equalsIgnoreCase(t.getType())) {
                        return t.getId();
                    }
                }
            }
            String preferredType = switch (scope) {
                case SCOPE_PACKAGE -> "MODULE_GUIDE";
                case SCOPE_REPOSITORY -> "README";
                default -> "API_REFERENCE";
            };
            for (DocTemplate t : templates) {
                if (preferredType.equalsIgnoreCase(t.getType())) {
                    return t.getId();
                }
            }
            if (!templates.isEmpty()) {
                return templates.get(0).getId();
            }
        }
        return 1L;
    }

    private String resolveTemplateType(String requestedTemplateType, Long templateId, String scope) {
        if (StringUtils.hasText(requestedTemplateType)) {
            return requestedTemplateType.trim();
        }
        if (docTemplateRepository != null && templateId != null) {
            Optional<DocTemplate> opt = docTemplateRepository.findById(templateId);
            if (opt.isPresent() && StringUtils.hasText(opt.get().getType())) {
                return opt.get().getType();
            }
        }
        return switch (scope) {
            case SCOPE_PACKAGE -> "MODULE_GUIDE";
            case SCOPE_REPOSITORY -> "README";
            default -> "API_REFERENCE";
        };
    }

    private String fetchFileContentFromGitHub(RepositoryEntity repo, String filePath, String branch, Long actorId) {
        try {
            String[] parts = parseOwnerAndRepo(repo.getRepoFullName());
            if (parts.length != 2) {
                return null;
            }
            String token = resolveGitHubToken(repo, actorId);
            return gitHubClient.getFileContent(token, parts[0], parts[1], filePath, branch);
        } catch (Exception ex) {
            log.debug("[AiDocService] Không thể tải file {} từ GitHub: {}", filePath, ex.getMessage());
            return null;
        }
    }

    private List<GitHubFileDto> fetchRepoTreeFromGitHub(RepositoryEntity repo, String branch, Long actorId) {
        try {
            String[] parts = parseOwnerAndRepo(repo.getRepoFullName());
            if (parts.length != 2) {
                return Collections.emptyList();
            }
            String token = resolveGitHubToken(repo, actorId);
            return gitHubClient.getRepositoryTree(token, parts[0], parts[1], branch, true);
        } catch (Exception ex) {
            log.debug("[AiDocService] Không thể tải cây thư mục từ GitHub: {}", ex.getMessage());
            return Collections.emptyList();
        }
    }

    private String resolveGitHubToken(RepositoryEntity repo, Long actorId) {
        if (gitHubConnectionRepository == null || repo == null) {
            return null;
        }
        if (actorId != null) {
            Optional<GitHubConnectionEntity> userConn = gitHubConnectionRepository
                    .findByWorkspaceIdAndUserId(repo.getWorkspaceId(), actorId);
            if (userConn.isPresent() && isUsableToken(userConn.get().getAccessTokenEncrypted())) {
                return userConn.get().getAccessTokenEncrypted();
            }
        }
        if (repo.getConnectionId() != null) {
            Optional<GitHubConnectionEntity> conn = gitHubConnectionRepository.findById(repo.getConnectionId());
            if (conn.isPresent() && isUsableToken(conn.get().getAccessTokenEncrypted())) {
                return conn.get().getAccessTokenEncrypted();
            }
        }
        Optional<GitHubConnectionEntity> wsConn = gitHubConnectionRepository
                .findFirstByWorkspaceIdOrderByCreatedAtDesc(repo.getWorkspaceId());
        if (wsConn.isPresent() && isUsableToken(wsConn.get().getAccessTokenEncrypted())) {
            return wsConn.get().getAccessTokenEncrypted();
        }
        return null;
    }

    private boolean isUsableToken(String token) {
        return StringUtils.hasText(token)
                && !"DUMMY_TOKEN".equalsIgnoreCase(token.trim())
                && !token.trim().startsWith("enc:v1:");
    }

    private String[] parseOwnerAndRepo(String fullName) {
        if (!StringUtils.hasText(fullName) || !fullName.contains("/")) {
            return new String[0];
        }
        int idx = fullName.indexOf('/');
        return new String[]{fullName.substring(0, idx).trim(), fullName.substring(idx + 1).trim()};
    }

    private List<AiDocGenerateRequestDto.CodeEntityItemDto> mergeCodeEntityDtos(
            List<AiDocGenerateRequestDto.CodeEntityItemDto> requestedEntities,
            List<CodeEntity> dbEntities
    ) {
        if (requestedEntities != null && !requestedEntities.isEmpty()) {
            return requestedEntities;
        }
        if (dbEntities == null || dbEntities.isEmpty()) {
            return Collections.emptyList();
        }
        return dbEntities.stream()
                .map(e -> AiDocGenerateRequestDto.CodeEntityItemDto.builder()
                        .entity_type(e.getEntityType() != null ? e.getEntityType() : "METHOD")
                        .class_name(e.getClassName())
                        .method_name(e.getMethodName())
                        .signature(e.getSignature() != null ? e.getSignature() : (e.getMethodName() != null ? e.getMethodName() + "()" : e.getClassName()))
                        .return_type(e.getReturnType() != null ? e.getReturnType() : "void")
                        .parameters(e.getParameters())
                        .start_line(e.getStartLine() != null ? e.getStartLine() : 1)
                        .end_line(e.getEndLine() != null ? e.getEndLine() : 1)
                        .doc_status(e.getDocStatus() != null ? e.getDocStatus() : "UNDOCUMENTED")
                        .javadoc(null)
                        .annotations(Collections.emptyList())
                        .imports(StringUtils.hasText(e.getImports()) ? Arrays.asList(e.getImports().split(",")) : Collections.emptyList())
                        .extends_class(e.getExtendsClass())
                        .implements_interfaces(StringUtils.hasText(e.getImplementsInterfaces()) ? Arrays.asList(e.getImplementsInterfaces().split(",")) : Collections.emptyList())
                        .call_targets(StringUtils.hasText(e.getCallTargets()) ? Arrays.asList(e.getCallTargets().split(",")) : Collections.emptyList())
                        .build())
                .collect(Collectors.toList());
    }

    private String findPrimaryClassName(
            List<CodeEntity> dbEntities,
            List<AiDocGenerateRequestDto.CodeEntityItemDto> aiEntities
    ) {
        if (dbEntities != null) {
            for (CodeEntity e : dbEntities) {
                if (StringUtils.hasText(e.getClassName())) {
                    return e.getClassName();
                }
            }
        }
        if (aiEntities != null) {
            for (var e : aiEntities) {
                if (StringUtils.hasText(e.class_name())) {
                    return e.class_name();
                }
            }
        }
        return null;
    }

    private String findCommitHash(List<CodeEntity> entities, String defaultCommit) {
        if (entities != null) {
            for (CodeEntity e : entities) {
                if (StringUtils.hasText(e.getCommitHash())) {
                    return e.getCommitHash();
                }
            }
        }
        return defaultCommit;
    }

    private String extractSimpleNameFromPath(String filePath) {
        if (!StringUtils.hasText(filePath)) {
            return "Component";
        }
        String normalized = filePath.replace('\\', '/');
        String fileName = normalized.contains("/")
                ? normalized.substring(normalized.lastIndexOf('/') + 1)
                : normalized;
        int dotIdx = fileName.lastIndexOf('.');
        return dotIdx > 0 ? fileName.substring(0, dotIdx) : fileName;
    }

    private String normalizePackagePathPrefix(String rawPackage) {
        if (!StringUtils.hasText(rawPackage)) {
            return "src/main/java";
        }
        String trimmed = rawPackage.trim().replace('\\', '/');
        // Nếu người dùng truyền kiểu com.example.service (không có dấu / và không kết thúc bằng đuôi file)
        if (!trimmed.contains("/") && trimmed.contains(".") && !trimmed.endsWith(".java") && !trimmed.endsWith(".ts") && !trimmed.endsWith(".py")) {
            return trimmed.replace('.', '/');
        }
        return trimmed.replaceAll("/+$", "");
    }

    private boolean matchesPackageScope(String filePath, String rawPackageInput, String normalizedPrefix) {
        String normFile = filePath.replace('\\', '/');
        if (normFile.startsWith(normalizedPrefix)) {
            return true;
        }
        if (normFile.contains("/" + normalizedPrefix + "/") || normFile.endsWith("/" + normalizedPrefix)) {
            return true;
        }
        if (StringUtils.hasText(rawPackageInput)) {
            String slashPkg = rawPackageInput.trim().replace('.', '/');
            return normFile.contains(slashPkg);
        }
        return false;
    }

    private String extractPackageDisplayName(String normalizedPrefix) {
        if (!StringUtils.hasText(normalizedPrefix)) {
            return "root";
        }
        String cleaned = normalizedPrefix.replace('\\', '/').replaceAll("^/+|/+$", "");
        if (cleaned.contains("src/main/java/")) {
            cleaned = cleaned.substring(cleaned.indexOf("src/main/java/") + "src/main/java/".length());
        }
        return cleaned.replace('/', '.');
    }

    private String firstNonBlank(String... values) {
        if (values == null) {
            return "";
        }
        for (String v : values) {
            if (StringUtils.hasText(v)) {
                return v.trim();
            }
        }
        return "";
    }

    private record ScopeOrchestrationContext(
            String scope,
            String targetSourcePath,
            String primaryName,
            String templateType,
            String sourceCode,
            String documentTitle,
            String documentTargetPath,
            String sourceCommit,
            List<CodeEntity> dbEntities,
            List<AiDocGenerateRequestDto.CodeEntityItemDto> aiEntities,
            List<String> scannedFiles
    ) {}
}
