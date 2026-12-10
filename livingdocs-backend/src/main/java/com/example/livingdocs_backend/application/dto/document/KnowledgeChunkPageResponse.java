package com.example.livingdocs_backend.application.dto.document;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * Paginated list of RAG knowledge chunks from {@code knowledge_chunks}.
 */
public record KnowledgeChunkPageResponse(
        List<KnowledgeChunkItem> items,
        long totalItems,
        int page,
        int size,
        long totalPages,
        long indexedCount,
        Map<Long, Long> repoChunkCounts
) {
    public record KnowledgeChunkItem(
            Long chunkId,
            Long repositoryId,
            String repoName,
            Long documentId,
            String documentTitle,
            String sourcePath,
            String content,
            int charCount,
            int chunkIndex,
            String commitHash,
            boolean indexed,
            OffsetDateTime createdAt
    ) {}
}
