package com.example.livingdocs_backend.infrastructure.worker.handler;

import com.example.livingdocs_backend.application.dto.ai.DocCoverageResponseDto;
import com.example.livingdocs_backend.application.dto.job.RepoScanJobPayload;
import com.example.livingdocs_backend.application.port.CodeIndexServicePort;
import com.example.livingdocs_backend.application.port.JobHandler;
import com.example.livingdocs_backend.domain.model.CodeEntity;
import com.example.livingdocs_backend.domain.model.Job;
import com.example.livingdocs_backend.infrastructure.sse.JobStreamService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Handler quét toàn bộ cấu trúc mã nguồn của kho lưu trữ dưới nền (REPO_SCAN).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RepoScanJobHandler implements JobHandler {

    private final CodeIndexServicePort codeIndexService;
    private final ObjectMapper objectMapper;
    private final JobStreamService jobStreamService;

    @Override
    public String getJobType() {
        return Job.TYPE_REPO_SCAN;
    }

    @Override
    public void handle(Job job) throws Exception {
        log.info("[JobHandler - REPO_SCAN] Bắt đầu quét kho mã nguồn cho Job #{}", job.getJobId());

        if (job.getPayloadJson() == null || job.getPayloadJson().isBlank()) {
            log.warn("[JobHandler - REPO_SCAN] Payload rỗng cho Job #{}, bỏ qua.", job.getJobId());
            return;
        }

        RepoScanJobPayload payload = objectMapper.readValue(job.getPayloadJson(), RepoScanJobPayload.class);
        Long repoId = payload.getRepositoryId();

        jobStreamService.publishProgress(
                job.getJobId(),
                "FETCHING_REPO",
                20,
                "Đang lấy thông tin kho lưu trữ và cây mã nguồn...",
                Map.of("repositoryId", repoId != null ? repoId : 0L)
        );

        jobStreamService.publishProgress(
                job.getJobId(),
                "EXTRACTING_AST",
                45,
                "Đang quét mã nguồn và bóc tách thực thể AST từ kho lưu trữ...",
                Map.of("repositoryId", repoId != null ? repoId : 0L)
        );

        DocCoverageResponseDto coverage = codeIndexService.scanRepositoryAst(repoId, payload.getBranch(), payload.getActorId());

        jobStreamService.publishProgress(
                job.getJobId(),
                "RAG_CONTEXT",
                85,
                "Đang tổng hợp độ bao phủ và đối chiếu khoảng trống tài liệu...",
                Map.of("entitiesCount", coverage.getTotalEntities())
        );

        job.setResultJson(objectMapper.writeValueAsString(coverage));

        jobStreamService.publishProgress(
                job.getJobId(),
                "COMPLETED",
                100,
                "Hoàn tất quét AST và đánh giá độ bao phủ kho lưu trữ.",
                coverage
        );

        log.info("[JobHandler - REPO_SCAN] Hoàn tất quét kho mã nguồn cho Job #{}", job.getJobId());
    }
}
