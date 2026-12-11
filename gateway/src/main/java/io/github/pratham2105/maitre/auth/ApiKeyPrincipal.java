package io.github.pratham2105.maitre.auth;

/** Who is calling. Stored on the request after a valid key; later read by rate limiting and logging. */
public record ApiKeyPrincipal(Long id, String name, String prefix) {
}