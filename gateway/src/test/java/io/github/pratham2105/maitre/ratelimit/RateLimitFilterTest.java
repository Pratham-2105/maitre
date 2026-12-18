package io.github.pratham2105.maitre.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.pratham2105.maitre.auth.ApiKeyPrincipal;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class RateLimitFilterTest {

    private final RateLimiter rateLimiter = mock(RateLimiter.class);
    private final RateLimitFilter filter = new RateLimitFilter(rateLimiter);
    private final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/chat/completions");
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final MockFilterChain chain = new MockFilterChain();

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void overTheLimitGets429WithRetryAfterAndNeverReachesTheController() throws Exception {
        authenticateAs(new ApiKeyPrincipal(7L, "laptop", "mt_abcdefgh"));
        when(rateLimiter.tryAcquire(7L)).thenReturn(new RateLimiter.Decision(false, 2500));

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("3");
        assertThat(response.getContentAsString()).contains("\"status\":429");
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void underTheLimitPassesThrough() throws Exception {
        authenticateAs(new ApiKeyPrincipal(7L, "laptop", "mt_abcdefgh"));
        when(rateLimiter.tryAcquire(7L)).thenReturn(new RateLimiter.Decision(true, 0));

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void adminTokenIsNeverCharged() throws Exception {
        authenticateAs("admin");

        filter.doFilter(request, response, chain);

        verifyNoInteractions(rateLimiter);
        assertThat(chain.getRequest()).isNotNull();
    }

    private static void authenticateAs(Object principal) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
    }
}