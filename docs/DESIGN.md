# Maitre: Design

Status: describes the system as of **M8** (v0.1 code complete; benchmark next). Individual
decisions are recorded in `adr/`.

## 1. Problem

A single self-hosted GPU running llama.cpp has a fixed number of parallel slots (here: 4).
When more requests arrive than there are slots, llama.cpp serves them in arrival order. A
one-line question stuck behind three 2,000-token essays waits for all of them, so short
requests get long tail latency even though they need very little GPU time.

Maitre is an OpenAI-compatible gateway in front of llama.cpp. It **owns the queue**: it admits
at most N requests (N = slots) and, from v0.2, picks the next one by **predicted output length**
(shortest job first, with aging so long jobs still finish). The headline result is short-request
p99 latency under SJF versus the FIFO baseline (v0.1), on the same hardware and workload.

**Goals:** the OpenAI `/v1/chat/completions` contract (streaming and non-streaming); per-key auth
and rate limits; bounded admission to llama.cpp; per-request latency data; learned scheduling;
a reproducible benchmark.

**Non-goals:** multiple model providers, cloud APIs, multi-node or multi-GPU routing, billing, a UI.

## 2. Architecture

```text
                    ┌───────────────────────────── gateway (Spring Boot, :8080) ─────────────────────────────┐
client ─ HTTP/SSE ─▶│ API key auth → rate limit → admission control (≤ N in flight, queue) → proxy/relay      │─▶ llama-server :8081
                    │                    │                       │                                             │   (N = 4 slots)
                    └────────────────────┼───────────────────────┼─────────────────────────────────────────────┘
                                         │                       │
                                      Redis 8               Postgres 18
                              (token buckets only)    (API keys, request log)
```

- **Gateway:** Java 25, Spring Boot 4.2, Spring MVC on virtual threads.
- **llama-server:** llama.cpp with Qwen3.5-4B Q4_K_M, 4 slots × 4k context, running natively on the host.
- **Postgres:** hashed API keys and one row per request (Flyway migrations V1–V3).
- **Redis:** per-key token buckets, updated atomically by a Lua script.
- **The queue is in the gateway's memory, not in Redis** (see `adr/0003`).
- **Predictor (v0.2):** ranks prompts by expected output length.

## 3. Request flow

One endpoint, `POST /v1/chat/completions`. The `stream` field in the body (not the `Accept`
header) decides the mode, as in the OpenAI API.

1. **Authentication.** `ApiKeyAuthFilter` hashes the bearer key and looks the hash up
   (`ROLE_CLIENT`). `AdminTokenFilter` compares the operator token in constant time (`ROLE_ADMIN`).
   Neither filter rejects anything itself.
2. **Authorization.** `/v1/**` needs `ROLE_CLIENT`, `/admin/**` needs `ROLE_ADMIN`, health and
   metrics are open, and everything else is denied. Unknown caller → `401`; wrong role → `403`.
3. **Rate limit.** `RateLimitFilter` takes one token from the key's bucket. If the bucket is empty → `429` with `Retry-After`.
4. **Validation.** The body binds to a typed DTO; bad input → `400` before it can occupy a slot.
5. **Admission.** The controller asks `SlotScheduler` for a permit and waits in the queue if all
   slots are busy. Queue full or waited longer than `max-wait` → `503` with `Retry-After`.
6. **Proxy.** Non-streaming: one blocking call to llama.cpp. Streaming: the upstream stream is
   opened *before* any byte goes to the client, then `data:` lines are relayed on a virtual thread
   with an idle watchdog.
7. **Release and record.** The permit is closed on every exit path, after the upstream connection
   is closed. `RequestRecorder` writes metrics and, off the request thread, one `request_log` row.

### Failure mapping

- **llama.cpp rejected the request (4xx):** `400` JSON error.
- **Can't connect, connection broke, upstream 5xx:** `502` JSON error before the first byte; `event: error` (502) after it.
- **Too slow** (connect 5 s, first token 30 s, idle 15 s, total 180 s): `504` JSON error before the first byte; `event: error` (504) after it.
- **Client disconnects mid-stream:** the gateway closes the raw upstream body, so llama.cpp frees the slot immediately; logged as `cancelled`, status `499`.

Once the `200` and the first token have gone out, the status can't change, so later failures
travel inside the stream as an SSE error event.

## 4. Admission control (M6)

- **Permits.** At most N requests hold a permit. Everyone else waits in a priority queue ordered
  by `SchedulingPolicy.rank()` (FIFO today: arrival order), with arrival order as the tie-breaker.
- **Hand-off.** A released slot goes directly to the next waiter, so the in-flight count never
  dips and a newcomer can't barge ahead of the queue. Each waiter has its own `Condition`, so a
  release wakes exactly one thread.
- **Leak-proof release.** `Permit.close()` is idempotent, and every exit path closes it:
  success, upstream error, idle timeout, client cancel. Tests cover double close, a full queue
  and wait timeouts; the live exit check sent 10 concurrent streams through 4 slots with llama.cpp's
  own `requests_deferred` staying at 0.
- **Limits.** `max-queue` (64) and `max-wait` (120 s) bound memory and waiting time.
- **Known limitation.** A client that disconnects *while queued* keeps its place until admitted.
  A stream then notices at its first token; a non-streaming request still runs once.

## 5. Rate limiting (M5)

A token bucket per API key in Redis: capacity 10, refill 0.5/s (bursts of 10, 30 requests per
minute sustained). A Lua script refills by elapsed time, takes a token and saves the result in one
atomic step, using Redis's own clock. Buckets expire once they would be full again. If Redis is
unreachable the limiter **fails open** and logs a warning. Details in `adr/0002`.

## 6. Observability (M7)

Each request carries a `RequestTrace`: arrival, admission, first and last token, token counts and
outcome (`ok` 200, `cancelled` 499, `upstream_error` 502/504, `rejected` 503).

- **Database:** one `request_log` row per request: queue wait, time to first token (including queue
  wait, because that is what the user experiences), mean inter-token latency, prompt and output
  tokens, end-to-end time.
- **Prometheus:** `maitre_requests_total`, histograms for queue wait, TTFT, ITL, end-to-end time and
  output tokens, and gauges for in-flight and queued requests.
- **Cardinality rule:** labels are only `outcome` and `stream`. Key and request IDs stay in the database.
- **Exact token counts** come from llama.cpp's final stream chunk (`timings`); for a cancelled
  stream, the gateway's own token count is used.

## 7. Deployment and testing (M8)

- **Compose (`compose.yaml`):** Postgres, Redis and the gateway, with only the gateway published, on
  127.0.0.1. llama.cpp stays on the host by default (reached via `host.docker.internal`), because a
  GPU container needs NVIDIA's container toolkit and a multi-GB image. An optional `gpu` profile runs it in Compose.
- **Gateway image:** a multi-stage build (JDK to build, JRE to run) running as a non-root user, with the JVM in UTC.
- **Tests:** unit tests for the key service, rate-limit filter, scheduler and recorder; an
  integration test with Testcontainers (real Postgres and Redis) and a fake llama.cpp built on the
  JDK's HTTP server, covering keys, completions, streaming, log rows and rate limiting end to end.
- **CI:** GitHub Actions runs `./mvnw verify` on every push.

## 8. Code map

Packages under `gateway/src/main/java/io/github/pratham2105/maitre/`:

- `config/`: `MaitreProperties` (llama.cpp URL, slots, timeouts), `SecurityConfig` (filter chain, roles, JSON 401/403).
- `auth/`: `ApiKey` entity and repository, `ApiKeyService` (create, hash, authenticate, revoke), both auth filters, `AdminKeyController`.
- `ratelimit/`: `RateLimiter` (runs `token_bucket.lua`), `RateLimitFilter`, `RateLimitProperties`.
- `scheduler/`: `SlotScheduler` and `Permit`, `SchedulingPolicy` and `FifoPolicy`, `SchedulerProperties`, `SchedulerRejectedException`.
- `proxy/`: `ChatCompletionController`, `LlamaCppClient` (HTTP client, stream relay, idle watchdog), request and response DTOs, `GatewayErrorHandler`.
- `observability/`: `RequestTrace`, `RequestRecorder`, `RequestLog` entity and repository.

## 9. Key decisions

- **Spring MVC + virtual threads, not WebFlux:** blocking code that reads top to bottom, with cheap idle connections. `adr/0001`.
- **Own token bucket in Redis Lua:** atomic, multi-instance-safe, no extra library. `adr/0002`.
- **In-memory queue, not Redis:** a queued request is an open HTTP connection that can't outlive the process, so the queue shouldn't either. `adr/0003`.
- **Admit at most N = slots:** if everything were forwarded, llama.cpp's FIFO would decide the order and there would be nothing to reorder.
- **Predict a ranking, not exact lengths (v0.2):** SJF only needs the order to be right, so the metric is Kendall's tau. Linear aging keeps a static sort key (`rank = predicted + rate × arrival`), so a plain priority queue still works.

## 10. Why not just use LiteLLM?

LiteLLM is a good, mature proxy. If you need one OpenAI-style API over many hosted providers,
with keys, budgets, spend tracking and fallbacks, use it. Maitre solves a different problem:

- **Different bottleneck.** LiteLLM routes *across* providers and deployments. Maitre is built for
  *one* saturated local backend with a fixed slot count, where the only lever left is the order in
  which waiting requests go in.
- **Scheduling needs admission control.** Reordering only works if the gateway holds requests back
  instead of forwarding them. In Maitre, "≤ N in flight + a queue it owns" is the core, not an add-on.
- **Predicted priority, not caller-declared priority.** The priority comes from a model that predicts
  output length from the prompt, so clients don't change anything.
- **A measurable claim.** The project stands or falls on one number: short-request p99 under SJF
  versus FIFO on the same hardware and workload.

What we give up: multi-provider support, LiteLLM's ecosystem and battle-testing, and the time it
takes to build auth, rate limiting and logging ourselves.