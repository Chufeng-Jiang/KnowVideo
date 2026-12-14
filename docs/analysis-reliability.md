# Analysis Quality, Failure Drills, and Monitoring

## Evidence and Semantics

Each claim first matches the declared ASR or OCR text in the same time interval. Rules check numbers, units, order, negation, and selected opposing expressions. Paraphrased claims require a unique Critic verdict and rationale in the same response under `claimChecks`, keyed by claim and timestamp. Rule-detected conflicts override model approval. Missing or duplicate checks trigger retries; results retain warnings at the round limit. For historical records without per-claim checks, the UI distinguishes the original Critic status from current evidence evaluation.

| Field | Meaning |
| --- | --- |
| `citationMatchRate` | Fraction of citations found in the declared source and time interval |
| `claimBindingRate` | Fraction of claims with locatable citations and no detected conflict, including unverified paraphrases |
| `claimEvidenceSupportRate` | Fraction of all claims identical to citations after normalization |
| `modelReviewedClaims` | Number of paraphrases individually reviewed by the model; errors remain possible |
| `contradictedClaims`, `unverifiedClaims`, `missingClaims` | Counts of conflicting, unverified, and uncited claims |

The [paired corpus](../server/src/main/resources/evaluation/claim-pairs.tsv) covers four modes with 27 pairs each. Each pair includes source, topic, keywords, original text, and an incorrect claim. `ClaimCorpusTest` feeds both correct text and incorrect drafts into fixed Planner, Executor, and Critic responses to verify acceptance, rejection, and second-round correction. Separate cases cover paraphrases, timestamp mismatch, truncated negation, and false model approval. These tests measure control logic, not hallucination rates on real user videos.

Run `./mvnw -B test -Dtest=ClaimCorpusTest` in `server` for this regression suite. For real inference, configure credentials and prices in an isolated environment and start with `AGENT_EVALUATION_ENABLED=true`. The five original complex tasks and 108 paired tasks run sequentially, totaling 113. Each requires at least planning, generation, and review; retries and retrieval incur additional charges. Inspect results by `offline_mode`. Startup fails if any task fails; keep evaluation disabled in normal service deployments.

## Integration and Recovery

Run `bash scripts/stack-test.sh` in a disposable Linux environment with free ports. Requirements: Docker Compose, JDK 21, Node 22.12+, Python 3, OpenSSL, FFmpeg, and Tesseract English/Chinese language packs. It uses an isolated Compose project and temporary directory, backend port 9090, and mock inference port 18997. MySQL, Redis, RocketMQ, MinIO, Qdrant, and media tools are real implementations; ASR, embeddings, and chat use fixed local responses. The first MinIO build requires network access.

1. Generate a video with audio and verify duplicate chunks, idempotent merging, playback, download, transcription, and SSE.
2. Stop the broker and submit a task; verify a pending MySQL dispatch record. Stop the backend and confirm the run ID remains unchanged. Restore both and wait for redispatch.
3. Inject a release decision contradicting the audio in round one while the model approves it. Verify evidence refresh, revision, terminal state, traces, metrics authentication, vector persistence, feedback, plan revision, follow-up, and deletion.
4. `InfrastructureSmokeTest` uses a separate temporary MySQL database to verify migrations, expiry/claim races, rollback on ledger failure, and legacy-message isolation. FFmpeg checks duration, stream metadata, deadline termination, and process-slot release.

Regular builds require at least 35% backend and 40% service-layer line coverage. The full-stack suite combines pre-packaging tests and the running application in one JaCoCo report, with thresholds of 67% and 70%. Reports are calculated independently and must not be added together. Actions uploads `jacoco` and `full-stack-coverage`.

Running tasks use `run_id`. Failure-ledger insertion and run-record deletion share a MySQL transaction; failed dead-letter copies are logged and counted. A scheduler checks unclaimed tasks past their total deadline. Consumers wait at most 30 seconds for shared-content locks, and services at most five minutes for context locks, both bounded by remaining task time. Media probing shares the remaining budget between process-slot waiting and execution. On timeout, cancel parallel branches, wait for exit, then release temporary space. After failures, inspect routing, run records, and the failure ledger; replay through the admin endpoint only after dependencies recover. Duplicate delivery remains possible. Reconcile actual charges for timed-out provider calls against provider bills.

## Resources and Cost

- `MEDIA_MAX_FRAMES` ranges from 1 to 5000 (default 5000). Frame extraction preserves aspect ratio within 1920x1080. Each instance estimates temporary storage at 64000 bytes per audio second plus 1 MiB per frame and reserves at least `MEDIA_TEMP_FREE_MIB` (default 512 MiB). Reduce frame counts under pressure; reject if even one frame will not fit. Actual file sizes vary; shared disks still need separate capacity limits.
- `AGENT_MAX_ESTIMATED_TOKENS` defaults to 50000. Configure input/output prices per million tokens before enabling `AGENT_MAX_ESTIMATED_COST`; its default 0 disables the monetary cap. Each chat call accounts for spent budget and estimates input; output is capped at 8192 tokens per call. `inputTokensReported` and `outputTokensReported` use reported model usage, falling back to estimates and incrementing `usageFallbackCalls` when absent. Limits cover one Agent execution, excluding ASR, embeddings, cross-instance charges, and unknown bills from failed requests.

## Tracing and Alerts

Requests may carry W3C `traceparent` version 00. Context propagates through response headers, persisted tasks, messages, and thread pools. Structured logs include parent/child spans and duration. Use `distributedTraceId` in `/analysis/agent-trace` to correlate a request; `traceId` still identifies each Agent execution. Current tracing uses logs and requires no separate collector.

Metrics are disabled by default. Enable with `METRICS_ENABLED=true` and a separately generated `METRICS_TOKEN`, for example using `openssl rand -hex 32`. Give the scraper the same token in a read-only file. Configure TLS and access restrictions for cross-host scraping. The following example is for same-host scraping.

```yaml
rule_files:
  - /etc/prometheus/alerts.yml
scrape_configs:
  - job_name: knowvedio
    metrics_path: /ops/metrics
    authorization:
      type: Bearer
      credentials_file: /etc/prometheus/secrets/knowvedio-token
    static_configs:
      - targets: ['127.0.0.1:9090']
```

Copy the [alert rules](../ops/alerts.yml) to the path above and adjust backlog thresholds to actual deadlines. Process counters reset on restart; database backlog and unresolved failures are shared values, so aggregate instances with `max`. CI uses `promtool` and synthetic time series to verify backlog duration, failure counts, and dispatch recovery. Rules cover scrape unavailability, dispatch errors, stalled tasks, unresolved failures, and resource pressure. Alertmanager routing and recipients belong to deployment configuration.

## Rollback

This change adds no database migration. Pause new submissions and drain in-flight tasks before rolling back frontend, backend, and orchestration files. Retain MySQL and object-storage volumes. Keep the locally built MinIO image if the previous image cannot be pulled. Back up checkpoints and confirm the previous version can read JSON containing per-claim verification records.
