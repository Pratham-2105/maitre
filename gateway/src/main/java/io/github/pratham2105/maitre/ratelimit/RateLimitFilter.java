package io.github.pratham2105.maitre.ratelimit;

import io.github.pratham2105.maitre.auth.ApiKeyPrincipal;
import io.github.pratham2105.maitre.config.SecurityConfig;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Charges one token per request to the calling API key. Runs after authorization, so only allowed
 * requests are charged. OncePerRequestFilter skips the async dispatch, so a stream is charged once.
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private final RateLimiter rateLimiter;

    public RateLimitFilter(RateLimiter rateLimiter) {
        this.rateLimiter = rateLimiter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof ApiKeyPrincipal principal) {
            RateLimiter.Decision decision = rateLimiter.tryAcquire(principal.id());
            if (!decision.allowed()) {
                response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));
                SecurityConfig.writeError(response, 429, "Too Many Requests",
                        "Rate limit exceeded; retry after " + decision.retryAfterSeconds() + " s");
                return;
            }
        }
        chain.doFilter(request, response);
    }
}