package com.example.livingdocs_backend.application.service;

import com.example.livingdocs_backend.infrastructure.ai.GeminiDirectClient;
import com.example.livingdocs_backend.infrastructure.persistence.entity.DocumentEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.DocumentVersionEntity;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocumentRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocumentVersionRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bộ phân tích đồng bộ thống nhất cho tài liệu Google Docs, Confluence và tài liệu LivingDocs.
 * Áp dụng lọc 3 tầng bằng Java trước + băm SHA-256 ảnh sơ đồ SRS để giảm ~90% token Gemini:
 * 1. SHA-256 Cache check (0 token nếu tài liệu & commit không đổi).
 * 2. Cắt đề mục + chấm điểm từ khóa từ git diff bằng Java -> chỉ gửi Mục lục + Top 4 đoạn liên quan.
 * 3. Băm SHA-256 từng ảnh sơ đồ SRS -> tái sử dụng mô tả đã cache, chỉ gọi Gemini Vision cho ảnh mới.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ExternalDocSyncAnalyzerService {

    private static final int MAX_SELECTED_SECTIONS = 4;
    private static final int MAX_SECTION_CHARS = 1500;
    private static final int MAX_DIFF_CHARS = 4500;
    private static final int MAX_DIAGRAM_IMAGES = 4;

    private final SpringDataDocumentRepository documentRepository;
    private final SpringDataDocumentVersionRepository documentVersionRepository;
    private final ExternalDocumentFetchService externalDocumentFetchService;
    private final GeminiDirectClient geminiDirectClient;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public record DocPatchSuggestion(
            String action,
            String section,
            String codeTrigger,
            String originalSnippet,
            String suggestedContent,
            String reason
    ) {
    }

    public record DiagramSummary(
            String section,
            String altText,
            String sha256,
            boolean fromCache,
            String summary
    ) {
    }

    public record ExternalDocSyncResult(
            Long documentId,
            String title,
            String sourceType,
            String sourceUrl,
            boolean cachedHit,
            int totalSections,
            int sentSections,
            int estimatedSavedPercent,
            String summary,
            List<DocPatchSuggestion> suggestions,
            List<DiagramSummary> diagrams
    ) {
    }

    private record DocSection(String heading, String body) {
    }

    public Optional<ExternalDocSyncResult> getCachedSyncResult(Long documentId) {
        if (documentId == null) return Optional.empty();
        DocumentEntity doc = documentRepository.findById(documentId).orElse(null);
        if (doc == null) return Optional.empty();
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT suggestions_json FROM external_doc_sync_cache WHERE document_id = ?",
                    documentId
            );
            if (rows.isEmpty()) return Optional.empty();
            JsonNode root = objectMapper.readTree(String.valueOf(rows.get(0).get("suggestions_json")));
            List<DocPatchSuggestion> suggestions = objectMapper.convertValue(
                    root.path("suggestions"),
                    new TypeReference<List<DocPatchSuggestion>>() {}
            );
            return Optional.of(new ExternalDocSyncResult(
                    doc.getDocId(),
                    doc.getTitle(),
                    doc.getSourceType(),
                    doc.getSourceUrl(),
                    true,
                    root.path("totalSections").asInt(0),
                    root.path("sentSections").asInt(0),
                    100,
                    root.path("summary").asText(""),
                    suggestions != null ? suggestions : List.of(),
                    List.of()
            ));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    public ExternalDocSyncResult analyzeDocumentAgainstDiff(
            Long documentId,
            String commitSha,
            String codeDiffText,
            Long workspaceId,
            boolean forceRefresh
    ) {
        DocumentEntity doc = documentRepository.findById(documentId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy tài liệu #" + documentId));

        String sourceType = StringUtils.hasText(doc.getSourceType()) ? doc.getSourceType().trim().toUpperCase(Locale.ROOT) : "MANUAL";
        String sourceUrl = doc.getSourceUrl();
        String docContent = "";
        List<ExternalDocumentFetchService.DiagramImageRef> rawImages = List.of();

        // Bước 1: Luôn kéo bản mới nhất từ Google Docs / Confluence nếu có sourceUrl
        if (isLiveExternalSource(sourceType) && StringUtils.hasText(sourceUrl)) {
            try {
                var fetched = externalDocumentFetchService.fetchContentWithDiagrams(sourceType, sourceUrl);
                if (StringUtils.hasText(fetched.markdownContent())) {
                    docContent = fetched.markdownContent();
                }
                rawImages = fetched.images() != null ? fetched.images() : List.of();
            } catch (Exception ex) {
                log.warn("[ExternalDocSync] Không tải được từ nguồn ngoài ({}): {}, dùng bản DB dự phòng", sourceUrl, ex.getMessage());
            }
        }

        if (!StringUtils.hasText(docContent)) {
            docContent = documentVersionRepository.findTopByDocIdOrderByVersionNumDesc(documentId)
                    .map(DocumentVersionEntity::getContent)
                    .orElse("");
        }

        String safeDiff = codeDiffText != null ? codeDiffText.trim() : "";
        String trimmedDiff = safeDiff.length() > MAX_DIFF_CHARS ? safeDiff.substring(0, MAX_DIFF_CHARS) + "\n...(đã rút gọn diff)" : safeDiff;

        // Xử lý ảnh sơ đồ SRS (băm SHA-256 & tái sử dụng cache)
        List<DiagramSummary> diagrams = analyzeDiagramsWithCache(rawImages, workspaceId);
        String diagramShaConcat = diagrams.stream().map(DiagramSummary::sha256).reduce("", (a, b) -> a + "|" + b);

        // Tầng 1: Kiểm tra Hash cache (0 token nếu tài liệu + ảnh + diff/commit không đổi)
        String contentHash = sha256Hex(docContent + "|" + trimmedDiff + "|" + diagramShaConcat);
        if (!forceRefresh) {
            Optional<ExternalDocSyncResult> cached = tryLoadCachedResult(doc, commitSha, contentHash, diagrams);
            if (cached.isPresent()) {
                return cached.get();
            }
        }

        // Tầng 2: Tách tài liệu 30 trang A4 thành các đề mục nhỏ & chấm điểm từ khóa từ git diff (0 token)
        List<DocSection> allSections = splitIntoSections(docContent);
        String toc = buildTableOfContents(allSections);
        List<DocSection> topSections = selectTopRelevantSections(allSections, trimmedDiff);

        StringBuilder selectedText = new StringBuilder();
        for (DocSection sec : topSections) {
            String body = sec.body().length() > MAX_SECTION_CHARS
                    ? sec.body().substring(0, MAX_SECTION_CHARS) + "\n..."
                    : sec.body();
            selectedText.append("### ").append(sec.heading()).append("\n").append(body).append("\n\n");
        }

        StringBuilder diagramContext = new StringBuilder();
        for (DiagramSummary d : diagrams) {
            diagramContext.append("- [Mục: ").append(d.section()).append(" | Ảnh: ").append(d.altText())
                    .append("]: ").append(d.summary()).append("\n");
        }

        // Tầng 3: Chỉ gửi Mục lục + Top 4 đoạn liên quan + Tóm tắt sơ đồ + Git diff cho Gemini
        int totalLen = Math.max(1, docContent.length());
        int sentLen = Math.min(totalLen, selectedText.length() + toc.length());
        int savedPercent = Math.max(0, Math.min(96, 100 - (int) Math.round((sentLen * 100.0) / totalLen)));

        String systemPrompt = "Bạn là chuyên gia đồng bộ tài liệu kỹ thuật LivingDocs (Google Docs, Confluence, SRS).\n"
                + "Nhiệm vụ: So sánh thay đổi mã nguồn (git diff) với Mục lục và các đoạn tài liệu / tóm tắt sơ đồ được trích lọc.\n"
                + "Trả về DUY NHẤT một JSON hợp lệ (không bọc markdown ```json) theo cấu trúc:\n"
                + "{\n"
                + "  \"summary\": \"Tóm tắt ngắn gọn bằng tiếng Việt những chỗ tài liệu bị lệch hoặc cần bổ sung\",\n"
                + "  \"suggestions\": [\n"
                + "    {\n"
                + "      \"action\": \"REPLACE\" hoặc \"INSERT_AFTER\" hoặc \"UPDATE_DIAGRAM\",\n"
                + "      \"section\": \"Tên đề mục cụ thể trên tài liệu (hoặc vị trí nên thêm)\",\n"
                + "      \"codeTrigger\": \"Tên file/hàm/endpoint trong commit gây ra thay đổi\",\n"
                + "      \"originalSnippet\": \"Đoạn chữ cũ đang bị lệch (nếu REPLACE, nếu INSERT_AFTER để rỗng)\",\n"
                + "      \"suggestedContent\": \"Nội dung mới hoàn chỉnh bằng tiếng Việt để thay thế hoặc chèn thêm\",\n"
                + "      \"reason\": \"Giải thích ngắn gọn tại sao đoạn này cần sửa/thêm\"\n"
                + "    }\n"
                + "  ]\n"
                + "}\n"
                + "Nếu mã nguồn mới hoàn toàn khớp tài liệu, trả về suggestions: [] và summary nêu rõ tài liệu vẫn đồng bộ.";

        String userPrompt = "Tài liệu: " + doc.getTitle() + " (Nguồn: " + sourceType + ")\n"
                + (StringUtils.hasText(commitSha) ? "Commit SHA: " + commitSha + "\n" : "")
                + "\n=== MỤC LỤC TÀI LIỆU ===\n" + (toc.isEmpty() ? "(Không có mục lục)" : toc)
                + "\n\n=== CÁC ĐOẠN LIÊN QUAN NHẤT (ĐÃ LỌC BẰNG JAVA) ===\n"
                + (selectedText.isEmpty() ? "(Tài liệu trống — đề xuất tạo mục mới)" : selectedText)
                + (!diagramContext.isEmpty() ? "\n=== SƠ ĐỒ TRONG TÀI LIỆU (ĐÃ BĂM SHA-256) ===\n" + diagramContext : "")
                + "\n=== THAY ĐỔI MÃ NGUỒN (GIT DIFF) ===\n"
                + (trimmedDiff.isEmpty() ? "(Không có git diff kèm theo — hãy rà soát cấu trúc tài liệu)" : trimmedDiff);

        List<DocPatchSuggestion> suggestions = new ArrayList<>();
        String summary = "Đã đối chiếu xong tài liệu với mã nguồn mới.";

        Optional<String> aiRaw = geminiDirectClient.callGemini(systemPrompt, userPrompt, 0.2, workspaceId);
        if (aiRaw.isPresent()) {
            try {
                String cleaned = stripCodeFence(aiRaw.get());
                JsonNode root = objectMapper.readTree(cleaned);
                if (root.has("summary")) {
                    summary = root.path("summary").asText(summary);
                }
                JsonNode arr = root.path("suggestions");
                if (arr.isArray()) {
                    for (JsonNode n : arr) {
                        suggestions.add(new DocPatchSuggestion(
                                n.path("action").asText("REPLACE"),
                                n.path("section").asText("Mục liên quan"),
                                n.path("codeTrigger").asText(""),
                                n.path("originalSnippet").asText(""),
                                n.path("suggestedContent").asText(""),
                                n.path("reason").asText("")
                        ));
                    }
                }
            } catch (Exception ex) {
                summary = aiRaw.get();
            }
        } else {
            summary = "Chưa gọi được Gemini API (hết quota hoặc thiếu key). Đã tách sẵn " + allSections.size()
                    + " đề mục và băm " + diagrams.size() + " sơ đồ.";
        }

        ExternalDocSyncResult result = new ExternalDocSyncResult(
                doc.getDocId(),
                doc.getTitle(),
                sourceType,
                sourceUrl,
                false,
                allSections.size(),
                topSections.size(),
                savedPercent,
                summary,
                suggestions,
                diagrams
        );

        saveSyncCache(doc.getDocId(), commitSha, contentHash, diagramShaConcat, result);
        return result;
    }

    private List<DiagramSummary> analyzeDiagramsWithCache(
            List<ExternalDocumentFetchService.DiagramImageRef> images,
            Long workspaceId
    ) {
        if (images == null || images.isEmpty()) return List.of();
        List<DiagramSummary> out = new ArrayList<>();
        for (ExternalDocumentFetchService.DiagramImageRef img : images) {
            if (out.size() >= MAX_DIAGRAM_IMAGES) break;
            byte[] bytes = externalDocumentFetchService.downloadDiagramImage(img);
            if (bytes == null || bytes.length == 0) continue;
            String sha = sha256Bytes(bytes);

            String cachedSummary = jdbcTemplate.query(
                    "SELECT summary_text FROM diagram_image_cache WHERE image_sha256 = ?",
                    rs -> rs.next() ? rs.getString("summary_text") : null,
                    sha
            );
            if (StringUtils.hasText(cachedSummary)) {
                out.add(new DiagramSummary(img.sectionTitle(), img.altText(), sha, true, cachedSummary));
                continue;
            }

            String mime = guessMimeType(img.imageUrl(), bytes);
            String prompt = "Hãy mô tả ngắn gọn (tối đa 5 câu tiếng Việt) các thành phần, thực thể/bảng dữ liệu, API hoặc luồng xử lý chính xuất hiện trong sơ đồ kỹ thuật thuộc mục '"
                    + img.sectionTitle() + "' này để dùng đối chiếu với code backend/frontend.";
            Optional<String> visionSummary = geminiDirectClient.analyzeDiagramImage(bytes, mime, prompt, workspaceId);
            if (visionSummary.isPresent()) {
                String text = visionSummary.get().trim();
                try {
                    jdbcTemplate.update(
                            """
                                INSERT INTO diagram_image_cache (image_sha256, source_url, mime_type, summary_text)
                                VALUES (?, ?, ?, ?)
                                ON CONFLICT (image_sha256) DO UPDATE SET summary_text = EXCLUDED.summary_text, updated_at = CURRENT_TIMESTAMP
                            """,
                            sha,
                            img.imageUrl().length() > 1000 ? img.imageUrl().substring(0, 1000) : img.imageUrl(),
                            mime,
                            text
                    );
                } catch (Exception ignored) {}
                out.add(new DiagramSummary(img.sectionTitle(), img.altText(), sha, false, text));
            }
        }
        return out;
    }

    private Optional<ExternalDocSyncResult> tryLoadCachedResult(
            DocumentEntity doc,
            String commitSha,
            String contentHash,
            List<DiagramSummary> diagrams
    ) {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT commit_sha, content_hash, suggestions_json FROM external_doc_sync_cache WHERE document_id = ?",
                    doc.getDocId()
            );
            if (rows.isEmpty()) return Optional.empty();
            Map<String, Object> row = rows.get(0);
            String storedHash = String.valueOf(row.get("content_hash"));
            String storedCommit = row.get("commit_sha") != null ? String.valueOf(row.get("commit_sha")) : null;
            if (!Objects.equals(storedHash, contentHash)) return Optional.empty();
            if (StringUtils.hasText(commitSha) && !Objects.equals(storedCommit, commitSha)) return Optional.empty();

            JsonNode root = objectMapper.readTree(String.valueOf(row.get("suggestions_json")));
            List<DocPatchSuggestion> suggestions = objectMapper.convertValue(
                    root.path("suggestions"),
                    new TypeReference<List<DocPatchSuggestion>>() {}
            );
            return Optional.of(new ExternalDocSyncResult(
                    doc.getDocId(),
                    doc.getTitle(),
                    doc.getSourceType(),
                    doc.getSourceUrl(),
                    true,
                    root.path("totalSections").asInt(0),
                    root.path("sentSections").asInt(0),
                    100,
                    root.path("summary").asText("Dùng kết quả cache (0 token)."),
                    suggestions != null ? suggestions : List.of(),
                    diagrams
            ));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private void saveSyncCache(
            Long documentId,
            String commitSha,
            String contentHash,
            String imageHashes,
            ExternalDocSyncResult result
    ) {
        try {
            String json = objectMapper.writeValueAsString(Map.of(
                    "summary", result.summary(),
                    "totalSections", result.totalSections(),
                    "sentSections", result.sentSections(),
                    "suggestions", result.suggestions()
            ));
            jdbcTemplate.update(
                    """
                        INSERT INTO external_doc_sync_cache (document_id, commit_sha, content_hash, image_hashes_json, suggestions_json)
                        VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT (document_id) DO UPDATE SET
                            commit_sha = EXCLUDED.commit_sha,
                            content_hash = EXCLUDED.content_hash,
                            image_hashes_json = EXCLUDED.image_hashes_json,
                            suggestions_json = EXCLUDED.suggestions_json,
                            updated_at = CURRENT_TIMESTAMP
                    """,
                    documentId,
                    commitSha,
                    contentHash,
                    imageHashes,
                    json
            );
        } catch (Exception ex) {
            log.debug("[ExternalDocSync] Không thể lưu cache: {}", ex.getMessage());
        }
    }

    private List<DocSection> splitIntoSections(String markdown) {
        if (!StringUtils.hasText(markdown)) return List.of();
        List<DocSection> sections = new ArrayList<>();
        String[] lines = markdown.split("\r?\n");
        String currentHeading = "Tổng quan";
        StringBuilder currentBody = new StringBuilder();

        for (String line : lines) {
            if (line.matches("^#{1,4}\\s+.+")) {
                if (currentBody.length() > 0) {
                    sections.add(new DocSection(currentHeading, currentBody.toString().trim()));
                    currentBody.setLength(0);
                }
                currentHeading = line.replaceFirst("^#{1,4}\\s+", "").trim();
            } else {
                currentBody.append(line).append("\n");
                if (currentBody.length() >= 1800) {
                    sections.add(new DocSection(currentHeading, currentBody.toString().trim()));
                    currentBody.setLength(0);
                }
            }
        }
        if (currentBody.length() > 0) {
            sections.add(new DocSection(currentHeading, currentBody.toString().trim()));
        }
        return sections;
    }

    private String buildTableOfContents(List<DocSection> sections) {
        StringBuilder sb = new StringBuilder();
        Set<String> seen = new LinkedHashSet<>();
        for (DocSection s : sections) {
            if (seen.add(s.heading())) {
                sb.append("- ").append(s.heading()).append("\n");
            }
            if (seen.size() >= 45) break;
        }
        return sb.toString().trim();
    }

    private List<DocSection> selectTopRelevantSections(List<DocSection> sections, String diffText) {
        if (sections.size() <= MAX_SELECTED_SECTIONS) {
            return sections;
        }
        Set<String> keywords = extractKeywords(diffText);
        if (keywords.isEmpty()) {
            return sections.subList(0, MAX_SELECTED_SECTIONS);
        }
        return sections.stream()
                .sorted((a, b) -> Integer.compare(scoreSection(b, keywords), scoreSection(a, keywords)))
                .limit(MAX_SELECTED_SECTIONS)
                .toList();
    }

    private int scoreSection(DocSection s, Set<String> keywords) {
        String haystack = (s.heading() + " " + s.body()).toLowerCase(Locale.ROOT);
        int score = 0;
        for (String kw : keywords) {
            if (s.heading().toLowerCase(Locale.ROOT).contains(kw)) {
                score += 4;
            } else if (haystack.contains(kw)) {
                score += 1;
            }
        }
        return score;
    }

    private Set<String> extractKeywords(String diff) {
        if (!StringUtils.hasText(diff)) return Set.of();
        Set<String> out = new LinkedHashSet<>();
        Matcher m = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{3,}").matcher(diff);
        Set<String> stop = Set.of("public", "private", "class", "import", "return", "string", "void", "const", "function", "null", "true", "false");
        while (m.find() && out.size() < 40) {
            String token = m.group().toLowerCase(Locale.ROOT);
            if (!stop.contains(token)) {
                out.add(token);
            }
        }
        return out;
    }

    private boolean isLiveExternalSource(String sourceType) {
        return "GOOGLE_DOCS".equals(sourceType)
                || "CONFLUENCE".equals(sourceType)
                || "NOTION".equals(sourceType)
                || "GITHUB_RAW".equals(sourceType);
    }

    private String guessMimeType(String url, byte[] bytes) {
        if (bytes.length >= 4 && bytes[0] == (byte) 0x89 && bytes[1] == 0x50) return "image/png";
        if (bytes.length >= 2 && bytes[0] == (byte) 0xFF && bytes[1] == (byte) 0xD8) return "image/jpeg";
        String lower = url != null ? url.toLowerCase(Locale.ROOT) : "";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        return "image/png";
    }

    private static String sha256Hex(String input) {
        return sha256Bytes((input != null ? input : "").getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Bytes(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception ex) {
            return String.valueOf(Arrays.hashCode(bytes));
        }
    }

    private static String stripCodeFence(String text) {
        String trimmed = text.trim();
        if (trimmed.startsWith("```")) {
            int nl = trimmed.indexOf('\n');
            if (nl > 0) trimmed = trimmed.substring(nl + 1);
            if (trimmed.endsWith("```")) trimmed = trimmed.substring(0, trimmed.length() - 3);
        }
        return trimmed.trim();
    }
}
