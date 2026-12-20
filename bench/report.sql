-- Latency report for one benchmark run. Each run has its own API key, so a run = one api_key_id.
-- Usage (from bench/):
--   Get-Content report.sql | docker compose -f ../compose.dev.yaml exec -T postgres psql -U maitre -d maitre_dev -v key=<key id>
-- Latency percentiles use successful requests only; failures are counted, not mixed in.

\echo '== per class (seconds) =='
SELECT CASE max_tokens WHEN 64 THEN 'short' WHEN 256 THEN 'medium' WHEN 1024 THEN 'long' ELSE 'other' END AS class,
       count(*)                                                AS n,
       count(*) FILTER (WHERE outcome <> 'ok')                 AS failed,
    round(avg(output_tokens) FILTER (WHERE outcome = 'ok')) AS avg_out_tok,
       round((percentile_cont(0.50) WITHIN GROUP (ORDER BY queue_wait_ms) FILTER (WHERE outcome = 'ok'))::numeric / 1000, 2) AS wait_p50,
       round((percentile_cont(0.99) WITHIN GROUP (ORDER BY queue_wait_ms) FILTER (WHERE outcome = 'ok'))::numeric / 1000, 2) AS wait_p99,
       round((percentile_cont(0.50) WITHIN GROUP (ORDER BY ttft_ms)       FILTER (WHERE outcome = 'ok'))::numeric / 1000, 2) AS ttft_p50,
       round((percentile_cont(0.99) WITHIN GROUP (ORDER BY ttft_ms)       FILTER (WHERE outcome = 'ok'))::numeric / 1000, 2) AS ttft_p99,
       round((percentile_cont(0.50) WITHIN GROUP (ORDER BY e2e_ms)        FILTER (WHERE outcome = 'ok'))::numeric / 1000, 2) AS e2e_p50,
       round((percentile_cont(0.99) WITHIN GROUP (ORDER BY e2e_ms)        FILTER (WHERE outcome = 'ok'))::numeric / 1000, 2) AS e2e_p99
FROM request_log
WHERE api_key_id = :key
GROUP BY max_tokens
ORDER BY max_tokens;

\echo '== whole run =='
WITH run AS (
    SELECT count(*)                                          AS requests,
           count(*) FILTER (WHERE outcome = 'ok')            AS ok,
           sum(output_tokens) FILTER (WHERE outcome = 'ok')  AS out_tokens,
           extract(epoch FROM max(created_at + e2e_ms * interval '1 millisecond') - min(created_at)) AS seconds
    FROM request_log
    WHERE api_key_id = :key
)
SELECT requests,
       ok,
       round(seconds::numeric, 1)              AS duration_s,
       round((ok / seconds)::numeric, 3)       AS req_per_s,
       round((out_tokens / seconds)::numeric, 1) AS out_tok_per_s
FROM run;