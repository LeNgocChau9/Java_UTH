package com.example.livingdocs_backend.application.port;

import com.example.livingdocs_backend.application.dto.github.CreateRepoRequest;
import com.example.livingdocs_backend.application.dto.github.RepoResponse;
import com.example.livingdocs_backend.application.dto.github.SyncRepoResponse;

import java.util.List;

/**
 * Port quản lý Repository và luồng đồng bộ PR / Commits từ GitHub.
 */
public interface RepositoryServicePort {

    /**
     * Thêm mới hoặc kết nối kho lưu trữ GitHub vào Workspace.
     *
     * @param request       Dữ liệu yêu cầu thêm repo
     * @param currentUserId ID người dùng thực hiện (từ JWT)
     * @return Thông tin repo đã lưu
     */
    RepoResponse addRepository(CreateRepoRequest request, Long currentUserId);

    /**
     * Đồng bộ danh sách PR và commits từ GitHub API về database cho repository chỉ định.
     *
     * @param repositoryId  ID của repository trong database
     * @param explicitToken Token ghi đè tuỳ chọn (nếu có, null nếu dùng token đã lưu)
     * @param currentUserId ID người dùng thực hiện
     * @return Kết quả thống kê số lượng PR & Commit đã đồng bộ
     */
    SyncRepoResponse syncRepository(Long repositoryId, String explicitToken, Long currentUserId);

    /**
     * Lấy danh sách repositories thuộc về một workspace.
     */
    List<RepoResponse> listRepositories(Long workspaceId);

    /**
     * Lấy thông tin chi tiết một repository.
     */
    RepoResponse getRepository(Long repositoryId);

    /**
     * Lấy danh sách Pull Requests đã lưu trong database của repository.
     */
    List<com.example.livingdocs_backend.infrastructure.persistence.entity.PullRequestEntity> getRepoPullRequests(Long repositoryId);

    /**
     * Lấy danh sách Commits đã lưu trong database của repository.
     */
    List<com.example.livingdocs_backend.infrastructure.persistence.entity.CommitEntity> getRepoCommits(Long repositoryId);

    /**
     * Lấy cây thư mục và danh sách toàn bộ file thực tế trong kho lưu trữ từ GitHub Git Trees API.
     */
    List<com.example.livingdocs_backend.application.dto.github.GitHubFileDto> getRepositoryTree(Long repositoryId, String treeSha, Long currentUserId);

    /**
     * Kiểm tra tính hợp lệ của GitHub token kết nối chỉ định.
     * Cập nhật trạng thái trong github_connections (EXPIRED, REVOKED, CONNECTED)
     * và bắn cảnh báo tới người dùng (ghi AuditLog & trả về thông điệp cảnh báo).
     */
    com.example.livingdocs_backend.application.dto.github.GitHubConnectionStatusResponse verifyConnectionToken(Long connectionId, Long currentUserId);

    /**
     * Kiểm tra toàn bộ token kết nối GitHub trong một workspace hoặc toàn hệ thống.
     * Tự động phát hiện và cảnh báo các token bị thu hồi hoặc hết hạn.
     */
    List<com.example.livingdocs_backend.application.dto.github.GitHubConnectionStatusResponse> verifyWorkspaceConnections(Long workspaceId, Long currentUserId);

    /**
     * Lấy nội dung mã nguồn thực tế của một file trong kho lưu trữ.
     */
    String getFileContent(Long repositoryId, String filePath, String branch, Long currentUserId);

    /**
     * Tự động đăng ký hoặc xác minh GitHub Webhook real-time (push + pull_request) cho repository.
     */
    default GitHubClientPort.WebhookSetupResult setupRepositoryWebhook(Long repositoryId, Long currentUserId) {
        return new GitHubClientPort.WebhookSetupResult(false, null, "", "Chưa hỗ trợ");
    }

    /**
     * Hủy liên kết GitHub hiện tại của nhóm (chỉ TECH_LEAD/MANAGER/ADMIN), đóng băng toàn bộ tài liệu cũ và vô hiệu hóa repo cũ.
     */
    void unlinkGroupGithubConnection(Long workspaceId, Long currentUserId);

    /**
     * Kết nối hoặc gia hạn kết nối GitHub của nhóm bằng Personal Access Token (PAT) không thời hạn.
     */
    com.example.livingdocs_backend.application.dto.github.GitHubConnectionStatusResponse connectGroupPatToken(Long workspaceId, String githubToken, Long currentUserId);
}


