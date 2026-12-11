package com.example.livingdocs_backend.infrastructure.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Lớp bảo vệ vòng ngoài (Perimeter Shield) chống DoS/DDoS và SQL Injection:
 * 1. Giới hạn tần suất theo IP (Sliding Window) + tự động khóa tạm thời 5 phút nếu flood quá ngưỡng.
 * 2. Chặn payload quá lớn (> 10MB) trước khi parse JSON.
 * 3. Kiểm tra tham số URL/QueryString phát hiện các mẫu tấn công SQL Injection phổ biến.
 */
@Slf4j
@Component
public class DdosAndSqliProtectionFilter extends OncePerRequestFilter {

    private static final long WINDOW_MS = 60_000L;
    private static final long BAN_DURATION_MS = 5 * 60_000L;
    private static final int MAX_TRACKED_IPS = 10_000;
    private static final long MAX_CONTENT_LENGTH_BYTES = 10L * 1024 * 1024;

    private static final int AUTH_LIMIT_PER_MIN = 20;
    private static final int AI_LIMIT_PER_MIN = 45;
    private static final int GENERAL_LIMIT_PER_MIN = 150;

    private static final Pattern SQLI_PATTERN = Pattern.compile(
            "(?i)(\\bunion\\s+(all\\s+)?select\\b"
                    + "|\\bselect\\b.{0,40}\\bfrom\\b.{0,40}\\binformation_schema\\b"
                    + "|\\b(pg_sleep|sleep|benchmark)\\s*\\("
                    + "|\\bwaitfor\\s+delay\\b"
                    + "|\\bxp_cmdshell\\b"
                    + "|;\\s*(drop|truncate|alter|delete|insert|update)\\s+(table|database|from|into)\\b"
                    + "|(['\"])\\s*(or|and)\\s*\\1?\\d+\\1?\\s*=\\s*\\1?\\d+)"
    );

    private static final class IpBucket {
        long windowStartMs;
        int count;
        long bannedUntilMs;

        IpBucket(long now) {
            this.windowStartMs = now;
            this.count = 0;
            this.bannedUntilMs = 0;
        }
    }

    private final ConcurrentHashMap<String, IpBucket> ipBuckets = new ConcurrentHashMap<>();

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {

        if (HttpMethod.OPTIONS.matches(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        String path = request.getRequestURI() != null ? request.getRequestURI() : "";
        if ("/api/health".equals(path) || "/error".equals(path)
                || path.startsWith("/swagger-ui") || path.startsWith("/v3/api-docs")) {
            filterChain.doFilter(request, response);
            return;
        }

        // 1. Chặn request có Content-Length quá lớn (chống memory exhaustion)
        long contentLength = request.getContentLengthLong();
        if (contentLength > MAX_CONTENT_LENGTH_BYTES) {
            writeJsonError(response, 413, "PAYLOAD_TOO_LARGE",
                    "Kích thước dữ liệu gửi lên vượt quá giới hạn cho phép (10MB).");
            return;
        }

        // 2. Kiểm tra SQL Injection trên URL & Query String
        String rawQuery = request.getQueryString();
        if (containsSqli(path) || (rawQuery != null && containsSqli(safeDecode(rawQuery)))) {
            String clientIp = extractClientIp(request);
            log.warn("[SecurityShield] Chặn nghi vấn SQL Injection từ IP={} path={}", clientIp, path);
            writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "SQLI_BLOCKED",
                    "Yêu cầu bị từ chối do phát hiện dấu hiệu tấn công SQL Injection.");
            return;
        }

        // 3. Kiểm tra Rate Limit / DoS / DDoS theo IP
        String clientIp = extractClientIp(request);
        int limit = resolveLimitForPath(path);
        long now = System.currentTimeMillis();

        if (ipBuckets.size() > MAX_TRACKED_IPS) {
            ipBuckets.entrySet().removeIf(e ->
                    now - e.getValue().windowStartMs > WINDOW_MS && e.getValue().bannedUntilMs < now);
        }

        String bucketKey = clientIp + ":" + tierKey(path);
        IpBucket bucket = ipBuckets.compute(bucketKey, (k, existing) -> {
            if (existing == null) {
                IpBucket created = new IpBucket(now);
                created.count = 1;
                return created;
            }
            if (existing.bannedUntilMs > now) {
                return existing;
            }
            if (now - existing.windowStartMs >= WINDOW_MS) {
                existing.windowStartMs = now;
                existing.count = 1;
                existing.bannedUntilMs = 0;
            } else {
                existing.count += 1;
                if (existing.count > limit * 2) {
                    existing.bannedUntilMs = now + BAN_DURATION_MS;
                }
            }
            return existing;
        });

        if (bucket.bannedUntilMs > now) {
            long retrySec = Math.max(1L, (bucket.bannedUntilMs - now) / 1000L);
            response.setHeader("Retry-After", String.valueOf(retrySec));
            log.warn("[SecurityShield] IP={} tạm khóa {}s do nghi vấn DoS/DDoS tại {}", clientIp, retrySec, path);
            writeJsonError(response, 429, "DDOS_TEMP_BLOCKED",
                    "Hệ thống phát hiện lưu lượng bất thường từ địa chỉ IP của bạn. Vui lòng thử lại sau ít phút.");
            return;
        }

        if (bucket.count > limit) {
            long retrySec = Math.max(1L, (WINDOW_MS - (now - bucket.windowStartMs)) / 1000L);
            response.setHeader("Retry-After", String.valueOf(retrySec));
            writeJsonError(response, 429, "RATE_LIMIT_EXCEEDED",
                    "Bạn gửi yêu cầu quá nhanh. Vui lòng chờ vài giây rồi thử lại.");
            return;
        }

        filterChain.doFilter(request, response);
    }

    private int resolveLimitForPath(String path) {
        if (path.startsWith("/api/auth/") || path.startsWith("/api/admin/users/forgot-password")) {
            return AUTH_LIMIT_PER_MIN;
        }
        if (path.startsWith("/api/v1/ai/") || path.startsWith("/api/ci/")) {
            return AI_LIMIT_PER_MIN;
        }
        return GENERAL_LIMIT_PER_MIN;
    }

    private String tierKey(String path) {
        if (path.startsWith("/api/auth/") || path.startsWith("/api/admin/users/forgot-password")) {
            return "auth";
        }
        if (path.startsWith("/api/v1/ai/") || path.startsWith("/api/ci/")) {
            return "ai";
        }
        return "gen";
    }

    private boolean containsSqli(String value) {
        return value != null && !value.isBlank() && SQLI_PATTERN.matcher(value).find();
    }

    private String safeDecode(String raw) {
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return raw;
        }
    }

    private String extractClientIp(HttpServletRequest request) {
        for (String header : new String[]{"CF-Connecting-IP", "True-Client-IP", "X-Forwarded-For", "X-Real-IP"}) {
            String val = request.getHeader(header);
            if (val != null && !val.isBlank() && !"unknown".equalsIgnoreCase(val.trim())) {
                return val.split(",")[0].trim();
            }
        }
        String remote = request.getRemoteAddr();
        return (remote != null && !remote.isBlank()) ? remote : "unknown";
    }

    private void writeJsonError(HttpServletResponse response, int status, String errorCode, String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(String.format(
                "{\"status\":%d,\"errorCode\":\"%s\",\"message\":\"%s\"}",
                status, errorCode, message.replace("\"", "\\\"")
        ));
    }
}
