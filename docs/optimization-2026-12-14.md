# Evidence verification and pagination optimization

## Changes

- Quotation matching preserves word boundaries. A word such as "available" can no longer match inside "unavailable".
- Negation checks recognize straight and typographic apostrophes in contractions, as well as "cannot". Complete negative quotations remain valid evidence.
- Evaluation groups citations by normalized claim and reuses quote checks, timestamp checks, and local verdicts within one evaluation. Caches do not survive a request or context change. Duplicate citations retain their original weighting in metrics.
- Migration V7 adds the non-unique index `idx_media_user_id (user_id, id)` for owner-scoped ID cursor pagination. Existing indexes and historical migrations are unchanged.

## Validation

Backend verification includes the existing 108-row claim corpus, batch-versus-individual verdict comparisons, reviewed paraphrases, ambiguous model reviews, negative quotations, word boundaries, whitespace, and cache isolation.

A fixed probe with 20 claims and 40 citations (each unique citation repeated twice) produced identical verdicts:
- Quote checks: 80 through the separate evaluation passes, 20 through the batch path.
- Timestamp checks: 40 through the separate passes, 20 through the batch path.

These are operation counts on a synthetic input, not end-to-end latency measurements.

## Database validation boundary

The migration follows the existing MySQL online-index convention (`ALGORITHM=INPLACE, LOCK=NONE`). Its integration assertion checks index column order after Flyway migration and retains the second-migration no-op check.

No running MySQL or Docker engine was available during this change, so the migration and query plan were not exercised against a live database. Before production rollout, run the database integration test against a disposable `knowvedio_ci` schema and inspect `EXPLAIN` for representative pagination queries. This index does not make arbitrary substring searches with `LOCATE` index-seekable.

## Retrieval and media-library follow-up

Retrieval now retains only the best three scored chunks, preserving input order for equal scores before the existing segment-level timestamp ordering. Selection uses O(N * K) comparisons and O(K) retained candidates with K fixed at three, instead of storing and sorting all scored chunks. Every chunk remains eligible: vector-store misses still use local cosine similarity, preserving fallback recall.

Query terms are normalized once per request, the query vector norm is computed once, empty keyword sets skip chunk-text assembly, and normalization uses Locale.ROOT. Empty chunk inputs do not call model or embedding providers. Ranking checks the current execution deadline.

A temporary comparison against the previous implementation used 2,000 synthetic chunks, 64-dimensional vectors, random seed 43, mocked providers, five warm-up pairs, and nine measured runs with alternating order. Results were identical. Median local retrieval time was 17.48 ms before and 11.07 ms after. This is a single local synthetic measurement; it excludes real model, network, and storage latency and is not a production speedup claim.

Media-list state, search, and pagination now live in useMediaLibrary.js. Search changes immediately invalidate and abort in-flight requests; reset and disposal cancel pending work and debounce timers. Pagination guards duplicate submissions and filters overlapping IDs. App.vue still owns user interactions and delegates list lifecycle cleanup to the module.

Validation: 216 backend tests passed, three environment-dependent integration tests skipped; 42 web tests and 61 extension tests passed. Backend verification, frontend build, and shared formatting checks passed. New tests compare bounded ranking with full sorting, stable ties, provider fallback, empty input, and locale independence; frontend cases cover stale responses, debouncing, cleanup, pagination, account switching, and malformed responses.

## Playback and evidence lifecycle follow-up

Playback URL loading now lives in useVideoPlayback.js. Requests are aborted when the panel closes, its media or type changes, or the workspace resets. Request identity and session checks prevent old URLs from overwriting newer state, including reopening the same media. Aborted work does not show an error; genuine failures remain retryable.

Player seeking and evidence-detail expansion now live in useEvidencePlayer.js. A new seek replaces the previous metadata listener. Panel, source, and player changes remove pending listeners. Evidence-detail requests are deduplicated per result and aborted when results or panels change. Disposal cancels pending operations and prevents new requests. Existing snippets remain available after detail failures.

Evidence searches now also receive an AbortSignal. Query changes, panel changes, revised analyses, and reset cancel obsolete searches while retaining response-generation checks. Cancellation of browser requests does not guarantee cancellation of provider work already running on the backend.

Thirteen new frontend regression tests cover deferred seeking, close/reopen, source/player replacement, timestamp bounds, detail deduplication and retry, late playback responses, media switching, query cancellation, and workspace reset. All 55 web tests, the shared formatting check, and the production build passed. No backend code changed in this follow-up; backend and extension totals above refer to their preceding validation runs. Tests use controlled promises and a simulated media element; no real browser video-playback test was run.

## Vector recovery, namespaces, and resumable chunks

Completed chunk sets now always receive a pending-vector marker, including sets whose embeddings all failed. Generation state is derived from each chunk's embedding; the pending marker tracks unfinished indexing. Repair generates only missing or invalid vectors, persists each successful repair, then uploads valid vectors. The marker is cleared only when every text-bearing chunk has a valid vector and the upload count equals the expected count. Empty-text chunks do not require embeddings.

Repair and foreground chunk construction use the same per-media distributed lock. Each repair attempt has a 90-second execution budget; embedding and Qdrant HTTP calls inherit the remaining deadline. Media existence is checked before and after repair/upload, and deleted media triggers vector and checkpoint cleanup. Upload failures retain generated vectors, so the next attempt does not call the embedding provider again for completed chunks.

Qdrant point IDs, payloads, and search filters now include the same model/revision schema key used by chunk checkpoints. The client also discards unversioned or mismatched response payloads. Media deletion deliberately filters only by media ID to remove every revision in the configured collection. A collection must still have one compatible vector dimension: dimension changes require an appropriate collection configuration. Same-dimensional model revisions can coexist without overwriting or querying each other's points.

Migration V8 schedules existing completed chunk snapshots for reindexing and preserves existing pending records. Until backfill finishes, unversioned Qdrant points are excluded and retrieval retains its local vector/keyword fallback. Old points are not automatically bulk-deleted by the migration. Only namespaces matching a running worker's configured model/revision are repaired.

Chunk construction persists a summary before its embedding call and persists successful embeddings afterward. Partial checkpoints have separate keys and do not count as a completed chunk set. Retry verifies original segments and window boundaries before reusing progress. The final snapshot, pending marker, and partial-checkpoint deletion commit together. The interruption test completes two summaries across failure and retry without regenerating either summary.

Because repaired vectors make chunk snapshots mutable, these snapshots now read from MySQL rather than Redis. This prevents stale cache backfills from replacing recovered data, at the cost of a database read for chunk loads. Source-context caching remains unchanged.

Validation: 235 backend tests passed, three environment-dependent integration tests skipped; Maven verify, packaging, and Spotless checks passed. Nineteen new tests cover interrupted construction, changed source segments, partial generation, upload failures, busy locks, media deletion, invalid vectors, namespace filtering, legacy payload exclusion, collection dimensions, and expired budgets. Qdrant protocol tests use a local HTTP simulator, not a real Qdrant instance. The MySQL integration test now exercises V7-to-V8 backfill behavior but could not run without the configured disposable database. No production migration or live-provider benchmark was performed.

## Remaining work

Run the database migration test and real Qdrant integration before deployment. Restricting retrieval to a smaller candidate set still needs recall comparisons with representative videos; bounded concurrency should be evaluated against provider quotas after recovery behavior is validated. Further frontend extraction can isolate analysis-panel rendering, authentication state, and export behavior while retaining accessibility and session isolation.

## Responsibility and lifecycle refactoring

Completed all six agreed refactoring areas:

1. AiService now owns main analysis orchestration and delegates follow-up questions to
   FollowUpService and interactive evidence searches to EvidenceSearchService. Public
   entry points remain compatible. Mode-scoped follow-up history, execution budgets,
   snippet-only search responses, and telemetry cleanup are preserved.
2. EvaluationResult replaces untyped evaluation maps in the service, controller, offline
   evaluator, and corpus tests. HTTP field names and null acceptance without ratings are
   covered by a serialization contract test. Feedback remains scoped by goal and mode.
3. MediaCheckpointService owns context, completed chunks, resumable chunk progress, and
   vector repair markers. AgentFeedbackService owns bounded feedback history.
   AgentCheckpointService retains goal/run/revision state and compatibility delegates.
   Existing SQL and Redis keys remain unchanged. Final chunks, their pending vector
   marker, and progress removal still share a transaction. Spring proxy tests verify
   transaction activation, commit order, and rollback when the marker write fails.
4. workspaceState.js centralizes compose, running, completed, and failed transitions,
   plus analysis-detail resets. Main task flags cannot retain stale error/reconnection
   state after retry or completion. Independent playback, evidence, feedback, and
   follow-up busy states remain separate; closing the view does not cancel server work.
5. useAuthSession, useReportExport, and AnalysisPanel are extracted from App.vue.
   Overlay focus capture/restoration, Escape handling, and focus trapping remain in the
   application. Panel callbacks preserve player/body DOM references. Login cancellation
   prevents delayed responses from restoring a closed or replaced session. Clipboard
   scratch elements and download object URLs are released even if the operation throws.
6. createRequestScope provides request cancellation, generations, completion cleanup,
   and disposal. Authentication, media listing, playback, and evidence search use it.
   Callers still own their authentication, media, and workspace identity checks.

Scope measurements: AiService.java decreased from 658 to 426 lines; App.vue decreased
from 2,425 to 2,009 lines, including its existing global styles.

Validation for this round:
- Backend spotless:apply verify: 244 tests, 241 passed, 3 infrastructure smoke tests
  skipped; compilation, packaging, and formatting checks passed.
- Frontend: 69 tests passed; formatting check and production build passed.
- Added coverage for service boundaries, evaluation JSON fields, transaction boundaries,
  request invalidation, authentication races, state recovery, export cleanup, and actual
  Vue panel rendering/action/reference updates.
- No dependency upgrades, database migrations, or extension behavior changes in this round.

Limits: the transaction tests exercise Spring proxies with a recording transaction
manager and mocked repository; they do not replace a live MySQL rollback test. Docker
infrastructure is unavailable, so the three infrastructure tests remain skipped.
Full browser and live media/provider integration were not exercised in this round.

## OpenRouter provider migration

Chat and embeddings now use OpenRouter by default. AiModelClient replaces the old
model-specific client name throughout services, tests, and documentation links.
Configuration uses ai.llm and separate ai.embedding settings. At that migration stage, speech transcription
still used a separate credential; the follow-up speech migration below supersedes that setup. The environment template, startup credential checks,
and disposable-stack mock gateway have been updated. The replaced provider profile,
guide, and unreferenced promotional image were removed.

The defaults are deepseek/deepseek-v3.2 for chat and baai/bge-m3 for embeddings.
Float embedding encoding is explicit. A dedicated video_chunks_openrouter collection
and openrouter-1 revision isolate new vectors and checkpoints. Old persisted data is
not deleted or bulk-reindexed. Setup and migration instructions are in
[OpenRouter integration](openrouter.md).

Validation: clean Maven build, formatting, and verification passed with 251 tests:
248 passed and 3 infrastructure smoke tests skipped. Seven new tests exercise the real
SDK/HTTP clients against a local mock server and verify configuration overrides,
credential separation, structured answers, tool-call round trips, embeddings,
authentication failures, and invalid-vector rejection. Shell syntax, Python fixture
syntax, and packaged-artifact checks passed. The clean JAR contains the renamed client
and no removed gateway profile.

No local .env or OpenRouter credential was present, so no paid/live provider requests
were made. Docker-backed end-to-end verification remains unavailable in this environment.

## Unified OpenRouter speech transcription

SpeechTranscriptionClient replaces the legacy provider-named ASR adapter. It derives
/audio/transcriptions from the shared OpenRouter base URL, uses the shared API key, and
sends multipart MP3 uploads with response_format=json. The default speech model is
openai/whisper-large-v3-turbo, configurable with OPENROUTER_ASR_MODEL. Malformed response
shapes cannot be accepted as transcript text. Existing retry limits and cancellation
behavior are retained.

Chat, embedding, and speech now share one OPENROUTER_API_KEY. The standalone speech
credential requirement was removed from the environment template and startup checks;
the disposable-stack fixture now verifies the same credential on all three endpoints.
Setup documentation and architecture notes reflect the unified provider.

The 60-second segmentation, minute-level evidence timestamps, and partial retry
behavior remain unchanged. Partial-transcript caches include the model ID, isolating
old-model fragments. Completed transcripts and contexts are preserved.

Validation: Maven verification, formatting, and packaging passed; 258 tests ran,
255 passed and 3 infrastructure tests were skipped. New coverage checks speech multipart
fields and MIME type, shared authentication, 400/401/402/404 non-retry behavior, 429/503
retries, invalid and empty responses, missing files, in-flight cancellation, and partial
cache separation after model changes. Shell/Python syntax and JAR contents were checked.
No live API call was made because no local provider credential is configured; Docker
infrastructure integration remains unverified in this environment.
