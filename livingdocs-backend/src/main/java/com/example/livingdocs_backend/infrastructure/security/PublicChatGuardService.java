package com.example.livingdocs_backend.infrastructure.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Guards unauthenticated landing-page AI chat against token abuse:
 * - Max 3 questions per 24h window across all client IP signals + HttpOnly visitor cookie.
 * - Blocks Cloudflare WARP (1.1.1.1) and explicit HTTP proxies.
 */
@Service
public class PublicChatGuardService {

    public static final int MAX_ANON_QUESTIONS = 3;
    private static final long WINDOW_MS = 24L * 60 * 60 * 1000;
    private static final String GUEST_COOKIE = "lvd_guest_chat_id";

    private static final class UsageBucket {
        int count;
        long windowStartMs;

        UsageBucket(long now) {
            this.count = 0;
            this.windowStartMs = now;
        }
    }

    public record GuardResult(boolean allowed, int remaining, String blockMessage) {
    }

    private final ConcurrentHashMap<String, UsageBucket> buckets = new ConcurrentHashMap<>();

    public GuardResult checkAndConsume(HttpServletRequest request, HttpServletResponse response) {
        if (request == null) {
            return new GuardResult(true, MAX_ANON_QUESTIONS - 1, null);
        }

        if (isExplicitProxyOrWarp(request)) {
            return new GuardResult(
                    false,
                    0,
                    "Phát hiện kết nối qua Proxy hoặc VPN (1.1.1.1). Vui lòng tắt Proxy/VPN hoặc đăng nhập để tiếp tục sử dụng ZaZa AI."
            );
        }

        long now = System.currentTimeMillis();
        Set<String> keys = collectTrackingKeys(request, response);
        if (keys.isEmpty()) {
            keys.add("ip:unknown");
        }

        // Periodic lightweight cleanup when map grows
        if (buckets.size() > 5000) {
            buckets.entrySet().removeIf(e -> now - e.getValue().windowStartMs > WINDOW_MS);
        }

        int highestCount = 0;
        for (String key : keys) {
            UsageBucket bucket = buckets.compute(key, (k, existing) -> {
                if (existing == null || now - existing.windowStartMs > WINDOW_MS) {
                    return new UsageBucket(now);
                }
                return existing;
            });
            synchronized (bucket) {
                if (bucket.count > highestCount) {
                    highestCount = bucket.count;
                }
            }
        }

        if (highestCount >= MAX_ANON_QUESTIONS) {
            return new GuardResult(
                    false,
                    0,
                    "Bạn đã sử dụng hết " + MAX_ANON_QUESTIONS + " lượt hỏi miễn phí. Vui lòng đăng nhập để tiếp tục sử dụng ZaZa AI."
            );
        }

        int newCount = highestCount + 1;
        for (String key : keys) {
            UsageBucket bucket = buckets.computeIfAbsent(key, k -> new UsageBucket(now));
            synchronized (bucket) {
                if (now - bucket.windowStartMs > WINDOW_MS) {
                    bucket.windowStartMs = now;
                    bucket.count = 0;
                }
                bucket.count = Math.max(bucket.count + 1, newCount);
            }
        }

        return new GuardResult(true, Math.max(0, MAX_ANON_QUESTIONS - newCount), null);
    }

    private Set<String> collectTrackingKeys(HttpServletRequest request, HttpServletResponse response) {
        Set<String> keys = new LinkedHashSet<>();

        addIpHeader(keys, request.getHeader("CF-Connecting-IP"));
        addIpHeader(keys, request.getHeader("True-Client-IP"));
        addIpHeader(keys, request.getHeader("X-Vercel-Forwarded-For"));
        addIpHeader(keys, request.getHeader("X-Real-IP"));

        String xff = request.getHeader("X-Forwarded-For");
        if (StringUtils.hasText(xff)) {
            String[] parts = xff.split(",");
            if (parts.length > 0) {
                addIpHeader(keys, parts[0]);
            }
            if (parts.length > 1) {
                addIpHeader(keys, parts[parts.length - 1]);
            }
        }

        String remoteAddr = request.getRemoteAddr();
        if (isPublicIp(remoteAddr)) {
            keys.add("ip:" + remoteAddr.trim());
        } else if (keys.isEmpty() && StringUtils.hasText(remoteAddr)) {
            keys.add("ip:" + remoteAddr.trim());
        }

        // HttpOnly cookie survives IP switches (1.1.1.1 / VPN / mobile network) in the same browser
        String guestId = extractCookie(request, GUEST_COOKIE);
        if (!StringUtils.hasText(guestId)) {
            guestId = UUID.randomUUID().toString();
            if (response != null) {
                Cookie cookie = new Cookie(GUEST_COOKIE, guestId);
                cookie.setHttpOnly(true);
                cookie.setPath("/");
                cookie.setMaxAge((int) (WINDOW_MS / 1000));
                cookie.setAttribute("SameSite", "Lax");
                response.addCookie(cookie);
            }
        }
        keys.add("guest:" + guestId);
        return keys;
    }

    private boolean isExplicitProxyOrWarp(HttpServletRequest request) {
        if (StringUtils.hasText(request.getHeader("Via"))
                || StringUtils.hasText(request.getHeader("Proxy-Connection"))
                || StringUtils.hasText(request.getHeader("X-Proxy-Id"))) {
            return true;
        }
        List<String> candidates = new ArrayList<>();
        String cfIp = request.getHeader("CF-Connecting-IP");
        if (StringUtils.hasText(cfIp)) candidates.add(cfIp.trim());
        String xReal = request.getHeader("X-Real-IP");
        if (StringUtils.hasText(xReal)) candidates.add(xReal.trim());
        String xff = request.getHeader("X-Forwarded-For");
        if (StringUtils.hasText(xff)) {
            candidates.add(xff.split(",")[0].trim());
        }
        for (String ip : candidates) {
            if (isCloudflareWarpIp(ip)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Cloudflare WARP (1.1.1.1) consumer egress ranges (104.28.0.0/16, 172.71.0.0/16, 8.21.0.0/16).
     */
    private boolean isCloudflareWarpIp(String ip) {
        if (!StringUtils.hasText(ip)) return false;
        return ip.startsWith("104.28.") || ip.startsWith("8.21.");
    }

    private void addIpHeader(Set<String> keys, String raw) {
        if (!StringUtils.hasText(raw)) return;
        String ip = raw.trim();
        if (isPublicIp(ip)) {
            keys.add("ip:" + ip);
        }
    }

    private boolean isPublicIp(String ip) {
        if (!StringUtils.hasText(ip)) return false;
        String s = ip.trim();
        return !s.equals("127.0.0.1")
                && !s.equals("::1")
                && !s.equals("0:0:0:0:0:0:0:1")
                && !s.startsWith("10.")
                && !s.startsWith("192.168.")
                && !s.matches("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*");
    }

    private String extractCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        for (Cookie c : cookies) {
            if (name.equals(c.getName()) && StringUtils.hasText(c.getValue())) {
                return c.getValue().trim();
            }
        }
        return null;
    }
}
