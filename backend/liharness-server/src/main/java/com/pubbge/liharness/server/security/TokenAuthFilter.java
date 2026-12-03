package com.pubbge.liharness.server.security;

import com.pubbge.liharness.server.ServerProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 要求 {@code /api/**} 请求携带 {@code Authorization: Bearer <令牌>}。
 *
 * <p>后端只监听回环地址，但同机的其他程序和网页仍可能访问到它，令牌用来确认请求来自桌面外壳。
 * 比较采用常量时间，避免通过响应耗时猜出令牌。没有配置令牌时拒绝全部请求。
 */
@Component
class TokenAuthFilter extends OncePerRequestFilter {

    private static final String PREFIX = "Bearer ";

    private final byte[] expected;

    TokenAuthFilter(ServerProperties properties) {
        this.expected = properties.token() == null ? new byte[0] : properties.token().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        byte[] given = header != null && header.startsWith(PREFIX)
            ? header.substring(PREFIX.length()).getBytes(StandardCharsets.UTF_8) : new byte[0];
        if (expected.length == 0 || !MessageDigest.isEqual(expected, given)) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"message\":\"缺少或错误的访问令牌\"}");
            return;
        }
        chain.doFilter(request, response);
    }
}
