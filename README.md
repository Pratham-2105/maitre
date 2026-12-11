# Maitre

A self-hosted, OpenAI-compatible LLM gateway in front of [llama.cpp](https://github.com/ggml-org/llama.cpp), heading toward **learned shortest-job-first scheduling**: predict how long each response will be, and serve short requests before long ones so they don't wait behind them.

> Status: work in progress (v0.1 milestones M1–M4 done). Design: [docs/DESIGN.md](docs/DESIGN.md).

## What works today
- `POST /v1/chat/completions`, OpenAI-compatible, streaming (SSE) and non-streaming
- Clean upstream error mapping (400 / 502 / 504), idle-stream timeout, client-disconnect cancellation
- API keys: stored as SHA-256 hashes, sent as `Authorization: Bearer mt_...`, revocable
- Admin endpoints `POST/GET/DELETE /admin/keys`, protected by an operator token

## Roadmap
- **v0.1:** rate limiting (Redis token bucket), FIFO queue + admission control, request log + metrics, Testcontainers + CI, Locust baseline
- **v0.2:** response-length ranker trained on real prompts, SJF scheduling with aging, p99 comparison vs v0.1

## Stack
Java 25 · Spring Boot 4 (MVC + virtual threads) · PostgreSQL · Redis · Flyway · llama.cpp

## Run locally (dev)
Requires Java 25, Docker, and a llama.cpp `llama-server` build with a GGUF model.

```bash
cp .env.example .env                      # fill in POSTGRES_PASSWORD and MAITRE_ADMIN_TOKEN
docker compose -f compose.dev.yaml up -d  # Postgres + Redis
llama-server -m <model>.gguf -np 4 -c 16384 --port 8081
cd gateway && set -a && . ../.env && set +a && ./mvnw spring-boot:run
```

Create a key, then call the API:
```bash
curl -s -X POST localhost:8080/admin/keys -H "Authorization: Bearer $MAITRE_ADMIN_TOKEN" \
     -H "Content-Type: application/json" -d '{"name":"dev"}'
curl -N localhost:8080/v1/chat/completions -H "Authorization: Bearer mt_..." \
     -H "Content-Type: application/json" \
     -d '{"model":"local","stream":true,"messages":[{"role":"user","content":"hi"}]}'
```

## Licence
MIT