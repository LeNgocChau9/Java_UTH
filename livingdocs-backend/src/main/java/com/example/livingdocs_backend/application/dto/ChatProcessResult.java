package com.example.livingdocs_backend.application.dto;

public record ChatProcessResult(
        String reply,
        String queryMode,
        String generatedSql,
        String provider,
        String model,
        boolean dataRetrievalSuccess
) {
}
