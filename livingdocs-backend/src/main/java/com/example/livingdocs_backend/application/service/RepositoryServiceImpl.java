package com.example.livingdocs_backend.application.service;

import com.example.livingdocs_backend.application.dto.github.*;
import com.example.livingdocs_backend.application.port.AuditServicePort;
import com.example.livingdocs_backend.application.port.GitHubClientPort;
import com.example.livingdocs_backend.application.port.RepositoryServicePort;
import com.example.livingdocs_backend.domain.exception.AuthenticationException;
import com.example.livingdocs_backend.domain.exception.GitHubApiException;
import com.example.livingdocs_backend.domain.model.AuditAction;
import com.example.livingdocs_backend.infrastructure.persistence.entity.CommitEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.GitHubConnectionEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.PullRequestEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.RepositoryEntity;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataCommitRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataGitHubConnectionRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataPullRequestRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataRepositoryRepository;
import com.example.livingdocs_backend.infrastructure.security.TenantAccessService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class RepositoryServiceImpl implements RepositoryServicePort {

    private final ConcurrentHashMap<Long, Object> repoSyncLocks = new ConcurrentHashMap<>();

    private final SpringDataRepositoryRepository repositoryRepository;
    private final SpringDataPullRequestRepository pullRequestRepository;
    private final SpringDataCommitRepository commitRepository;
    private final SpringDataGitHubConnectionRepository gitHubConnectionRepository;
    private final GitHubClientPort gitHubClient;
    private final AuditServicePort auditServicePort;

    @Autowired(required = false)
    private TenantAccessService tenantAccessService;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocumentChangeAlertRepository alertRepository;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataDocumentRepository documentRepository;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.notification.ExternalIntegrationWebhookDispatcher webhookDispatcher;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.sse.SseNotificationService sseNotificationService;

    @Autowired(required = false)
    private com.example.livingdocs_backend.application.port.JobQueue jobQueue;

    @Autowired(required = false)
    private com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.github.GitHubOAuthClient gitHubOAuthClient;

    @Autowired(required = false)
    private com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataCodeEntityRepository codeEntityRepository;

    @org.springframework.beans.factory.annotation.Value("${app.public-backend-url:https://livingdocs-backend.onrender.com}")
    private String publicBackendUrl;

    @org.springframework.beans.factory.annotation.Value("${github.webhook.secret:}")
    private String webhookSecret;

    private static final Long DEFAULT_WORKSPACE_ID = 1L;

    @Override
    @Transactional
    public RepoResponse addRepository(CreateRepoRequest request, Long currentUserId) {
        Long workspaceId = tenantAccessService != null
                ? tenantAccessService.resolveWriteWorkspaceId(request.workspaceId())
                : (request.workspaceId() != null ? request.workspaceId() : DEFAULT_WORKSPACE_ID);
        String repoFullName = request.repoFullName().trim();
        String repoName = StringUtils.hasText(request.repoName())
                ? request.repoName().trim()
                : extractRepoName(repoFullName);

        // Kiểm tra xem repo đã tồn tại trong workspace này chưa
        Optional<RepositoryEntity> existing = repositoryRepository.findByWorkspaceIdAndRepoFullName(workspaceId,
                repoFullName);
        if (existing.isPresent()) {
            return mapToRepoResponse(existing.get());
        }

        // Tìm hoặc tạo kết nối GitHub connection cho workspace
        Long connectionId = resolveOrCreateConnection(workspaceId, currentUserId, request.githubToken(), repoFullName);

        Long githubRepoId = request.githubRepoId() != null
                ? request.githubRepoId()
                : (long) Math.abs(repoFullName.hashCode());

        RepositoryEntity entity = RepositoryEntity.builder()
                .workspaceId(workspaceId)
                .connectionId(connectionId)
                .githubRepoId(githubRepoId)
                .repoName(repoName)
                .repoFullName(repoFullName)
                .defaultBranch(StringUtils.hasText(request.defaultBranch()) ? request.defaultBranch().trim() : "main")
                .cloneUrl(StringUtils.hasText(request.cloneUrl()) ? request.cloneUrl().trim()
                        : "https://github.com/" + repoFullName + ".git")
                .isActive(true)
                .autoDocEnabled(true)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();

        RepositoryEntity saved = repositoryRepository.save(entity);
        log.info("Đã thêm Repository [{}] vào Workspace [{}] thành công", repoFullName, workspaceId);

        // Tự động đăng ký GitHub Webhook real-time (best-effort, không chặn luồng thêm repo)
        try {
            String token = resolveTokenForSync(saved, request.githubToken(), currentUserId);
            String[] parts = parseOwnerAndRepo(saved.getRepoFullName());
            ensureWebhookQuietly(saved, token, parts[0], parts[1]);
        } catch (Exception ignored) {
        }

        return mapToRepoResponse(saved);
    }

    @Override
    @Transactional
    public GitHubClientPort.WebhookSetupResult setupRepositoryWebhook(Long repositoryId, Long currentUserId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(repositoryId);
        }
        RepositoryEntity repo = repositoryRepository.findById(repositoryId)
                .orElseThrow(() -> new GitHubApiException("Không tìm thấy repository với ID: " + repositoryId, 404));
        if (tenantAccessService != null) {
            tenantAccessService.requireWorkspaceAccess(repo.getWorkspaceId());
        }
        String[] parts = parseOwnerAndRepo(repo.getRepoFullName());
        String token = resolveTokenForSync(repo, null, currentUserId);
        return ensureWebhookQuietly(repo, token, parts[0], parts[1]);
    }

    private GitHubClientPort.WebhookSetupResult ensureWebhookQuietly(
            RepositoryEntity repo, String token, String owner, String repoName) {
        String base = StringUtils.hasText(publicBackendUrl)
                ? publicBackendUrl.trim().replaceAll("/+$", "")
                : "https://livingdocs-backend.onrender.com";
        String webhookUrl = base + "/api/webhooks/github";
        try {
            GitHubClientPort.WebhookSetupResult res = gitHubClient.ensureRepositoryWebhook(
                    token, owner, repoName, webhookUrl, webhookSecret);
            log.info("[WebhookAutoSetup] Repo [{}]: registered={}, msg={}",
                    repo.getRepoFullName(), res.registered(), res.message());
            return res;
        } catch (Exception ex) {
            log.warn("[WebhookAutoSetup] Lỗi gắn Webhook cho [{}]: {}", repo.getRepoFullName(), ex.getMessage());
            return new GitHubClientPort.WebhookSetupResult(false, null, webhookUrl, ex.getMessage());
        }
    }

    @Override
    @Transactional
    public SyncRepoResponse syncRepository(Long repositoryId, String explicitToken, Long currentUserId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(repositoryId);
        }
        Object lock = repoSyncLocks.computeIfAbsent(repositoryId, k -> new Object());
        synchronized (lock) {
            RepositoryEntity repo = repositoryRepository.findById(repositoryId)
                    .orElseThrow(
                            () -> new GitHubApiException("Không tìm thấy repository với ID: " + repositoryId, 404));
            if (tenantAccessService != null) {
                tenantAccessService.requireWorkspaceAccess(repo.getWorkspaceId());
            }

            String[] parts = parseOwnerAndRepo(repo.getRepoFullName());
            String owner = parts[0];
            String repoName = parts[1];

            // Lấy token để gọi GitHub API
            String token = resolveTokenForSync(repo, explicitToken, currentUserId);

            log.info("Bắt đầu đồng bộ repository [{}] (ID: {})...", repo.getRepoFullName(), repositoryId);

            // Ghi nhận mốc commit cũ nhất gần đây trong DB trước khi đồng bộ (chỉ bắt commit thiếu cho repo đã có commit cũ)
            List<CommitEntity> previousCommits = commitRepository.findByRepositoryIdOrderByCommittedAtDesc(repositoryId);
            String previousCommitSha = (previousCommits != null && !previousCommits.isEmpty())
                    ? previousCommits.get(0).getCommitHash()
                    : null;
            boolean hadExistingBaseline = StringUtils.hasText(previousCommitSha);

            // 1. Đồng bộ Pull Requests (cả open và closed) + cảnh báo PR mở mới nếu repo đã từng đồng bộ
            int syncedPrs = syncPullRequests(repo, token, owner, repoName, hadExistingBaseline);

            // 2. Đồng bộ Commits + đối chiếu số commit bị thiếu so với mốc cũ
            CommitSyncSummary commitSummary = syncCommitsWithCatchUp(repo, token, owner, repoName, previousCommitSha);

            // 3. Tự động đảm bảo GitHub Webhook real-time đã được gắn trên repo
            GitHubClientPort.WebhookSetupResult webhookRes = ensureWebhookQuietly(repo, token, owner, repoName);

            // 4. Cập nhật last_synced_at
            Instant now = Instant.now();
            repo.setLastSyncedAt(now);
            repo.setUpdatedAt(now);
            repositoryRepository.save(repo);

            // 5. Nếu kho chưa có dữ liệu AST trong code_entities, tự đẩy tác vụ quét AST nền
            if (codeEntityRepository != null && jobQueue != null && objectMapper != null) {
                try {
                    if (codeEntityRepository.findByRepositoryId(repo.getRepositoryId()).isEmpty()) {
                        var scanPayload = com.example.livingdocs_backend.application.dto.job.RepoScanJobPayload.builder()
                                .repositoryId(repo.getRepositoryId())
                                .branch(repo.getDefaultBranch())
                                .actorId(currentUserId)
                                .build();
                        jobQueue.enqueue("REPO_SCAN", objectMapper.writeValueAsString(scanPayload));
                    }
                } catch (Exception ex) {
                    log.debug("[SyncRepo] Bỏ qua đẩy REPO_SCAN nền cho {}: {}", repo.getRepoFullName(), ex.getMessage());
                }
            }

            String summaryMessage = commitSummary.missedCommitsCount() > 0
                    ? String.format("Đồng bộ thành công! Phát hiện & bù %d commit bị thiếu (từ %s → %s).",
                            commitSummary.missedCommitsCount(),
                            shortSha(previousCommitSha),
                            shortSha(commitSummary.latestCommitSha()))
                    : "Đồng bộ repository thành công!";

            log.info("Hoàn tất đồng bộ [{}]: {} PRs, {} Commits, {} commit bị thiếu, webhook={}",
                    repo.getRepoFullName(), syncedPrs, commitSummary.syncedCount(),
                    commitSummary.missedCommitsCount(), webhookRes.registered());

            return SyncRepoResponse.builder()
                    .repositoryId(repo.getRepositoryId())
                    .repoFullName(repo.getRepoFullName())
                    .syncedPullRequestsCount(syncedPrs)
                    .syncedCommitsCount(commitSummary.syncedCount())
                    .missedCommitsCount(commitSummary.missedCommitsCount())
                    .previousCommitSha(previousCommitSha)
                    .latestCommitSha(commitSummary.latestCommitSha())
                    .webhookRegistered(webhookRes.registered())
                    .webhookMessage(webhookRes.message())
                    .syncedAt(now)
                    .message(summaryMessage)
                    .build();
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<RepoResponse> listRepositories(Long workspaceId) {
        if (tenantAccessService != null) {
            TenantAccessService.TenantScope scope = tenantAccessService.currentScope();
            if (scope.unassigned()) {
                return List.of();
            }
            Long targetWorkspaceId = tenantAccessService.resolveReadWorkspaceId(workspaceId);
            return filterActiveGroupRepositories(targetWorkspaceId).stream()
                    .map(this::mapToRepoResponse)
                    .toList();
        }
        Long targetWorkspaceId = workspaceId != null ? workspaceId : DEFAULT_WORKSPACE_ID;
        return filterActiveGroupRepositories(targetWorkspaceId).stream()
                .map(this::mapToRepoResponse)
                .toList();
    }

    private List<RepositoryEntity> filterActiveGroupRepositories(Long targetWorkspaceId) {
        List<RepositoryEntity> list = targetWorkspaceId != null
                ? repositoryRepository.findByWorkspaceId(targetWorkspaceId)
                : repositoryRepository.findAll();
        if (targetWorkspaceId == null) {
            Map<Long, Long> primaryByWorkspace = gitHubConnectionRepository.findAll().stream()
                    .filter(c -> c.getWorkspaceId() != null && c.getConnectionId() != null)
                    .collect(Collectors.toMap(
                            GitHubConnectionEntity::getWorkspaceId,
                            c -> c,
                            (a, b) -> {
                                Instant at = a.getUpdatedAt();
                                Instant bt = b.getUpdatedAt();
                                if (at == null) return b;
                                if (bt == null) return a;
                                return bt.isAfter(at) ? b : a;
                            }))
                    .entrySet().stream()
                    .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().getConnectionId()));
            return list.stream()
                    .filter(r -> Boolean.TRUE.equals(r.getIsActive()))
                    .filter(r -> r.getWorkspaceId() != null
                            && primaryByWorkspace.get(r.getWorkspaceId()) != null
                            && primaryByWorkspace.get(r.getWorkspaceId()).equals(r.getConnectionId()))
                    .toList();
        }
        Long primaryConnId = gitHubConnectionRepository.findFirstByWorkspaceIdOrderByUpdatedAtDesc(targetWorkspaceId)
                .map(GitHubConnectionEntity::getConnectionId)
                .orElse(null);
        if (primaryConnId == null) {
            return List.of();
        }
        return list.stream()
                .filter(r -> Boolean.TRUE.equals(r.getIsActive()))
                .filter(r -> primaryConnId.equals(r.getConnectionId()))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public RepoResponse getRepository(Long repositoryId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(repositoryId);
        }
        RepositoryEntity repo = repositoryRepository.findById(repositoryId)
                .orElseThrow(() -> new GitHubApiException("Không tìm thấy repository với ID: " + repositoryId, 404));
        if (tenantAccessService != null) {
            tenantAccessService.requireWorkspaceAccess(repo.getWorkspaceId());
        }
        return mapToRepoResponse(repo);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PullRequestEntity> getRepoPullRequests(Long repositoryId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(repositoryId);
        }
        return pullRequestRepository.findByRepositoryIdOrderByGithubCreatedAtDesc(repositoryId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<CommitEntity> getRepoCommits(Long repositoryId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(repositoryId);
        }
        return commitRepository.findByRepositoryIdOrderByCommittedAtDesc(repositoryId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<GitHubFileDto> getRepositoryTree(Long repositoryId, String treeSha, Long currentUserId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(repositoryId);
        }
        RepositoryEntity repo = repositoryRepository.findById(repositoryId)
                .orElseThrow(() -> new GitHubApiException("Không tìm thấy repository với ID: " + repositoryId, 404));
        if (tenantAccessService != null) {
            tenantAccessService.requireWorkspaceAccess(repo.getWorkspaceId());
        }

        String[] parts = parseOwnerAndRepo(repo.getRepoFullName());
        String owner = parts[0];
        String repoName = parts[1];

        String token = resolveTokenForSync(repo, null, currentUserId);
        String sha = StringUtils.hasText(treeSha) ? treeSha.trim() : repo.getDefaultBranch();

        log.info("Lấy cây thư mục từ GitHub cho [{}] @{}", repo.getRepoFullName(), sha);
        try {
            return gitHubClient.getRepositoryTree(token, owner, repoName, sha, true);
        } catch (Exception ex) {
            log.warn("Không thể lấy cây Git tree từ GitHub API cho {}: {}. Trả về rỗng.", repo.getRepoFullName(),
                    ex.getMessage());
            return Collections.emptyList();
        }
    }

    private int syncPullRequests(RepositoryEntity repo, String token, String owner, String repoName, boolean hadExistingBaseline) {
        List<GitHubPullRequestDto> prs;
        try {
            prs = gitHubClient.listPullRequests(token, owner, repoName, "all");
        } catch (Exception ex) {
            log.warn("Không thể lấy danh sách PR cho {}/{} (thử lấy open): {}", owner, repoName, ex.getMessage());
            prs = gitHubClient.listPullRequests(token, owner, repoName, "open");
        }

        if (prs == null || prs.isEmpty()) {
            return 0;
        }

        // ponytail: Tải tất cả PR hiện có vào Map để update in-place, tránh duplicate
        // key uk_pr_repo_number và N+1 queries
        Map<Integer, PullRequestEntity> existingPrMap = pullRequestRepository
                .findByRepositoryId(repo.getRepositoryId()).stream()
                .collect(Collectors.toMap(PullRequestEntity::getPrNumber, p -> p, (p1, p2) -> p1));

        Set<Integer> processedPrNumbers = new HashSet<>();
        List<PullRequestEntity> entitiesToSave = new ArrayList<>();
        List<GitHubPullRequestDto> newlyDiscoveredOpenPrs = new ArrayList<>();

        for (GitHubPullRequestDto prDto : prs) {
            if (prDto.number() == null || !processedPrNumbers.add(prDto.number())) {
                continue;
            }

            PullRequestEntity prEntity = existingPrMap.get(prDto.number());
            boolean isNewPr = (prEntity == null);
            boolean headUpdated = (!isNewPr && StringUtils.hasText(prDto.headCommitSha())
                    && !prDto.headCommitSha().equals(prEntity.getHeadCommitHash()));
            if (prEntity == null) {
                prEntity = PullRequestEntity.builder()
                        .repositoryId(repo.getRepositoryId())
                        .prNumber(prDto.number())
                        .createdAt(Instant.now())
                        .build();
                existingPrMap.put(prDto.number(), prEntity);
            }

            prEntity.setGithubPrId(prDto.id() != null ? prDto.id() : (long) prDto.number());
            prEntity.setTitle(StringUtils.hasText(prDto.title()) ? prDto.title() : "No Title");
            prEntity.setHeadBranch(prDto.headBranch() != null ? prDto.headBranch() : "");
            prEntity.setBaseBranch(prDto.baseBranch() != null ? prDto.baseBranch() : repo.getDefaultBranch());
            prEntity.setHeadCommitHash(prDto.headCommitSha() != null ? prDto.headCommitSha() : "");
            prEntity.setBaseCommitHash(prDto.baseCommitSha() != null ? prDto.baseCommitSha() : "");
            prEntity.setState(prDto.state() != null ? prDto.state().toUpperCase() : "OPEN");
            prEntity.setAuthorUsername(prDto.authorLogin());
            prEntity.setGithubCreatedAt(prDto.createdAt());
            prEntity.setGithubUpdatedAt(prDto.updatedAt());
            prEntity.setGithubClosedAt(prDto.closedAt());
            prEntity.setUpdatedAt(Instant.now());

            entitiesToSave.add(prEntity);
            if (hadExistingBaseline && (isNewPr || headUpdated) && "OPEN".equalsIgnoreCase(prEntity.getState())) {
                newlyDiscoveredOpenPrs.add(prDto);
            }
        }

        pullRequestRepository.saveAll(entitiesToSave);

        if (!newlyDiscoveredOpenPrs.isEmpty()) {
            notifyCaughtUpPullRequests(repo, newlyDiscoveredOpenPrs);
        }
        return entitiesToSave.size();
    }

    private record CommitSyncSummary(int syncedCount, int missedCommitsCount, String latestCommitSha) {}

    private CommitSyncSummary syncCommitsWithCatchUp(
            RepositoryEntity repo, String token, String owner, String repoName, String previousCommitSha) {
        String defaultBranch = StringUtils.hasText(repo.getDefaultBranch()) ? repo.getDefaultBranch().trim() : "main";
        List<GitHubCommitDto> commits = gitHubClient.listCommits(token, owner, repoName, defaultBranch, 100);
        if (commits == null) {
            commits = Collections.emptyList();
        }

        // ponytail: Tải tất cả Commits hiện có vào Map để update in-place, tránh
        // duplicate key uk_commit_repo_hash và N+1 queries
        Map<String, CommitEntity> existingCommitMap = commitRepository
                .findByRepositoryId(repo.getRepositoryId()).stream()
                .collect(Collectors.toMap(CommitEntity::getCommitHash, c -> c, (c1, c2) -> c1));

        // Chỉ tính commit bị thiếu khi repo ĐÃ TỪNG có commit cũ trong hệ thống
        int missedCommitsCount = 0;
        List<GitHubCommitDto> missedCommitsChronological = new ArrayList<>();
        String latestCommitSha = commits.isEmpty() ? previousCommitSha : commits.get(0).sha();

        if (StringUtils.hasText(previousCommitSha) && StringUtils.hasText(latestCommitSha)
                && !previousCommitSha.equals(latestCommitSha)) {
            GitHubClientPort.CommitCompareResult compare = gitHubClient.compareCommits(
                    token, owner, repoName, previousCommitSha, defaultBranch);
            if (compare != null && compare.aheadBy() > 0) {
                missedCommitsCount = compare.aheadBy();
                if (compare.commits() != null && !compare.commits().isEmpty()) {
                    missedCommitsChronological.addAll(compare.commits());
                }
            } else if (compare == null) {
                // Fallback nếu baseSha không compare được (force-push / lịch sử dài)
                for (GitHubCommitDto dto : commits) {
                    if (!StringUtils.hasText(dto.sha()) || previousCommitSha.equals(dto.sha())
                            || existingCommitMap.containsKey(dto.sha())) {
                        break;
                    }
                    missedCommitsChronological.add(dto);
                }
                Collections.reverse(missedCommitsChronological);
                missedCommitsCount = missedCommitsChronological.size();
            }
        }

        // Gộp danh sách commits từ listCommits + compareCommits để lưu đầy đủ vào DB
        List<GitHubCommitDto> allToSave = new ArrayList<>(commits);
        for (GitHubCommitDto mc : missedCommitsChronological) {
            if (StringUtils.hasText(mc.sha()) && allToSave.stream().noneMatch(c -> mc.sha().equals(c.sha()))) {
                allToSave.add(mc);
            }
        }

        Set<String> processedHashes = new HashSet<>();
        List<CommitEntity> entitiesToSave = new ArrayList<>();

        for (GitHubCommitDto commitDto : allToSave) {
            if (!StringUtils.hasText(commitDto.sha()) || !processedHashes.add(commitDto.sha())) {
                continue;
            }

            CommitEntity commitEntity = existingCommitMap.get(commitDto.sha());
            if (commitEntity == null) {
                commitEntity = CommitEntity.builder()
                        .repositoryId(repo.getRepositoryId())
                        .commitHash(commitDto.sha())
                        .createdAt(Instant.now())
                        .build();
                existingCommitMap.put(commitDto.sha(), commitEntity);
            }

            commitEntity.setAuthorName(commitDto.authorName() != null ? commitDto.authorName() : "Unknown");
            commitEntity.setAuthorEmail(commitDto.authorEmail());
            commitEntity.setCommitMessage(commitDto.message() != null ? commitDto.message() : "");
            commitEntity.setCommittedAt(commitDto.authorDate() != null ? commitDto.authorDate() : Instant.now());

            entitiesToSave.add(commitEntity);
        }

        if (!entitiesToSave.isEmpty()) {
            commitRepository.saveAll(entitiesToSave);
        }

        if (missedCommitsCount > 0 && !missedCommitsChronological.isEmpty()) {
            notifyCaughtUpCommits(repo, previousCommitSha, missedCommitsCount, missedCommitsChronological);
        }

        return new CommitSyncSummary(entitiesToSave.size(), missedCommitsCount, latestCommitSha);
    }

    private void notifyCaughtUpCommits(
            RepositoryEntity repo,
            String previousCommitSha,
            int totalMissed,
            List<GitHubCommitDto> missedCommits) {
        Long linkedDocId = resolveLatestDocId(repo.getRepositoryId());
        if (linkedDocId == null) {
            return;
        }
        Set<String> existingPendingCommits = new HashSet<>();
        if (alertRepository != null) {
            for (var a : alertRepository.findByRepositoryId(repo.getRepositoryId())) {
                if (a.getSourceCommit() != null && "PENDING".equalsIgnoreCase(a.getStatus())) {
                    existingPendingCommits.add(a.getSourceCommit());
                }
            }
        }

        int displayTotal = Math.max(totalMissed, missedCommits.size());
        String oldShort = shortSha(previousCommitSha);
        int idx = 0;
        for (GitHubCommitDto c : missedCommits) {
            idx++;
            String sha = c.sha();
            if (!StringUtils.hasText(sha) || existingPendingCommits.contains(sha)) {
                continue;
            }
            existingPendingCommits.add(sha);
            String curShort = shortSha(sha);
            String author = StringUtils.hasText(c.authorName()) ? c.authorName() : "Developer";
            String msg = StringUtils.hasText(c.message()) ? c.message().trim() : "Cập nhật mã nguồn";
            String details = String.format("[Bù commit thiếu %d/%d so với %s] Commit %s từ %s: %s",
                    idx, displayTotal, oldShort, curShort, author, msg);

            if (alertRepository != null) {
                var alert = com.example.livingdocs_backend.infrastructure.persistence.entity.DocumentChangeAlertEntity.builder()
                        .repositoryId(repo.getRepositoryId())
                        .documentId(linkedDocId)
                        .sourceCommit(sha)
                        .classification("SEMANTIC")
                        .severity("HIGH")
                        .status("PENDING")
                        .details(details)
                        .createdAt(Instant.now())
                        .build();
                alertRepository.save(alert);
            }
            if (webhookDispatcher != null) {
                webhookDispatcher.dispatchDriftAlert(
                        repo.getRepositoryId(),
                        linkedDocId,
                        "HIGH",
                        details,
                        repo.getRepoFullName() + " @" + curShort + " (" + idx + "/" + displayTotal + ")"
                );
            }
            if (sseNotificationService != null) {
                sseNotificationService.broadcastDriftAlert(repo.getWorkspaceId(), Map.of(
                        "type", "DRIFT_ALERT_CREATED",
                        "source", "SYNC_CATCHUP",
                        "workspaceId", repo.getWorkspaceId() != null ? repo.getWorkspaceId() : 1L,
                        "repositoryId", repo.getRepositoryId(),
                        "sourceCommit", sha,
                        "missedCommitsCount", displayTotal,
                        "details", details
                ));
            }
        }

        // Kích hoạt Auto-Update Pipeline cho commit mới nhất vừa bắt bù
        if (jobQueue != null && objectMapper != null) {
            try {
                GitHubCommitDto latest = missedCommits.get(missedCommits.size() - 1);
                var autoDocPayload = com.example.livingdocs_backend.application.dto.drift.AutoDocUpdateJobPayload.builder()
                        .repositoryId(repo.getRepositoryId())
                        .repoFullName(repo.getRepoFullName())
                        .eventType("sync_catchup")
                        .headCommitSha(latest.sha())
                        .baseCommitSha(previousCommitSha)
                        .commitAuthor(StringUtils.hasText(latest.authorName()) ? latest.authorName() : "Developer")
                        .commitMessage(StringUtils.hasText(latest.message()) ? latest.message() : "Đồng bộ bù " + displayTotal + " commit")
                        .changedFiles(Collections.emptyList())
                        .build();
                jobQueue.enqueue(GitHubWebhookServiceImpl.JOB_TYPE_AUTO_DOC_UPDATE,
                        objectMapper.writeValueAsString(autoDocPayload));
            } catch (Exception ex) {
                log.warn("[SyncCatchUp] Lỗi đẩy job AUTO_DOC_UPDATE cho [{}]: {}", repo.getRepoFullName(), ex.getMessage());
            }
        }
    }

    private void notifyCaughtUpPullRequests(RepositoryEntity repo, List<GitHubPullRequestDto> newPrs) {
        Long linkedDocId = resolveLatestDocId(repo.getRepositoryId());
        if (linkedDocId == null) {
            return;
        }
        var existingAlerts = alertRepository != null ? alertRepository.findByRepositoryId(repo.getRepositoryId()) : Collections.<com.example.livingdocs_backend.infrastructure.persistence.entity.DocumentChangeAlertEntity>emptyList();

        for (GitHubPullRequestDto pr : newPrs) {
            boolean dup = existingAlerts.stream().anyMatch(a -> Long.valueOf(pr.number()).equals(a.getSourcePrId())
                    && "PENDING".equalsIgnoreCase(a.getStatus())
                    && (!StringUtils.hasText(pr.headCommitSha()) || pr.headCommitSha().equals(a.getSourceCommit())));
            if (dup) {
                continue;
            }
            String author = StringUtils.hasText(pr.authorLogin()) ? pr.authorLogin() : "Developer";
            String title = StringUtils.hasText(pr.title()) ? pr.title() : "No Title";
            String details = String.format("[Đồng bộ bù] Pull Request #%d từ %s: %s", pr.number(), author, title);

            if (alertRepository != null) {
                var prAlert = com.example.livingdocs_backend.infrastructure.persistence.entity.DocumentChangeAlertEntity.builder()
                        .repositoryId(repo.getRepositoryId())
                        .documentId(linkedDocId)
                        .sourcePrId(pr.number().longValue())
                        .sourceCommit(pr.headCommitSha())
                        .classification("SEMANTIC")
                        .severity("HIGH")
                        .status("PENDING")
                        .details(details)
                        .createdAt(Instant.now())
                        .build();
                alertRepository.save(prAlert);
            }
            if (webhookDispatcher != null) {
                webhookDispatcher.dispatchDriftAlert(
                        repo.getRepositoryId(),
                        linkedDocId,
                        "HIGH",
                        details,
                        repo.getRepoFullName() + " PR #" + pr.number()
                );
            }
            if (sseNotificationService != null) {
                sseNotificationService.broadcastDriftAlert(repo.getWorkspaceId(), Map.of(
                        "type", "DRIFT_ALERT_CREATED",
                        "source", "PULL_REQUEST_SYNC",
                        "workspaceId", repo.getWorkspaceId() != null ? repo.getWorkspaceId() : 1L,
                        "repositoryId", repo.getRepositoryId(),
                        "sourcePrId", pr.number(),
                        "details", details
                ));
            }
            if (jobQueue != null && objectMapper != null) {
                try {
                    var jobPayload = com.example.livingdocs_backend.application.dto.drift.PrDriftScanJobPayload.builder()
                            .repositoryId(repo.getRepositoryId())
                            .repoFullName(repo.getRepoFullName())
                            .prNumber(pr.number())
                            .prTitle(title)
                            .authorUsername(author)
                            .headCommitHash(pr.headCommitSha())
                            .baseCommitHash(pr.baseCommitSha())
                            .action("synchronize")
                            .build();
                    jobQueue.enqueue(GitHubWebhookServiceImpl.JOB_TYPE_PR_DRIFT_SCAN,
                            objectMapper.writeValueAsString(jobPayload));
                } catch (Exception ex) {
                    log.warn("[SyncCatchUp] Lỗi đẩy job PR_DRIFT_SCAN cho PR #{}: {}", pr.number(), ex.getMessage());
                }
            }
        }
    }

    private Long resolveLatestDocId(Long repositoryId) {
        if (documentRepository == null) {
            return null;
        }
        return documentRepository.findByRepoIdOrderByUpdatedAtDesc(repositoryId).stream()
                .filter(d -> !Boolean.TRUE.equals(d.getIsFrozen()))
                .findFirst()
                .map(com.example.livingdocs_backend.infrastructure.persistence.entity.DocumentEntity::getDocId)
                .orElse(null);
    }

    private String shortSha(String sha) {
        if (!StringUtils.hasText(sha)) return "N/A";
        String clean = sha.trim();
        return clean.length() > 7 ? clean.substring(0, 7) : clean;
    }

    private Long resolveOrCreateConnection(Long workspaceId, Long userId, String token, String repoFullName) {
        Long effectiveUserId = userId != null ? userId : 1L;

        return gitHubConnectionRepository.findFirstByWorkspaceIdOrderByUpdatedAtDesc(workspaceId)
                .map(GitHubConnectionEntity::getConnectionId)
                .orElseGet(() -> {
                    String owner = parseOwnerAndRepo(repoFullName)[0];
                    GitHubConnectionEntity conn = GitHubConnectionEntity.builder()
                            .workspaceId(workspaceId)
                            .userId(effectiveUserId)
                            .githubUsername(owner)
                            .accessTokenEncrypted(StringUtils.hasText(token) ? token.trim() : "DUMMY_TOKEN")
                            .status("CONNECTED")
                            .createdAt(Instant.now())
                            .updatedAt(Instant.now())
                            .build();
                    return gitHubConnectionRepository.save(conn).getConnectionId();
                });
    }

    @Override
    @Transactional
    public void unlinkGroupGithubConnection(Long workspaceId, Long currentUserId) {
        Long targetWorkspaceId = tenantAccessService != null
                ? tenantAccessService.resolveWriteWorkspaceId(workspaceId)
                : (workspaceId != null ? workspaceId : DEFAULT_WORKSPACE_ID);
        if (targetWorkspaceId == null) {
            throw new IllegalArgumentException("Không xác định được nhóm làm việc để hủy liên kết GitHub.");
        }

        freezeWorkspaceReposAndDocs(targetWorkspaceId);

        List<GitHubConnectionEntity> conns = gitHubConnectionRepository.findByWorkspaceId(targetWorkspaceId);
        String removedHandles = conns.stream()
                .map(GitHubConnectionEntity::getGithubUsername)
                .filter(StringUtils::hasText)
                .distinct()
                .collect(Collectors.joining(", "));
        if (!conns.isEmpty()) {
            gitHubConnectionRepository.deleteAll(conns);
            gitHubConnectionRepository.flush();
        }

        if (auditServicePort != null) {
            auditServicePort.recordSecurityAction(
                    currentUserId != null ? currentUserId : 1L,
                    AuditAction.GITHUB_TOKEN_REVOKED,
                    "GITHUB_CONNECTION",
                    String.valueOf(targetWorkspaceId),
                    "Hủy liên kết GitHub của nhóm (workspaceId=" + targetWorkspaceId
                            + (StringUtils.hasText(removedHandles) ? ", tài khoản=" + removedHandles : "")
                            + ") và đóng băng tài liệu cũ.");
        }
    }

    @Override
    @Transactional
    public GitHubConnectionStatusResponse connectGroupPatToken(Long workspaceId, String githubToken, Long currentUserId) {
        if (!StringUtils.hasText(githubToken)) {
            throw new GitHubApiException("Vui lòng nhập Personal Access Token (PAT) hợp lệ.", 400);
        }
        String trimmedToken = githubToken.trim();
        GitHubTokenValidationResult val = gitHubClient.validateToken(trimmedToken);
        if (val == null || !val.isValid() || !StringUtils.hasText(val.getGithubUsername())) {
            throw new GitHubApiException("Token GitHub (PAT) không hợp lệ hoặc đã hết hạn.", 400);
        }

        Long targetWorkspaceId = tenantAccessService != null
                ? tenantAccessService.resolveWriteWorkspaceId(workspaceId)
                : (workspaceId != null ? workspaceId : DEFAULT_WORKSPACE_ID);
        if (targetWorkspaceId == null) {
            throw new IllegalArgumentException("Không xác định được nhóm làm việc.");
        }

        Optional<GitHubConnectionEntity> existingOpt = gitHubConnectionRepository
                .findFirstByWorkspaceIdOrderByUpdatedAtDesc(targetWorkspaceId);
        boolean accountChanged = existingOpt.isPresent()
                && StringUtils.hasText(existingOpt.get().getGithubUsername())
                && !existingOpt.get().getGithubUsername().equalsIgnoreCase(val.getGithubUsername().trim());

        if (accountChanged) {
            freezeWorkspaceReposAndDocs(targetWorkspaceId);
            List<GitHubConnectionEntity> oldConns = gitHubConnectionRepository.findByWorkspaceId(targetWorkspaceId);
            if (!oldConns.isEmpty()) {
                gitHubConnectionRepository.deleteAll(oldConns);
                gitHubConnectionRepository.flush();
            }
            existingOpt = Optional.empty();
        }

        Instant now = Instant.now();
        GitHubConnectionEntity conn = existingOpt.orElseGet(() -> GitHubConnectionEntity.builder()
                .workspaceId(targetWorkspaceId)
                .userId(currentUserId != null ? currentUserId : 1L)
                .createdAt(now)
                .build());
        if (currentUserId != null) {
            conn.setUserId(currentUserId);
        }
        conn.setGithubUsername(val.getGithubUsername().trim());
        conn.setAccessTokenEncrypted(trimmedToken);
        conn.setStatus("CONNECTED");
        conn.setTokenScope(val.getScopes());
        conn.setTokenExpiresAt(val.getExpiresAt());
        conn.setUpdatedAt(now);
        conn = gitHubConnectionRepository.save(conn);

        final Long activeConnId = conn.getConnectionId();
        List<GitHubConnectionEntity> duplicates = gitHubConnectionRepository.findByWorkspaceId(targetWorkspaceId).stream()
                .filter(c -> !activeConnId.equals(c.getConnectionId()))
                .toList();
        if (!duplicates.isEmpty()) {
            for (RepositoryEntity repo : repositoryRepository.findByWorkspaceId(targetWorkspaceId)) {
                if (repo.getConnectionId() != null && !activeConnId.equals(repo.getConnectionId())) {
                    repo.setIsActive(false);
                    repo.setConnectionId(null);
                    repositoryRepository.save(repo);
                }
            }
            repositoryRepository.flush();
            gitHubConnectionRepository.deleteAll(duplicates);
        }

        if (gitHubOAuthClient != null) {
            var ghRepos = gitHubOAuthClient.fetchUserRepositories(conn.getAccessTokenEncrypted(), conn.getGithubUsername());
            for (var item : ghRepos) {
                if (!StringUtils.hasText(item.fullName())) {
                    continue;
                }
                String fullName = item.fullName().trim();
                String name = StringUtils.hasText(item.name())
                        ? item.name().trim()
                        : (fullName.contains("/") ? fullName.substring(fullName.indexOf('/') + 1) : fullName);
                Long ghRepoId = item.id() != null ? item.id() : (long) Math.abs(fullName.hashCode());
                RepositoryEntity existingRepo = repositoryRepository
                        .findByWorkspaceIdAndRepoFullName(targetWorkspaceId, fullName)
                        .orElseGet(() -> repositoryRepository
                                .findByWorkspaceIdAndGithubRepoId(targetWorkspaceId, ghRepoId)
                                .orElse(null));
                if (existingRepo != null) {
                    existingRepo.setConnectionId(activeConnId);
                    existingRepo.setIsActive(true);
                    existingRepo.setUpdatedAt(now);
                    repositoryRepository.save(existingRepo);
                } else {
                    repositoryRepository.save(RepositoryEntity.builder()
                            .workspaceId(targetWorkspaceId)
                            .connectionId(activeConnId)
                            .githubRepoId(ghRepoId)
                            .repoName(name)
                            .repoFullName(fullName)
                            .defaultBranch(StringUtils.hasText(item.defaultBranch()) ? item.defaultBranch().trim() : "main")
                            .cloneUrl(StringUtils.hasText(item.cloneUrl()) ? item.cloneUrl().trim() : "https://github.com/" + fullName + ".git")
                            .isActive(true)
                            .autoDocEnabled(true)
                            .createdAt(now)
                            .updatedAt(now)
                            .build());
                }
            }
        }

        if (auditServicePort != null) {
            auditServicePort.recordSecurityAction(
                    currentUserId != null ? currentUserId : 1L,
                    AuditAction.GITHUB_LINKED,
                    "GITHUB_CONNECTION",
                    String.valueOf(conn.getConnectionId()),
                    "Cập nhật kết nối GitHub nhóm @" + conn.getGithubUsername() + " bằng token cá nhân (PAT).");
        }

        return GitHubConnectionStatusResponse.builder()
                .connectionId(conn.getConnectionId())
                .workspaceId(conn.getWorkspaceId())
                .userId(conn.getUserId())
                .githubUsername(conn.getGithubUsername())
                .status("CONNECTED")
                .valid(true)
                .tokenScope(conn.getTokenScope())
                .tokenExpiresAt(conn.getTokenExpiresAt())
                .lastCheckedAt(now)
                .build();
    }

    private void freezeWorkspaceReposAndDocs(Long workspaceId) {
        List<RepositoryEntity> wsRepos = repositoryRepository.findByWorkspaceId(workspaceId);
        if (!wsRepos.isEmpty()) {
            Instant now = Instant.now();
            for (RepositoryEntity repo : wsRepos) {
                repo.setIsActive(false);
                repo.setConnectionId(null);
                repo.setUpdatedAt(now);
            }
            repositoryRepository.saveAll(wsRepos);
            repositoryRepository.flush();
        }
        if (documentRepository != null) {
            var wsDocs = documentRepository.findByWorkspaceId(workspaceId);
            if (!wsDocs.isEmpty()) {
                for (var doc : wsDocs) {
                    doc.setIsFrozen(true);
                }
                documentRepository.saveAll(wsDocs);
                documentRepository.flush();
            }
        }
    }

    private String resolveTokenForSync(RepositoryEntity repo, String explicitToken, Long currentUserId) {
        if (StringUtils.hasText(explicitToken)) {
            return explicitToken.trim();
        }

        // 1. Ưu tiên tìm token từ kết nối GitHub của chính user hiện tại đang thao tác
        if (currentUserId != null) {
            Optional<GitHubConnectionEntity> userConn = gitHubConnectionRepository
                    .findByWorkspaceIdAndUserId(repo.getWorkspaceId(), currentUserId);
            if (userConn.isPresent() && StringUtils.hasText(userConn.get().getAccessTokenEncrypted())
                    && !"DUMMY_TOKEN".equals(userConn.get().getAccessTokenEncrypted())
                    && !userConn.get().getAccessTokenEncrypted().startsWith("enc:v1:")) {
                return userConn.get().getAccessTokenEncrypted();
            }
        }

        // 2. Tìm từ connection đã liên kết với repository
        if (repo.getConnectionId() != null) {
            Optional<GitHubConnectionEntity> conn = gitHubConnectionRepository.findById(repo.getConnectionId());
            if (conn.isPresent() && StringUtils.hasText(conn.get().getAccessTokenEncrypted())
                    && !"DUMMY_TOKEN".equals(conn.get().getAccessTokenEncrypted())
                    && !conn.get().getAccessTokenEncrypted().startsWith("enc:v1:")) {
                return conn.get().getAccessTokenEncrypted();
            }
        }

        // 3. Tìm connection mới nhất của workspace
        Optional<GitHubConnectionEntity> wsConn = gitHubConnectionRepository
                .findFirstByWorkspaceIdOrderByCreatedAtDesc(repo.getWorkspaceId());
        if (wsConn.isPresent() && StringUtils.hasText(wsConn.get().getAccessTokenEncrypted())
                && !"DUMMY_TOKEN".equals(wsConn.get().getAccessTokenEncrypted())
                && !wsConn.get().getAccessTokenEncrypted().startsWith("enc:v1:")) {
            return wsConn.get().getAccessTokenEncrypted();
        }

        // 4. Nếu chuỗi có tiền tố enc:v1: cũ (do mock data trước đây), trả về null để
        // gọi API công khai hoặc báo lỗi xác thực
        return null;
    }

    private String extractRepoName(String repoFullName) {
        int idx = repoFullName.lastIndexOf('/');
        return (idx >= 0 && idx < repoFullName.length() - 1) ? repoFullName.substring(idx + 1) : repoFullName;
    }

    private String[] parseOwnerAndRepo(String repoFullName) {
        String[] parts = repoFullName.split("/", 2);
        if (parts.length < 2) {
            return new String[] { repoFullName, repoFullName };
        }
        return new String[] { parts[0].trim(), parts[1].trim() };
    }

    @Override
    @Transactional
    public GitHubConnectionStatusResponse verifyConnectionToken(Long connectionId, Long currentUserId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireConnectionAccess(connectionId);
        }
        GitHubConnectionEntity connection = gitHubConnectionRepository.findById(connectionId)
                .orElseThrow(
                        () -> new IllegalArgumentException("Không tìm thấy kết nối GitHub với ID: " + connectionId));
        if (tenantAccessService != null) {
            tenantAccessService.requireWorkspaceAccess(connection.getWorkspaceId());
        }

        return doVerifyAndProcessConnection(connection, currentUserId);
    }

    @Override
    @Transactional
    public List<GitHubConnectionStatusResponse> verifyWorkspaceConnections(Long workspaceId, Long currentUserId) {
        Long effectiveWorkspaceId = workspaceId;
        if (tenantAccessService != null) {
            TenantAccessService.TenantScope scope = tenantAccessService.currentScope();
            if (scope.unassigned()) {
                throw AuthenticationException.forbidden(
                        TenantAccessService.ERR_NO_ENTERPRISE, TenantAccessService.MSG_NO_ENTERPRISE);
            }
            effectiveWorkspaceId = tenantAccessService.resolveReadWorkspaceId(workspaceId);
        }
        List<GitHubConnectionEntity> connections;
        if (effectiveWorkspaceId != null) {
            connections = gitHubConnectionRepository.findByWorkspaceId(effectiveWorkspaceId);
        } else {
            connections = gitHubConnectionRepository.findAll();
        }

        List<GitHubConnectionStatusResponse> results = new ArrayList<>();
        for (GitHubConnectionEntity conn : connections) {
            results.add(doVerifyAndProcessConnection(conn, currentUserId));
        }
        return results;
    }

    private GitHubConnectionStatusResponse doVerifyAndProcessConnection(GitHubConnectionEntity connection,
            Long currentUserId) {
        String token = connection.getAccessTokenEncrypted();
        Instant now = Instant.now();

        // 1. Kiểm tra ngày hết hạn cục bộ nếu có
        boolean locallyExpired = connection.getTokenExpiresAt() != null && connection.getTokenExpiresAt().isBefore(now);

        // 2. Gọi GitHub REST API qua GitHubClient để kiểm tra tính hợp lệ thực tế
        GitHubTokenValidationResult valResult = gitHubClient.validateToken(token);

        String previousStatus = connection.getStatus();
        String newStatus;
        String warningMessage = null;

        if (locallyExpired || "EXPIRED".equalsIgnoreCase(valResult.getStatus())) {
            newStatus = "EXPIRED";
            warningMessage = "CẢNH BÁO: Access Token GitHub cho tài khoản @" + connection.getGithubUsername()
                    + " đã hết hạn. Vui lòng bấm nút 'Gia hạn phiên' để kết nối lại tài khoản GitHub mà không làm gián đoạn tự động hóa tài liệu.";
        } else if (!valResult.isValid() || "REVOKED".equalsIgnoreCase(valResult.getStatus())) {
            newStatus = "REVOKED";
            warningMessage = "CẢNH BÁO: Access Token GitHub cho tài khoản @" + connection.getGithubUsername()
                    + " không hợp lệ hoặc đã bị thu hồi (Revoked). Vui lòng bấm nút 'Gia hạn phiên' để cấp lại quyền truy cập.";
        } else {
            newStatus = "CONNECTED";
        }

        // 3. Cập nhật trạng thái trong database
        connection.setStatus(newStatus);
        if (valResult.getExpiresAt() != null) {
            connection.setTokenExpiresAt(valResult.getExpiresAt());
        }
        if (StringUtils.hasText(valResult.getScopes())) {
            connection.setTokenScope(valResult.getScopes());
        }
        connection.setUpdatedAt(now);
        gitHubConnectionRepository.save(connection);

        // 4. Nếu trạng thái token bị lỗi (hết hạn hoặc revoked), bắn cảnh báo tới người
        // dùng và ghi nhật ký kiểm toán
        if (!"CONNECTED".equals(newStatus)) {
            AuditAction auditAction = "EXPIRED".equals(newStatus)
                    ? AuditAction.GITHUB_TOKEN_EXPIRED
                    : AuditAction.GITHUB_TOKEN_REVOKED;

            Long actorId = currentUserId != null ? currentUserId : connection.getUserId();
            String detail = String.format(
                    "Token GitHub của user @%s (connectionId=%d, workspaceId=%d) không còn hợp lệ: %s. Trạng thái chuyển từ %s -> %s",
                    connection.getGithubUsername(), connection.getConnectionId(), connection.getWorkspaceId(),
                    warningMessage, previousStatus, newStatus);

            auditServicePort.recordSecurityAction(actorId, auditAction, "GITHUB_CONNECTION",
                    connection.getConnectionId().toString(), detail);

            log.warn("[SECURITY ALERT] {}", detail);
        }

        String renewUrl = !"CONNECTED".equals(newStatus) ? "/api/auth/github?mode=link" : null;

        return GitHubConnectionStatusResponse.builder()
                .connectionId(connection.getConnectionId())
                .workspaceId(connection.getWorkspaceId())
                .userId(connection.getUserId())
                .githubUsername(connection.getGithubUsername())
                .status(newStatus)
                .valid("CONNECTED".equals(newStatus))
                .tokenScope(connection.getTokenScope())
                .tokenExpiresAt(connection.getTokenExpiresAt())
                .lastCheckedAt(now)
                .warningMessage(warningMessage)
                .renewUrl(renewUrl)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public String getFileContent(Long repositoryId, String filePath, String branch, Long currentUserId) {
        if (tenantAccessService != null) {
            tenantAccessService.requireRepositoryAccess(repositoryId);
        }
        RepositoryEntity repo = repositoryRepository.findById(repositoryId)
                .orElseThrow(() -> new GitHubApiException("Không tìm thấy repository với ID: " + repositoryId, 404));
        if (tenantAccessService != null) {
            tenantAccessService.requireWorkspaceAccess(repo.getWorkspaceId());
        }

        String[] parts = parseOwnerAndRepo(repo.getRepoFullName());
        String owner = parts[0];
        String repoName = parts[1];
        String token = resolveTokenForSync(repo, null, currentUserId);
        String ref = StringUtils.hasText(branch) ? branch.trim() : repo.getDefaultBranch();

        // 1. Tải trực tiếp từ GitHub Contents API bằng OAuth token
        String content = gitHubClient.getFileContent(token, owner, repoName, filePath, ref);
        if (StringUtils.hasText(content)) {
            return content;
        }

        // 2. Fallback đọc file từ thư mục làm việc cục bộ
        try {
            java.nio.file.Path directPath = java.nio.file.Paths.get(filePath);
            if (java.nio.file.Files.exists(directPath) && !java.nio.file.Files.isDirectory(directPath)) {
                return java.nio.file.Files.readString(directPath, java.nio.charset.StandardCharsets.UTF_8);
            }
            java.nio.file.Path candidate = java.nio.file.Paths.get(".").toAbsolutePath().normalize().resolve(filePath);
            if (java.nio.file.Files.exists(candidate) && !java.nio.file.Files.isDirectory(candidate)) {
                return java.nio.file.Files.readString(candidate, java.nio.charset.StandardCharsets.UTF_8);
            }
            java.nio.file.Path parentCandidate = java.nio.file.Paths.get("..").toAbsolutePath().normalize().resolve(filePath);
            if (java.nio.file.Files.exists(parentCandidate) && !java.nio.file.Files.isDirectory(parentCandidate)) {
                return java.nio.file.Files.readString(parentCandidate, java.nio.charset.StandardCharsets.UTF_8);
            }
        } catch (Exception ex) {
            log.debug("Fallback đọc file cục bộ thất bại: {}", ex.getMessage());
        }

        return null;
    }

    private RepoResponse mapToRepoResponse(RepositoryEntity entity) {
        String tokenStatus = "DISCONNECTED";
        boolean tokenValid = false;
        String warningMsg = null;

        if (entity.getConnectionId() != null) {
            Optional<GitHubConnectionEntity> connOpt = gitHubConnectionRepository.findById(entity.getConnectionId());
            if (connOpt.isPresent()) {
                GitHubConnectionEntity conn = connOpt.get();
                tokenStatus = conn.getStatus();
                tokenValid = "CONNECTED".equalsIgnoreCase(conn.getStatus());
                if ("EXPIRED".equalsIgnoreCase(conn.getStatus())) {
                    warningMsg = "Mã khóa truy cập (Token) của tài khoản @" + conn.getGithubUsername() + " đã hết hạn.";
                } else if ("REVOKED".equalsIgnoreCase(conn.getStatus())) {
                    warningMsg = "Mã khóa truy cập (Token) của tài khoản @" + conn.getGithubUsername() + " đã bị thu hồi hoặc không hợp lệ.";
                }
            }
        }

        return RepoResponse.builder()
                .repositoryId(entity.getRepositoryId())
                .workspaceId(entity.getWorkspaceId())
                .connectionId(entity.getConnectionId())
                .githubRepoId(entity.getGithubRepoId())
                .repoName(entity.getRepoName())
                .repoFullName(entity.getRepoFullName())
                .defaultBranch(entity.getDefaultBranch())
                .cloneUrl(entity.getCloneUrl())
                .isActive(entity.getIsActive())
                .autoDocEnabled(entity.getAutoDocEnabled())
                .lastSyncedAt(entity.getLastSyncedAt())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .tokenStatus(tokenStatus)
                .tokenValid(tokenValid)
                .tokenWarningMessage(warningMsg)
                .build();
    }
}
