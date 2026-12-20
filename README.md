# Maitre

[![CI](https://github.com/Pratham-2105/maitre/actions/workflows/ci.yml/badge.svg)](https://github.com/Pratham-2105/maitre/actions/workflows/ci.yml)

A self-hosted, OpenAI-compatible gateway for [llama.cpp](https://github.com/ggml-org/llama.cpp) that **owns the request queue**:
API keys, per-key rate limits, admission control and per-request latency metrics today, and
**learned shortest-job-first scheduling** next.

Built for single-node and small self-hosted deployments: one GPU box, mixed short and long
requests, and a fixed number of llama.cpp slots.

> Status: **v0.1 released** (FIFO baseline, benchmarked). v0.2, learned shortest-job-first, is in progress.
> Design: [docs/DESIGN.md](docs/DESIGN.md)

## Why

llama.cpp serves a fixed number of requests at once (its slots). When more arrive, they wait in
arrival order, so a quick question can sit behind several long generations. Maitre lets only as
many requests through as there are slots and queues the rest itself, which is what makes
reordering that queue possible.

One illustrative run from the request log (10 concurrent streams, 4 slots, about 300 tokens each):

- **Requests 1–4:** waited 0 s for a slot; first token after 0.7 s
- **Requests 5–8:** waited 7.9 s; first token after 8.1 s
- **Requests 9–10:** waited 15.2 s; first token after 15.4 s

The last two requests needed about 130 ms of GPU time to start answering and waited 15 s for it.
v0.2 orders the queue by predicted response length so short requests stop paying that wait.

## Benchmark (v0.1, FIFO)

RTX 4050 laptop GPU, Qwen3.5-4B Q4_K_M, 4 slots, open-loop load at about 85% of capacity
([full results and method](bench/v0.1-baseline.md)):

- **Mix A** (80% short / 15% medium / 5% long): short requests' time to first token is 0.8 s at the median but **20.4 s at p99**
- **Mix B** (50% / 30% / 20%): short requests' p99 time to first token is **32.7 s**, for about 1.3 s of actual work; every class has nearly the same p99 wait
- **Bursty** (20 requests every 60 s): short requests' p99 time to first token is **15.6 s**

Under FIFO a short request's wait depends on what arrived just before it, not on its own size.
v0.2 targets that tail.

## Features

## Features

- **OpenAI-compatible** `POST /v1/chat/completions`, streaming (SSE) and non-streaming
- **API keys**: stored only as SHA-256 hashes, revocable, managed through admin endpoints
- **Per-key rate limiting**: token bucket in Redis (atomic Lua script); `429` with `Retry-After`; keeps serving if Redis is down
- **Admission control**: at most `slots` requests reach llama.cpp; the rest wait in a FIFO queue inside the gateway; `503` with `Retry-After` when the queue is full or a request waits too long
- **Robust streaming**: clean upstream error mapping, idle-stream timeout, cancellation when the client disconnects; slots are released on every exit path
- **Observability**: one Postgres row per request (queue wait, time to first token, inter-token latency, tokens, outcome) and Prometheus metrics
- **One-command stack** with Docker Compose; CI runs integration tests against real Postgres and Redis

## Architecture

```text
client ──Bearer mt_...──▶ API key auth ──▶ rate limit ──────────▶ admission control ──────▶ llama-server
                                           (Redis token bucket)    (≤ N in flight,           (N slots)
                                                                    rest queue here)
                                                                          │
                                                                          └──▶ request log (Postgres)
```

Spring Boot 4 on Java 25 (Spring MVC with virtual threads), PostgreSQL 18, Redis 8, Flyway, Micrometer/Prometheus.

## Quick start

Prerequisites: Docker, and `llama-server` running on the host with a GGUF model.

```bash
# 1. llama.cpp on the host, 4 slots (keep -np equal to the gateway's slot count)
llama-server -m <model>.gguf -ngl all -np 4 -c 16384 --metrics --host 127.0.0.1 --port 8081

# 2. secrets
cp .env.example .env
#    set POSTGRES_PASSWORD, and MAITRE_ADMIN_TOKEN to the output of:  openssl rand -hex 32

# 3. the stack: gateway + Postgres + Redis (first build takes a few minutes)
docker compose up --build -d

# 4. wait until the gateway reports UP (Spring needs ~15 s after the container starts)
curl -s localhost:8080/actuator/health

# 5. create an API key (the full key is shown only once)
curl -s -X POST localhost:8080/admin/keys -H "Authorization: Bearer $MAITRE_ADMIN_TOKEN" \
     -H "Content-Type: application/json" -d '{"name":"dev"}'

# 6. chat (llama-server answers with whichever model it loaded)
curl -N localhost:8080/v1/chat/completions -H "Authorization: Bearer mt_..." \
     -H "Content-Type: application/json" \
     -d '{"model":"local","stream":true,"messages":[{"role":"user","content":"hi"}]}'
```

The gateway reaches llama.cpp on the host through `host.docker.internal:8081`. With an NVIDIA GPU
set up for Docker, llama.cpp can run in Compose instead: see the `gpu` profile in `compose.yaml`.

## API

Endpoints:

- `POST /v1/chat/completions`: chat completion, streaming or not. Auth: `Bearer mt_...` (an API key)
- `POST /admin/keys`: create a key, body `{"name":"..."}`. Auth: `Bearer <admin token>`
- `GET /admin/keys`: list keys (hashes are never shown). Auth: admin token
- `DELETE /admin/keys/{id}`: revoke a key. Auth: admin token
- `GET /actuator/health`: health of the gateway, Postgres and Redis. No auth
- `GET /actuator/prometheus`: metrics. No auth (the port is bound to 127.0.0.1)

Status codes:

- `401` / `403`: missing or invalid key / key not allowed on this endpoint
- `429`: rate limit exceeded (see the `Retry-After` header)
- `503`: queue full, or no free slot within `max-wait` (see the `Retry-After` header)
- `400`: llama.cpp rejected the request (e.g. prompt too long for a slot)
- `502` / `504`: llama.cpp unreachable or the connection broke / llama.cpp too slow

Once a stream has started, errors arrive inside it as an `event: error` with the same JSON body.

## Configuration

Set through environment variables (see `.env.example`); defaults live in `gateway/src/main/resources/application.yaml`.

- `MAITRE_LLAMA_CPP_SLOTS` (default `4`): requests allowed at llama.cpp at once; must match llama-server's `-np`
- `MAITRE_RATE_LIMIT_ENABLED` (default `true`): per-key rate limiting on or off
- `MAITRE_RATE_LIMIT_CAPACITY` (default `10`): burst size per key
- `MAITRE_RATE_LIMIT_REFILL_PER_SECOND` (default `0.5`): sustained rate, here 30 requests per minute
- `MAITRE_SCHEDULER_MAX_QUEUE` (default `64`): waiting requests beyond this get `503` immediately
- `MAITRE_SCHEDULER_MAX_WAIT` (default `120s`): longest a request waits for a slot before `503`

## Metrics

`maitre_requests_total{outcome,stream}`, `maitre_queue_wait_seconds`, `maitre_ttft_seconds`
(time to first token, including queue wait), `maitre_itl_seconds` (mean inter-token latency),
`maitre_e2e_seconds`, `maitre_output_tokens`, `maitre_scheduler_in_flight`, `maitre_scheduler_queued`.
Latencies are histograms, so percentiles can be computed in Prometheus. Labels are deliberately
limited to `outcome` and `stream`: per-key detail lives in the `request_log` table.

## Development

```bash
docker compose -f compose.dev.yaml up -d                       # Postgres + Redis on 127.0.0.1
cd gateway
set -a && . ../.env && set +a                                  # load .env into this shell
./mvnw spring-boot:run -Dspring-boot.run.jvmArguments=-Duser.timezone=UTC
./mvnw verify                                                  # all tests; Docker required (Testcontainers)
```

The integration tests start throwaway Postgres and Redis containers and a fake llama.cpp server,
so they run on any machine with Docker, including CI without a GPU.

## Roadmap

- **v0.1** (done): everything above, plus a reproducible open-loop benchmark ([results](bench/v0.1-baseline.md))
- **v0.2**: response-length ranker trained on real prompts; shortest-job-first with aging behind `scheduler: fifo | sjf`; FIFO vs SJF on the same workloads

## Licence

MIT