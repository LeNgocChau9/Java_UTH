package com.example.livingdocs_backend.infrastructure.web.controller;

import com.example.livingdocs_backend.application.dto.*;
import com.example.livingdocs_backend.infrastructure.export.MarkdownToDocxExporter;
import com.example.livingdocs_backend.application.dto.RegenerateEntityDocRequest;
import com.example.livingdocs_backend.application.dto.RegenerateEntityDocResponse;
import com.example.livingdocs_backend.application.dto.ai.AiDocGenerateRequestDto;
import com.example.livingdocs_backend.application.dto.ai.AiDocGenerateResponseDto;
import com.example.livingdocs_backend.application.port.AiDocumentationServicePort;
import com.example.livingdocs_backend.application.port.AuditServicePort;
import com.example.livingdocs_backend.application.port.DocumentServicePort;
import com.example.livingdocs_backend.domain.model.AuditAction;
import com.example.livingdocs_backend.infrastructure.security.TenantAccessService;
import com.example.livingdocs_backend.infrastructure.security.UserPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import com.example.livingdocs_backend.infrastructure.persistence.entity.CodeEntityJpaEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.DocCodeLinkEntity;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataCodeEntityRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocCodeLinkRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/documents")
@RequiredArgsConstructor
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "Document - Quản lý tài liệu & Phiên bản", description = "API CRUD tài liệu, tự động tạo phiên bản kèm chuỗi băm (hash chain) đảm bảo toàn vẹn lịch sử")
public class DocumentController {

    private final DocumentServicePort documentServicePort;
    private final AiDocumentationServicePort aiDocumentationServicePort;
    private final SpringDataDocCodeLinkRepository docCodeLinkRepository;
    private final SpringDataCodeEntityRepository codeEntityRepository;
    private final AuditServicePort auditServicePort;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocumentRepository springDataDocumentRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.livingdocs_backend.application.port.ReviewServicePort reviewServicePort;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.livingdocs_backend.application.port.JobQueue jobQueue;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TenantAccessService tenantAccessService;

    @PostMapping
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Tạo tài liệu mới", description = "Tạo mới tài liệu và tự động tạo phiên bản v1 kèm chuỗi băm khởi tạo (Genesis Hash).")
    public ResponseEntity<DocumentResponse> createDocument(
            @Valid @RequestBody CreateDocumentRequest request,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {

        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        String actorRole = extractRole(userPrincipal);

        DocumentResponse response = documentServicePort.createDocument(request, actorId, actorRole);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping(value = "/import/docx", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Nạp tài liệu từ file Word (.docx)", description = "Tải lên file Word, chuẩn hóa sang Markdown, tự động tạo phiên bản v1 kèm Genesis Hash và lập chỉ mục doc_code_links.")
    public ResponseEntity<DocumentResponse> importDocx(
            @RequestParam("file") MultipartFile file,
            @RequestParam("repoId") Long repoId,
            @RequestParam(value = "title", required = false) String title,
            @RequestParam(value = "targetPath", required = false) String targetPath,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {

        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        String actorRole = extractRole(userPrincipal);

        DocumentResponse response = documentServicePort.importDocxDocument(file, repoId, title, targetPath, actorId, actorRole);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/import/external")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Liên kết tài liệu ngoài (Google Docs hoặc Confluence)", description = "Liên kết 1 tài liệu chính từ Google Docs hoặc Confluence cho kho lưu trữ và tự động chuẩn hóa sang Markdown.")
    public ResponseEntity<DocumentResponse> importExternal(
            @Valid @RequestBody ImportExternalDocRequest request,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {

        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        String actorRole = extractRole(userPrincipal);

        DocumentResponse response = documentServicePort.importExternalDocument(request, actorId, actorRole);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/repo/{repoId}/canonical")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Lấy tài liệu liên kết chính thức duy nhất của Repository")
    public ResponseEntity<Map<String, Object>> getCanonicalByRepo(@PathVariable Long repoId) {
        var canonical = documentServicePort.getCanonicalDocumentForRepo(repoId);
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("linked", canonical.isPresent());
        body.put("document", canonical.orElse(null));
        return ResponseEntity.ok(body);
    }

    @PostMapping("/{docId}/sync-external")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Đồng bộ lại nội dung từ Google Docs hoặc Confluence vào chính tài liệu đã liên kết")
    public ResponseEntity<DocumentResponse> syncLinkedExternal(
            @PathVariable Long docId,
            @RequestBody(required = false) Map<String, String> body,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {

        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        String actorRole = extractRole(userPrincipal);
        String apiToken = body != null ? body.get("apiToken") : null;
        return ResponseEntity.ok(documentServicePort.syncLinkedExternalDocument(docId, apiToken, actorId, actorRole));
    }

    @PutMapping("/{docId}")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Cập nhật tài liệu (tự tạo phiên bản mới)", description = "Cập nhật tài liệu và tự động sinh bản ghi phiên bản mới v(N+1) liên kết mã băm prev_hash với phiên bản v(N). Chặn ghi đè tài liệu đã PUBLISHED hoặc tự ý đổi raw status.")
    public ResponseEntity<DocumentResponse> updateDocument(
            @PathVariable Long docId,
            @Valid @RequestBody UpdateDocumentRequest request,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {

        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        String actorRole = extractRole(userPrincipal);

        DocumentResponse response = documentServicePort.updateDocument(docId, request, actorId, actorRole);
        return ResponseEntity.ok(response);
    }

    @PutMapping("/{docId}/collection")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Gán hoặc gỡ tài liệu khỏi Bộ sưu tập", description = "Cập nhật trực tiếp collectionId cho tài liệu mà không tạo phiên bản nội dung mới.")
    public ResponseEntity<DocumentDetailResponse> assignDocumentCollection(
            @PathVariable Long docId,
            @RequestBody(required = false) Map<String, Object> body) {
        Long collectionId = null;
        if (body != null && body.get("collectionId") != null) {
            Object raw = body.get("collectionId");
            if (raw instanceof Number num) {
                collectionId = num.longValue();
            } else if (!raw.toString().isBlank()) {
                collectionId = Long.parseLong(raw.toString().trim());
            }
        }
        final Long targetCollectionId = collectionId;
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
            if (targetCollectionId != null) {
                tenantAccessService.requireCollectionAccess(targetCollectionId);
            }
        }
        if (springDataDocumentRepository != null) {
            springDataDocumentRepository.findById(docId).ifPresent(doc -> {
                doc.setCollectionId(targetCollectionId);
                springDataDocumentRepository.save(doc);
            });
        }
        return ResponseEntity.ok(documentServicePort.getDocumentById(docId));
    }

    @PostMapping("/{docId}/submit-review")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Gửi tài liệu để review", description = "Chuyển trạng thái tài liệu từ DRAFT sang UNDER_REVIEW_STAFF tuân theo máy trạng thái.")
    public ResponseEntity<DocumentResponse> submitForReview(
            @PathVariable Long docId,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {

        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        DocumentResponse response = documentServicePort.submitForReview(docId, actorId);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/{docId}/staff-review")
    @PreAuthorize("hasAnyRole('STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Staff đánh giá tài liệu (Duyệt cấp 1)", description = "Chỉ Staff hoặc Manager mới có quyền duyệt cấp 1 để chuyển tài liệu từ UNDER_REVIEW_STAFF sang UNDER_REVIEW_MANAGER hoặc REJECTED hoặc PUBLISHED.")
    public ResponseEntity<DocumentResponse> processStaffReview(
            @PathVariable Long docId,
            @RequestBody(required = false) StaffReviewDecisionRequest request,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {

        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        String actorRole = extractRole(userPrincipal);
        String actorEmail = userPrincipal != null ? userPrincipal.getEmail() : null;

        if (reviewServicePort != null) {
            com.example.livingdocs_backend.application.dto.StaffActionRequest actionReq =
                    com.example.livingdocs_backend.application.dto.StaffActionRequest.builder()
                            .decision(request != null ? request.getDecision() : "APPROVE")
                            .comment(request != null ? request.getComment() : null)
                            .actorRole(actorRole)
                            .build();
            com.example.livingdocs_backend.application.dto.ReviewActionResponse actionResp =
                    reviewServicePort.handleStaffAction(docId, actionReq, actorId, actorRole, actorEmail);
            return ResponseEntity.ok(actionResp.getDocument());
        }

        DocumentResponse response = documentServicePort.processStaffReview(docId, request, actorId, actorRole);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/{docId}/manager-review")
    @PreAuthorize("hasAnyRole('MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Manager phê duyệt tài liệu (Duyệt cấp 2)", description = "Chỉ Manager mới có quyền duyệt cấp 2: Phê duyệt xuất bản (PUBLISHED + push GitHub commit), Trả lại Staff (UNDER_REVIEW_STAFF) hoặc Từ chối (REJECTED).")
    public ResponseEntity<DocumentResponse> processManagerReview(
            @PathVariable Long docId,
            @RequestBody(required = false) ManagerReviewDecisionRequest request,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {

        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        String actorRole = extractRole(userPrincipal);
        DocumentResponse response = documentServicePort.processManagerReview(docId, request, actorId, actorRole);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/{docId}/audit-trail")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Xem nhật ký lịch sử thay đổi (Audit trail)", description = "Lấy toàn bộ lịch sử các hành động thay đổi, gửi duyệt, nhận xét của Staff và phê duyệt của Manager đối với tài liệu.")
    public ResponseEntity<List<DocumentAuditLogResponse>> getDocumentAuditTrail(@PathVariable Long docId) {
        return ResponseEntity.ok(documentServicePort.getDocumentAuditLogs(docId));
    }

    @GetMapping("/{docId}")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Xem chi tiết tài liệu", description = "Lấy thông tin tài liệu kèm nội dung phiên bản mới nhất và danh sách các phiên bản trong lịch sử.")
    public ResponseEntity<DocumentDetailResponse> getDocument(@PathVariable Long docId) {
        return ResponseEntity.ok(documentServicePort.getDocumentById(docId));
    }

    @GetMapping(value = "/{docId}/export/docx", produces = {
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/octet-stream",
            "*/*"
    })
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Xuất tài liệu sang file Word (.docx)", description = "Chuyển đổi tài liệu hiện tại sang định dạng Microsoft Word (.docx).")
    public ResponseEntity<byte[]> exportDocumentToDocx(@PathVariable Long docId) {
        DocumentDetailResponse doc = documentServicePort.getDocumentById(docId);
        String markdown = (doc != null && doc.getLatestVersion() != null && doc.getLatestVersion().getContent() != null)
                ? doc.getLatestVersion().getContent() : "";
        String title = (doc != null && doc.getTitle() != null && !doc.getTitle().isBlank()) ? doc.getTitle() : "Document-" + docId;
        byte[] docxBytes = MarkdownToDocxExporter.exportMarkdownToDocx(markdown, title);

        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + sanitizeFilename(title) + ".docx\"")
                .body(docxBytes);
    }

    @PostMapping(value = "/export/docx", produces = {
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/octet-stream",
            "*/*"
    })
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Xuất nội dung Markdown sang file Word (.docx)", description = "Nhận nội dung Markdown và trả về file Word (.docx).")
    public ResponseEntity<byte[]> exportRawMarkdownToDocx(@RequestBody ExportDocxRequest request) {
        String markdown = request != null && request.markdown() != null ? request.markdown() : "";
        String title = request != null && request.title() != null && !request.title().isBlank() ? request.title() : "LivingDocs";
        byte[] docxBytes = MarkdownToDocxExporter.exportMarkdownToDocx(markdown, title);

        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + sanitizeFilename(title) + ".docx\"")
                .body(docxBytes);
    }

    private String sanitizeFilename(String name) {
        if (name == null || name.isBlank()) return "document";
        String cleaned = name.replaceAll("[^a-zA-Z0-9_.-]", "_");
        return cleaned.isBlank() ? "document" : cleaned;
    }


    @GetMapping
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Danh sách tài liệu", description = "Lấy danh sách toàn bộ tài liệu, hỗ trợ lọc theo repoId hoặc collectionId.")
    public ResponseEntity<List<DocumentResponse>> listDocuments(
            @RequestParam(required = false) Long repoId,
            @RequestParam(required = false) Long collectionId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long templateId) {
        return ResponseEntity.ok(documentServicePort.searchDocuments(repoId, collectionId, keyword, status, templateId));
    }

    @GetMapping("/chunks")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Danh sách khối tri thức RAG (Chunks)", description = "Liệt kê các đoạn chunk trong knowledge_chunks kèm số ký tự, nguồn tài liệu và trạng thái lập chỉ mục.")
    public ResponseEntity<com.example.livingdocs_backend.application.dto.document.KnowledgeChunkPageResponse> listKnowledgeChunks(
            @RequestParam(required = false) Long repoId,
            @RequestParam(required = false) Long docId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(documentServicePort.listKnowledgeChunks(repoId, docId, keyword, page, size));
    }

    @PostMapping("/chunks")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Thêm khối tri thức thủ công", description = "Cho phép người dùng thêm trực tiếp một khối tri thức tùy chỉnh vào kho lưu trữ để ZAZA AI sử dụng khi trả lời.")
    public ResponseEntity<com.example.livingdocs_backend.application.dto.document.KnowledgeChunkPageResponse.KnowledgeChunkItem> createKnowledgeChunk(
            @RequestBody Map<String, Object> body) {
        Long repoId = body.get("repositoryId") instanceof Number n ? n.longValue() : null;
        Long docId = body.get("documentId") instanceof Number n ? n.longValue() : null;
        String sourcePath = body.get("sourcePath") != null ? String.valueOf(body.get("sourcePath")) : null;
        String content = body.get("content") != null ? String.valueOf(body.get("content")) : null;
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(documentServicePort.createKnowledgeChunk(repoId, docId, sourcePath, content));
    }

    @PutMapping("/chunks/{chunkId}")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Cập nhật khối tri thức", description = "Chỉnh sửa nội dung/nguồn của một chunk và tự động lập lại chỉ mục vector.")
    public ResponseEntity<com.example.livingdocs_backend.application.dto.document.KnowledgeChunkPageResponse.KnowledgeChunkItem> updateKnowledgeChunk(
            @PathVariable Long chunkId,
            @RequestBody Map<String, Object> body) {
        String sourcePath = body.get("sourcePath") != null ? String.valueOf(body.get("sourcePath")) : null;
        String content = body.get("content") != null ? String.valueOf(body.get("content")) : null;
        return ResponseEntity.ok(documentServicePort.updateKnowledgeChunk(chunkId, sourcePath, content));
    }

    @DeleteMapping("/chunks/{chunkId}")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Xóa khối tri thức", description = "Xóa một chunk khỏi bảng knowledge_chunks.")
    public ResponseEntity<Map<String, Object>> deleteKnowledgeChunk(@PathVariable Long chunkId) {
        documentServicePort.deleteKnowledgeChunk(chunkId);
        return ResponseEntity.ok(Map.of("status", 200, "message", "Đã xóa khối tri thức #" + chunkId));
    }

    @DeleteMapping("/{docId}")
    @PreAuthorize("hasAnyRole('DEVELOPER','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Xóa tài liệu", description = "Xóa tài liệu cùng các dữ liệu liên kết và ghi nhận audit log. Tài liệu đã PUBLISHED chỉ cho phép ADMIN hoặc MANAGER xóa.")
    public ResponseEntity<Map<String, Object>> deleteDocument(
            @PathVariable Long docId,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {

        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        documentServicePort.deleteDocument(docId, actorId);

        return ResponseEntity.ok(Map.of(
                "status", HttpStatus.OK.value(),
                "message", "Đã xóa thành công tài liệu ID: " + docId
        ));
    }

    @GetMapping("/{docId}/versions")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Xem lịch sử tất cả các phiên bản", description = "Lấy danh sách các phiên bản đã lưu của tài liệu, sắp xếp từ mới nhất đến cũ nhất.")
    public ResponseEntity<List<DocumentVersionResponse>> getVersions(@PathVariable Long docId) {
        return ResponseEntity.ok(documentServicePort.getDocumentVersions(docId));
    }

    @GetMapping("/{docId}/versions/{versionNum}")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Xem chi tiết một phiên bản cụ thể", description = "Lấy thông tin chi tiết và nội dung của một phiên bản cụ thể theo số versionNum.")
    public ResponseEntity<DocumentVersionResponse> getVersion(
            @PathVariable Long docId,
            @PathVariable Integer versionNum) {
        return ResponseEntity.ok(documentServicePort.getDocumentVersion(docId, versionNum));
    }

    @GetMapping("/{docId}/verify-integrity")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Kiểm tra toàn vẹn chuỗi băm (Anti-Tamper Verification)", description = "Xác minh toàn bộ chuỗi băm SHA-256 từ v1 đến vN để đảm bảo không có phiên bản nào bị chỉnh sửa trái phép ngoài luồng.")
    public ResponseEntity<IntegrityCheckResponse> verifyIntegrity(@PathVariable Long docId) {
        return ResponseEntity.ok(documentServicePort.verifyIntegrity(docId));
    }

    @PostMapping("/{docId}/rollback/{targetVersion}")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Khôi phục tài liệu về phiên bản chỉ định", description = "Khôi phục nội dung tài liệu về một phiên bản chỉ định trong quá khứ. Tự động tạo phiên bản mới tiếp theo để bảo toàn tính bất biến và toàn vẹn chuỗi băm lịch sử.")
    public ResponseEntity<RollbackResponse> rollbackToVersion(
            @PathVariable Long docId,
            @PathVariable Integer targetVersion,
            @RequestParam(required = false) String reason,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {

        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        String actorRole = extractRole(userPrincipal);

        RollbackResponse response = documentServicePort.rollbackToVersion(
                docId, targetVersion, reason, actorId, actorRole);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/{docId}/rollback")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Khôi phục tài liệu về phiên bản chỉ định (qua Request Body)", description = "Khôi phục nội dung tài liệu với tham số chi tiết trong Request Body bao gồm số phiên bản mục tiêu (targetVersion) hoặc ID phiên bản (versionId), lý do khôi phục và vai trò thực hiện.")
    public ResponseEntity<RollbackResponse> rollbackWithBody(
            @PathVariable Long docId,
            @Valid @RequestBody RollbackDocumentRequest request,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {

        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        String actorRole = (request != null && request.getActorRole() != null && !request.getActorRole().isBlank())
                ? request.getActorRole() : extractRole(userPrincipal);

        RollbackResponse response;
        if (request != null && request.getVersionId() != null && request.getVersionId() > 0) {
            response = documentServicePort.rollbackByVersionId(
                    docId, request.getVersionId(), request.getReason(), actorId, actorRole);
        } else {
            Integer targetVer = request != null ? request.getTargetVersion() : null;
            response = documentServicePort.rollbackToVersion(
                    docId, targetVer, request != null ? request.getReason() : null, actorId, actorRole);
        }
        return ResponseEntity.ok(response);
    }

    @PostMapping("/{docId}/rollback/version/{versionId}")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Khôi phục tài liệu theo ID bản ghi phiên bản (versionId)", description = "Hoàn tác nội dung tài liệu về bất kỳ bản ghi phiên bản nào được lưu trong bảng lịch sử thay đổi theo versionId.")
    public ResponseEntity<RollbackResponse> rollbackByVersionId(
            @PathVariable Long docId,
            @PathVariable Long versionId,
            @RequestParam(required = false) String reason,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {

        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        String actorRole = extractRole(userPrincipal);

        RollbackResponse response = documentServicePort.rollbackByVersionId(
                docId, versionId, reason, actorId, actorRole);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/collection/{collectionId}/rollback")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Khôi phục hàng loạt toàn bộ Bộ sưu tập về phiên bản trước", description = "Khôi phục hàng loạt toàn bộ các tài liệu thuộc cùng một bộ sưu tập nhằm phục hồi nhanh chóng trạng thái an toàn trước khi xảy ra một đợt cập nhật tự động bị lỗi.")
    public ResponseEntity<com.example.livingdocs_backend.application.dto.CollectionRollbackResponse> rollbackCollectionFromDocs(
            @PathVariable Long collectionId,
            @RequestBody(required = false) com.example.livingdocs_backend.application.dto.CollectionRollbackRequest request,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {

        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        String actorRole = extractRole(userPrincipal);

        var response = documentServicePort.rollbackCollection(collectionId, request, actorId, actorRole);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/{docId}/publish-to-github")
    @PreAuthorize("hasAnyRole('MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Xuất bản tài liệu lên GitHub", description = "Khi Manager duyệt xuất bản, gọi GitHub Contents API (PUT /repos/{owner}/{repo}/contents/{path}) với token người dùng, tự động tạo commit chứa file Markdown vào repo và lưu commit hash, link commit vào bảng document_versions.")
    public ResponseEntity<PublishToGitHubResponse> publishToGitHub(
            @PathVariable Long docId,
            @Valid @RequestBody PublishToGitHubRequest request,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {

        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        PublishToGitHubResponse response = documentServicePort.publishToGitHub(docId, request, actorId);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/{docId}/reopen-draft")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Mở lại bản nháp từ trạng thái REJECTED", description = "Chuyển trạng thái tài liệu từ REJECTED về DRAFT để tiếp tục chỉnh sửa.")
    public ResponseEntity<DocumentResponse> reopenDraft(
            @PathVariable Long docId,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {
        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        String actorRole = extractRole(userPrincipal);
        DocumentResponse response = documentServicePort.reopenDraft(docId, actorId, actorRole);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/{docId}/changelogs")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Lấy danh sách nhật ký thay đổi của tài liệu", description = "Truy xuất danh sách changelogs được tự động ghi lại mỗi khi tài liệu được tạo mới, chỉnh sửa, duyệt hoặc khôi phục.")
    public ResponseEntity<List<ChangelogResponse>> getDocumentChangelogs(@PathVariable Long docId) {
        List<ChangelogResponse> changelogs = documentServicePort.getDocumentChangelogs(docId);
        return ResponseEntity.ok(changelogs);
    }

    private String extractRole(UserPrincipal userPrincipal) {
        if (userPrincipal == null || userPrincipal.getAuthorities() == null || userPrincipal.getAuthorities().isEmpty()) {
            return "DEV";
        }
        String auth = userPrincipal.getAuthorities().iterator().next().getAuthority();
        return auth.startsWith("ROLE_") ? auth.substring(5) : auth;
    }

    @PostMapping("/generate-ai")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(
            summary = "Điều phối sinh tài liệu AI theo 3 phạm vi (FILE, PACKAGE, REPOSITORY)",
            description = "Hỗ trợ 3 phạm vi (FILE, PACKAGE, REPOSITORY) và chế độ chạy nền bất đồng bộ (?async=true trả về jobId để lắng nghe SSE /api/jobs/{jobId}/stream)."
    )
    public ResponseEntity<?> generateAiDocumentation(
            @RequestBody AiDocGenerateRequestDto request,
            @RequestParam(name = "async", defaultValue = "false") boolean async,
            @AuthenticationPrincipal UserPrincipal userPrincipal
    ) {
        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        String actorRole = extractRole(userPrincipal);

        if (async && jobQueue != null) {
            if (tenantAccessService != null) {
                if (request != null && request.repository_id() != null) {
                    tenantAccessService.requireRepositoryAccess(request.repository_id());
                } else {
                    tenantAccessService.resolveWriteWorkspaceId(null);
                }
            }
            try {
                com.example.livingdocs_backend.application.dto.job.AiDocGenJobPayload payload =
                        com.example.livingdocs_backend.application.dto.job.AiDocGenJobPayload.builder()
                                .repositoryId(request != null ? request.repository_id() : null)
                                .title(request != null ? request.title() : null)
                                .docType(request != null && request.scope() != null ? request.scope() : "FILE")
                                .actorId(actorId)
                                .actorRole(actorRole)
                                .prompt(request != null ? request.note() : null)
                                .fullRequest(request)
                                .build();
                com.fasterxml.jackson.databind.ObjectMapper mapper = objectMapper != null
                        ? objectMapper
                        : new com.fasterxml.jackson.databind.ObjectMapper();
                String payloadJson = mapper.writeValueAsString(payload);
                com.example.livingdocs_backend.domain.model.Job job = jobQueue.enqueue(
                        com.example.livingdocs_backend.domain.model.Job.TYPE_AI_DOC_GEN,
                        payloadJson
                );
                return ResponseEntity.accepted().body(Map.of(
                        "jobId", job.getJobId(),
                        "status", job.getStatus().name(),
                        "type", job.getType(),
                        "streamUrl", "/api/jobs/" + job.getJobId() + "/stream",
                        "message", "Đã đẩy yêu cầu sinh tài liệu AI vào hàng đợi xử lý nền."
                ));
            } catch (Exception ex) {
                throw new RuntimeException("Không thể đẩy tác vụ AI_DOC_GEN vào hàng đợi: " + ex.getMessage(), ex);
            }
        }

        AiDocGenerateResponseDto response = aiDocumentationServicePort.generateDocumentation(request, actorId, actorRole);
        if (auditServicePort != null) {
            String docId = response != null && response.docId() != null ? response.docId().toString() : null;
            auditServicePort.recordSecurityAction(actorId, AuditAction.AI_DOCUMENT_GENERATED, "DOCUMENT", docId,
                    "Sinh tài liệu AI. Phạm vi: " + (request != null ? request.scope() : ""));
        }
        return ResponseEntity.ok(response);
    }


    @GetMapping("/{docId}/code-links")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Lấy danh sách bằng chứng xác thực Grounding (doc_code_links) của tài liệu",
               description = "Trả về danh sách các tệp nguồn, lớp, hàm và khoảng dòng code được liên kết với tài liệu này.")
    public ResponseEntity<List<com.example.livingdocs_backend.application.dto.GroundingEvidenceItem>> getDocumentCodeLinks(
            @PathVariable Long docId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireDocumentAccess(docId);
        }
        if (docCodeLinkRepository == null) {
            return ResponseEntity.ok(List.of());
        }
        List<DocCodeLinkEntity> links = docCodeLinkRepository.findByDocumentId(docId);
        List<com.example.livingdocs_backend.application.dto.GroundingEvidenceItem> result = new java.util.ArrayList<>();
        for (DocCodeLinkEntity link : links) {
            Integer startLine = null;
            Integer endLine = null;
            String signature = null;
            String commitHash = null;

            if (link.getEntityId() != null && codeEntityRepository != null) {
                var entityOpt = codeEntityRepository.findById(link.getEntityId());
                if (entityOpt.isPresent()) {
                    var entity = entityOpt.get();
                    startLine = entity.getStartLine();
                    endLine = entity.getEndLine();
                    signature = entity.getSignature();
                    commitHash = entity.getCommitHash();
                }
            }

            result.add(com.example.livingdocs_backend.application.dto.GroundingEvidenceItem.builder()
                    .linkId(link.getLinkId())
                    .documentId(link.getDocumentId())
                    .entityId(link.getEntityId())
                    .filePath(link.getFilePath())
                    .className(link.getClassName())
                    .methodName(link.getMethodName())
                    .signature(signature)
                    .startLine(startLine)
                    .endLine(endLine)
                    .commitHash(commitHash)
                    .createdAt(link.getCreatedAt())
                    .build());
        }
        return ResponseEntity.ok(result);
    }

    @PostMapping("/{docId}/regenerate-entity")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(
            summary = "Táº¡o láº¡i hoáº·c cáº­p nháº­t riÃªng tÃ i liá»‡u cá»§a má»™t thá»±c thá»ƒ mÃ£ nguá»“n (hÃ m/lá»›p)",
            description = "Cho phÃ©p láº­p trÃ¬nh viÃªn táº¡o láº¡i hoáº·c cáº­p nháº­t riÃªng tÃ i liá»‡u cá»§a má»™t hÃ m/lá»›p cá»¥ thá»ƒ khi hÃ m Ä‘Ã³ cÃ³ sá»­a Ä‘á»•i nhá» mÃ  khÃ´ng cáº§n sinh láº¡i toÃ n bá»™ file. Há»‡ thá»‘ng trÃ­ch xuáº¥t mÃ£ nguá»“n hÃ m/lá»›p, gá»i AI Engine (/v1/docs/rewrite-suggestion) viáº¿t láº¡i vÃ  cáº­p nháº­t trá»±c tiáº¿p vÃ o tÃ i liá»‡u tá»•ng thá»ƒ kÃ¨m phiÃªn báº£n má»›i."
    )
    public ResponseEntity<RegenerateEntityDocResponse> regenerateEntityDocumentation(
            @PathVariable Long docId,
            @RequestBody RegenerateEntityDocRequest request,
            @AuthenticationPrincipal UserPrincipal userPrincipal
    ) {
        Long actorId = userPrincipal != null ? userPrincipal.getUserId() : null;
        String actorRole = extractRole(userPrincipal);
        RegenerateEntityDocResponse response = documentServicePort.regenerateEntityDoc(docId, request, actorId, actorRole);
        return ResponseEntity.ok(response);
    }
}
