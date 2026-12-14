# Prewriting Audit

## Confirmed Facts

- The project has a complete chain: chunked upload/merge, async dispatch, VideoContext, long-video retrieval, Planner-Executor-Critic, checkpoints, SSE, and follow-up questions.
- ASR uses 60-second slices; visuals use scene changes, a 30-second fallback, and perceptual hashing. Separate bounded pools run both branches concurrently.
- AgentLoop maintains goal, plan, result, Critic feedback, and round rather than simply making three calls. Missing tasks, unsupported claims, and timestamps drive context refresh and reruns.
- Executor binds each claim to timestamps, sources, and original text; software checks these against VideoContext.
- Round, duration, estimated-token, and estimated-cost limits constrain the Agent. Exhaustion enters a separate terminal state without repeated MQ retries.
- Five-minute chunks use keyword/embedding TopK ranking; unavailable Qdrant/embeddings fall back to local ranking.
- MySQL is checkpoint recovery truth and Redis a seven-day cache, separating video context from goal-level Plan, CriticState, and Result.
- Four offline golden cases cover complementary ASR/OCR, audio-only, visual-only, and conflicting sources; no actual results are available in this audit.

## Required Corrections

- At the time of this audit, the public GitHub page showed 197 stars; use 190+ on the resume until it reaches 200.
- Older docs described frontend full-file MD5 as upload identity. Current code uses server-generated uploadId and computes content MD5 during merging.
- Older docs described MinIO composeObject; current code sequentially merges into a temporary file, hashes it, then uploads the complete file.
- Dual-end chunk MD5 checks, automatic MinIO lifecycle cleanup, and dual-written MySQL chunk state must not be claimed as implemented.
- Analysis now uses SSE with exponential reconnect and status restoration, replacing documented three-second polling.
- Redisson RRateLimiter supplies user/global quotas, replacing the described handwritten Redis Hash/Lua bucket.
- Provider retries and MQ retries are distinct: bounded ASR/LLM backoff occurs first, then task failure reaches MQ redelivery.
- Qdrant is now integrated with local hybrid fallback; the old in-process-only description is obsolete.
- Describe speech, subtitles, and keyframe text rather than general visual understanding. OCR does not understand every action, chart, or visual meaning.

## Personal Contribution Boundaries

- This is a personal open-source project. Describe design and implementation while acknowledging substantial AI coding assistance.
- Demonstrate problem identification, alternative comparison, state boundaries, AI-code review, and failure-path completion.
- There is no production traffic or online SLA; do not present demo architecture as large-scale production validation.

## Implementation Limits

- This is a bounded workflow: the model cannot create arbitrary tools, loop indefinitely, or access outside-video information.
- Claim checks verify binding, sources, and text matches; they cannot replace all human entailment judgments.
- Duration checks occur between model stages and cannot interrupt an already-blocking call in this version.
- Token use is character-estimated; meaningful cost limits require actual prices.
- Four offline cases are only a regression starting point, not sufficient proof of model quality.
- Feedback currently lives mainly in Redis and metrics, not a durable evaluation/automatic optimization loop.

# Question Lineup

## Retained Core Topics

- Preserve the strongest backend reasoning: why async, chunking, idempotency, rate limits, and recovery at each layer.
- Organize Agent questions around perception, retrieval, execution, verification, termination, and recovery.
- Keep questions that expose technical judgment; remove definitions and repetitive one-line summaries.

## Necessary Additions

- What claim verification checks, and why an existing quote does not prove a conclusion.
- How Critic changes context and drives targeted retrieval rather than identical regeneration.
- How four budget types work and why exhaustion must not trigger more MQ retries.
- How to design minimal offline evaluation and compare it with a single prompt.
- How Qdrant, MySQL checkpoints, SSE, and goal-specific idempotency fit the original chain.

## Removed or Merged Topics

- Remove standalone topics on AI-generated frontend code, fashionable Agent terminology, and one-sentence pitches.
- Remove unrelated ordered RocketMQ consumption and rote Redisson default-parameter questions.
- Merge chunk loss, 99% disconnects, and weak-network recovery; merge duplicate consumption, distributed locks, and unique constraints.
- Keep one AI-coding section explaining AI work, personal work, and how hallucinations are caught.

# Project Introduction

## Positioning and Complete Workflow

### Q1: Introduce KnowVedio in one or two minutes

KnowVedio is a long-video understanding platform developed with AI coding assistance. Users upload courses, meetings, or screen recordings and request notes, procedures, or claim checks. Timestamped speech/keyframe evidence is retrieved by goal, then Planner, Executor, and Critic decompose, generate, and verify structured results linked to the original video.

The engineering track handles large files, slow processing, and unstable providers through resumable uploads, RocketMQ, Redisson, quotas, and retries. The AI track handles missing input, distracting context, and unsupported results through VideoContext, hybrid retrieval, bounded AgentLoop, and checkpoints. Reusable evidence comes before goal-driven analysis.

### Q2: What is the upload-to-result flow?

Initialize an upload and concurrently send chunks of at most 5MB. uploadId records ownership. MinIO writes precede Redis success indexes. After all chunks finish, merge sequentially, compute MD5, save the media asset, and clean temporary chunks.

Apply user/global quotas and active-task deduplication using content fingerprint and goal digest. Publish mediaId, fingerprint, and userGoal to RocketMQ and return 202. Consumers acquire Redisson locks and check checkpoints. Build ASR/OCR context only when absent, then five-minute summaries, keywords, and embeddings. Coarse retrieval precedes Planner/Executor/Critic; missing tasks, claims, and timestamps drive bounded refresh rounds. Persist results/checkpoints in MySQL, cache in Redis, and stream stages through SSE for conclusions, evidence, and follow-ups.

### Q3: What user problem does this solve?

The starting point was university course recordings lasting one or two hours. Users want usable notes, action items, or manuals rather than generic summaries, with clickable evidence timestamps and continuing questions.

Reliable uploads admit long videos; VideoContext/retrieval finds relevant evidence; AgentLoop creates outputs for different goals. Plans and traces are supporting UI; the real value is verifiable conclusions, resumable tasks, and reusable video assets.

### Q4: What is hardest?

Engineering reliability spans uploads, FFmpeg, ASR, OCR, embeddings, and LLMs without full restarts or duplicate calls after redelivery. Agent quality requires complete relevant evidence and conclusions traceable to original video.

Boundaries are central: MQ reschedules, Redisson limits concurrent content-goal execution, database state supplies final idempotency, and checkpoints locate resumption. Planner decomposes, Executor generates from evidence, Critic identifies gaps, and software controls budgets/termination.

### Q5: How were ASR, OCR, embeddings, and LLMs chosen?

Selection balances Chinese-video accuracy, cost, integration, and traceability. OpenRouter-hosted Whisper Large V3 Turbo transcribes 60-second MP3 slices for minute-level timing. Local Tesseract handles subtitles/slides/code, not complex charts. BGE-M3 measures goal/chunk-summary similarity. LangChain4j connects Planner/Executor/Critic to configurable models through OpenRouter, with deepseek/deepseek-v3.2 as the default. BGE-M3 uses the OpenRouter model ID baai/bge-m3; ASR, chat, and embeddings share the OpenRouter credential.

Each capability is encapsulated. One perception branch can survive the other; embeddings/Qdrant can fall back locally; LLM output faces structure/evidence checks. Model changes mainly affect adapters and cache versions, not VideoContext, Agent state, or workflow.

### Q6: Where is data stored?

MySQL stores users, assets, results, failures, and checkpoints as recovery truth. MinIO stores videos/keyframes. Redis stores upload progress, active tasks, quotas, hot checkpoints, traces, and short-term feedback. Qdrant stores video-isolated vectors; hits still load original VideoSegments from checkpoints.

The important boundary is truth versus acceleration: Redis loss should hurt speed, Qdrant loss semantic recall, neither should permanently lose tasks or block analysis. Large binaries stay out of MySQL; final state stays out of cache-only storage.

### Q7: With AI-generated code, what is your contribution?

AI accelerates coding and solution search, but does not determine business boundaries. Choosing pools, MQ, locks, or vectors depends on duration, failure cost, existing Redis, reuse scope, and goals. uploadId identity, content-plus-goal idempotency, and changing context after Critic failure require understanding the underlying problems.

I ask AI for alternatives, then verify against code, official APIs, and actual workflows. Reviews focus on state ordering, swallowed errors, duplicate side effects, and caches mistaken for truth. The value is identifying plausible-looking code that fails to close business loops, not counting handwritten lines.

### Q8: What limitations remain?

The fixed workflow does not suit open-web autonomous exploration. OCR cannot fully understand actions/charts/formulas. Deterministic checks plus Critic cannot prove every claim. This document version has four unvalidated evaluation samples and no durable feedback loop.

These limits do not negate the goal: a searchable, verifiable, recoverable backend workflow. Add visual models, larger evaluations, and general tool orchestration when actual demand warrants them.

# Planner-Executor-Critic: Task Decomposition, Claim Verification, Feedback Reruns, and Structured Output

## Background and Core Problem

### Q1: Why is one model summary insufficient?

Goals vary among notes, minutes, procedures, and claim checks. One prompt makes omitted requirements, used evidence, and conclusions hard for software to inspect; poor results require whole-output rewrites.

Controllable execution requires planning, generation, and verification. Planner creates checkable tasks, Executor completes them with evidence, and Critic converts gaps into actionable feedback so the backend knows progress, failure causes, and required corrections.

### Q2: Why is this an Agent rather than three LLM calls?

The distinction is goal-oriented state and feedback-driven actions. State includes userGoal, Plan, retrieved context, AnalysisResult, CriticResult, round, and budget. Failed review selects replanning, evidence refresh, or structural rewrite before another round.

Describe it as a bounded Video Agent Workflow: models interpret/judge while software controls tools, state, budgets, retries, and termination. It is not fully autonomous, but has goals, plans, tools, feedback, and loops for a specific business task.

## State, Roles, and Execution

### Q3: What do the three roles and deterministic software do?

Planner generates one to five verifiable tasks without outside-video research. Executor reads Plan/context and returns title, conclusions, evidence, and suggestions. Critic checks goals, completion, support, and structure, returning missing tasks, unsupported claims, and timestamps.

Software limits tasks, validates fields, checks timestamps/sources, decides context refresh, records checkpoints, counts tokens, and terminates on exhausted budgets. Unstable model output cannot arbitrarily change system state.

### Q4: What is the execution sequence?

Retrieve goal-relevant chunks before Planner. Load goal checkpoints and reuse valid plans; otherwise plan and repair incomplete structure. Executor drafts with citations, persists the draft, then enters Critic.

Deterministic checks follow Critic. Save passing results; otherwise classify feedback. Missing requirements trigger replanning, unsupportedClaims/requiredTimestamps retrieve original evidence, and structural issues trigger rewrite. Continue until passing or budget termination.

### Q5: How are Planner tasks kept executable?

Tasks must be supported by available video evidence/tools, sufficiently specific to verify, and limited to one through five. The model cannot request unsupported internet searches or an uncontrolled long plan.

Empty, oversized, or incompletely understood plans receive one repair. Critic missingRequirements requests revision; failed replanning retains the old plan to preserve useful work.

## Claim Verification and Feedback Reruns

### Q6: What exactly is verified?

Every conclusion has an exact evidence.claim binding plus timestamp, source, and original quote. Software finds the VideoSegment, checks only declared ASR/OCR sources, normalizes text, and applies containment/lightweight bigram coverage.

This prevents fabricated timestamps, nonexistent quotes, and uncited conclusions, but does not fully prove entailment. LLM Critic supplies semantic judgment; describe detection and traceability, not eliminated hallucinations.

### Q7: How does a failed Critic round change the next one?

Structured feedback distinguishes missingRequirements, unsupportedClaims, requiredTimestamps, and ordinary corrections when evidence is already sufficient.

Retrieve only for evidence gaps. Combine goal, failed feedback, and unsupported claims into a query; force inclusion of segments near requiredTimestamps; merge with prior context under the character budget. Missing tasks revise Plan first. The next round therefore receives a changed plan or evidence, not an identical prompt.

### Q8: What happens after invalid output, insufficient evidence, or two failed rounds?

Invalid JSON gets one strict-format retry; empty business fields are not success. Retain confirmable portions and warn about unsupported claims rather than filling gaps with outside knowledge.

At the round limit, save the best result with warnings and Critic feedback. Call failures use checkpoint/MQ recovery. Budget exhaustion is intentional termination into BUDGET_EXHAUSTED; retries would only spend more without changing the limit.

## Budgets, Evaluation, and Boundaries

### Q9: Why is a two-round cap insufficient?

Rounds alone do not bound slow calls, oversized contexts, or changing model prices. Limit rounds, duration, estimated tokens, and cost, reading trace usage after key stages and stopping if any limit is exceeded.

Two rounds provide a minimal generate-then-correct loop. Tokens use character estimates, costs need real prices, and this version checks time only between stages. These are explainable constraints, not exact billing or forced cancellation of issued HTTP calls.

### Q10: How can AgentLoop be compared with a single prompt?

Fix contexts/goals and compare single-prompt, Planner+Executor, and full P-E-C. Measure structure, goal/timestamp coverage, evidence/claim support, calls, rounds, latency, tokens, and budget terminations.

This document version provides four minimal golden cases for complementary modalities, single-modality fallback, and conflict, running the real AgentLoop. Without actual results it is a regression framework, not evidence of a pass rate. Add human references, difficult negatives, and cross-model regression to avoid self-validation.

# Parallel ASR and Keyframe OCR: Timeline Fusion into Multimodal VideoContext

## Background and Core Problem

### Q1: Why is ASR alone insufficient?

Courses and screen recordings include formulas referred to verbally, silent commands/errors, and displayed dates/owners. Stronger models cannot recover evidence omitted during input processing.

Treat speech and keyframe text as independent sources. VideoContext aligns them on one timeline so retrieval and Agent roles share an evidence structure instead of separate ASR/OCR adapters.

## Construction and Technology Choices

### Q2: How is VideoContext built?

Reuse a video checkpoint first. Otherwise create a workspace and submit ASR/OCR to separate bounded pools. FFmpeg makes 60-second audio slices for timestamped transcripts. Scene changes plus a 30-second fallback select frames; perceptual hashing deduplicates them before OCR and MinIO upload.

Merge both branches into 60-second windows: ASR by segment start and OCR by frame time. Windows may contain either or both. VideoSegments store start/end, transcript, OCR, and frames; together they form VideoContext.

### Q3: What do scene detection, fallback sampling, and perceptual hashing each solve?

Scene detection captures slide/window/page changes while avoiding fixed-rate duplicates. Slow writing/static pages may not cross the threshold, so capture after 30 seconds without selection. Perceptual hashing skips OCR on similar adjacent images.

These mechanisms capture important changes, retain static content, and avoid repeated recognition. Thresholds are course-video starting points, not universal standards; cursor motion, animation, and camera shake still create noise.

### Q4: Why fixed 60-second ASR slices?

Hosted ASR lacks stable sentence timestamps, so slices establish minimum temporal bounds. Too-short slices multiply requests/failures/retries; too-long slices weaken retrieval and claim localization.

Sixty seconds balances requests and evidence granularity. It supports minute-level, not sentence-level, precision. Better ASR can replace TranscriptSegment with finer timestamps without changing VideoContext.

### Q5: Why CompletableFuture rather than two MQ topics?

MQ moves the whole task off web threads; ASR/OCR are branches of one task that must converge. Dedicated pools and CompletableFuture provide parallelism without independent deployment needs, approaching the slower branch duration.

Topics would add subtask state, aggregation, timeouts, duplicates, and partial-failure coordination without current benefit. Bounded queues/rejection protect CPU/network/memory. Split services when hardware or scaling requirements diverge.

## Partial Failures, Conflicts, and Fallbacks

### Q6: How are partial ASR/OCR failures handled?

Futures return branch results instead of immediately propagating one branch error. ASR isolates slices and OCR frames, preserving successes. Keep the surviving branch and record missing data; fail VideoContext only when both fail or no valid segment remains.

Agent claims must match available sources. OCR-only can report screen text but not infer narration; ASR-only cannot claim slide access. Goals requiring a missing modality should receive partial output or insufficient-evidence notices.

### Q7: What about conflicting sources, offsets, and window boundaries?

Neither source overwrites the other. Preserve original text and identify claim sources. Report conflicts rather than definite facts; Critic checks this. An offline case specifically contains conflicting launch dates.

Left-closed/right-open windows put a frame at 60 seconds in the next window. The current system cannot repair every audiovisual offset and must reduce timing confidence. Greater precision could use a global offset estimate or sentence-level ASR with narrower fusion.

### Q8: Why not use an end-to-end video model?

Such models suit short videos and one-off understanding. This project prioritizes long-video reuse, follow-ups, and traceability. Reuploading full videos for each goal makes cost/latency difficult to control and does not naturally create searchable, recoverable assets.

ASR+OCR is a longer pipeline but persists reusable timestamped evidence. It misses nontext visual meaning, actions, and complex charts. A reasonable upgrade is targeted visual-model calls for low-confidence or strongly visual tasks, not all frames.

## Measurement and Review

### Q9: How would VideoContext be evaluated against ASR-only?

Compare transcript-only input with ASR+OCR on slide/code/demo-heavy videos. Measure visual-concept recall, goal/timestamp coverage, claim support, OCR calls, duplicates, construction time, and context length.

The code records ASR/OCR calls, branch/frame failures, and context length, but no formal experiment report exists. Explain methodology and instrumentation without invented gains.

# Hierarchical Summaries and Hybrid Retrieval with Checkpoints for On-Demand Evidence and Recovery

## Long-Video Context Compression

### Q1: Why not send the entire VideoContext?

Long videos produce large ASR/OCR text. Repeated full input wastes tokens, distracts from goals, and repeats material during follow-ups. The model needs the most relevant original evidence.

Chunk summaries/vectors locate evidence; original VideoSegments support generation and verification. Summaries are lossy and cannot be final factual sources. Claims must cite original ASR/OCR/timestamps.

### Q2: What is the complete retrieval flow?

Videos longer than five minutes form five-minute chunks containing original segments, a summary under 200 words, keywords, and summary embeddings. Embed the goal, retrieve within mediaId using Qdrant, blend semantic/keyword scores 0.7/0.3, and choose Top3.

Expand original segments instead of handing summaries directly to Executor, with a 24000-character context cap. Short videos use raw segments without unnecessary summary/vector calls.

### Q3: Why keywords and embeddings together?

Embeddings match semantically similar wording, such as recursion efficiency versus time complexity. Keywords retain exact B+ tree, HashMap, function, number, and chapter terms. Either alone misses the other strength.

Current keyword logic checks whether goals contain chunk terms, sufficient for a demo with dozens of chunks per video but not a search engine. Introduce BM25/reranking when scale or measured recall requires it.

### Q4: What if Qdrant or embeddings are unavailable?

Summary failure uses truncated original text; embedding failure uses an empty vector. Qdrant failures increment fallback metrics and use local cosine/keyword ranking. Keywords retain minimum recall without vectors.

Fallback preserves execution but may reduce quality; do not claim equivalence silently. Expose vectorStoreFallbacks, embeddingFallbacks, and low scores through traces or alerts.

## Agent Integration and Retrieval Recovery

### Q5: How do Planner and Critic use retrieval?

Initial goal-level retrieval gives Planner focused evidence at low cost, but may favor one intent. Critic returns feedback, missingRequirements, unsupportedClaims, and requiredTimestamps for renewed search.

The next context combines prior evidence, targeted segments, and new chunk hits. Per-task queries are a future refinement; the current five-task cap avoids that extra call layer.

### Q6: What about omitted summary content, wrong hits, or insufficient TopK?

Keywords and vectors can both miss omitted content. requiredTimestamps bypasses summaries and loads originals. Hits are only candidates: Executor binds originals and Critic/rules verify evidence.

Fixed Top3 and a character budget are controlled starting points. Dynamic TopK expansion and neighboring chunks are not implemented; describe them as improvements for low scores or unsupported claims.

## Checkpoint State and Recovery

### Q7: How do checkpoints differ from caching, idempotency, and MQ retries?

MQ retries provide execution opportunities, idempotency prevents duplicate effects, caching accelerates repeated reads, and checkpoints locate the internal resume stage.

If Executor succeeds but Critic fails, MQ redelivers, the goal lock prevents concurrent consumers, and checkpoints restore the draft at Critic. Redis only speeds reads; MySQL restores after cache loss.

### Q8: What is stored, and why video versus goal levels?

Video-level outputs—VideoContext, chunks, summaries, keywords, embeddings—depend on content and are reusable. Goal-level Plan, draft, CriticState, and Result depend on userGoal and use goalDigest isolation.

Notes and procedures share ASR/OCR/indexes, not plans/results. This supports follow-ups, content reuse, and goal idempotency without old-state contamination.

### Q9: How is persistence handled when Redis fails?

Upsert serialized output and stage in MySQL, then update Redis Hash after commit. Read cache first, falling back on absence/corruption and refilling. Redis expires after seven days; MySQL does not, preventing permanent task loss through eviction.

MinIO retains binaries; checkpoints store structured context/references. Feedback and traces currently mainly reside in Redis for thirty and seven days respectively, not durable business truth; long-term evaluation needs improvement.

### Q10: How does recovery vary by stage?

VideoContext skips ASR/OCR; chunks skip summaries/embeddings; Plan begins Executor; a draft begins Critic; failed Critic refreshes evidence; Result only needs final persistence/display.

Individual ASR slices and OCR frames currently isolate failure within a build rather than persist per-item checkpoints. Save expensive outputs at clear boundaries first; refine when very-long-video failure costs justify it.

### Q11: How are false completion, concurrent recovery, and version contamination prevented?

Persist output and stage together and validate Plan/Result before terminal reuse. Acquire the content-fingerprint/goalDigest lock before recovery and consult database state during progression to avoid overwrites.

Checkpoint names do not encode all prompt/schema/embedding versions. Selective invalidation remains needed: schema changes rebuild context, embedding changes rebuild vectors, Executor prompt changes rerun Executor onward.

## Measurement and Review

### Q12: How are retrieval and checkpoint benefits demonstrated?

Compare full input with retrieval using relevant-time Recall@K, claim support, tokens, context length, and latency. Inject failures after context, chunks, plan, draft, and Critic to inspect resume points, repeated calls, results, and duplicate records.

Traces record highest retrieval score, chunk count, context length, checkpoint hits, calls, and stage timing. Without real load/regression results, discuss methodology and instrumentation rather than token-saving or recovery-rate percentages.

# Chunked Resumable Uploads with Redis Progress for GB-Scale Videos on Unstable Networks

## Background and Core Problem

### Q1: Why is ordinary Multipart upload unsuitable?

Videos often exceed hundreds of MB or 1GB. A late network failure forces full retransmission while the server holds a long connection. Whole-file failure granularity gives poor weak-network behavior.

Chunking preserves successes and resends only missing blocks, at the cost of state, merging, cleanup, and idempotency complexity directly justified by long videos.

## Upload Protocol and Flow

### Q2: What is the complete chunked-upload flow?

Initialize with filename/count, validate extension/user/count, generate uploadId, and store filename/count/userId in Redis for one day. Subsequent requests use uploadId rather than MD5 as the task key.

Check ownership, index, and 5MB cap; write MinIO before Redis Set. After refresh/reconnection, query the Set and send only missing indexes, then call complete.

### Q3: Why insist on MinIO before Redis?

Redis indexes represent successfully stored objects. Recording first could report success for a failed write and only reveal missing files at merge. Store first for trustworthy progress.

If MinIO succeeds but Redis fails, retry overwrites the deterministic uploadId/chunkIndex object. Repeatable writes preserve correct state without duplicate business results.

### Q4: How are merge order and idempotency guaranteed?

Acquire the uploadId Redisson lock and inspect completedKey; return existing mediaId if complete. Otherwise verify the Redis count, read MinIO chunks 0 through N-1 into a temporary file, and compute MD5 while writing.

Upload the complete file, save media_files, write completedKey, then remove chunks/Redis metadata. MD5 is a post-merge content fingerprint for analysis reuse, not a comparison with a frontend-precomputed hash.

### Q5: Why 5MB chunks and at most 410?

Chunks are capped at 5MB and count at 410, covering about 2GB. This bounds retransmission size without excessive HTTP requests/objects and protects demo upload volume and temporary merge resources.

These are not universally optimal values. Larger videos need request-limit, disk-capacity, and merge-strategy changes, not just a higher totalChunks. GB-scale is accurate; arbitrary 10GB support is not.

## Failures, Concurrency, and Security

### Q6: How does recovery work after a failed chunk or 99% disconnection?

Failed chunks do not enter the Redis Set; successes remain. Query the original uploadId, resend missing indexes, then call complete again. Repeated chunkIndex uploads cannot duplicate Set entries.

Recovery requires Redis metadata within its one-day TTL. Expired sessions reinitialize, limiting temporary memory use rather than promising indefinite resumption.

### Q7: What about concurrent or repeated complete calls?

The merge lock admits one thread per uploadId. Later calls check completedKey, verify ownership, and return the same media. Locks address concurrency; completedKey addresses post-completion duplication.

A crash between object upload and database insert can orphan objects; between insert and completedKey it can repeat merging. There is no cross-store transaction; production needs deterministic object paths and unique business keys with compensation.

### Q8: What happens to MinIO chunks after Redis failure or expiry?

Requests fail rather than bypass ownership checks. Transient failures can resume if state survives; total Redis loss requires reinitialization because the code does not rebuild progress by scanning MinIO.

Normal merging removes chunks, but abandoned/expired sessions lack automatic object cleanup in this version. Configure lifecycle rules on chunk-uploads as an improvement, not an implemented feature.

### Q9: How is access to other users' uploads prevented?

uploadId is not authorization. Metadata userId is checked on progress, chunk, and merge requests; media ownership is checked again after completion. Knowing another ID does not grant access.

Strip filename paths, restrict extensions, require UUID IDs, and validate chunk indexes/counts server-side. These checks matter more than hiding frontend buttons.

## Measurement and Review

### Q10: How would resumption be verified?

Use fixed videos and disconnect/refresh at 30%, 70%, and 99%, measuring retransmitted bytes, completion time, and final MD5. Test duplicate/missing chunks, concurrent complete, Redis outages, and MinIO failures.

Measure recovery rate/file consistency, repeated bytes/chunk retries/merge time, and Redis/MinIO temporary footprint. No such results are recorded here, so claims remain qualitative.

# RocketMQ Scheduling with Redisson + MD5 for Content Reuse and Idempotent Consumption

## Background and Responsibilities

### Q1: Why does analysis need RocketMQ?

The FFmpeg/ASR/OCR/embedding/LLM chain exceeds normal HTTP durations. Synchronous work holds web threads and lacks durable handoff after disconnection. Local pools retain tasks in one process, complicating restart recovery and independent scaling.

RocketMQ supplies persistent task entry and rescheduling. Web code validates, limits, registers, and publishes, returning 202. Consumers handle long work. This improves request occupancy, redelivery, and separation, not processing speed itself.

### Q2: What is the submission-to-consumption flow?

Verify ownership, calculate contentHash/goalDigest, acquire activeKey through SETNX, then rate-limit and publish. Failed sends remove activeKey and staged revisions. Successful dispatch returns 202 and emits QUEUED.

Consumers revalidate fields, lock the same content-goal identity, check media existence, and count delivery. Reuse matching completion or run AiService with checkpoint restoration/context/AgentLoop/persistence. Save completedKey, emit terminal state, and clear activity.

## Content Reuse and Idempotency

### Q3: Why not use MD5 alone?

MD5 identifies content. Notes and procedures share perception/indexing but not plans/results. MD5-only locks would exclude distinct goals or return wrong outputs.

contentHash+goalDigest keys active tasks, locks, completion, and retries. Content identifies the video; digest isolates goals. Video checkpoints cross goals, goal checkpoints do not.

### Q4: What do locks, active markers, and checkpoints each solve?

activeKey rejects duplicate submissions quickly. Redisson coordinates concurrent deliveries across consumers. Checkpoints/completedKey identify completed work and resume points.

Locks do not prove historical noncompletion; expiring Redis markers are not permanent facts. Final results and recovery state live in MySQL, checked after locking.

### Q5: Why Redisson rather than JVM locks or SETNX?

JVM locks are process-local. Existing Redis means no new infrastructure; Redisson supplies ownership and WatchDog renewal for unpredictable Agent durations.

tryLock omits fixed leaseTime, enabling renewal while the owner lives. Exit stops renewal and expiry releases the lock. WatchDog reduces premature expiry, but Redis failures/JVM pauses still require state checks and idempotent writes.

### Q6: What does content deduplication save, and is instant upload implemented?

The strongest reuse is in analysis: matching content/goals reuse AnalysisResult, while different goals reuse video context/indexes and avoid repeated ASR/OCR/embeddings.

Uploads still store separate files by uploadId and obtain MD5 after merging. content_hash has an ordinary index, not cross-user instant-object reuse. Describe processing/consumption deduplication, not single-copy object storage.

## Message Failures and State Completion

### Q7: How are duplicate deliveries handled?

Timeouts, crashes, or lost acknowledgments may redeliver. Design for at least once: lock the goal, check completedKey/MySQL checkpoints, reuse completion or resume the latest stage.

Database writes, checkpoint upserts, and deterministic keys converge repeated work. Locks reduce concurrent entry; identity, checks, and repeatable writes supply idempotency.

### Q8: What happens after three failures?

Redis counts content-goal attempts. First two failures publish RETRYING, retain activeKey, and rethrow. At three, record failed_analysis_tasks, publish the original message to the failure topic, and mark DEAD_LETTERED.

This is a custom topic/table, not a complete native DLQ operations system. Admin APIs inspect/replay; production needs alerts, owners, and poison-message replay controls.

### Q9: Can failed SSE notification lose an already-dispatched task?

No. Broker acceptance is independent of notification. Log event failures without pretending dispatch failed or clearing activeKey and permitting duplicates.

SSE reconnects with backoff and returns current MySQL/checkpoint state on subscription. There is no durable complete event log, so intermediate events may be missed while final business state remains recoverable.

### Q10: How should backlog be handled?

Distinguish producer spikes, slow consumers, and poison retries. ASR/OCR/LLM dependencies often dominate; extra consumers may exhaust quotas or CPU. Inspect queue delay, timing, retries, and throttling first.

Scale instances/queues if compute permits; reduce production or quota-limit consumption if providers dominate. Isolate failures promptly. This version has traces and a failure table, not a complete dashboard; backlog handling is a design method, not validated performance.

## Measurement and Review

### Q11: How would async and idempotency be validated?

Compare synchronous versus submission response time, web-thread use, and final success. Concurrently submit identical content/goals, force redelivery/stage failures, and inspect calls, result records, and recovery points.

The latest resume removed the 60-second-to-50ms claim. Keep reproducible wording: fast task acceptance, MQ processing, and state/SSE completion rather than unsupported attractive metrics.

# Redis Rate Limits and Exponential Backoff to Bound AI Cost and Handle Provider Instability

## Rate-Limit Goals and Implementation

### Q1: Why must video analysis be rate-limited?

One request may trigger many ASR slices, OCR frames, embeddings, and Agent calls. Abuse consumes CPU, provider quota, and tokens and slows everyone.

Limit before MQ so unwanted work never enters the queue. User and global quotas protect fairness and total capacity.

### Q2: How is the limiter implemented?

Redisson RRateLimiter handles Redis state, not handwritten Hash/Lua. Defaults: five analyses per user per minute and thirty globally. Both permits are required and shared across instances.

Request limits do not precisely represent tokens. Five-minute and two-hour videos differ. Strict budgets need context-weighted estimates or consumer-side provider TPM quotas.

### Q3: Why a token-bucket approach?

Fixed windows can admit adjacent batches at boundaries; leaky buckets queue small bursts even when idle. Token buckets constrain long-term rates while permitting small interactive bursts.

Five and thirty are demo protection defaults, not load-tested optima. Production tuning should reflect TPM, CPU, queue waits, and user tiers.

### Q4: What if the user permit succeeds but global permission or dispatch fails?

Global rejection returns 429 without refunding the user permit in this version. This wastes quota but does not over-admit. Stricter accounting could reverse order or refund.

Dispatch failure clears activeKey and staged revisions and returns failure. Permits replenish naturally; no distributed Redis/MQ transaction is attempted. Avoid phantom permanently-processing tasks.

### Q5: Fail open or closed when Redis is unavailable?

Quotas and activity checks depend on Redis, so errors reject submissions. Fail-closed protects paid calls from uncontrolled cost/concurrency.

New tasks are unavailable during outages. Use Redis HA and clear errors rather than inconsistent local fallback limiters.

## Retry Layers and Termination

### Q6: How do API and MQ retries differ?

ASR/LLM local retries handle transient network, 429, and server failures within current context, waiting one/two seconds with at most three attempts. Persistent task failure reaches MQ, whose redelivery restores checkpoints.

Bound both layers; after three task attempts use the failure topic. Exhausted budgets, invalid arguments, and permission errors are not transient MQ-retry cases.

### Q7: Why exponential backoff, and what remains?

Immediate retries often fail before recovery; fixed intervals synchronize load. Increasing waits suits transient network and quota recovery.

Thread.sleep occupies workers and no jitter means synchronized wakeups remain possible. Add jitter or delayed messages/scheduling at higher scale.

### Q8: Which errors should retry?

ASR retries network/429/5xx and rejects other 4xx. This document version still broadly retries LLM RuntimeException, potentially repeating permanent argument/authentication failures.

Prefer retries for timeouts, connection failures, 429, and selected 5xx; fail authentication, arguments, missing models, and policy rejection immediately; allow one JSON-format repair. Classification prevents retry amplification.

### Q9: Can retries duplicate billing or results?

A lost response may hide provider success, so another generation can charge again. Content-goal checkpoints and database upserts converge business results, but do not remove provider ambiguity.

Use task/request idempotency keys when supported. Otherwise bounded retries, budgets, and idempotent persistence limit harm. Unique results do not imply unique provider charges.

## Measurement and Review

### Q10: How would limits and retries be verified?

Submit concurrently with one and multiple users; verify both thresholds, 429 responses, actual MQ message counts, and activeKey cleanup. Inject timeouts, 429, 500, authentication, and JSON errors; record calls, waits, final stages, and failure-topic routing.

Measure success/error classification, rejections/retries/redeliveries/budget stops, and latency/thread/duplicate-token cost. Instrumentation exists but formal data does not; invent no success rates.

# AI Coding Appendix

## Development Method and Authenticity

### Q1: How do you use AI without handing it the whole project?

Decompose requirements into uploads, scheduling, perception, retrieval, AgentLoop, and recovery. Ask for module-level alternatives/code with explicit interfaces, inputs/outputs, and failure constraints. Review entry points, state, external calls, and failures afterward.

AI explores alternatives and writes mechanical code; I judge duration, cost, and recovery fit. Upload merging, goal-specific idempotency, and targeted Critic evidence illustrate why the first answer was not accepted blindly.

### Q2: What AI-coding problems did you find?

Invented APIs, mismatched frontend/backend contracts, swallowed exceptions, and unnecessary components are common. Check actual dependency versions and official APIs, compile or make minimal calls, walk failure states, and identify each component's business purpose.

Older docs described composeObject, handwritten Lua, and frontend MD5 after code had changed. Interview preparation must track the current version rather than memorizing obsolete designs.

### Q3: What thinking does this work demonstrate?

The main lesson is putting uncertain intelligence within deterministic boundaries. Models understand goals, plan, and judge semantics; software owns evidence, state, concurrency, budgets, retries, and termination. Caches/vectors can fail, but final task state must remain recoverable and traceable.

AI coding follows the same principle: generated candidates must be validated against business constraints, real code, and evidence. Explaining choices, failure behavior, and limits matters more than adding Agent terminology.
