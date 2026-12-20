"""
Open-loop load generator for Maitre benchmarks.

Requests leave on a pre-computed, seeded schedule (Poisson arrivals, or bursts) instead of
"send the next one when the last one finishes". A closed loop slows down whenever the server
does, which hides exactly the queueing being measured (coordinated omission).
The same arguments and --seed always produce the same trace, so v0.2 can replay it.

Latency numbers come from the gateway's request_log (one API key per run); this script only
drives the load and reports what the client saw.

Examples:
  python run.py --label mixA --mix 80/15/5 --rate 1.25 --requests 300
  python run.py --label burst --mix 80/15/5 --burst 20 --burst-every 60 --requests 200
"""

import argparse
import asyncio
import os
import random
import time
from collections import Counter
from datetime import datetime
from pathlib import Path

import httpx

CLASSES = ["short", "medium", "long"]
MAX_TOKENS = {"short": 64, "medium": 256, "long": 1024}  # request_log.max_tokens identifies the class
TEMPLATES = {
    "short": "In one sentence, what is {topic}?",
    "medium": "Explain {topic} in about 150 words.",
    "long": "Write a detailed essay of at least 1000 words on {topic}, "
            "with an introduction, several sections and a conclusion.",
}
TOPICS = [
    "a hash table", "photosynthesis", "inflation", "the TCP handshake", "a black hole",
    "the French Revolution", "vaccination", "a compiler", "monsoon rainfall", "supply and demand",
    "a neural network", "plate tectonics", "the stock market", "public-key cryptography",
    "the water cycle", "a database index",
]
# The sampling settings from HANDOVER, so every run (and v0.2's rerun) uses the same ones.
SAMPLING = {"temperature": 0.7, "top_p": 0.8, "top_k": 20, "min_p": 0.0, "presence_penalty": 1.5}


def parse_args():
    p = argparse.ArgumentParser(description="Open-loop benchmark for Maitre")
    p.add_argument("--label", required=True, help="short run name, used in the API key name")
    p.add_argument("--mix", default="80/15/5", help="percent short/medium/long")
    p.add_argument("--rate", type=float, default=1.0, help="mean arrivals per second (Poisson)")
    p.add_argument("--burst", type=int, default=0, help="if > 0: send this many requests at once...")
    p.add_argument("--burst-every", type=float, default=60.0, help="...every this many seconds")
    p.add_argument("--requests", type=int, default=300)
    p.add_argument("--seed", type=int, default=42)
    p.add_argument("--url", default="http://127.0.0.1:8080")
    return p.parse_args()


def read_admin_token():
    """MAITRE_ADMIN_TOKEN from the environment, otherwise from the repo's .env file."""
    token = os.environ.get("MAITRE_ADMIN_TOKEN")
    if token:
        return token
    env_file = Path(__file__).resolve().parent.parent / ".env"
    for line in env_file.read_text().splitlines():
        if line.startswith("MAITRE_ADMIN_TOKEN="):
            return line.split("=", 1)[1].split("#")[0].strip()
    raise SystemExit("MAITRE_ADMIN_TOKEN not found in the environment or in .env")


def build_schedule(args):
    """Returns [(send_at_seconds, class, prompt)]; identical for identical arguments."""
    rng = random.Random(args.seed)
    weights = [float(x) for x in args.mix.split("/")]
    schedule = []
    t = 0.0
    for i in range(args.requests):
        if args.burst > 0:
            t = (i // args.burst) * args.burst_every
        else:
            t += rng.expovariate(args.rate)  # Poisson process: exponential gaps between arrivals
        cls = rng.choices(CLASSES, weights=weights)[0]
        prompt = TEMPLATES[cls].format(topic=rng.choice(TOPICS))
        schedule.append((t, cls, prompt))
    return schedule


def create_key(url, admin_token, name):
    response = httpx.post(f"{url}/admin/keys", json={"name": name},
                          headers={"Authorization": f"Bearer {admin_token}"}, timeout=10)
    response.raise_for_status()
    body = response.json()
    return body["id"], body["key"]


async def send_one(client, url, key, cls, prompt):
    body = {"model": "qwen", "stream": True, "max_tokens": MAX_TOKENS[cls],
            "messages": [{"role": "user", "content": prompt}], **SAMPLING}
    try:
        async with client.stream("POST", f"{url}/v1/chat/completions", json=body,
                                 headers={"Authorization": f"Bearer {key}"}) as response:
            async for _ in response.aiter_lines():
                pass  # read to the end; the timings are measured by the gateway
            return cls, response.status_code
    except httpx.HTTPError as e:
        return cls, type(e).__name__


async def warm_up(url, key):
    """A few requests first, so cold caches don't land in the measured run."""
    async with httpx.AsyncClient(timeout=120) as client:
        await asyncio.gather(*(send_one(client, url, key, "short", TEMPLATES["short"].format(topic=t))
                               for t in TOPICS[:4]))


async def run(args, key, schedule):
    limits = httpx.Limits(max_connections=500, max_keepalive_connections=100)
    timeout = httpx.Timeout(300.0, connect=10.0)  # may queue up to max-wait (120 s), then generate
    async with httpx.AsyncClient(limits=limits, timeout=timeout) as client:
        start = time.monotonic()
        worst_lag = 0.0
        tasks = []
        for send_at, cls, prompt in schedule:
            delay = send_at - (time.monotonic() - start)
            if delay > 0:
                await asyncio.sleep(delay)
            else:
                worst_lag = max(worst_lag, -delay)  # how late the generator itself was
            tasks.append(asyncio.create_task(send_one(client, args.url, key, cls, prompt)))
        results = await asyncio.gather(*tasks)
        return results, time.monotonic() - start, worst_lag


def main():
    args = parse_args()
    admin = read_admin_token()
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")

    _, warm_key = create_key(args.url, admin, f"bench-warmup-{stamp}")
    asyncio.run(warm_up(args.url, warm_key))

    key_id, key = create_key(args.url, admin, f"bench-{args.label}-{stamp}")
    schedule = build_schedule(args)
    print(f"run '{args.label}': {len(schedule)} requests over ~{schedule[-1][0]:.0f} s, key id {key_id}")

    results, elapsed, lag = asyncio.run(run(args, key, schedule))

    print(f"done in {elapsed:.0f} s; generator was at most {lag * 1000:.0f} ms late")
    print("requests per class:", dict(Counter(cls for cls, _ in results)))
    print("client-side statuses:", dict(Counter(str(status) for _, status in results)))
    print("report:  Get-Content report.sql | docker compose -f ../compose.dev.yaml exec -T "
          f"postgres psql -U maitre -d maitre_dev -v key={key_id}")


if __name__ == "__main__":
    main()