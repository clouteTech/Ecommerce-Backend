package com.shop.common.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/** Authenticates service-to-service calls on /api/internal/** with the shared X-Internal-Key (never routed by the Gateway). */
public class InternalKeyFilter extends OncePerRequestFilter {
    private final byte[] key;

    public InternalKeyFilter(String key) {
        if (key == null || key.length() < 16) throw new IllegalStateException("INTERNAL_API_KEY must be at least 16 characters");
        this.key = key.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        if (req.getRequestURI().startsWith("/api/internal/")) {
            String given = req.getHeader("X-Internal-Key");
            if (given != null && MessageDigest.isEqual(key, given.getBytes(StandardCharsets.UTF_8))) {
                SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken("internal", null, List.of(new SimpleGrantedAuthority("ROLE_INTERNAL"))));
            }
        }
        chain.doFilter(req, res);
    }
}