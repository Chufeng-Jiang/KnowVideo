# Performance and Code Governance Record (2026-11-22)

Baseline: `421dcd2`; branch: `codex/performance-governance-20261121`. Preserve uploads, transcription, analysis, revision, follow-up, evidence search, export, and extension features while reducing duplicate work/resource contention and enforcing standards in CI. Target personal/small-team long-video use on one development machine or service instance, with higher load handled through queues and explicit budgets.

Apply the user-requested [Ponytail](https://github.com/DietrichGebert/ponytail/blob/main/skills/ponytail/SKILL.md) principles: trace calls/data, reuse libraries/platform capabilities, and add abstractions only for real problems. Review covers media entry, consumption, context/chunks/retrieval, checkpoint/list caches, model/native tools, web workspace, extension, and CI. Preserve previous fixes and later evidence-type validation.

## Implemented Changes

| Original issue | Change and validation |
| --- | --- |
| Each five-minute window rescanned all segments and iterated empty time spans. | Sort once and use a cursor over existing windows. Partition scanning changes from O(windows × segments) to O(segments), retaining O(n log n) sorting. Regressions cover ordering, nulls, boundaries, large gaps, and summary/embedding fallback; original evidence is preserved. |
| Concurrent goals/evidence searches rebuilt missing chunk caches. | Acquire a media-level Redisson lock and recheck checkpoints inside it; persist/index once. Wait at most 30 seconds within the Agent deadline. Two-thread tests verify one build/index, no caching of failure, and lock release on exhaustion. |
| Default MQ threads and independently launched FFmpeg/OCR made resource use difficult to control. | Set minimum/maximum MQ threads to 2 by default. MediaProcessRunner admits at most two top-level processes; controlled FFmpeg input/output/filter threads default to 1, OCR uses OMP_THREAD_LIMIT=1. Downloader admission is shared, but its child-thread behavior remains tool-dependent. |
| Tool waiting, timeout, interruption, and termination were scattered. | Centralize 30-second admission waits, total deadlines, errors, and cleanup; return a recognizable 503 when busy. Stop live children before parents and release capacity. ASR/OCR loops check interruption. Tests cover exclusion, environment, rejection, startup failure, timeout, interruption, and capacity recovery. |
| Core executor threads remained alive while idle. | Enable core-thread timeout while retaining bounded queues, rejection, and shutdown semantics; active capacity does not expand without bounds with CPU count. |
| Ownership-only analysis checks fetched complete transcripts/results; consumer existence checks fetched entire rows. | Use lightweight metadata projections and exists queries with identical ownership rules. Tests exclude transcript_text/ai_summary and retain missing/unauthorized rejection. Transcription endpoints still fetch required text. |
| Status queries loaded usually absent revision checkpoints and reread activity. | Read activity once and query pending revisions only for active tasks. Completed tasks avoid unnecessary database misses. Redis failures still permit persisted nonpending results without inventing unknown/completed revision state. |
| Separate payload/stage HSET calls added round trips and partial visibility. | One Hash putAll writes the fields, followed by TTL. Keep database transactions, postcommit caching, and invalidation. Tests verify grouped writes and no stage regression from old field refill; no cross-store atomicity is claimed. |
| App-level rendering rebuilt cards on timer/input changes and repeatedly searched tasks per card. | Extract MediaCard.vue with stable props/events; precompute a Map preserving first-match semantics. Move styles, states, actions, deletion feedback, and responsive rules with it. |
| Large JSON/text responses lacked application compression. | Compress responses above 2KB, excluding SSE and compressed media. Production proxy savings were not measured; reconcile proxy configuration on deployment. |

Budgets are per backend instance. ANALYSIS_WORKER_CONCURRENCY=2 replaces the dependency annotation default of 20, reducing simultaneous expensive workflows rather than claiming measured CPU savings. MEDIA_MAX_PROCESSES=2 and MEDIA_PROCESS_THREADS=1 are tunable. Limits may increase queueing without reducing audio quality, frame rules/resolution, or Agent requirements.

## Measurements and Regression

| Item | Result and scope |
| --- | --- |
| Chunk microbenchmark | Compile baseline VideoChunkingService under another name and compare identical mocked summary/embedding dependencies: 3600 shuffled minute segments, 720 windows, identical outputs. Four warmups and nine alternating runs give medians 24.419ms → 11.916ms, about 51.2% less local time. This synthetic 60-hour timeline benchmark excludes real models, network, and databases. |
| Web rendering | Mount 1000 cards with the real Vue renderer. Ten unrelated parent updates retain 1000 card renders; changing one card yields 1001. Tests inspect actual renders, not timing thresholds. Parent iteration/VNode creation remain; this is not virtualization. |
| Concurrent chunking | Two requests and one shared lock produce one build/persist/index and both reuse it; failures and unlocks are covered. Mock Redis locking uses local ReentrantLock, not multi-instance load testing. |
| Native FFmpeg | Actual MediaProcessRunner generates a three-second 640×360 12fps video, extracts one frame with the production expression, and exports a 15675-byte MP3. This proves local command/thread compatibility, not long-video throughput or recognition quality. |
| Web browser | Local demo checks cards, empty search/clear, and completed analysis. At 390px viewport document width is 390px with no horizontal overflow; action buttons are 332px. Restore default viewport afterward. |
| Dependency security | Compatible Vue/locked dependencies updated; npm audit moves from four high findings to zero. No SSR is used, so SSR advisories are not described as confirmed runtime exploits. |
| Automation/build | 129 local tests pass: backend 48 including four architecture rules, web 27, extension 54; 21 more than baseline 108. mvn spotless:apply verify covers tests, executable JAR, and formatting. Web build, Prettier, Compose, and git diff --check pass. Remote CI is determined by Actions for the commit. |

Formatters are development tools and architecture checks are test-only; no runtime framework was added. Production JS is 179.45KB (gzip 64.63KB), CSS 25.05KB; Vue patch updates/component extraction did not reduce bundles. Benefits concern repeated work, payloads, active concurrency, and idle resource release.

## Code and File Governance

Use pinned Spotless/Google Java Format for Java and pinned Prettier for JS/Vue/CSS/HTML/JSON. EditorConfig/Git attributes standardize encoding/indentation/newlines. CI runs Maven verify and frontend formatting; four ArchUnit rules constrain controller access, reverse dependencies, data types, and constructor injection.

MediaProcessRunner consolidates five duplicated process-control responsibilities; MediaCard has independent data/update behavior. Preserve layering/mode strategies without unused factories/interfaces. See [CONTRIBUTING.md](../CONTRIBUTING.md).

Baseline contains 172 Git files, excluding dependencies, targets, builds, and runtime configuration. Remove unreferenced server/HELP.md and two screenshots, agent-result.png and video-agent-demo.png, about 102KB total. Keep referenced screenshots, reviews, tests, migrations, and Maven Wrapper. New executor/component/tests/config/docs explain increased file count; count reduction is not a goal. Git retains recovery history.

## Unverified Boundaries

Docker was not running; no real multi-process/full-stack stress tests across Redis/RocketMQ/MySQL/MinIO/Qdrant or real ASR/LLM calls were performed. Tesseract was absent; OCR thread limits were checked through subprocess environments, not Chinese recognition quality. No production CPU/RSS, long-video latency, real-device, or Core Web Vitals data supports arbitrary-concurrency claims.

Existing messaging/recovery remains. Global exactly-once behavior across stores/MQ, durable event replay, and all delete/in-flight races remain architectural boundaries. Multi-instance deployments must account for aggregate process and provider quotas.
