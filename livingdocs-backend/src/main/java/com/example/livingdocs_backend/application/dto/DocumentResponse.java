package com.example.livingdocs_backend.application.dto;

import com.example.livingdocs_backend.domain.model.DocumentStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DocumentResponse {

    @Schema(description = "ID tài liệu", example = "1")
    private Long docId;

    @Schema(description = "ID bộ sưu tập", example = "1")
    private Long collectionId;

    @Schema(description = "ID kho lưu trữ GitHub", example = "1")
    private Long repoId;

    @Schema(description = "Tiêu đề tài liệu", example = "Hướng dẫn Kiến trúc Hệ thống LivingDocs")
    private String title;

    @Schema(description = "Đường dẫn file đích", example = "docs/architecture.md")
    private String targetPath;

    @Schema(description = "Trạng thái phê duyệt tài liệu", example = "DRAFT")
    private DocumentStatus status;

    @Schema(description = "Số phiên bản hiện tại", example = "1")
    private Integer currentVersion;

    @Schema(description = "Thông tin phiên bản mới nhất kèm chuỗi băm")
    private DocumentVersionResponse latestVersion;

    @Schema(description = "Thời điểm tạo")
    private Instant createdAt;

    @Schema(description = "Thời điểm cập nhật mới nhất")
    private Instant updatedAt;

    @Schema(description = "Template đã dùng khi sinh tài liệu", example = "1")
    private Long templateId;

    @Schema(description = "Nguồn tài liệu ban đầu (DOCX, GOOGLE_DOCS, CONFLUENCE, JIRA, MARKDOWN, AI_GENERATED, MANUAL)", example = "DOCX")
    private String sourceType;

    @Schema(description = "Đường dẫn URL hoặc ID gốc của tài liệu nguồn", example = "https://docs.google.com/document/d/...")
    private String sourceUrl;

    @Schema(description = "true khi Markdown thiếu đề mục bắt buộc của template")
    private Boolean structureWarning;

    @Schema(description = "Các đề mục bắt buộc còn thiếu")
    private java.util.List<String> missingHeadings;

    @Schema(description = "Đoạn trích dẫn nổi bật (highlighted snippet) từ tìm kiếm toàn văn hoặc ngữ nghĩa")
    private String snippet;

    @Schema(description = "Điểm tương đồng kết hợp (Hybrid Score) từ 0.0 đến 1.0")
    private Double similarityScore;

    @Schema(description = "true nếu tài liệu đã bị đóng băng do kho GitHub cũ của nhóm đã hủy liên kết")
    private Boolean isFrozen;
}
