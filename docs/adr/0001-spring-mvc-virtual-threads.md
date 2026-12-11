# ADR 0001: Spring MVC with virtual threads, not WebFlux

- Status: accepted
- Date: 2026-11-27

## Context
The gateway is I/O-bound. Each request holds an upstream connection to llama.cpp for seconds to minutes while tokens stream back. It must hold many such long-lived connections cheaply, and it also uses blocking libraries: JDBC/JPA, Flyway, Redis.

## Options
1. **Spring MVC on platform threads.** Simple blocking code, but every in-flight stream pins an OS thread (default pool ~200, ~1 MB stack each), so the thread count caps concurrency.
2. **Spring WebFlux (Reactor).** Non-blocking and scales well, but it needs a reactive style throughout, R2DBC instead of JPA, and harder debugging (fragmented stack traces). Too steep to learn alongside the rest of this project's two-month scope.
3. **Spring MVC on virtual threads (Java 21+).** Same blocking code as option 1. The JVM parks a virtual thread during blocking I/O and frees its carrier thread, so idle streams cost kilobytes, not an OS thread.

## Decision
Option 3: `spring.threads.virtual.enabled=true` on Java 25.

## Consequences
- Straight-line code with readable stack traces; JPA, JDBC, RestClient and SseEmitter all work unchanged.
- Java 24+ no longer pins virtual threads inside `synchronized` (JEP 491), which removes the main historical pitfall.
- Virtual threads remove the thread limit, not other limits. The Hikari pool (max 10) still bounds DB concurrency, and llama.cpp's slots (4) bound GPU concurrency, which is what the M6 queue manages.
- Revisit if the gateway ever needs tens of thousands of concurrent streams, or depends on a reactive-only library.