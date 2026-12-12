package com.example.livingdocs_backend.infrastructure.web.controller;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.livingdocs_backend.application.dto.github.CreateRepoRequest;
import com.example.livingdocs_backend.application.dto.github.RepoResponse;
import com.example.livingdocs_backend.application.dto.github.SyncRepoResponse;
import com.example.livingdocs_backend.application.port.CodeIndexServicePort;
import com.example.livingdocs_backend.application.service.DocsBundleService;
import com.example.livingdocs_backend.application.port.RepositoryServicePort;
import com.example.livingdocs_backend.domain.model.CodeEntity;
import com.example.livingdocs_backend.infrastructure.github.GitHubOAuthClient;
import com.example.livingdocs_backend.infrastructure.persistence.entity.GitHubConnectionEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.RepositoryEntity;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataCommitRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataGitHubConnectionRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataRepositoryRepository;
import com.example.livingdocs_backend.infrastructure.security.TenantAccessService;
import com.example.livingdocs_backend.infrastructure.security.UserPrincipal;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/**
 * Controller cung cấp REST API quản lý kho lưu trữ GitHub và đồng bộ dữ liệu.
 */
@RestController
@RequestMapping({"/api/repos", "/api/repositories"})
@RequiredArgsConstructor
@Tag(name = "Repositories", description = "Quản lý kết nối Repo GitHub và đồng bộ PR, Commit")
public class RepositoryController {

    private final RepositoryServicePort repositoryService;
    private final GitHubOAuthClient gitHubOAuthClient;
    private final SpringDataGitHubConnectionRepository gitHubConnectionRepository;
    private final SpringDataRepositoryRepository repositoryRepository;
    private final SpringDataCommitRepository commitRepository;
    private final CodeIndexServicePort codeIndexService;
    private final DocsBundleService docsBundleService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.livingdocs_backend.application.port.DocumentServicePort documentServicePort;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.livingdocs_backend.application.service.WebhookDeliveryService webhookDeliveryService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TenantAccessService tenantAccessService;

    @PostMapping
    @PreAuthorize("hasAnyRole('DEVELOPER','TECH_LEAD','MANAGER','ADMIN')")
    @Operation(summary = "Thêm kho lưu trữ GitHub vào Workspace")
    public ResponseEntity<RepoResponse> addRepository(
            @Valid @RequestBody CreateRepoRequest request,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {
        Long userId = userPrincipal != null ? userPrincipal.getUserId() : 1L;
        RepoResponse response = repositoryService.addRepository(request, userId);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/{id}/sync")
    @PreAuthorize("hasAnyRole('DEVELOPER','TECH_LEAD','MANAGER','ADMIN')")
    @Operation(summary = "Đồng bộ PR và Commit từ GitHub về Database")
    public ResponseEntity<SyncRepoResponse> syncRepository(
            @PathVariable("id") Long id,
            @RequestParam(value = "token", required = false) String token,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {
        Long userId = userPrincipal != null ? userPrincipal.getUserId() : 1L;
        SyncRepoResponse response = repositoryService.syncRepository(id, token, userId);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/{id}/setup-webhook")
    @PreAuthorize("hasAnyRole('DEVELOPER','TECH_LEAD','MANAGER','ADMIN')")
    @Operation(summary = "Tự động đăng ký GitHub Webhook real-time cho repository")
    public ResponseEntity<com.example.livingdocs_backend.application.port.GitHubClientPort.WebhookSetupResult> setupRepositoryWebhook(
            @PathVariable("id") Long id,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {
        Long userId = userPrincipal != null ? userPrincipal.getUserId() : 1L;
        return ResponseEntity.ok(repositoryService.setupRepositoryWebhook(id, userId));
    }

    @GetMapping(value = "/{id}/export-docs-zip", produces = {"application/zip", "application/octet-stream", "*/*"})
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Xuất ZIP tài liệu đã duyệt của kho", description = "Đóng gói tài liệu APPROVED và PUBLISHED theo targetPath, kèm README.md, SUMMARY.md và openapi.md.")
    public ResponseEntity<byte[]> exportRepositoryDocsZip(@PathVariable("id") Long id) {
        byte[] zip = docsBundleService.exportRepository(id);
        return ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"repository-" + id + "-docs.zip\"")
                .contentType(org.springframework.http.MediaType.parseMediaType("application/zip"))
                .body(zip);
    }

    @PostMapping("/{id}/reindex")
    @PreAuthorize("hasAnyRole('DEVELOPER','TECH_LEAD','MANAGER','ADMIN')")
    @Operation(summary = "Tái lập chỉ mục Vector RAG cho kho lưu trữ", description = "Băm nhỏ và lập vector embedding cho toàn bộ tài liệu PUBLISHED và thực thể code trong repository.")
    public ResponseEntity<java.util.Map<String, Object>> reindexRepository(@PathVariable("id") Long id) {
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(id);
        }
        int indexed = documentServicePort != null ? documentServicePort.reindexRepository(id) : 0;
        java.util.Map<String, Object> resp = new java.util.HashMap<>();
        resp.put("status", "SUCCESS");
        resp.put("repositoryId", id);
        resp.put("indexedChunks", indexed);
        resp.put("message", "Đã tái lập chỉ mục Vector RAG thành công cho kho lưu trữ.");
        return ResponseEntity.ok(resp);
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Lấy danh sách các Repository trong Workspace")
    public ResponseEntity<List<RepoResponse>> listRepositories(
            @RequestParam(value = "workspaceId", required = false) Long workspaceId,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {
        Long targetWorkspaceId = workspaceId;
        if (tenantAccessService != null) {
            TenantAccessService.TenantScope scope = tenantAccessService.currentScope();
            if (scope.unassigned()) {
                return ResponseEntity.ok(List.of());
            }
            targetWorkspaceId = tenantAccessService.resolveReadWorkspaceId(workspaceId);
        } else if (targetWorkspaceId == null) {
            targetWorkspaceId = 1L;
        }
        Long userId = userPrincipal != null ? userPrincipal.getUserId() : null;
        if (targetWorkspaceId != null) {
            autoImportReposIfNeeded(targetWorkspaceId, userId);
        }
        List<RepoResponse> list = repositoryService.listRepositories(workspaceId);
        return ResponseEntity.ok(list);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Lấy chi tiết một Repository theo ID")
    public ResponseEntity<RepoResponse> getRepository(@PathVariable("id") Long id) {
        RepoResponse repo = repositoryService.getRepository(id);
        return ResponseEntity.ok(repo);
    }

    @GetMapping("/{id}/pulls")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Lấy danh sách PR đã lưu của Repository")
    public ResponseEntity<List<com.example.livingdocs_backend.infrastructure.persistence.entity.PullRequestEntity>> getPullRequests(
            @PathVariable("id") Long id,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(id);
        }
        autoSyncRepoIfNeverSynced(id, userPrincipal != null ? userPrincipal.getUserId() : 1L);
        return ResponseEntity.ok(repositoryService.getRepoPullRequests(id));
    }

    @GetMapping("/{id}/commits")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Lấy danh sách Commits đã lưu của Repository")
    public ResponseEntity<List<com.example.livingdocs_backend.infrastructure.persistence.entity.CommitEntity>> getCommits(
            @PathVariable("id") Long id,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(id);
        }
        autoSyncRepoIfNeverSynced(id, userPrincipal != null ? userPrincipal.getUserId() : 1L);
        return ResponseEntity.ok(repositoryService.getRepoCommits(id));
    }

    @GetMapping("/{id}/webhook-deliveries")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Lấy lịch sử giao nhận GitHub Webhook của Repository")
    public ResponseEntity<List<com.example.livingdocs_backend.infrastructure.persistence.entity.WebhookDeliveryEntity>> getWebhookDeliveries(
            @PathVariable("id") Long id) {
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(id);
        }
        if (webhookDeliveryService == null) {
            return ResponseEntity.ok(List.of());
        }
        return ResponseEntity.ok(webhookDeliveryService.getDeliveriesByRepository(id));
    }

    @GetMapping("/{id}/tree")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Lấy cây thư mục và danh sách file thực tế từ GitHub API")
    public ResponseEntity<List<com.example.livingdocs_backend.application.dto.github.GitHubFileDto>> getRepositoryTree(
            @PathVariable("id") Long id,
            @RequestParam(value = "sha", required = false) String sha,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {
        Long userId = userPrincipal != null ? userPrincipal.getUserId() : 1L;
        return ResponseEntity.ok(repositoryService.getRepositoryTree(id, sha, userId));
    }

    @GetMapping("/{id}/file-content")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Lấy nội dung mã nguồn thực tế của file từ GitHub hoặc hệ thống")
    public ResponseEntity<java.util.Map<String, String>> getFileContent(
            @PathVariable("id") Long id,
            @RequestParam("path") String path,
            @RequestParam(value = "branch", required = false) String branch,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {
        Long userId = userPrincipal != null ? userPrincipal.getUserId() : 1L;
        String content = repositoryService.getFileContent(id, path, branch, userId);
        if (content == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(java.util.Map.of("filePath", path, "content", content));
    }

    @GetMapping("/{id}/code-entities")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Lấy danh sách các phần tử mã nguồn (Code Entities) theo Repo ID")
    public ResponseEntity<List<CodeEntity>> getCodeEntitiesByRepo(@PathVariable("id") Long id) {
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(id);
        }
        if (codeIndexService == null) {
            return ResponseEntity.ok(List.of());
        }
        return ResponseEntity.ok(codeIndexService.getEntitiesByRepository(id));
    }

    @PostMapping("/connections/{connectionId}/verify")
    @PreAuthorize("hasAnyRole('DEVELOPER','TECH_LEAD','MANAGER','ADMIN')")
    @Operation(summary = "Kiểm tra tính hợp lệ của GitHub Access Token và bắn cảnh báo nếu hết hạn/bị revoke")
    public ResponseEntity<com.example.livingdocs_backend.application.dto.github.GitHubConnectionStatusResponse> verifyConnection(
            @PathVariable("connectionId") Long connectionId,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {
        Long userId = userPrincipal != null ? userPrincipal.getUserId() : 1L;
        return ResponseEntity.ok(repositoryService.verifyConnectionToken(connectionId, userId));
    }

    @PostMapping("/connections/verify-all")
    @PreAuthorize("hasAnyRole('DEVELOPER','TECH_LEAD','MANAGER','ADMIN')")
    @Operation(summary = "Quét kiểm tra toàn bộ kết nối GitHub Token trong workspace và bắn cảnh báo")
    public ResponseEntity<List<com.example.livingdocs_backend.application.dto.github.GitHubConnectionStatusResponse>> verifyAllConnections(
            @RequestParam(value = "workspaceId", required = false) Long workspaceId,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {
        Long userId = userPrincipal != null ? userPrincipal.getUserId() : 1L;
        return ResponseEntity.ok(repositoryService.verifyWorkspaceConnections(workspaceId, userId));
    }

    @GetMapping("/connections")
    @PreAuthorize("hasAnyRole('DEVELOPER','STAFF','MANAGER','TECH_LEAD','ADMIN')")
    @Operation(summary = "Lấy kết nối GitHub dùng chung của nhóm và trạng thái hiện tại")
    public ResponseEntity<List<com.example.livingdocs_backend.application.dto.github.GitHubConnectionStatusResponse>> listConnections(
            @RequestParam(value = "workspaceId", required = false) Long workspaceId) {
        List<GitHubConnectionEntity> connections;
        if (tenantAccessService != null) {
            TenantAccessService.TenantScope scope = tenantAccessService.currentScope();
            if (scope.unassigned()) {
                return ResponseEntity.ok(List.of());
            }
            Long targetWorkspaceId = tenantAccessService.resolveReadWorkspaceId(workspaceId);
            connections = targetWorkspaceId != null
                    ? gitHubConnectionRepository.findFirstByWorkspaceIdOrderByUpdatedAtDesc(targetWorkspaceId)
                            .map(List::of).orElseGet(List::of)
                    : new java.util.ArrayList<>(gitHubConnectionRepository.findAll().stream()
                            .filter(c -> c.getWorkspaceId() != null)
                            .collect(java.util.stream.Collectors.toMap(
                                    GitHubConnectionEntity::getWorkspaceId,
                                    c -> c,
                                    (a, b) -> {
                                        var at = a.getUpdatedAt();
                                        var bt = b.getUpdatedAt();
                                        if (at == null) return b;
                                        if (bt == null) return a;
                                        return bt.isAfter(at) ? b : a;
                                    }))
                            .values());
        } else {
            Long targetWorkspaceId = workspaceId != null ? workspaceId : 1L;
            connections = gitHubConnectionRepository.findFirstByWorkspaceIdOrderByUpdatedAtDesc(targetWorkspaceId)
                    .map(List::of).orElseGet(List::of);
        }
        List<com.example.livingdocs_backend.application.dto.github.GitHubConnectionStatusResponse> list = connections
                .stream()
                .map(conn -> com.example.livingdocs_backend.application.dto.github.GitHubConnectionStatusResponse
                        .builder()
                        .connectionId(conn.getConnectionId())
                        .workspaceId(conn.getWorkspaceId())
                        .userId(conn.getUserId())
                        .githubUsername(conn.getGithubUsername())
                        .status(conn.getStatus())
                        .valid("CONNECTED".equalsIgnoreCase(conn.getStatus()))
                        .tokenScope(conn.getTokenScope())
                        .tokenExpiresAt(conn.getTokenExpiresAt())
                        .lastCheckedAt(conn.getUpdatedAt())
                        .renewUrl(!"CONNECTED".equalsIgnoreCase(conn.getStatus()) ? "/api/auth/github?mode=link" : null)
                        .build())
                .toList();
        return ResponseEntity.ok(list);
    }

    @PostMapping("/connections/group/unlink")
    @PreAuthorize("hasAnyRole('TECH_LEAD','MANAGER','ADMIN')")
    @Operation(summary = "Hủy liên kết GitHub của nhóm và đóng băng toàn bộ tài liệu cũ")
    public ResponseEntity<java.util.Map<String, Object>> unlinkGroupGithub(
            @RequestParam(value = "workspaceId", required = false) Long workspaceId,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {
        Long userId = userPrincipal != null ? userPrincipal.getUserId() : 1L;
        repositoryService.unlinkGroupGithubConnection(workspaceId, userId);
        return ResponseEntity.ok(java.util.Map.of(
                "unlinked", true,
                "message", "Đã hủy liên kết GitHub của nhóm và đóng băng toàn bộ tài liệu cũ."));
    }

    @PostMapping("/connections/group/pat")
    @PreAuthorize("hasAnyRole('TECH_LEAD','MANAGER','ADMIN')")
    @Operation(summary = "Liên kết hoặc cập nhật GitHub của nhóm bằng Personal Access Token")
    public ResponseEntity<com.example.livingdocs_backend.application.dto.github.GitHubConnectionStatusResponse> connectGroupPat(
            @RequestBody java.util.Map<String, Object> body,
            @AuthenticationPrincipal UserPrincipal userPrincipal) {
        Long userId = userPrincipal != null ? userPrincipal.getUserId() : 1L;
        Long workspaceId = null;
        if (body != null && body.get("workspaceId") instanceof Number num) {
            workspaceId = num.longValue();
        }
        String githubToken = body != null && body.get("githubToken") != null
                ? String.valueOf(body.get("githubToken"))
                : "";
        return ResponseEntity.ok(repositoryService.connectGroupPatToken(workspaceId, githubToken, userId));
    }

    private void autoImportReposIfNeeded(Long workspaceId, Long userId) {
        if (workspaceId == null) {
            return;
        }
        try {
            var primaryConnOpt = gitHubConnectionRepository.findFirstByWorkspaceIdOrderByUpdatedAtDesc(workspaceId);
            if (primaryConnOpt.isEmpty()) {
                return;
            }
            GitHubConnectionEntity primaryConn = primaryConnOpt.get();
            if (repositoryRepository.findByConnectionId(primaryConn.getConnectionId()).isEmpty()
                    && repositoryRepository.findByWorkspaceId(workspaceId).stream()
                            .noneMatch(r -> Boolean.TRUE.equals(r.getIsActive()))) {
                importReposFromConnection(workspaceId, primaryConn);
            }
        } catch (Exception ignored) {
        }
    }

    private void importReposFromConnection(Long workspaceId, GitHubConnectionEntity conn) {
        if (conn == null || conn.getConnectionId() == null) {
            return;
        }
        List<GitHubOAuthClient.GitHubRepoItem> ghRepos = gitHubOAuthClient
                .fetchUserRepositories(conn.getAccessTokenEncrypted(), conn.getGithubUsername());
        for (GitHubOAuthClient.GitHubRepoItem item : ghRepos) {
            if (!StringUtils.hasText(item.fullName())) {
                continue;
            }
            String fullName = item.fullName().trim();
            String name = StringUtils.hasText(item.name())
                    ? item.name().trim()
                    : (fullName.contains("/") ? fullName.substring(fullName.indexOf('/') + 1) : fullName);
            Long ghRepoId = item.id() != null ? item.id() : (long) Math.abs(fullName.hashCode());

            RepositoryEntity existing = repositoryRepository
                    .findByWorkspaceIdAndRepoFullName(workspaceId, fullName)
                    .orElseGet(() -> repositoryRepository
                            .findByWorkspaceIdAndGithubRepoId(workspaceId, ghRepoId)
                            .orElse(null));

            if (existing != null) {
                existing.setConnectionId(conn.getConnectionId());
                existing.setUpdatedAt(Instant.now());
                repositoryRepository.save(existing);
            } else {
                RepositoryEntity entity = RepositoryEntity.builder()
                        .workspaceId(workspaceId)
                        .connectionId(conn.getConnectionId())
                        .githubRepoId(ghRepoId)
                        .repoName(name)
                        .repoFullName(fullName)
                        .defaultBranch(StringUtils.hasText(item.defaultBranch()) ? item.defaultBranch().trim() : "main")
                        .cloneUrl(StringUtils.hasText(item.cloneUrl()) ? item.cloneUrl().trim()
                                : "https://github.com/" + fullName + ".git")
                        .isActive(true)
                        .autoDocEnabled(true)
                        .createdAt(Instant.now())
                        .updatedAt(Instant.now())
                        .build();
                repositoryRepository.save(entity);
            }
        }
    }

    private void autoSyncRepoIfNeverSynced(Long repositoryId, Long userId) {
        try {
            Optional<RepositoryEntity> repoOpt = repositoryRepository.findById(repositoryId);
            if (repoOpt.isPresent()) {
                RepositoryEntity repo = repoOpt.get();
                // Đồng bộ nếu chưa từng sync hoặc đã quá 3 phút kể từ lần sync trước
                boolean isStale = repo.getLastSyncedAt() == null ||
                        repo.getLastSyncedAt().isBefore(java.time.Instant.now().minus(java.time.Duration.ofMinutes(3)));
                if (isStale) {
                    repositoryService.syncRepository(repositoryId, null, userId);
                }
            }
        } catch (Exception ignored) {
        }
    }
}
