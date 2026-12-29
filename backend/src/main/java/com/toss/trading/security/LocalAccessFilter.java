package com.toss.trading.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/**
 * 로그인 기능이 없는 API이므로 이 PC의 대시보드에서 온 요청만 통과시킵니다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LocalAccessFilter extends OncePerRequestFilter {

    static final int MAX_BODY_BYTES = 64 * 1024;
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");
    private static final List<String> PROXY_HEADERS =
            List.of("Forwarded", "X-Forwarded-For", "X-Forwarded-Host", "X-Real-IP", "CF-Connecting-IP");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // DNS 리바인딩: 공격자 도메인이 127.0.0.1을 가리켜도 Host 헤더에는 그 도메인이 남습니다.
        if (!isLocalAuthority(request.getHeader("Host"), request.getLocalPort())) {
            reject(response, 403, "Host not allowed");
            return;
        }
        // 터널이나 프록시를 거친 외부 요청
        if (PROXY_HEADERS.stream().anyMatch(h -> request.getHeader(h) != null)) {
            reject(response, 403, "Proxied requests are not allowed");
            return;
        }
        // 다른 사이트의 페이지가 보낸 요청 (img 태그처럼 Origin이 없는 GET 포함)
        String origin = request.getHeader("Origin");
        if ("cross-site".equalsIgnoreCase(request.getHeader("Sec-Fetch-Site"))
                || origin != null && !isAllowedOrigin(origin, request.getLocalPort())) {
            reject(response, 403, "Cross-site requests are not allowed");
            return;
        }
        // 길이를 알 수 없는 본문은 크기 제한을 적용할 수 없으므로 받지 않습니다.
        if (request.getHeader("Transfer-Encoding") != null) {
            reject(response, 411, "Content-Length required");
            return;
        }
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            reject(response, 413, "Request body too large");
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean isLocalAuthority(String authority, int port) {
        String suffix = ":" + port;
        return authority != null && authority.endsWith(suffix)
                && LOCAL_HOSTS.contains(authority.substring(0, authority.length() - suffix.length()).toLowerCase());
    }

    private static boolean isAllowedOrigin(String origin, int port) {
        return origin.equals("http://localhost:5173")
                || origin.startsWith("http://") && isLocalAuthority(origin.substring("http://".length()), port);
    }

    private static void reject(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("text/plain;charset=UTF-8");
        response.setHeader("Connection", "close");
        response.getWriter().write(message);
    }
}
