package com.example.livingdocs_backend.application.service;

import com.example.livingdocs_backend.application.dto.NotificationDto;
import com.example.livingdocs_backend.application.dto.NotificationListResponse;
import com.example.livingdocs_backend.domain.exception.AuthenticationException;
import com.example.livingdocs_backend.infrastructure.security.TenantAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class NotificationService {

    private final JdbcTemplate jdbcTemplate;

    private static final RowMapper<NotificationDto> NOTIFICATION_ROW_MAPPER = (rs, rowNum) -> new NotificationDto(
            rs.getLong("notification_id"),
            rs.getLong("user_id"),
            rs.getObject("workspace_id") != null ? rs.getLong("workspace_id") : null,
            rs.getString("type"),
            rs.getString("title"),
            rs.getString("message"),
            rs.getString("reference_type"),
            rs.getObject("reference_id") != null ? rs.getLong("reference_id") : null,
            rs.getBoolean("is_read"),
            formatTimestamp(rs.getTimestamp("created_at"))
    );

    public NotificationDto createNotification(Long userId,
                                              Long workspaceId,
                                              String type,
                                              String title,
                                              String message,
                                              String referenceType,
                                              Long referenceId) {
        if (userId == null) {
            throw new IllegalArgumentException("userId không được để trống khi tạo thông báo");
        }
        String sql = """
            INSERT INTO notifications (user_id, workspace_id, type, title, message, reference_type, reference_id, is_read)
            VALUES (?, ?, ?, ?, ?, ?, ?, false)
            RETURNING notification_id, user_id, workspace_id, type, title, message, reference_type, reference_id, is_read, created_at
        """;
        List<NotificationDto> rows = jdbcTemplate.query(
                sql,
                NOTIFICATION_ROW_MAPPER,
                userId,
                workspaceId,
                type,
                title,
                message,
                referenceType,
                referenceId
        );
        if (rows.isEmpty()) {
            throw new IllegalStateException("Không thể tạo thông báo mới");
        }
        return rows.get(0);
    }

    public NotificationListResponse getNotificationsForUser(Long userId, boolean unreadOnly, int limit) {
        if (userId == null) {
            throw AuthenticationException.unauthorized("Vui lòng đăng nhập để xem thông báo.");
        }
        int safeLimit = Math.max(1, Math.min(limit, 100));
        String sql = unreadOnly
                ? """
                    SELECT notification_id, user_id, workspace_id, type, title, message, reference_type, reference_id, is_read, created_at
                    FROM notifications
                    WHERE user_id = ? AND is_read = false
                    ORDER BY created_at DESC, notification_id DESC
                    LIMIT ?
                """
                : """
                    SELECT notification_id, user_id, workspace_id, type, title, message, reference_type, reference_id, is_read, created_at
                    FROM notifications
                    WHERE user_id = ?
                    ORDER BY created_at DESC, notification_id DESC
                    LIMIT ?
                """;
        List<NotificationDto> items = jdbcTemplate.query(sql, NOTIFICATION_ROW_MAPPER, userId, safeLimit);
        long unreadCount = countUnreadForUser(userId);
        return new NotificationListResponse(unreadCount, items);
    }

    public long countUnreadForUser(Long userId) {
        if (userId == null) {
            return 0L;
        }
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE user_id = ? AND is_read = false",
                Long.class,
                userId
        );
        return count != null ? count : 0L;
    }

    public long markAsRead(Long notificationId, Long userId) {
        if (userId == null) {
            throw AuthenticationException.unauthorized("Vui lòng đăng nhập để thao tác thông báo.");
        }
        List<Long> owners = jdbcTemplate.query(
                "SELECT user_id FROM notifications WHERE notification_id = ?",
                (rs, rowNum) -> rs.getLong("user_id"),
                notificationId
        );
        if (owners.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy thông báo #" + notificationId);
        }
        Long ownerUserId = owners.get(0);
        if (!Objects.equals(ownerUserId, userId)) {
            throw AuthenticationException.forbidden(
                    TenantAccessService.ERR_TENANT_DENIED,
                    "Bạn không có quyền đánh dấu đã đọc thông báo của người dùng khác."
            );
        }
        jdbcTemplate.update(
                "UPDATE notifications SET is_read = true WHERE notification_id = ? AND user_id = ?",
                notificationId,
                userId
        );
        return countUnreadForUser(userId);
    }

    public long markAllAsRead(Long userId) {
        if (userId == null) {
            throw AuthenticationException.unauthorized("Vui lòng đăng nhập để thao tác thông báo.");
        }
        jdbcTemplate.update(
                "UPDATE notifications SET is_read = true WHERE user_id = ? AND is_read = false",
                userId
        );
        return countUnreadForUser(userId);
    }

    private static String formatTimestamp(Timestamp ts) {
        return ts != null ? ts.toInstant().toString() : Instant.now().toString();
    }
}
