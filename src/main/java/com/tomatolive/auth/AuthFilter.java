package com.tomatolive.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.ErrorBody;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;

/** JWT check plus a fixed-window rate limit. */
@Component
public class AuthFilter extends OncePerRequestFilter {
    private final JwtService jwt;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final int limit;

    public AuthFilter(JwtService jwt, StringRedisTemplate redis, ObjectMapper json,
                      @Value("${app.rate-limit-per-10s}") int limit) {
        this.jwt = jwt;
        this.redis = redis;
        this.json = json;
        this.limit = limit;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String path = req.getServletPath();
        boolean open = !path.startsWith("/api/") || path.equals("/api/payments/webhook")
                || path.startsWith("/api/eval/actors") || path.startsWith("/api/auth/");
        if (path.startsWith("/api/auth/") && !allow("ip:" + req.getRemoteAddr(), res)) return;
        if (!open) {
            String header = req.getHeader("Authorization");
            String token = header != null && header.startsWith("Bearer ") ? header.substring(7) : null;
            // browsers' EventSource cannot set headers, so the tracking stream also takes ?token=
            if (token == null && path.endsWith("/track")) token = req.getParameter("token");
            Principal principal;
            try {
                principal = jwt.verify(token);
            } catch (RuntimeException e) {
                write(res, 401, "UNAUTHORIZED", "A valid bearer token is required");
                return;
            }
            if (!allow("user:" + principal.id(), res)) return;
            req.setAttribute("principal", principal);
        }
        chain.doFilter(req, res);
    }

    private boolean allow(String who, HttpServletResponse res) throws IOException {
        String key = "rate:" + who + ":" + System.currentTimeMillis() / 10_000;
        Long n = redis.opsForValue().increment(key);
        if (n != null && n == 1) redis.expire(key, Duration.ofSeconds(20));
        if (n == null || n <= limit) return true;
        write(res, 429, "RATE_LIMITED", "Too many requests, slow down");
        return false;
    }

    private void write(HttpServletResponse res, int status, String code, String message) throws IOException {
        res.setStatus(status);
        res.setContentType("application/json");
        json.writeValue(res.getOutputStream(), ErrorBody.of(code, message));
    }
}
