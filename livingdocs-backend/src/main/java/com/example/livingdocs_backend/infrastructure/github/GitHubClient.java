package com.example.livingdocs_backend.infrastructure.github;

/**
 * Task tuần 7: GitHub REST Client hỗ trợ Pull Request Reviews API (/pulls/{pr}/reviews) và inline suggestions.
 */
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import com.example.livingdocs_backend.application.dto.github.GitHubCheckRunResultDto;
import com.example.livingdocs_backend.application.dto.github.GitHubCommitDto;
import com.example.livingdocs_backend.application.dto.github.GitHubFileDto;
import com.example.livingdocs_backend.application.dto.github.GitHubPublishResultDto;
import com.example.livingdocs_backend.application.dto.github.GitHubPullRequestDto;
import com.example.livingdocs_backend.application.port.GitHubClientPort;
import com.example.livingdocs_backend.domain.exception.GitHubApiException;
import com.example.livingdocs_backend.domain.exception.GitHubRateLimitException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import lombok.extern.slf4j.Slf4j;

/**
 * Triển khai gọi GitHub REST API v3 sử dụng RestClient của Spring Framework 6 /
 * Spring Boot 3.
 * Hỗ trợ các chức năng:
 * - Lấy danh sách file / cây thư mục trong repository (Git Trees API)
 * - Lấy thông tin Pull Request (chi tiết và danh sách)
 * - Lấy danh sách Commits
 * - Xử lý Rate Limit (HTTP 403 / 429) với thông tin reset time, limit,
 * remaining.
 */
@Slf4j
@Component
public class GitHubClient implements GitHubClientPort {

    private static final String DEFAULT_BASE_URL = "https://api.github.com";
    private static final String GITHUB_API_VERSION = "2022-11-28";

    private final RestClient restClient;

    public GitHubClient() {
        org.springframework.http.client.SimpleClientHttpRequestFactory factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(10000);
        this.restClient = RestClient.builder()
                .requestFactory(factory)
                .baseUrl(DEFAULT_BASE_URL)
                .build();
    }

    public GitHubClient(RestClient restClient) {
        this.restClient = restClient;
    }

    private List<GitHubFileDto> fetchGitTreeResponse(String token, String uri) {
        GitTreeResponse response = executeWithAuth(token, uri)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(GitTreeResponse.class);

        if (response == null || response.tree() == null) {
            return Collections.emptyList();
        }

        return response.tree().stream()
                .map(item -> GitHubFileDto.builder()
                        .path(item.path())
                        .mode(item.mode())
                        .type(item.type())
                        .sha(item.sha())
                        .size(item.size())
                        .url(item.url())
                        .build())
                .toList();
    }

    @Override
    public List<GitHubFileDto> getRepositoryTree(String token, String owner, String repo, String treeSha,
            boolean recursive) {
        String targetTreeSha = StringUtils.hasText(treeSha) ? treeSha : "HEAD";
        String uri = UriComponentsBuilder.fromPath("/repos/{owner}/{repo}/git/trees/{tree_sha}")
                .queryParam("recursive", recursive ? "1" : "0")
                .buildAndExpand(owner, repo, targetTreeSha)
                .toUriString();

        try {
            return fetchGitTreeResponse(token, uri);
        } catch (RestClientResponseException ex) {
            String remHeader = ex.getResponseHeaders() != null
                    ? ex.getResponseHeaders().getFirst("x-ratelimit-remaining")
                    : null;
            if ("0".equals(remHeader) || ex.getStatusCode().value() == 429) {
                handleErrorResponse(ex, "getRepositoryTree (" + owner + "/" + repo + ")");
            }
            // Tự động thử lại không token nếu token cũ bị 401 Bad credentials (áp dụng cho
            // Public repository)
            if (StringUtils.hasText(token) && ex.getStatusCode().value() == 401) {
                try {
                    log.info(
                            "Token GitHub bị 401 Bad credentials cho {}/{}. Tự động fallback sang chế độ Public (anonymous)...",
                            owner, repo);
                    return fetchGitTreeResponse(null, uri);
                } catch (Exception ex2) {
                    log.warn("Thử lại chế độ Public cho {}/{} thất bại: {}", owner, repo, ex2.getMessage());
                }
            }
            log.warn("Không thể lấy cây git tree từ GitHub API cho {}/{}: {}. Trả về rỗng thay vì throw 500.", owner,
                    repo, ex.getMessage());
            return Collections.emptyList();
        } catch (GitHubRateLimitException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("Không thể lấy cây git tree từ GitHub API cho {}/{}: {}. Trả về rỗng thay vì throw 500.", owner,
                    repo, ex.getMessage());
            return Collections.emptyList();
        }
    }

    @Override
    public GitHubPullRequestDto getPullRequest(String token, String owner, String repo, int prNumber) {
        String uri = "/repos/{owner}/{repo}/pulls/{pull_number}";

        try {
            GitPullResponse pr = executeWithAuth(token, uri, owner, repo, prNumber)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(GitPullResponse.class);

            if (pr == null) {
                throw new GitHubApiException("Không tìm thấy PR #" + prNumber + " của repo " + owner + "/" + repo, 404);
            }

            return mapToPullRequestDto(pr);
        } catch (RestClientResponseException ex) {
            handleErrorResponse(ex, "getPullRequest (" + owner + "/" + repo + " #" + prNumber + ")");
            return null;
        } catch (GitHubApiException | GitHubRateLimitException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("Lỗi khi lấy thông tin PR #{} của {}/{}: {}", prNumber, owner, repo, ex.getMessage(), ex);
            throw new GitHubApiException("Lỗi khi lấy thông tin PR #" + prNumber + ": " + ex.getMessage(), 500, ex);
        }
    }

    @Override
    public List<com.example.livingdocs_backend.application.dto.github.GitHubPrFileDto> getPullRequestFiles(
            String token, String owner, String repo, int prNumber) {
        String uri = "/repos/{owner}/{repo}/pulls/{pull_number}/files?per_page=100";
        try {
            return executeWithAuth(token, uri, owner, repo, prNumber)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(new org.springframework.core.ParameterizedTypeReference<List<com.example.livingdocs_backend.application.dto.github.GitHubPrFileDto>>() {
                    });
        } catch (Exception ex) {
            log.warn("[GitHubClient] Lỗi khi lấy danh sách files của PR #{} ({}/{}): {}", prNumber, owner, repo,
                    ex.getMessage());
            return Collections.emptyList();
        }
    }

    @Override
    public List<com.example.livingdocs_backend.application.dto.github.GitHubPrFileDto> getCommitFiles(
            String token, String owner, String repo, String commitSha) {
        if (!StringUtils.hasText(commitSha)) {
            return Collections.emptyList();
        }
        String uri = "/repos/{owner}/{repo}/commits/{commit_sha}";
        try {
            com.fasterxml.jackson.databind.JsonNode root = executeWithAuth(token, uri, owner, repo, commitSha)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(com.fasterxml.jackson.databind.JsonNode.class);

            if (root == null || !root.hasNonNull("files") || !root.get("files").isArray()) {
                return Collections.emptyList();
            }

            List<com.example.livingdocs_backend.application.dto.github.GitHubPrFileDto> files = new ArrayList<>();
            for (com.fasterxml.jackson.databind.JsonNode f : root.get("files")) {
                files.add(com.example.livingdocs_backend.application.dto.github.GitHubPrFileDto.builder()
                        .sha(f.path("sha").asText(null))
                        .filename(f.path("filename").asText())
                        .status(f.path("status").asText("modified"))
                        .previousFilename(f.path("previous_filename").asText(null))
                        .patch(f.path("patch").asText(null))
                        .rawUrl(f.path("raw_url").asText(null))
                        .build());
            }
            log.info("[GitHubClient] Lấy thành công {} files từ commit {} ({}/{})", files.size(), commitSha, owner, repo);
            return files;
        } catch (Exception ex) {
            log.warn("[GitHubClient] Lỗi khi lấy files của commit {} ({}/{}): {}", commitSha, owner, repo, ex.getMessage());
            return Collections.emptyList();
        }
    }

    @Override
    public List<GitHubPullRequestDto> listPullRequests(String token, String owner, String repo, String state) {
        String targetState = StringUtils.hasText(state) ? state : "open";
        try {
            return doFetchPullRequests(token, owner, repo, targetState);
        } catch (RestClientResponseException ex) {
            if (StringUtils.hasText(token) && ex.getStatusCode().value() == 401) {
                try {
                    log.info(
                            "Token GitHub bị 401 khi lấy PR cho {}/{}. Tự động fallback sang chế độ Public (anonymous)...",
                            owner, repo);
                    return doFetchPullRequests(null, owner, repo, targetState);
                } catch (Exception ex2) {
                    log.warn("Thử lại lấy PR chế độ Public thất bại: {}", ex2.getMessage());
                }
            }
            handleErrorResponse(ex, "listPullRequests (" + owner + "/" + repo + ")");
            return Collections.emptyList();
        } catch (Exception ex) {
            log.warn("Lỗi khi lấy danh sách PR của {}/{}: {}. Trả về rỗng.", owner, repo, ex.getMessage());
            return Collections.emptyList();
        }
    }

    private List<GitHubPullRequestDto> doFetchPullRequests(String token, String owner, String repo,
            String targetState) {
        String uri = UriComponentsBuilder.fromPath("/repos/{owner}/{repo}/pulls")
                .queryParam("state", targetState)
                .queryParam("per_page", 100)
                .buildAndExpand(owner, repo)
                .toUriString();

        List<GitPullResponse> list = executeWithAuth(token, uri)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(new ParameterizedTypeReference<List<GitPullResponse>>() {
                });

        if (list == null) {
            return Collections.emptyList();
        }

        java.util.List<GitPullResponse> allPulls = new java.util.ArrayList<>(list);
        int page = 2;
        while (list.size() == 100 && page <= 10) {
            String nextUri = UriComponentsBuilder.fromPath("/repos/{owner}/{repo}/pulls")
                    .queryParam("state", targetState)
                    .queryParam("per_page", 100)
                    .queryParam("page", page)
                    .buildAndExpand(owner, repo)
                    .toUriString();
            list = executeWithAuth(token, nextUri)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(new ParameterizedTypeReference<List<GitPullResponse>>() {
                    });
            if (list == null || list.isEmpty()) {
                break;
            }
            allPulls.addAll(list);
            page++;
        }

        return allPulls.stream()
                .map(this::mapToPullRequestDto)
                .toList();
    }

    @Override
    public List<GitHubCommitDto> listCommits(String token, String owner, String repo, String sha, int limit) {
        int perPage = (limit > 0 && limit <= 100) ? limit : 30;
        try {
            return doFetchCommits(token, owner, repo, sha, perPage);
        } catch (RestClientResponseException ex) {
            if (StringUtils.hasText(token) && ex.getStatusCode().value() == 401) {
                try {
                    log.info(
                            "Token GitHub bị 401 khi lấy Commits cho {}/{}. Tự động fallback sang chế độ Public (anonymous)...",
                            owner, repo);
                    return doFetchCommits(null, owner, repo, sha, perPage);
                } catch (Exception ex2) {
                    log.warn("Thử lại lấy Commits chế độ Public thất bại: {}", ex2.getMessage());
                }
            }
            handleErrorResponse(ex, "listCommits (" + owner + "/" + repo + ")");
            return Collections.emptyList();
        } catch (Exception ex) {
            log.warn("Lỗi khi lấy commits của {}/{}: {}. Trả về rỗng.", owner, repo, ex.getMessage());
            return Collections.emptyList();
        }
    }

    private List<GitHubCommitDto> doFetchCommits(String token, String owner, String repo, String sha, int perPage) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromPath("/repos/{owner}/{repo}/commits")
                .queryParam("per_page", perPage);
        if (StringUtils.hasText(sha)) {
            builder.queryParam("sha", sha);
        }
        String uri = builder.buildAndExpand(owner, repo).toUriString();

        List<GitCommitResponse> commits = executeWithAuth(token, uri)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(new ParameterizedTypeReference<List<GitCommitResponse>>() {
                });

        if (commits == null) {
            return Collections.emptyList();
        }

        java.util.List<GitCommitResponse> allCommits = new java.util.ArrayList<>(commits);
        int page = 2;
        while (perPage == 100 && commits.size() == 100 && page <= 10) {
            UriComponentsBuilder nextBuilder = UriComponentsBuilder.fromPath("/repos/{owner}/{repo}/commits")
                    .queryParam("per_page", 100)
                    .queryParam("page", page);
            if (StringUtils.hasText(sha)) {
                nextBuilder.queryParam("sha", sha);
            }
            String nextUri = nextBuilder.buildAndExpand(owner, repo).toUriString();
            commits = executeWithAuth(token, nextUri)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(new ParameterizedTypeReference<List<GitCommitResponse>>() {
                    });
            if (commits == null || commits.isEmpty()) {
                break;
            }
            allCommits.addAll(commits);
            page++;
        }

        return allCommits.stream()
                .map(c -> {
                    GitCommitDetail detail = c.commit();
                    List<String> parents = c.parents() != null
                            ? c.parents().stream().map(GitParent::sha).toList()
                            : Collections.emptyList();

                    return GitHubCommitDto.builder()
                            .sha(c.sha())
                            .message(detail != null ? detail.message() : null)
                            .authorName(detail != null && detail.author() != null ? detail.author().name() : null)
                            .authorEmail(detail != null && detail.author() != null ? detail.author().email() : null)
                            .authorDate(detail != null && detail.author() != null ? detail.author().date() : null)
                            .committerName(
                                    detail != null && detail.committer() != null ? detail.committer().name() : null)
                            .committerEmail(
                                    detail != null && detail.committer() != null ? detail.committer().email()
                                            : null)
                            .committerDate(
                                    detail != null && detail.committer() != null ? detail.committer().date() : null)
                            .htmlUrl(c.htmlUrl())
                            .parentShas(parents)
                            .build();
                })
                .toList();
    }

    @Override
    public String createOrUpdateFile(String token, String owner, String repo, String filePath, String content,
            String commitMessage, String branch) {
        String cleanPath = filePath.startsWith("/") ? filePath.substring(1) : filePath;
        String uri = "/repos/{owner}/{repo}/contents/" + cleanPath;

        // 1. Kiểm tra xem file đã tồn tại trên branch hay chưa để lấy sha hiện tại
        String existingFileSha = null;
        try {
            String checkUri = UriComponentsBuilder.fromPath("/repos/{owner}/{repo}/contents/{path}")
                    .queryParam("ref", StringUtils.hasText(branch) ? branch : "main")
                    .buildAndExpand(owner, repo, cleanPath)
                    .toUriString();

            GitFileContentResponse fileResp = executeWithAuth(token, checkUri)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(GitFileContentResponse.class);

            if (fileResp != null) {
                existingFileSha = fileResp.sha();
            }
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() != 404) {
                log.warn("Không thể kiểm tra file SHA hiện tại cho {}/{}/{}: {}", owner, repo, cleanPath,
                        ex.getMessage());
            }
        } catch (Exception ignored) {
            // File có thể chưa tồn tại, bỏ qua lỗi 404
        }

        // 2. Base64 encode content
        String base64Content = java.util.Base64.getEncoder().encodeToString(
                content != null ? content.getBytes(java.nio.charset.StandardCharsets.UTF_8) : new byte[0]);

        java.util.Map<String, Object> requestBody = new java.util.HashMap<>();
        requestBody.put("message",
                StringUtils.hasText(commitMessage) ? commitMessage : "docs: publish documentation via LivingDocs");
        requestBody.put("content", base64Content);
        if (StringUtils.hasText(branch)) {
            requestBody.put("branch", branch);
        }
        if (existingFileSha != null) {
            requestBody.put("sha", existingFileSha);
        }

        try {
            RestClient.RequestBodySpec requestSpec = restClient.put()
                    .uri(uri, owner, repo)
                    .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                    .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON);

            if (StringUtils.hasText(token)) {
                requestSpec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim());
            }

            GitCommitContentResponse response = requestSpec
                    .body(requestBody)
                    .retrieve()
                    .body(GitCommitContentResponse.class);

            if (response != null && response.commit() != null) {
                log.info("Đã tạo commit thành công lên GitHub: {}/{}/{} (SHA: {})", owner, repo, cleanPath,
                        response.commit().sha());
                return response.commit().sha();
            }
            return "SUCCESS";
        } catch (RestClientResponseException ex) {
            handleErrorResponse(ex, "createOrUpdateFile (" + owner + "/" + repo + " path: " + cleanPath + ")");
            return null;
        } catch (Exception ex) {
            log.error("Lỗi khi đẩy commit lên GitHub {}/{}/{}: {}", owner, repo, cleanPath, ex.getMessage(), ex);
            throw new GitHubApiException("Lỗi khi đẩy commit lên GitHub: " + ex.getMessage(), 500, ex);
        }
    }

    /**
     * Tạo hoặc cập nhật một file trong GitHub repository bằng Contents API.
     * PUT /repos/{owner}/{repo}/contents/{path}
     * <p>
     * Quy trình:
     * 1. Kiểm tra file có tồn tại không (GET Contents API) để lấy SHA hiện tại.
     * 2. Mã hóa nội dung thành Base64 (GitHub yêu cầu).
     * 3. Gửi PUT request kèm SHA nếu cập nhật, không cần SHA nếu tạo mới.
     */
    @Override
    public GitHubPublishResultDto putFileContent(String token, String owner, String repo,
            String filePath, String content,
            String commitMessage, String currentSha) {

        String uri = "/repos/{owner}/{repo}/contents/{path}";

        // 1. Mã hóa nội dung thành Base64 (GitHub Contents API yêu cầu)
        String base64Content = Base64.getEncoder().encodeToString(
                content != null ? content.getBytes(java.nio.charset.StandardCharsets.UTF_8)
                        : new byte[0]);

        // 2. Xây dựng request body
        Map<String, Object> body = new HashMap<>();
        body.put("message", commitMessage);
        body.put("content", base64Content);

        // Nếu file đã tồn tại phải cung cấp sha của file hiện tại
        if (StringUtils.hasText(currentSha)) {
            body.put("sha", currentSha);
        }

        try {
            // 3. Gửi PUT request tới GitHub Contents API
            GitContentsResponse response = restClient.method(HttpMethod.PUT)
                    .uri(uri, owner, repo, filePath)
                    .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                    .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(GitContentsResponse.class);

            if (response == null || response.commit() == null) {
                throw new GitHubApiException("GitHub Contents API không trả về thông tin commit cho file: " + filePath,
                        500);
            }

            String sha = response.commit().sha();
            String htmlUrl = response.commit().htmlUrl();

            log.info("Đã xuất bản file '{}' lên {}/{} | Commit SHA: {}", filePath, owner, repo, sha);

            return GitHubPublishResultDto.builder()
                    .commitSha(sha)
                    .commitUrl(htmlUrl)
                    .filePath(filePath)
                    .build();

        } catch (RestClientResponseException ex) {
            handleErrorResponse(ex, "putFileContent (" + owner + "/" + repo + "/" + filePath + ")");
            return null; // handleErrorResponse always throws, this line is unreachable
        } catch (GitHubApiException | GitHubRateLimitException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("Lỗi khi xuất bản file '{}' lên {}/{}: {}", filePath, owner, repo, ex.getMessage(), ex);
            throw new GitHubApiException("Lỗi khi xuất bản tài liệu lên GitHub: " + ex.getMessage(), 500, ex);
        }
    }

    /**
     * Lấy SHA hiện tại của một file trong repo (null nếu file chưa tồn tại).
     * Gọi GET /repos/{owner}/{repo}/contents/{path} trước khi PUT để update.
     */
    public String getCurrentFileSha(String token, String owner, String repo, String filePath) {
        String uri = "/repos/{owner}/{repo}/contents/{path}";
        try {
            GitSingleFileResponse resp = restClient.get()
                    .uri(uri, owner, repo, filePath)
                    .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                    .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(GitSingleFileResponse.class);
            return resp != null ? resp.sha() : null;
        } catch (RestClientResponseException ex) {
            // 404 = file chưa tồn tại, OK để tạo mới
            if (ex.getStatusCode().value() == 404) {
                log.debug("File '{}' chưa tồn tại trên {}/{}, sẽ tạo mới.", filePath, owner, repo);
                return null;
            }
            handleErrorResponse(ex, "getCurrentFileSha (" + filePath + ")");
            return null;
        } catch (Exception ex) {
            log.warn("Không thể kiểm tra SHA file '{}': {}", filePath, ex.getMessage());
            return null;
        }
    }

    @Override
    public String getFileContent(String token, String owner, String repo, String filePath, String ref) {
        if (!StringUtils.hasText(filePath)) {
            return null;
        }
        String cleanPath = filePath.startsWith("/") ? filePath.substring(1) : filePath;
        try {
            UriComponentsBuilder builder = UriComponentsBuilder.fromPath("/repos/{owner}/{repo}/contents/{path}");
            if (StringUtils.hasText(ref)) {
                builder.queryParam("ref", ref.trim());
            }
            String uri = builder.buildAndExpand(owner, repo, cleanPath).toUriString();

            GitSingleFileResponse resp = executeWithAuth(token, uri)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(GitSingleFileResponse.class);

            if (resp != null && StringUtils.hasText(resp.content())) {
                String normalized = resp.content().replaceAll("\\s+", "");
                byte[] decoded = Base64.getDecoder().decode(normalized);
                return new String(decoded, java.nio.charset.StandardCharsets.UTF_8);
            }
            return null;
        } catch (Exception ex) {
            log.debug("Không thể tải nội dung file '{}' từ GitHub {}/{}: {}", cleanPath, owner, repo, ex.getMessage());
            return null;
        }
    }

    /**
     * Kiểm tra tính hợp lệ của access token kết nối GitHub.
     * Gọi GET /user để xác thực token.
     * Xử lý trường hợp 401 Unauthorized (token revoked/invalid) hoặc hết hạn.
     */
    @Override
    public com.example.livingdocs_backend.application.dto.github.GitHubTokenValidationResult validateToken(
            String token) {
        if (!StringUtils.hasText(token) || "DUMMY_TOKEN".equalsIgnoreCase(token.trim())) {
            return com.example.livingdocs_backend.application.dto.github.GitHubTokenValidationResult.builder()
                    .valid(false)
                    .status("REVOKED")
                    .message("Token GitHub rỗng hoặc là token mẫu (DUMMY_TOKEN)")
                    .build();
        }

        try {
            var responseEntity = restClient.get()
                    .uri("/user")
                    .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                    .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .toEntity(GitUserResponse.class);

            GitUserResponse user = responseEntity.getBody();
            HttpHeaders headers = responseEntity.getHeaders();
            String scopes = headers.getFirst("X-OAuth-Scopes");

            // Kiểm tra thời gian hết hạn nếu có trong header
            Instant expiresAt = null;
            String expiresHeader = headers.getFirst("github-authentication-token-expiration");
            if (StringUtils.hasText(expiresHeader)) {
                try {
                    // Header có định dạng UTC date string hoặc timestamp
                    expiresAt = Instant.parse(expiresHeader);
                } catch (Exception ignored) {
                }
            }

            String username = user != null ? user.login() : "unknown";
            return com.example.livingdocs_backend.application.dto.github.GitHubTokenValidationResult.builder()
                    .valid(true)
                    .status("CONNECTED")
                    .githubUsername(username)
                    .scopes(scopes)
                    .expiresAt(expiresAt)
                    .message("Token GitHub hợp lệ và đang kết nối ổn định.")
                    .build();

        } catch (RestClientResponseException ex) {
            int statusCode = ex.getStatusCode().value();
            String body = ex.getResponseBodyAsString();
            HttpHeaders responseHeaders = ex.getResponseHeaders();
            String authHeader = responseHeaders != null ? responseHeaders.getFirst(HttpHeaders.WWW_AUTHENTICATE) : null;
            log.warn("GitHub validateToken trả về HTTP {}: {}", statusCode, body);

            boolean isExpired = (body != null && body.toLowerCase().contains("expired"))
                    || (authHeader != null && authHeader.toLowerCase().contains("expired"));

            if (statusCode == 401) {
                // Token bị thu hồi (revoked), bad credentials hoặc đã hết hạn
                if (isExpired) {
                    return com.example.livingdocs_backend.application.dto.github.GitHubTokenValidationResult.builder()
                            .valid(false)
                            .status("EXPIRED")
                            .message("Token GitHub đã hết hạn: "
                                    + (StringUtils.hasText(body) ? body : "The token has expired"))
                            .build();
                } else {
                    return com.example.livingdocs_backend.application.dto.github.GitHubTokenValidationResult.builder()
                            .valid(false)
                            .status("REVOKED")
                            .message("Token GitHub đã bị thu hồi (Revoked) hoặc không hợp lệ: " + body)
                            .build();
                }
            } else if (statusCode == 403) {
                // Token hết hạn hoặc không đủ quyền / bị revoke
                if (isExpired) {
                    return com.example.livingdocs_backend.application.dto.github.GitHubTokenValidationResult.builder()
                            .valid(false)
                            .status("EXPIRED")
                            .message("Token GitHub đã hết hạn: "
                                    + (StringUtils.hasText(body) ? body : "The token has expired"))
                            .build();
                } else {
                    return com.example.livingdocs_backend.application.dto.github.GitHubTokenValidationResult.builder()
                            .valid(false)
                            .status("REVOKED")
                            .message("Token GitHub không đủ quyền truy cập hoặc đã bị thu hồi (Revoked) (HTTP 403): "
                                    + body)
                            .build();
                }
            } else {
                return com.example.livingdocs_backend.application.dto.github.GitHubTokenValidationResult.builder()
                        .valid(false)
                        .status("REVOKED")
                        .message("Lỗi xác thực GitHub Token (HTTP " + statusCode + "): " + body)
                        .build();
            }
        } catch (Exception ex) {
            log.error("Lỗi khi kiểm tra GitHub token: {}", ex.getMessage());
            return com.example.livingdocs_backend.application.dto.github.GitHubTokenValidationResult.builder()
                    .valid(false)
                    .status("REVOKED")
                    .message("Không thể kết nối đến GitHub API để xác thực token: " + ex.getMessage())
                    .build();
        }
    }

    @Override
    public Long createPullRequestComment(String token, String owner, String repo, int prNumber, String body) {
        String uri = UriComponentsBuilder.fromPath("/repos/{owner}/{repo}/issues/{issue_number}/comments")
                .buildAndExpand(owner, repo, prNumber)
                .toUriString();

        log.info("Đăng comment cảnh báo lên PR #{} của repo {}/{}", prNumber, owner, repo);

        Map<String, String> requestBody = Map.of("body", body);

        try {
            var requestSpec = restClient.post()
                    .uri(uri)
                    .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                    .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(requestBody);

            if (StringUtils.hasText(token)) {
                requestSpec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim());
            }

            var responseEntity = requestSpec.retrieve().toEntity(GitCommentResponse.class);
            GitCommentResponse commentResponse = responseEntity.getBody();
            if (commentResponse != null && commentResponse.id() != null) {
                log.info("Đăng comment thành công lên PR #{}, comment_id={}", prNumber, commentResponse.id());
                return commentResponse.id();
            }
            return 1L; // ID giả lập nếu response rỗng
        } catch (RestClientResponseException ex) {
            handleErrorResponse(ex, "createPullRequestComment PR #" + prNumber);
            return null;
        } catch (Exception ex) {
            log.error("Lỗi ngoại lệ khi đăng comment lên PR #{}: {}", prNumber, ex.getMessage(), ex);
            throw new GitHubApiException("Không thể đăng comment lên PR: " + ex.getMessage(), 500, ex);
        }
    }

    @Override
    public Long createPullRequestReview(
            String token,
            String owner,
            String repo,
            int prNumber,
            String commitId,
            String body,
            String event,
            List<PrReviewInlineComment> comments
    ) {
        String uri = UriComponentsBuilder.fromPath("/repos/{owner}/{repo}/pulls/{pull_number}/reviews")
                .buildAndExpand(owner, repo, prNumber)
                .toUriString();

        log.info("[GitHubClient] Tạo PR Inline Review (/pulls/{}/reviews) cho repo {}/{}", prNumber, owner, repo);

        Map<String, Object> payload = new LinkedHashMap<>();
        if (StringUtils.hasText(commitId)) {
            payload.put("commit_id", commitId.trim());
        }
        payload.put("body", StringUtils.hasText(body) ? body : "LivingDocs PR Review");
        payload.put("event", StringUtils.hasText(event) ? event : "COMMENT");

        if (comments != null && !comments.isEmpty()) {
            List<Map<String, Object>> commentList = new ArrayList<>();
            for (var c : comments) {
                if (StringUtils.hasText(c.path()) && c.line() != null && StringUtils.hasText(c.body())) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("path", c.path());
                    item.put("line", c.line());
                    item.put("side", StringUtils.hasText(c.side()) ? c.side() : "RIGHT");
                    item.put("body", c.body());
                    commentList.add(item);
                }
            }
            if (!commentList.isEmpty()) {
                payload.put("comments", commentList);
            }
        }

        try {
            var requestSpec = restClient.post()
                    .uri(uri)
                    .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                    .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(payload);

            if (StringUtils.hasText(token)) {
                requestSpec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim());
            }

            var responseEntity = requestSpec.retrieve().toEntity(GitCommentResponse.class);
            GitCommentResponse reviewResponse = responseEntity.getBody();
            if (reviewResponse != null && reviewResponse.id() != null) {
                log.info("[GitHubClient] Tạo PR Review thành công trên PR #{}, review_id={}", prNumber, reviewResponse.id());
                return reviewResponse.id();
            }
            return 1L;
        } catch (RestClientResponseException ex) {
            log.warn("[GitHubClient] Không tạo được PR review có inline comments (HTTP {}), fallback sang review chung: {}",
                    ex.getStatusCode(), ex.getResponseBodyAsString());
            try {
                Map<String, Object> fallbackPayload = new LinkedHashMap<>();
                if (StringUtils.hasText(commitId)) {
                    fallbackPayload.put("commit_id", commitId.trim());
                }
                fallbackPayload.put("body", body);
                fallbackPayload.put("event", "COMMENT");

                var fbSpec = restClient.post()
                        .uri(uri)
                        .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                        .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .body(fallbackPayload);
                if (StringUtils.hasText(token)) {
                    fbSpec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim());
                }
                var fbRes = fbSpec.retrieve().toEntity(GitCommentResponse.class).getBody();
                return fbRes != null ? fbRes.id() : createPullRequestComment(token, owner, repo, prNumber, body);
            } catch (Exception fbEx) {
                log.error("[GitHubClient] Fallback review cũng lỗi, gọi sang issue-comment: {}", fbEx.getMessage());
                return createPullRequestComment(token, owner, repo, prNumber, body);
            }
        } catch (Exception ex) {
            log.error("[GitHubClient] Lỗi kết nối khi gọi reviews API, fallback sang comment: {}", ex.getMessage());
            return createPullRequestComment(token, owner, repo, prNumber, body);
        }
    }

    @Override
    public Long updatePullRequestComment(String token, String owner, String repo, Long commentId, String body) {
        String uri = UriComponentsBuilder.fromPath("/repos/{owner}/{repo}/issues/comments/{comment_id}")
                .buildAndExpand(owner, repo, commentId)
                .toUriString();

        log.info("Cập nhật comment ID={} trên PR của repo {}/{}", commentId, owner, repo);
        Map<String, String> requestBody = Map.of("body", body);

        try {
            var requestSpec = restClient.patch()
                    .uri(uri)
                    .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                    .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(requestBody);

            if (StringUtils.hasText(token)) {
                requestSpec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim());
            }

            var responseEntity = requestSpec.retrieve().toEntity(GitCommentResponse.class);
            GitCommentResponse commentResponse = responseEntity.getBody();
            if (commentResponse != null && commentResponse.id() != null) {
                log.info("Cập nhật comment thành công ID={}", commentResponse.id());
                return commentResponse.id();
            }
            return commentId;
        } catch (Exception patchEx) {
            try {
                var fallbackSpec = restClient.post()
                        .uri(uri)
                        .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                        .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                        .header("X-HTTP-Method-Override", "PATCH")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .body(requestBody);
                if (StringUtils.hasText(token)) {
                    fallbackSpec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim());
                }
                var fallbackEntity = fallbackSpec.retrieve().toEntity(GitCommentResponse.class);
                GitCommentResponse commentResponse = fallbackEntity.getBody();
                if (commentResponse != null && commentResponse.id() != null) {
                    return commentResponse.id();
                }
                return commentId;
            } catch (Exception ex) {
                log.error("Lỗi khi cập nhật comment ID #{}: {}", commentId, ex.getMessage());
                return commentId;
            }
        }
    }

    @Override
    public List<com.example.livingdocs_backend.application.dto.github.GitHubCommentDto> listPullRequestComments(
            String token, String owner, String repo, int prNumber) {
        String uri = UriComponentsBuilder.fromPath("/repos/{owner}/{repo}/issues/{issue_number}/comments")
                .buildAndExpand(owner, repo, prNumber)
                .toUriString();
        try {
            var requestSpec = restClient.get()
                    .uri(uri)
                    .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                    .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                    .accept(MediaType.APPLICATION_JSON);
            if (StringUtils.hasText(token)) {
                requestSpec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim());
            }
            GitCommentResponse[] responses = requestSpec.retrieve().body(GitCommentResponse[].class);
            if (responses == null || responses.length == 0) {
                return Collections.emptyList();
            }
            List<com.example.livingdocs_backend.application.dto.github.GitHubCommentDto> dtos = new ArrayList<>();
            for (GitCommentResponse r : responses) {
                dtos.add(com.example.livingdocs_backend.application.dto.github.GitHubCommentDto.builder()
                        .id(r.id())
                        .htmlUrl(r.htmlUrl())
                        .body(r.body())
                        .build());
            }
            return dtos;
        } catch (Exception ex) {
            log.debug("Không thể lấy danh sách comment PR #{} trên {}/{}: {}", prNumber, owner, repo, ex.getMessage());
            return Collections.emptyList();
        }
    }

    @Override
    public Long findExistingPullRequestComment(String token, String owner, String repo, int prNumber, String marker) {
        if (!StringUtils.hasText(marker)) {
            return null;
        }
        try {
            var comments = listPullRequestComments(token, owner, repo, prNumber);
            for (var c : comments) {
                if (c.getBody() != null && c.getBody().contains(marker)) {
                    log.info("Tìm thấy comment cũ khớp marker '{}', ID={}", marker, c.getId());
                    return c.getId();
                }
            }
        } catch (Exception ex) {
            log.debug("Lỗi khi tìm comment theo marker: {}", ex.getMessage());
        }
        return null;
    }

    /**
     * Tạo RestClient request với Header Authentication và GitHub API Version tiêu
     * chuẩn.
     */
    private RestClient.RequestHeadersSpec<?> executeWithAuth(String token, String uri, Object... uriVariables) {
        RestClient.RequestHeadersSpec<?> spec = restClient.get()
                .uri(uri, uriVariables)
                .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                .header("X-GitHub-Api-Version", GITHUB_API_VERSION);

        if (StringUtils.hasText(token)) {
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim());
        }

        return spec;
    }

    /**
     * Kiểm tra và phân loại lỗi HTTP từ GitHub API, đặc biệt là Rate Limit.
     */
    private void handleErrorResponse(RestClientResponseException ex, String operation) {
        HttpStatusCode status = ex.getStatusCode();
        HttpHeaders headers = ex.getResponseHeaders();

        int limit = parseHeaderInt(headers, "x-ratelimit-limit", 0);
        int remaining = parseHeaderInt(headers, "x-ratelimit-remaining", 0);
        long resetEpoch = parseHeaderLong(headers, "x-ratelimit-reset", 0L);
        Instant resetTime = resetEpoch > 0 ? Instant.ofEpochSecond(resetEpoch) : null;

        String responseBody = ex.getResponseBodyAsString();

        // Kiểm tra mã 429 hoặc 403 khi remaining == 0 hoặc response chứa rate limit
        boolean isRateLimited = status.value() == 429
                || (status.value() == 403 && (remaining == 0
                        || (responseBody != null && responseBody.toLowerCase().contains("rate limit"))));

        if (isRateLimited) {
            String msg = String.format(
                    "GitHub API Rate Limit vượt quá ngưỡng cho phép trong thao tác [%s]. Hạn mức: %d, Còn lại: %d, Reset lúc: %s",
                    operation, limit, remaining, resetTime != null ? resetTime.toString() : "N/A");
            log.warn(msg);
            throw new GitHubRateLimitException(msg, resetTime, limit, remaining);
        }

        log.error("Lỗi HTTP {} từ GitHub API khi thực hiện [{}]: {}", status.value(), operation, responseBody);
        if (status.value() == 403 && responseBody != null) {
            String lower = responseBody.toLowerCase();
            if (lower.contains("resource not accessible") || lower.contains("must have")
                    || lower.contains("permission") || lower.contains("write access")) {
                throw new GitHubApiException(
                        "Token GitHub chưa có quyền ghi file vào kho. Liên kết lại GitHub với quyền repo rồi phê duyệt và cam kết lại.",
                        403, ex);
            }
        }
        if (status.value() == 401 || status.value() == 403) {
            throw new GitHubApiException("Phiên đăng nhập đã hết hạn", status.value(), ex);
        }
        throw new GitHubApiException("Không thể đồng bộ dữ liệu từ GitHub lúc này. Vui lòng thử lại sau.",
                status.value(), ex);
    }

    private int parseHeaderInt(HttpHeaders headers, String headerName, int defaultValue) {
        if (headers == null)
            return defaultValue;
        String val = headers.getFirst(headerName);
        if (val == null)
            return defaultValue;
        try {
            return Integer.parseInt(val.trim());
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private long parseHeaderLong(HttpHeaders headers, String headerName, long defaultValue) {
        if (headers == null)
            return defaultValue;
        String val = headers.getFirst(headerName);
        if (val == null)
            return defaultValue;
        try {
            return Long.parseLong(val.trim());
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private GitHubPullRequestDto mapToPullRequestDto(GitPullResponse pr) {
        return GitHubPullRequestDto.builder()
                .id(pr.id())
                .number(pr.number())
                .title(pr.title())
                .body(pr.body())
                .state(pr.state())
                .headBranch(pr.head() != null ? pr.head().ref() : null)
                .headCommitSha(pr.head() != null ? pr.head().sha() : null)
                .baseBranch(pr.base() != null ? pr.base().ref() : null)
                .baseCommitSha(pr.base() != null ? pr.base().sha() : null)
                .authorLogin(pr.user() != null ? pr.user().login() : null)
                .authorAvatarUrl(pr.user() != null ? pr.user().avatarUrl() : null)
                .htmlUrl(pr.htmlUrl())
                .merged(pr.merged())
                .createdAt(pr.createdAt())
                .updatedAt(pr.updatedAt())
                .closedAt(pr.closedAt())
                .mergedAt(pr.mergedAt())
                .build();
    }

    // --- JSON Mapping Record Classes cho GitHub REST API ---

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitTreeResponse(
            String sha,
            String url,
            List<GitTreeItem> tree,
            Boolean truncated) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitTreeItem(
            String path,
            String mode,
            String type,
            String sha,
            Long size,
            String url) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitPullResponse(
            Long id,
            Integer number,
            String title,
            String body,
            String state,
            Boolean merged,
            @JsonProperty("html_url") String htmlUrl,
            GitBranchRef head,
            GitBranchRef base,
            GitUserRef user,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("closed_at") Instant closedAt,
            @JsonProperty("merged_at") Instant mergedAt) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitBranchRef(
            String ref,
            String sha) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitUserRef(
            Long id,
            String login,
            @JsonProperty("avatar_url") String avatarUrl) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitCommitResponse(
            String sha,
            @JsonProperty("html_url") String htmlUrl,
            GitCommitDetail commit,
            List<GitParent> parents) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitCommitDetail(
            String message,
            GitCommitAuthor author,
            GitCommitAuthor committer) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitCommitAuthor(
            String name,
            String email,
            Instant date) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitParent(
            String sha) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitFileContentResponse(
            String sha,
            String path,
            String name) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitCommitContentResponse(
            GitCommitContentDetail commit) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitCommitContentDetail(
            String sha,
            @JsonProperty("html_url") String htmlUrl,
            String message) {
    }

    // --- Response records cho GitHub Contents API (PUT /repos/.../contents/...)
    // ---

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitContentsResponse(
            GitContentsFile content,
            GitContentsCommit commit) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitContentsFile(
            String name,
            String path,
            String sha,
            @JsonProperty("html_url") String htmlUrl) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitContentsCommit(
            String sha,
            String message,
            @JsonProperty("html_url") String htmlUrl) {
    }

    // Response khi GET một file đơn lẻ để lấy SHA hiện tại hoặc nội dung
    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitSingleFileResponse(
            String sha,
            String name,
            String path,
            String content,
            String encoding,
            @JsonProperty("html_url") String htmlUrl) {
    }

    // Response khi GET /user để kiểm tra token
    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitUserResponse(
            Long id,
            String login,
            String name,
            String email,
            @JsonProperty("avatar_url") String avatarUrl) {
    }

    // Response khi POST comment lên Pull Request
    @JsonIgnoreProperties(ignoreUnknown = true)
    record GitCommentResponse(
            Long id,
            @JsonProperty("html_url") String htmlUrl,
            String body) {
    }

    @Override
    public GitHubCheckRunResultDto postCheckRun(
            String token,
            String owner,
            String repo,
            String headSha,
            String checkName,
            String status,
            String conclusion,
            String title,
            String summary,
            String detailsUrl
    ) {
        if (!StringUtils.hasText(token) || !StringUtils.hasText(owner) || !StringUtils.hasText(repo) || !StringUtils.hasText(headSha)) {
            log.warn("[GitHubClient] Không thể tạo Check Run: thiếu thông tin bắt buộc (token, repo, headSha).");
            return null;
        }

        String finalCheckName = StringUtils.hasText(checkName) ? checkName : "LivingDocs / Drift Guard";
        String finalStatus = StringUtils.hasText(status) ? status : "completed";

        // Thử gửi qua GitHub Checks API trước (yêu cầu quyền checks:write của GitHub App hoặc Fine-grained PAT)
        try {
            Map<String, Object> body = new HashMap<>();
            body.put("name", finalCheckName);
            body.put("head_sha", headSha);
            body.put("status", finalStatus);
            if ("completed".equalsIgnoreCase(finalStatus) && StringUtils.hasText(conclusion)) {
                body.put("conclusion", conclusion);
                body.put("completed_at", Instant.now().toString());
            }
            if (StringUtils.hasText(detailsUrl)) {
                body.put("details_url", detailsUrl);
            }

            Map<String, Object> output = new HashMap<>();
            output.put("title", StringUtils.hasText(title) ? title : "Kiểm tra tính toàn vẹn tài liệu");
            output.put("summary", StringUtils.hasText(summary) ? summary : "LivingDocs đã phân tích sai lệch cho PR.");
            body.put("output", output);

            JsonNode resp = restClient.post()
                    .uri("/repos/{owner}/{repo}/check-runs", owner, repo)
                    .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                    .header(HttpHeaders.ACCEPT, "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);

            if (resp != null) {
                Long checkId = resp.path("id").isNumber() ? resp.path("id").asLong() : null;
                String htmlUrl = resp.path("html_url").asText("");
                log.info("[GitHubClient] Tạo Check Run thành công qua Checks API: checkId={}, conclusion={}", checkId, conclusion);
                return GitHubCheckRunResultDto.builder()
                        .checkRunId(checkId)
                        .name(finalCheckName)
                        .headSha(headSha)
                        .status(finalStatus)
                        .conclusion(conclusion)
                        .title(title)
                        .summary(summary)
                        .detailsUrl(detailsUrl)
                        .htmlUrl(htmlUrl)
                        .completedAt(Instant.now())
                        .build();
            }
        } catch (Exception ex) {
            log.warn("[GitHubClient] Checks API chưa khả dụng hoặc thiếu quyền checks:write ({}). Tự động fallback sang Commit Status API...", ex.getMessage());
        }

        // Fallback sang GitHub Commit Statuses API (POST /repos/{owner}/{repo}/statuses/{sha})
        // Commit Statuses API hoạt động trên mọi loại Personal Access Token (repo:status) và trực tiếp điều khiển thanh trạng thái PR
        try {
            String state = "pending";
            if ("completed".equalsIgnoreCase(finalStatus)) {
                if ("success".equalsIgnoreCase(conclusion)) {
                    state = "success";
                } else if ("failure".equalsIgnoreCase(conclusion) || "action_required".equalsIgnoreCase(conclusion)) {
                    state = "failure";
                } else {
                    state = "error";
                }
            }

            String desc = title != null && !title.isBlank() ? title : summary;
            if (desc != null && desc.length() > 140) {
                desc = desc.substring(0, 137) + "...";
            }

            Map<String, Object> statusBody = new HashMap<>();
            statusBody.put("state", state);
            statusBody.put("context", finalCheckName);
            statusBody.put("description", desc != null ? desc : "LivingDocs Status");
            if (StringUtils.hasText(detailsUrl)) {
                statusBody.put("target_url", detailsUrl);
            }

            JsonNode statusResp = restClient.post()
                    .uri("/repos/{owner}/{repo}/statuses/{sha}", owner, repo, headSha)
                    .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                    .header(HttpHeaders.ACCEPT, "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(statusBody)
                    .retrieve()
                    .body(JsonNode.class);

            if (statusResp != null) {
                Long statusId = statusResp.path("id").isNumber() ? statusResp.path("id").asLong() : null;
                log.info("[GitHubClient] Gửi trạng thái Commit Status thành công: statusId={}, state={}", statusId, state);
                return GitHubCheckRunResultDto.builder()
                        .checkRunId(statusId)
                        .name(finalCheckName)
                        .headSha(headSha)
                        .status(finalStatus)
                        .conclusion(conclusion)
                        .title(title)
                        .summary(summary)
                        .detailsUrl(detailsUrl)
                        .htmlUrl(statusResp.path("target_url").asText(""))
                        .completedAt(Instant.now())
                        .build();
            }
        } catch (Exception ex2) {
            log.error("[GitHubClient] Lỗi gửi Commit Status lên GitHub cho SHA {}: {}", headSha, ex2.getMessage(), ex2);
        }

        return null;
    }

    @Override
    public WebhookSetupResult ensureRepositoryWebhook(
            String token,
            String owner,
            String repo,
            String webhookUrl,
            String secret) {
        if (!StringUtils.hasText(token) || "DUMMY_TOKEN".equalsIgnoreCase(token.trim())) {
            return new WebhookSetupResult(false, null, webhookUrl, "Chưa có GitHub Token hợp lệ để tự động gắn Webhook.");
        }
        if (!StringUtils.hasText(webhookUrl)) {
            return new WebhookSetupResult(false, null, "", "Chưa cấu hình URL Backend công khai cho Webhook.");
        }
        String normalizedUrl = webhookUrl.trim().replaceAll("/+$", "");

        Map<String, Object> config = new HashMap<>();
        config.put("url", normalizedUrl);
        config.put("content_type", "json");
        config.put("insecure_ssl", "0");
        if (StringUtils.hasText(secret)) {
            config.put("secret", secret.trim());
        }

        try {
            JsonNode hooks = restClient.get()
                    .uri("/repos/{owner}/{repo}/hooks?per_page=50", owner, repo)
                    .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                    .header(HttpHeaders.ACCEPT, "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim())
                    .retrieve()
                    .body(JsonNode.class);

            if (hooks != null && hooks.isArray()) {
                for (JsonNode hook : hooks) {
                    String existingUrl = hook.path("config").path("url").asText("").trim().replaceAll("/+$", "");
                    if (normalizedUrl.equalsIgnoreCase(existingUrl)) {
                        Long hookId = hook.path("id").isNumber() ? hook.path("id").asLong() : null;
                        boolean active = hook.path("active").asBoolean(false);
                        boolean hasPush = false;
                        boolean hasPr = false;
                        JsonNode eventsNode = hook.path("events");
                        if (eventsNode.isArray()) {
                            for (JsonNode ev : eventsNode) {
                                String e = ev.asText("");
                                if ("push".equalsIgnoreCase(e) || "*".equals(e)) hasPush = true;
                                if ("pull_request".equalsIgnoreCase(e) || "*".equals(e)) hasPr = true;
                            }
                        }
                        if (active && hasPush && hasPr) {
                            return new WebhookSetupResult(true, hookId, normalizedUrl, "GitHub Webhook real-time đã được kích hoạt sẵn.");
                        }
                        if (hookId != null) {
                            Map<String, Object> patchBody = new HashMap<>();
                            patchBody.put("active", true);
                            patchBody.put("events", List.of("push", "pull_request"));
                            patchBody.put("config", config);
                            restClient.patch()
                                    .uri("/repos/{owner}/{repo}/hooks/{hookId}", owner, repo, hookId)
                                    .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                                    .header(HttpHeaders.ACCEPT, "application/vnd.github+json")
                                    .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim())
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .body(patchBody)
                                    .retrieve()
                                    .toBodilessEntity();
                            return new WebhookSetupResult(true, hookId, normalizedUrl, "Đã cập nhật & kích hoạt GitHub Webhook real-time.");
                        }
                    }
                }
            }

            Map<String, Object> createBody = new HashMap<>();
            createBody.put("name", "web");
            createBody.put("active", true);
            createBody.put("events", List.of("push", "pull_request"));
            createBody.put("config", config);

            JsonNode created = restClient.post()
                    .uri("/repos/{owner}/{repo}/hooks", owner, repo)
                    .header(HttpHeaders.USER_AGENT, "LivingDocs-GitHubClient/1.0")
                    .header(HttpHeaders.ACCEPT, "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token.trim())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(createBody)
                    .retrieve()
                    .body(JsonNode.class);

            Long hookId = created != null && created.path("id").isNumber() ? created.path("id").asLong() : null;
            log.info("[GitHubClient] Đã tự động đăng ký Webhook #{} cho {}/{} -> {}", hookId, owner, repo, normalizedUrl);
            return new WebhookSetupResult(true, hookId, normalizedUrl, "Đã tự động đăng ký GitHub Webhook real-time thành công!");
        } catch (RestClientResponseException ex) {
            int code = ex.getStatusCode().value();
            if (code == 422) {
                return new WebhookSetupResult(true, null, normalizedUrl, "GitHub Webhook đã tồn tại trên repository.");
            }
            if (code == 403 || code == 404) {
                log.warn("[GitHubClient] Không thể tự gắn Webhook cho {}/{} (HTTP {}): thiếu quyền admin:repo_hook hoặc không phải chủ repo", owner, repo, code);
                return new WebhookSetupResult(false, null, normalizedUrl,
                        "Token GitHub chưa có quyền admin:repo_hook — hãy bấm 'Cấp lại quyền & Kết nối lại' để cấp quyền tự gắn Webhook.");
            }
            log.warn("[GitHubClient] Lỗi đăng ký Webhook cho {}/{} (HTTP {}): {}", owner, repo, code, ex.getMessage());
            return new WebhookSetupResult(false, null, normalizedUrl, "Lỗi đăng ký GitHub Webhook (HTTP " + code + ").");
        } catch (Exception ex) {
            log.warn("[GitHubClient] Lỗi kết nối khi đăng ký Webhook cho {}/{}: {}", owner, repo, ex.getMessage());
            return new WebhookSetupResult(false, null, normalizedUrl, "Không thể kết nối GitHub để đăng ký Webhook: " + ex.getMessage());
        }
    }

    @Override
    public CommitCompareResult compareCommits(
            String token,
            String owner,
            String repo,
            String baseSha,
            String headRef) {
        if (!StringUtils.hasText(baseSha) || !StringUtils.hasText(headRef)) {
            return null;
        }
        try {
            String spec = baseSha.trim() + "..." + headRef.trim();
            String uri = UriComponentsBuilder.fromPath("/repos/{owner}/{repo}/compare/{spec}")
                    .buildAndExpand(owner, repo, spec)
                    .toUriString();

            JsonNode resp = executeWithAuth(token, uri)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(JsonNode.class);

            if (resp == null) {
                return null;
            }
            int aheadBy = resp.path("ahead_by").asInt(0);
            List<GitHubCommitDto> resultCommits = new ArrayList<>();
            JsonNode commitsNode = resp.path("commits");
            if (commitsNode.isArray()) {
                for (JsonNode item : commitsNode) {
                    String sha = item.path("sha").asText("");
                    if (!StringUtils.hasText(sha)) continue;
                    JsonNode commitObj = item.path("commit");
                    JsonNode authorObj = commitObj.path("author");
                    String authorName = authorObj.path("name").asText(item.path("author").path("login").asText("Unknown"));
                    String authorEmail = authorObj.path("email").asText("");
                    String message = commitObj.path("message").asText("");
                    Instant authorDate = null;
                    String dateStr = authorObj.path("date").asText("");
                    if (StringUtils.hasText(dateStr)) {
                        try {
                            authorDate = Instant.parse(dateStr);
                        } catch (Exception ignored) {
                        }
                    }
                    resultCommits.add(GitHubCommitDto.builder()
                            .sha(sha)
                            .message(message)
                            .authorName(authorName)
                            .authorEmail(authorEmail)
                            .authorDate(authorDate)
                            .htmlUrl(item.path("html_url").asText(""))
                            .parentShas(Collections.emptyList())
                            .build());
                }
            }
            return new CommitCompareResult(aheadBy, resultCommits);
        } catch (Exception ex) {
            log.debug("[GitHubClient] Không thể compare {}...{} cho {}/{}: {}", baseSha, headRef, owner, repo, ex.getMessage());
            return null;
        }
    }
}
