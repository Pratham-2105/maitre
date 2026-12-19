package io.github.pratham2105.maitre.config;

import io.github.pratham2105.maitre.auth.AdminTokenFilter;
import io.github.pratham2105.maitre.auth.ApiKeyAuthFilter;
import io.github.pratham2105.maitre.auth.ApiKeyService;
import io.github.pratham2105.maitre.ratelimit.RateLimitFilter;
import io.github.pratham2105.maitre.ratelimit.RateLimiter;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, ApiKeyService apiKeyService, RateLimiter rateLimiter,
                                            @Value("${MAITRE_ADMIN_TOKEN}") String adminToken) throws Exception {
        // Created here, not as @Components: Boot would also register filter beans globally and run them twice.
        ApiKeyAuthFilter apiKeyFilter = new ApiKeyAuthFilter(apiKeyService);
        AdminTokenFilter adminFilter = new AdminTokenFilter(adminToken);

        http
                .csrf(csrf -> csrf.disable())
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // The original request was already checked; a stream's completion pass and error pages carry no key.
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health", "/actuator/prometheus").permitAll()
                        .requestMatchers("/v1/**").hasRole("CLIENT")
                        .requestMatchers("/admin/**").hasRole("ADMIN")
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, e) ->
                                writeError(response, 401, "Unauthorized", "Missing or invalid API key"))
                        .accessDeniedHandler((request, response, e) ->
                                writeError(response, 403, "Forbidden", "This credential cannot access this endpoint")))
                .addFilterBefore(adminFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(apiKeyFilter, UsernamePasswordAuthenticationFilter.class)
                // After authorization, so 401s and 403s never cost a rate-limit token.
                .addFilterAfter(new RateLimitFilter(rateLimiter), AuthorizationFilter.class);
        return http.build();
    }

    public static void writeError(HttpServletResponse response, int status, String error, String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"timestamp\":\"" + Instant.now() + "\",\"status\":" + status
                + ",\"error\":\"" + error + "\",\"message\":\"" + message + "\"}");
    }
}