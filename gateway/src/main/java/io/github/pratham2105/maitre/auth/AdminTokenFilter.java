package io.github.pratham2105.maitre.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Grants ROLE_ADMIN to requests bearing the operator token from MAITRE_ADMIN_TOKEN. Never rejects by itself. */
public class AdminTokenFilter extends OncePerRequestFilter {

    private static final String BEARER = "Bearer ";
    private static final int MIN_TOKEN_LENGTH = 32;

    private final byte[] adminToken;

    public AdminTokenFilter(String adminToken) {
        if (adminToken == null || adminToken.length() < MIN_TOKEN_LENGTH) {
            throw new IllegalStateException("MAITRE_ADMIN_TOKEN must be at least " + MIN_TOKEN_LENGTH + " characters");
        }
        this.adminToken = adminToken.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.startsWith(BEARER)) {
            byte[] presented = header.substring(BEARER.length()).trim().getBytes(StandardCharsets.UTF_8);
            // Constant-time: equals() stops at the first wrong byte, and that timing difference leaks the token.
            if (MessageDigest.isEqual(presented, adminToken)) {
                SecurityContextHolder.getContext().setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated("admin", null,
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
            }
        }
        chain.doFilter(request, response);
    }
}