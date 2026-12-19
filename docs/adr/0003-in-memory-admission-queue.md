# ADR 0003: Admission queue in gateway memory, not in Redis

- Status: accepted (supersedes the earlier plan of a Redis sorted set)
- Date: 2026-12-18

## Context
The gateway must keep at most N requests (N = llama.cpp slots) in flight and hold the rest in a
queue it can reorder (FIFO in v0.1, SJF in v0.2). Every queued request is an open HTTP connection
held by the gateway process. The target deployment is one GPU, so one gateway.

## Options
1. **In-memory:** a lock, a priority queue and permits inside the gateway.
2. **Redis sorted set + Redis slot counter.** Shared by several gateways, but a crashed gateway
   leaves its slots counted as busy forever unless leases with TTLs and heartbeats are added;
   waiters must poll or subscribe to be woken.
3. **Redisson** (a Redis-backed semaphore with expiring permits). Less code than option 2, but a
   new dependency and the same distributed behaviour to debug.
4. **Postgres queue** (`FOR UPDATE SKIP LOCKED`). Durable, but adds polling latency and a write per
   request, and the durability is useless: the waiting connection dies with the process anyway.
5. **Message broker** (RabbitMQ, Kafka). Built for submit-now-collect-later jobs, not live HTTP
   streams; Kafka has no priorities.
6. **No gateway queue.** llama.cpp queues in arrival order and nothing can be reordered.

## Decision
Option 1. `SlotScheduler` hands out `Permit`s; waiters sit in a `PriorityQueue` ordered by
`SchedulingPolicy.rank()` with arrival order as the tie-breaker. A released slot is handed directly
to the next waiter. `Permit.close()` is idempotent.

## Consequences
- No slot leaks on a crash: the queue and the slots it guards die and restart together.
- Microsecond admission; waiting virtual threads cost almost nothing.
- SJF in v0.2 is a new `rank()` implementation; linear aging keeps the key static, so the
  priority queue stays valid.
- One gateway instance per backend set. One instance can front many GPUs (the GPUs, not the
  gateway, are the bottleneck); a shared queue with leases is only needed for gateway high
  availability and is left for later.
- A client that disconnects while queued keeps its place until admitted (known limitation).