package com.bluephizz.admin.security;

import com.bluephizz.common.ApiKeyHasher;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class AdminAuthFilter extends OncePerRequestFilter {

    public static final String HEADER_ADMIN_KEY = "X-Admin-Key";

    private final String expectedAdminKey;

    public AdminAuthFilter(@Value("${admin.api-key:}") String expectedAdminKey) {
        if (expectedAdminKey == null || expectedAdminKey.isBlank()) {
            throw new IllegalStateException("ADMIN_API_KEY (admin.api-key) must be set and non-blank");
        }
        this.expectedAdminKey = expectedAdminKey;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/admin/");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String provided = request.getHeader(HEADER_ADMIN_KEY);
        if (provided == null || !ApiKeyHasher.constantTimeEquals(expectedAdminKey, provided)) {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            response.getWriter().write(
                    "{\"type\":\"about:blank\",\"title\":\"Unauthorized\",\"status\":401,\"detail\":\"Invalid or missing X-Admin-Key\"}");
            return;
        }
        filterChain.doFilter(request, response);
    }
}
