package com.example.livingdocs_backend.infrastructure.web.controller;

import com.example.livingdocs_backend.application.dto.AuthResponse;
import com.example.livingdocs_backend.application.dto.GitHubProfileRequest;
import com.example.livingdocs_backend.application.dto.LoginRequest;
import com.example.livingdocs_backend.application.dto.RegisterRequest;
import com.example.livingdocs_backend.application.dto.UserProfileResponse;
import com.example.livingdocs_backend.application.port.AuditServicePort;
import com.example.livingdocs_backend.application.port.AuthServicePort;
import com.example.livingdocs_backend.domain.model.AuditAction;
import com.example.livingdocs_backend.infrastructure.config.GitHubOAuthProperties;
import com.example.livingdocs_backend.infrastructure.github.GitHubOAuthClient;
import com.example.livingdocs_backend.infrastructure.persistence.entity.GitHubConnectionEntity;
import com.example.livingdocs_backend.infrastructure.persistence.entity.RepositoryEntity;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataGitHubConnectionRepository;
import com.example.livingdocs_backend.infrastructure.persistence.repository.SpringDataRepositoryRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
@Tag(name = "Authentication & User", description = "Các API xác thực tài khoản JWT và thông tin người dùng")
public class AuthController {

    private final AuthServicePort authServicePort;
    private final GitHubOAuthClient gitHubOAuthClient;
    private final GitHubOAuthProperties gitHubOAuthProperties;
    private final SpringDataGitHubConnectionRepository gitHubConnectionRepository;
    private final SpringDataRepositoryRepository repositoryRepository;
    private final com.example.livingdocs_backend.application.port.RepositoryServicePort repositoryServicePort;
    private final com.example.livingdocs_backend.application.port.AdminUserServicePort adminUserServicePort;
    private final com.example.livingdocs_backend.domain.repository.UserRepositoryPort userRepositoryPort;
    private final com.example.livingdocs_backend.infrastructure.security.JwtTokenProvider jwtTokenProvider;
    private final AuditServicePort auditServicePort;

    // Lưu tạm state -> userId/redirect trong bộ nhớ để đảm bảo không bị mất cookie khi đi qua Next.js proxy
    private final Map<String, Long> pendingLinkUsers = new ConcurrentHashMap<>();
    private final Map<String, String> pendingRedirects = new ConcurrentHashMap<>();

    @PostMapping("/auth/register")
    @Operation(summary = "Đăng ký tài khoản mới", description = "Tạo tài khoản mới ở trạng thái chờ Quản trị viên phê duyệt (PENDING), chưa cấp JWT token")
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
        AuthResponse response = authServicePort.register(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/auth/login")
    @Operation(summary = "Đăng nhập hệ thống", description = "Xác thực email và mật khẩu bằng BCrypt, trả về JWT Access Token")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        AuthResponse response = authServicePort.login(request);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/auth/forgot-password")
    @Operation(summary = "Gửi yêu cầu quên mật khẩu đến quyền ADMIN", description = "Người dùng nhập email khi quên mật khẩu, hệ thống chuyển yêu cầu này đến danh sách chờ Admin phê duyệt và cấp lại.")
    public ResponseEntity<com.example.livingdocs_backend.application.dto.PasswordResetRequestResponse> forgotPassword(
            @Valid @RequestBody com.example.livingdocs_backend.application.dto.ForgotPasswordRequest request) {
        com.example.livingdocs_backend.application.dto.PasswordResetRequestResponse response = adminUserServicePort.requestPasswordReset(request);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/auth/refresh")
    @Operation(summary = "Gia hạn phiên đăng nhập", description = "Làm mới và cấp JWT Access Token mới khi phiên gần hết hạn hoặc cần kéo dài")
    public ResponseEntity<AuthResponse> refresh(@RequestHeader(value = "Authorization", required = false) String authHeader) {
        AuthResponse response = authServicePort.refreshToken(authHeader);
        return ResponseEntity.ok(response);
    }

    @GetMapping({"/me", "/users/me", "/profile"})
    @PreAuthorize("isAuthenticated()")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "Lấy thông tin tài khoản hiện tại", description = "Xác thực Bearer token từ Authorization header và trả về thông tin cá nhân kèm tùy chọn thông báo")
    public ResponseEntity<UserProfileResponse> getCurrentUser(Principal principal) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        UserProfileResponse profile = authServicePort.getCurrentUserProfile(principal.getName());
        return ResponseEntity.ok(profile);
    }

    @PutMapping({"/me", "/users/me", "/profile"})
    @PreAuthorize("isAuthenticated()")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "Cập nhật thông tin cá nhân", description = "Cho phép người dùng tự đổi họ tên, ảnh đại diện, đổi mật khẩu và lưu tùy chọn thông báo của chính mình")
    public ResponseEntity<UserProfileResponse> updateProfile(
            @Valid @RequestBody com.example.livingdocs_backend.application.dto.UpdateProfileRequest request,
            Principal principal) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        UserProfileResponse updated = authServicePort.updateProfile(principal.getName(), request);
        return ResponseEntity.ok(updated);
    }

    @PutMapping({"/me/password", "/users/me/password"})
    @PreAuthorize("isAuthenticated()")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "Đổi mật khẩu cá nhân", description = "Cho phép người dùng tự đổi mật khẩu bằng cách xác nhận mật khẩu hiện tại (oldPassword) và mật khẩu mới (newPassword)")
    public ResponseEntity<UserProfileResponse> changePassword(
            @Valid @RequestBody com.example.livingdocs_backend.application.dto.UpdateProfileRequest request,
            Principal principal) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        UserProfileResponse updated = authServicePort.updateProfile(principal.getName(), request);
        return ResponseEntity.ok(updated);
    }

    @GetMapping({"/me/notification-preferences", "/users/me/notification-preferences", "/profile/notification-preferences"})
    @PreAuthorize("isAuthenticated()")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "Xem tùy chọn nhận thông báo cá nhân", description = "Trả về cấu hình bật/tắt thông báo: tài liệu mới cần duyệt (reviewEnabled), cảnh báo sai lệch mã nguồn (driftAlertEnabled/documentEnabled), sự cố mã khóa truy cập GitHub (githubTokenIssueEnabled/githubEnabled) và nhận qua email (emailEnabled)")
    public ResponseEntity<com.example.livingdocs_backend.application.dto.UserNotificationPreferencesDto> getNotificationPreferences(
            Principal principal) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(authServicePort.getNotificationPreferences(principal.getName()));
    }

    @PutMapping({"/me/notification-preferences", "/users/me/notification-preferences", "/profile/notification-preferences"})
    @PreAuthorize("isAuthenticated()")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "Cập nhật tùy chọn nhận thông báo cá nhân", description = "Lưu cấu hình bật/tắt nhận thông báo khi có tài liệu mới cần duyệt, cảnh báo sai lệch mã nguồn hoặc khi mã khóa truy cập GitHub gặp sự cố cần cấp quyền lại")
    public ResponseEntity<com.example.livingdocs_backend.application.dto.UserNotificationPreferencesDto> updateNotificationPreferences(
            @RequestBody com.example.livingdocs_backend.application.dto.UserNotificationPreferencesDto request,
            Principal principal) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(authServicePort.updateNotificationPreferences(principal.getName(), request));
    }

    // ═══ Đăng nhập hoặc Liên kết bằng GitHub OAuth2 (Authorization Code Flow) ═══

    @GetMapping("/auth/github")
    @Operation(summary = "Bắt đầu đăng nhập hoặc liên kết bằng GitHub", description = "Sinh state chống CSRF rồi chuyển hướng trình duyệt sang trang cho phép của GitHub.")
    public void githubAuthorize(@RequestParam(value = "redirect", required = false) String redirect,
                                @RequestParam(value = "token", required = false) String token,
                                @RequestParam(value = "mode", required = false) String mode,
                                @RequestParam(value = "forceLogin", required = false) Boolean forceLogin,
                                HttpServletRequest request,
                                HttpServletResponse response) throws IOException {
        if (!gitHubOAuthClient.isConfigured()) {
            response.sendRedirect(gitHubOAuthProperties.getLoginUrl() + "?error=oauth_not_configured");
            return;
        }

        String state = UUID.randomUUID().toString();
        String cleanRedirect = sanitizeRedirect(redirect);
        pendingRedirects.put(state, cleanRedirect);
        addCookie(response, "ld_oauth_state", state, 600);
        addCookie(response, "ld_oauth_redirect", cleanRedirect, 600);

        // Lấy token từ query param hoặc từ cookie livingdocs_access_token nếu đang ở chế độ liên kết (mode=link)
        String resolvedToken = token;
        if ((resolvedToken == null || resolvedToken.isBlank()) && "link".equalsIgnoreCase(mode)) {
            resolvedToken = readCookie(request, "livingdocs_access_token");
        }

        if (resolvedToken != null && !resolvedToken.isBlank()) {
            Long linkUserId = null;
            try {
                linkUserId = jwtTokenProvider.getUserIdFromToken(resolvedToken);
            } catch (Exception ignored) {
            }
            if (linkUserId != null) {
                pendingLinkUsers.put(state, linkUserId);
                addCookie(response, "ld_oauth_link_user_id", String.valueOf(linkUserId), 600);
            } else {
                addCookie(response, "ld_oauth_link_user_id", "", 0);
            }
        } else {
            addCookie(response, "ld_oauth_link_user_id", "", 0);
        }

        response.sendRedirect(gitHubOAuthClient.buildAuthorizeUrl(state, Boolean.TRUE.equals(forceLogin)));
    }

    @GetMapping("/auth/github/callback")
    @Operation(summary = "GitHub OAuth callback", description = "Nhận code từ GitHub, trao đổi token, tạo/cập nhật người dùng hoặc liên kết rồi chuyển hướng về frontend kèm JWT.")
    public void githubCallback(@RequestParam(value = "code", required = false) String code,
                               @RequestParam(value = "state", required = false) String state,
                               @RequestParam(value = "error", required = false) String error,
                               HttpServletRequest request,
                               HttpServletResponse response) throws IOException {
        String loginUrl = gitHubOAuthProperties.getLoginUrl();

        if (error != null) {
            if (state != null) {
                pendingRedirects.remove(state);
                pendingLinkUsers.remove(state);
            }
            clearOAuthCookies(response);
            response.sendRedirect(loginUrl + "?error=" + urlEncode(error));
            return;
        }
        if (code == null || state == null) {
            clearOAuthCookies(response);
            response.sendRedirect(loginUrl + "?error=oauth_failed");
            return;
        }

        String cookieState = readCookie(request, "ld_oauth_state");
        String memoryRedirect = pendingRedirects.remove(state);
        Long memoryLinkUserId = pendingLinkUsers.remove(state);
        String redirectTarget = memoryRedirect != null ? memoryRedirect : readCookie(request, "ld_oauth_redirect");
        String linkUserIdStr = readCookie(request, "ld_oauth_link_user_id");
        clearOAuthCookies(response);

        boolean stateValid = (cookieState != null && cookieState.equals(state)) || memoryRedirect != null;
        if (!stateValid) {
            response.sendRedirect(loginUrl + "?error=oauth_state");
            return;
        }

        Long resolvedLinkUserId = memoryLinkUserId;
        if (resolvedLinkUserId == null && linkUserIdStr != null && !linkUserIdStr.isBlank()) {
            try {
                resolvedLinkUserId = Long.parseLong(linkUserIdStr);
            } catch (NumberFormatException ignored) {
            }
        }

        try {
            GitHubOAuthClient.GitHubIdentity identity = gitHubOAuthClient.fetchIdentity(code);

            // Kiểm tra xem đây có phải luồng liên kết tài khoản cho người dùng đang đăng nhập không
            if (resolvedLinkUserId != null) {
                final Long linkUserId = resolvedLinkUserId;
                java.util.Optional<com.example.livingdocs_backend.domain.model.User> userOpt = userRepositoryPort.findById(linkUserId);
                if (userOpt.isPresent()) {
                    com.example.livingdocs_backend.domain.model.User currentUser = userOpt.get();
                    String userStatus = currentUser.getStatus() != null ? currentUser.getStatus().trim().toUpperCase() : "ACTIVE";
                    if (!"ACTIVE".equals(userStatus)) {
                        response.sendRedirect(loginUrl + redirectQueryForBlockedStatus(userStatus));
                        return;
                    }

                    boolean isAdmin = currentUser.getRoles() != null && currentUser.getRoles().contains(com.example.livingdocs_backend.domain.model.RoleType.ROLE_ADMIN);
                    Long workspaceId = currentUser.getWorkspaceId();
                    if (workspaceId == null) {
                        if (isAdmin) {
                            workspaceId = 1L;
                        } else {
                            response.sendRedirect(gitHubOAuthProperties.getFrontendUrl() + "/cai-dat?error=no_enterprise");
                            return;
                        }
                    }

                    final Long targetWorkspaceId = workspaceId;

                    // 1. Mỗi nhóm chỉ có 1 kết nối GitHub dùng chung
                    java.util.Optional<GitHubConnectionEntity> existingWsConnOpt =
                            gitHubConnectionRepository.findFirstByWorkspaceIdOrderByUpdatedAtDesc(targetWorkspaceId);
                    boolean accountChanged = existingWsConnOpt.isPresent()
                            && isDifferentGithubAccount(existingWsConnOpt.get(), identity);

                    boolean canSwitchGroupGithub = currentUser.getRoles() != null && currentUser.getRoles().stream()
                            .anyMatch(r -> r == com.example.livingdocs_backend.domain.model.RoleType.ROLE_ADMIN
                                    || r == com.example.livingdocs_backend.domain.model.RoleType.ROLE_MANAGER
                                    || r == com.example.livingdocs_backend.domain.model.RoleType.ROLE_TECH_LEAD);

                    if (accountChanged && !canSwitchGroupGithub) {
                        response.sendRedirect(gitHubOAuthProperties.getFrontendUrl() + "/kho-luu-tru?error=group_github_switch_forbidden");
                        return;
                    }

                    if (accountChanged) {
                        repositoryServicePort.unlinkGroupGithubConnection(targetWorkspaceId, linkUserId);
                        existingWsConnOpt = java.util.Optional.empty();
                    }

                    GitHubConnectionEntity conn = existingWsConnOpt.orElseGet(() -> GitHubConnectionEntity.builder()
                            .workspaceId(targetWorkspaceId)
                            .userId(linkUserId)
                            .createdAt(Instant.now())
                            .build());

                    conn.setUserId(linkUserId);
                    conn.setGithubUserId(identity.id());
                    conn.setGithubUsername(identity.login());
                    conn.setAccessTokenEncrypted(identity.accessToken() != null ? identity.accessToken() : "placeholder");
                    conn.setStatus("CONNECTED");
                    conn.setTokenExpiresAt(null);
                    conn.setUpdatedAt(Instant.now());
                    conn = gitHubConnectionRepository.save(conn);
                    recordGitHubLink(linkUserId, conn);

                    // 2. Xóa các kết nối dư thừa khác trong cùng workspaceId nếu có (đảm bảo 1 nhóm = 1 GitHub)
                    cleanupOtherWorkspaceConnections(targetWorkspaceId, conn);

                    // 3. Tự động kéo danh sách Repositories từ tài khoản GitHub vừa liên kết về đúng Workspace
                    autoSyncGitHubRepositories(targetWorkspaceId, conn);
                    int totalMissedCommits = syncAllWorkspaceRepositories(targetWorkspaceId, linkUserId, conn.getConnectionId());

                    // 4. Lưu danh tính GitHub & cập nhật avatar nếu chưa có
                    currentUser.setGithubUserId(identity.id());
                    currentUser.setGithubUsername(identity.login());
                    if (currentUser.getAvatarUrl() == null || currentUser.getAvatarUrl().isBlank()) {
                        currentUser.setAvatarUrl(identity.avatarUrl());
                    }
                    userRepositoryPort.save(currentUser);

                    // 5. Cấp lại token JWT cho chính user hiện tại kèm workspaceId
                    java.util.Set<String> roleStrings = currentUser.getRoles() != null
                            ? currentUser.getRoles().stream().map(Enum::name).collect(java.util.stream.Collectors.toSet())
                            : java.util.Collections.singleton("ROLE_DEVELOPER");

                    String newToken = jwtTokenProvider.generateToken(
                            currentUser.getUserId(), currentUser.getEmail(), roleStrings, currentUser.getWorkspaceId());

                    String target = sanitizeRedirect(redirectTarget);
                    String callbackUrl = gitHubOAuthProperties.getFrontendCallbackUrl()
                            + "?token=" + urlEncode(newToken)
                            + "&githubRenewed=true"
                            + "&missedCommits=" + totalMissedCommits
                            + "&redirect=" + urlEncode(target);
                    response.sendRedirect(callbackUrl);
                    return;
                }
            }

            // Luồng thông thường: Đăng nhập bằng GitHub khi chưa có phiên đăng nhập
            GitHubProfileRequest profile = new GitHubProfileRequest(
                    identity.id(), identity.login(), identity.name(), identity.email(), identity.avatarUrl());
            AuthResponse auth = authServicePort.loginWithGithub(profile);

            // Tài khoản GitHub đăng nhập lần đầu -> ở trạng thái PENDING, không cấp JWT, không tạo github_connections
            if (Boolean.TRUE.equals(auth.getPendingApproval()) || !StringUtils.hasText(auth.getToken())) {
                response.sendRedirect(loginUrl + "?notice=pending_approval");
                return;
            }

            // Tài khoản ACTIVE: chỉ tạo/đồng bộ github_connections nếu user đã thuộc 1 doanh nghiệp (hoặc ADMIN)
            try {
                Long userId = auth.getUser().getUserId();
                boolean isAdmin = auth.getUser().getRoles() != null && auth.getUser().getRoles().stream()
                        .anyMatch(r -> "ADMIN".equalsIgnoreCase(r) || "ROLE_ADMIN".equalsIgnoreCase(r));
                Long workspaceId = auth.getUser().getWorkspaceId();
                if (workspaceId == null && isAdmin) {
                    workspaceId = 1L;
                }
                if (workspaceId != null && gitHubConnectionRepository.findByWorkspaceId(workspaceId).isEmpty()) {
                    GitHubConnectionEntity conn = GitHubConnectionEntity.builder()
                            .workspaceId(workspaceId)
                            .userId(userId)
                            .githubUserId(identity.id())
                            .githubUsername(identity.login())
                            .accessTokenEncrypted(identity.accessToken() != null ? identity.accessToken() : "placeholder")
                            .status("CONNECTED")
                            .createdAt(Instant.now())
                            .updatedAt(Instant.now())
                            .build();
                    conn = gitHubConnectionRepository.save(conn);
                    recordGitHubLink(userId, conn);

                    autoSyncGitHubRepositories(workspaceId, conn);
                }
            } catch (Exception connEx) {
                // Không để lỗi connection chặn đăng nhập
            }

            String target = sanitizeRedirect(redirectTarget);
            String callbackUrl = gitHubOAuthProperties.getFrontendCallbackUrl()
                    + "?token=" + urlEncode(auth.getToken())
                    + "&redirect=" + urlEncode(target);
            response.sendRedirect(callbackUrl);
        } catch (com.example.livingdocs_backend.domain.exception.AuthenticationException authEx) {
            String query = redirectQueryForErrorCode(authEx.getErrorCode());
            response.sendRedirect(loginUrl + query);
        } catch (Exception ex) {
            response.sendRedirect(loginUrl + "?error=oauth_failed");
        }
    }

    private static String redirectQueryForErrorCode(String errorCode) {
        if ("ACCOUNT_PENDING".equals(errorCode)) {
            return "?notice=account_pending";
        }
        if ("ACCOUNT_REJECTED".equals(errorCode)) {
            return "?error=account_rejected";
        }
        if ("ACCOUNT_LOCKED".equals(errorCode)) {
            return "?error=account_locked";
        }
        return "?error=oauth_failed";
    }

    private static String redirectQueryForBlockedStatus(String status) {
        if ("PENDING".equalsIgnoreCase(status)) {
            return "?notice=account_pending";
        }
        if ("REJECTED".equalsIgnoreCase(status)) {
            return "?error=account_rejected";
        }
        return "?error=account_locked";
    }

    private void recordGitHubLink(Long userId, GitHubConnectionEntity conn) {
        if (auditServicePort == null || conn == null) {
            return;
        }
        auditServicePort.recordSecurityAction(
                userId,
                AuditAction.GITHUB_LINKED,
                "GITHUB_CONNECTION",
                conn.getConnectionId() != null ? conn.getConnectionId().toString() : null,
                "Liên kết GitHub @" + conn.getGithubUsername());
    }

    private boolean isDifferentGithubAccount(GitHubConnectionEntity existing, GitHubOAuthClient.GitHubIdentity identity) {
        if (existing == null || identity == null) {
            return false;
        }
        if (existing.getGithubUserId() != null && identity.id() != null) {
            return !existing.getGithubUserId().equals(identity.id());
        }
        if (StringUtils.hasText(existing.getGithubUsername()) && StringUtils.hasText(identity.login())) {
            return !existing.getGithubUsername().trim().equalsIgnoreCase(identity.login().trim());
        }
        return false;
    }

    private void cleanupOtherWorkspaceConnections(Long workspaceId, GitHubConnectionEntity activeConn) {
        if (workspaceId == null || activeConn == null || activeConn.getConnectionId() == null) {
            return;
        }
        try {
            Long activeId = activeConn.getConnectionId();
            List<GitHubConnectionEntity> stale = gitHubConnectionRepository.findByWorkspaceId(workspaceId).stream()
                    .filter(c -> !activeId.equals(c.getConnectionId()))
                    .toList();
            if (!stale.isEmpty()) {
                for (RepositoryEntity repo : repositoryRepository.findByWorkspaceId(workspaceId)) {
                    if (repo.getConnectionId() != null && !activeId.equals(repo.getConnectionId())) {
                        repo.setIsActive(false);
                        repo.setConnectionId(null);
                        repositoryRepository.save(repo);
                    }
                }
                repositoryRepository.flush();
                gitHubConnectionRepository.deleteAll(stale);
            }
        } catch (Exception ignored) {
        }
    }

    private void autoSyncGitHubRepositories(Long workspaceId, GitHubConnectionEntity conn) {
        if (conn == null || conn.getConnectionId() == null) {
            return;
        }
        try {
            List<GitHubOAuthClient.GitHubRepoItem> ghRepos =
                    gitHubOAuthClient.fetchUserRepositories(conn.getAccessTokenEncrypted(), conn.getGithubUsername());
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
                    existing.setIsActive(true);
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
                            .cloneUrl(StringUtils.hasText(item.cloneUrl()) ? item.cloneUrl().trim() : "https://github.com/" + fullName + ".git")
                            .isActive(true)
                            .autoDocEnabled(true)
                            .createdAt(Instant.now())
                            .updatedAt(Instant.now())
                            .build();
                    repositoryRepository.save(entity);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void addCookie(HttpServletResponse response, String name, String value, int maxAgeSeconds) {
        Cookie cookie = new Cookie(name, value);
        cookie.setHttpOnly(true);
        cookie.setPath("/");
        cookie.setMaxAge(maxAgeSeconds);
        response.addCookie(cookie);
    }

    private static void clearOAuthCookies(HttpServletResponse response) {
        addCookie(response, "ld_oauth_state", "", 0);
        addCookie(response, "ld_oauth_redirect", "", 0);
        addCookie(response, "ld_oauth_link_user_id", "", 0);
    }

    private static String readCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    /** Chỉ cho phép điều hướng nội bộ (tránh open-redirect). Mặc định về /dashboard. */
    private static String sanitizeRedirect(String redirect) {
        if (redirect == null || redirect.isBlank()) {
            return "/dashboard";
        }
        String trimmed = redirect.trim();
        if (!trimmed.startsWith("/") || trimmed.startsWith("//")) {
            return "/dashboard";
        }
        return trimmed;
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private int syncAllWorkspaceRepositories(Long workspaceId, Long userId, Long activeConnectionId) {
        int totalMissed = 0;
        try {
            List<RepositoryEntity> repos = repositoryRepository.findByWorkspaceId(workspaceId).stream()
                    .filter(r -> Boolean.TRUE.equals(r.getIsActive()))
                    .filter(r -> activeConnectionId == null || activeConnectionId.equals(r.getConnectionId()))
                    .toList();
            for (RepositoryEntity repo : repos) {
                try {
                    var res = repositoryServicePort.syncRepository(repo.getRepositoryId(), null, userId);
                    if (res != null && res.missedCommitsCount() > 0) {
                        totalMissed += res.missedCommitsCount();
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return totalMissed;
    }
}
