# Maitre: Design

Status: describes the system as of **M3** (non-streaming and streaming proxy). Later milestones
are marked *planned*. Detailed class-level design lives in `LLD.md`; individual decisions in `adr/`.

## 1. Problem

A single self-hosted GPU running llama.cpp has a fixed number of parallel slots (here: 4).
When more requests arrive than there are slots, llama.cpp serves them in arrival order. A
one-line question stuck behind three 2,000-token essays waits for all of them, so short
requests get long tail latency even though they need very little GPU time.

Maitre is an OpenAI-compatible gateway in front of llama.cpp. Its end goal is to **own the queue**,
admit at most N requests (N = slots), and pick the next one by **predicted output length**
(shortest job first, with aging so long jobs still finish). The measured result is short-request
p99 latency, compared against a plain FIFO baseline (v0.1).

**Goals:** OpenAI `/v1/chat/completions` contract (streaming and non-streaming); per-key auth and
rate limits; bounded admission to llama.cpp; learned scheduling; reproducible benchmark.

**Non-goals:** multiple model providers, multi-node or multi-GPU routing, billing, a UI.

## 2. Architecture

```
                       ┌──────────────────────── gateway (Spring Boot, :8080) ───────────────────────┐
client ── HTTP/SSE ──▶ │ [M4 API key] → [M5 token bucket] → [v0.2 length predictor] → [M6 queue ≤N] │ ──▶ llama-server :8081
                       │                    proxy: ChatCompletionController + LlamaCppClient        │      (4 slots)
                       └───────────────┬───────────────────────────────┬──────────────────────────────┘
                                       │                               │
                                 Postgres 18                       Redis 8
                           (API keys, request log)          (rate limits, queue)
```

Built today (M1–M3): the proxy path, typed config, health checks, Postgres + Redis wired up with a
Flyway baseline (no tables yet). Everything in `[brackets]` is planned.

| Component | Role | Status |
|---|---|---|
| Gateway (Java 25, Spring Boot 4.2, Spring MVC + virtual threads) | OpenAI-compatible edge, validation, error mapping, streaming relay | M1–M3 done |
| llama-server (llama.cpp, Qwen3.5-4B Q4_K_M) | Inference, 4 slots × 4k context | running natively |
| Postgres | API keys (hashed), request log | schema in M4 / M7 |
| Redis | token buckets (Lua), queue as a sorted set | M5 / M6 |
| Predictor (FastAPI + ONNX) | ranks prompts by expected output length | v0.2 |

## 3. Request flow (as built)

One endpoint, `POST /v1/chat/completions`. The `stream` field in the body (not the `Accept`
header) decides the mode, as in the OpenAI API.

1. The JSON body binds to a typed DTO and is validated. Unknown fields are dropped. Bad input → `400`.
2. **Non-streaming:** a blocking call to llama.cpp (180 s budget), response mapped back to the
   OpenAI shape.
3. **Streaming:** the gateway opens the upstream stream *before* it commits any bytes to the client.
   It then relays `data:` lines on a virtual thread. A per-stream watchdog thread enforces the idle
   timeout. If the client disconnects, the gateway closes the raw upstream body so llama.cpp frees
   the slot right away.

### Failure mapping

| What went wrong | Before first byte | After first byte |
|---|---|---|
| llama.cpp rejected the request (4xx) | `400` JSON error | n/a |
| Can't connect, connection broke, upstream 5xx | `502` JSON error | `event: error` (502) |
| Too slow (connect 5 s, first token 30 s, idle 15 s, total 180 s) | `504` JSON error | `event: error` (504) |

Once the `200` and the first token have gone out, the status code can't change, so failures after
that point are sent as an SSE error event.

## 4. Key decisions

- **Spring MVC + virtual threads, not WebFlux.** Blocking code that reads top to bottom, while still
  allowing thousands of mostly-idle connections. See `adr/0001-spring-mvc-virtual-threads.md`.
- **The gateway admits at most N = slots (planned, M6).** If everything were forwarded, llama.cpp's own
  FIFO would decide the order and the gateway would have nothing left to reorder.
- **Predict a ranking, not exact lengths (v0.2).** SJF only needs the order to be right, so the
  metric is Kendall's tau, not mean error.
- **Own token bucket in Redis Lua (M5).** Check-and-decrement happens atomically on the server.

## 5. Why not just use LiteLLM?

LiteLLM is a good, mature proxy. If you need one OpenAI-style API over many hosted providers,
with keys, budgets, spend tracking and fallbacks, use it. Maitre solves a different problem:

- **Different bottleneck.** LiteLLM is built for routing *across* providers and deployments. Maitre
  is built for *one* saturated local backend with a fixed slot count, where the only lever left is
  the order in which waiting requests go in.
- **Scheduling needs admission control.** Reordering only works if the gateway holds back requests
  instead of forwarding them. Maitre makes "≤ N in flight + a queue it owns" the core of its design.
  In a general-purpose proxy that would be an add-on.
- **Predicted priority, not caller-declared priority.** Where a proxy supports priorities, the
  caller has to supply them. Maitre's priority comes from a model that predicts output length from
  the prompt, so clients don't change anything.
- **Measurable claim.** The project stands or falls on one number: short-request p99 under SJF
  versus FIFO on the same hardware and the same workload.

What we give up: multi-provider support, LiteLLM's ecosystem and battle-testing, and the time it
takes to build auth, rate limiting and logging ourselves.
