# KnowVedio Interview Deep Dive: Six Key Features

## Project Overview

### Q1: Introduce KnowVedio in two minutes

KnowVedio is a long-video understanding platform I developed with AI coding assistance. Users upload courses, meetings, or screen recordings and request study notes, meeting action items, or operating procedures. The system converts videos into timestamped speech and keyframe-text evidence, retrieves relevant segments, and uses Planner, Executor, and Critic for decomposition, structured generation, and per-claim verification. Users can ask follow-up questions and jump to the original video to verify evidence.

The engineering track addresses large files, long processing, and unstable providers through resumable uploads, RocketMQ, Redisson, rate limits, retries, and checkpoints. The Agent track addresses diverse goals, excessive context, and unsupported conclusions through VideoContext, hierarchical summaries, hybrid retrieval, and a bounded AgentLoop.

The core approach is to convert video into reusable, traceable evidence, then let the Agent analyze within explicit evidence, state, and budget boundaries rather than sending the entire video to a model and hoping for a useful result.

### Q2: What is the complete upload-to-result flow?

The frontend initializes an upload and divides the file into chunks of at most 5MB. The backend generates uploadId and stores ownership and chunk count. Each chunk is written to MinIO before its index enters a Redis Set. After all chunks finish, the frontend calls complete; the backend merges them in order and computes MD5 while writing.

Analysis submission applies user/global rate limits and deduplicates by content fingerprint and goal digest. Accepted tasks enter RocketMQ; HTTP returns queue acceptance. The consumer acquires a goal-level distributed lock and reads checkpoints.

Without VideoContext, ASR and keyframe OCR run concurrently and merge into a minute-level timeline. Long videos form five-minute chunks with summaries, keywords, and embeddings. Goal-based retrieval selects chunks and expands original evidence for Planner, Executor, and Critic. Failed verification triggers bounded plan/evidence corrections based on missing tasks, unsupported claims, and requested timestamps.

MySQL stores final results and recovery state; Redis hot data; MinIO videos/keyframes; Qdrant chunk vectors. SSE delivers progress. On reconnect, the frontend resubscribes and reads current state; business results do not depend on the connection.

### Q3: What was most difficult?

Engineering reliability spans uploads, FFmpeg, ASR, OCR, embeddings, and LLM calls. Failures must not force a complete restart, and redelivery must not create duplicate results or repeat all model calls.

Agent quality requires sufficient but focused evidence and conclusions locatable in the original video. A Critic that merely says failed supplies neither a revised plan nor new evidence, so the loop only repeats generation.

Two loops address this: MQ, idempotency, and checkpoints reschedule and resume work; task decomposition, claim-evidence binding, and targeted Critic retrieval make outputs inspectable and correctable.

### Q4: Why different storage systems?

MySQL holds users, media assets, final results, failures, and Agent checkpoints as the source of truth. MinIO stores complete videos, chunks, and frames. Redis stores upload progress, active tasks, quotas, hot checkpoints, short-lived traces, and feedback. Qdrant stores chunk vectors isolated by video.

Redis loss should affect speed, not permanently lose tasks. Qdrant failure should degrade semantic retrieval, not block analysis. Videos/images stay out of MySQL, and final state must not exist only in cache.

# 1. Bounded Planner-Executor-Critic Workflow

## Positioning, Choices, and the Complete Loop

### Q1: Why an Agent workflow, and why Planner-Executor-Critic?

One model call can summarize, but the same video may require notes, action items, procedures, or fact-checking. A single prompt makes omissions, evidence use, and conclusions difficult for software to inspect; inadequate results require rewriting everything.

Video analysis has relatively fixed capabilities and stages. Planner turns goals into checkable tasks, Executor completes them from evidence, and Critic produces structured feedback so software can add tasks, retrieve evidence, or rewrite.

ReAct suits open tasks with uncertain tools and execution paths; this scenario does not need unlimited think-act cycles. Multi-agent designs add communication, consistency, and cost without evidence of superiority here. This is a bounded Video Agent Workflow: models interpret and judge; software controls state, tools, evidence, budgets, and termination.

### Q2: Explain AgentLoop using a concrete goal

For a two-hour data-structures course, a goal might request binary-tree concepts, traversal rules, and review questions. Initial goal-based chunk retrieval saves Planner from reading the full video. It creates one to five tasks such as definitions, three traversal orders, complexity, and review questions.

The current Executor reads the complete plan and retrieved evidence in one call, covers tasks logically, and returns title, conclusions, evidence, and suggestions. Multiple Planner tasks do not imply separate Executors or sub-agents: one constrained Executor handles the whole plan to reduce calls and state orchestration.

Suppose Executor states preorder is root-left-right and cites ASR/slide text near minute 32. If Critic finds a complexity claim unsupported, it puts it in unsupportedClaims and requests relevant timestamps. The system combines goal, feedback, and claim into a new query, loads original segments, and asks Executor to correct only identified issues.

Passing results are saved. At a round or budget limit, retain confirmable results with a warning. This connects goal, plan, execution, evidence, feedback, changed context, and termination.

### Q3: What constrains Planner and Executor?

Planner must create one to five verifiable actions achievable from current VideoContext. Empty plans, missing understanding, too many tasks, or excessive lengths trigger one repair; missing requirements trigger replanning. Current Plan contains understanding and tasks, not audio/visual dependency fields; do not present proposed fields as implemented.

Executor must cover Plan, avoid facts outside VideoContext, and return title, conclusions, evidence, and suggestions. Every conclusion binds at least one citation with timestamp, source, and original text.

Invalid JSON gets one strict-structure retry with the same requirements. A second parse failure throws a node exception for checkpoint/task recovery rather than fake success through an empty object. Raw invalid responses are not persistently stored; describe structure retries, not persisted raw responses.

## Claim Verification, Feedback Reruns, and Termination

### Q4: What does claim-level verification check?

First, each conclusion has matching evidence.claim. Second, software verifies real VideoSegment timestamps, ASR/OCR/both sources, and quoted text in the source. It normalizes spaces, punctuation, and case, then applies containment and lightweight bigram coverage.

Third, LLM Critic evaluates entailment, omissions, and conflicts. Deterministic rules catch fabricated timestamps, wrong sources, and nonexistent quotes; semantic judgments can still fail. This makes unsupported conclusions detectable, traceable, and retryable rather than eliminating hallucinations.

Executor and Critic may share model blind spots. Rules enforce structure and evidence existence while Critic handles semantics. Higher requirements may justify another Critic model or larger human evaluation sets, but version one does not add multi-agent cost for appearances.

### Q5: Why is a failed Critic round not repeated generation?

missingRequirements triggers plan revision; unsupportedClaims becomes retrieval queries; requiredTimestamps loads nearby original segments; ordinary feedback indicates enough evidence but incorrect structure or wording.

Retrieve only for evidence gaps. Merge previous evidence, targeted segments, and newly retrieved chunks within the context budget. Replan for omitted tasks; reuse context for structural corrections.

The value is feedback changing the next plan, query, or evidence, not another model call alone. Unchanged-context loops are not meaningful correction.

### Q6: How does the Agent persist, terminate, recover, and demonstrate value?

AgentState stores goal, Plan, Result, CriticResult, and round. Plan, draft, CriticState, and final result are goal-level checkpoints; VideoContext and chunks are video-level. A saved draft allows retry to resume directly at Critic.

Limits cover the maximum two rounds, elapsed time between stages, estimated tokens, and estimated cost. Budget exhaustion enters BUDGET_EXHAUSTED rather than unlimited MQ retries. In this documented version, checks occur between model stages and cannot cancel an already-blocking call; tokens use character estimates and meaningful costs require real prices. State these limits explicitly.

Compare single-prompt, Planner+Executor, and full P-E-C using identical contexts/goals. Measure coverage, structure, timestamps, evidence/claim support, calls, rounds, latency, tokens, and budget termination. This document version has four minimal golden cases and an evaluation entry point, insufficient for measured improvement claims; explain the design without inventing percentages.

# 2. Multimodal VideoContext from ASR and Keyframe OCR

## Perception Design and Construction

### Q1: Why is ASR insufficient, and what is VideoContext?

Courses, meetings, and screen recordings include more than speech: a teacher refers to a formula, a silent demo shows commands/errors, or slides show dates and owners. Stronger downstream models cannot recover omitted input.

Speech and keyframe text are independent evidence sources. VideoContext is a project-defined temporal model, not a framework standard. VideoSegments contain start/end times, ASR, OCR, and frame references. Retrieval and Agent roles consume it rather than separately adapting ASR/OCR/FFmpeg formats.

This is lightweight ASR+OCR multimodality. OCR reads subtitles, slides, and code, but not all actions, charts, expressions, or complex formulas. Describe speech, subtitles, and keyframe text rather than complete visual understanding.

### Q2: How is VideoContext constructed?

Reuse the video checkpoint first. Otherwise create a temporary workspace and submit ASR/OCR to separate bounded executors. Branches run concurrently while retaining their internal flows.

FFmpeg removes visuals, encodes MP3, and slices audio into 60-second files. Hosted ASR processes them sequentially; indexes define time bounds, e.g. 60-120 seconds for the second file. Individual failures preserve successful segments; all failing fails the ASR branch.

The visual branch uses scene changes and a 30-second fallback, then dHash deduplication. Local Tesseract with English/Chinese packs reads retained frames. Upload frames to MinIO, falling back to original-video timestamp references on failure. Merge both branches into 60-second ASR-only, OCR-only, or combined segments.

VideoContext fails when both branches fail or no valid segments remain. Remove temporary audio, images, and FFmpeg logs afterward.

### Q3: How does scene detection work?

Use FFmpeg select scene scores rather than a custom trained vision model. It compares decoded frames and produces normalized visual differences. Keep the first frame, select when score exceeds 0.35, and force a frame 30 seconds after the previous selection.

Variable-frame-rate output preserves selected frames; showinfo logs pts_time, converted by Java to milliseconds. Scene detection finds potentially useful changes, not semantic content.

Resize frames to 9x8 grayscale, compare adjacent pixels rowwise, and form a 64-bit dHash. XOR with the previous hash and count changed bits; Hamming distance at most 5 skips OCR for near-duplicates, including repeated static-slide fallback frames.

Scene scores capture slide/window changes; the fallback covers slow writing/static explanation; dHash reduces animation/cursor/fallback duplication. Values 0.35 and 5 are empirical course-video starting points, not standards. Label important pages across slides, handwriting, and screen recordings; compare recall, duplicates, OCR calls, and misses before tuning.

## Temporal Fusion, Parallelism, and Failure Handling

### Q4: Why 60-second slices and fusion windows?

Hosted ASR lacks reliable sentence timestamps, so fixed slices establish time ranges. Short slices increase requests/retries; long ones weaken localization. Sixty seconds balances calls and precision, supporting minute-level rather than sentence-level positioning.

Divide timestamps into 60-second windows. ASR enters by segment start, OCR by frame time. Left-closed/right-open windows assign a frame at 120 seconds only to 120-180 seconds.

Build shared windows first, then fill both sources, preserving OCR-only silent segments and ASR-only speech. Sentence-level ASR can later refine segments without replacing higher interfaces.

### Q5: Why CompletableFuture rather than two RocketMQ topics?

RocketMQ separates whole analysis tasks from web requests; ASR and OCR are branches within one task. No independent deployment/scaling is currently needed. CompletableFuture plus dedicated pools makes duration approach the slower branch rather than their sum.

Separate topics require subtask IDs, branch state, aggregation, timeouts, duplicates, and partial-failure coordination. The current scale does not justify that cost. Split when hardware, ownership, or scaling needs diverge.

Do not use the common ForkJoinPool. ASR uses a bounded network pool and OCR a bounded CPU-sized pool, rejecting full queues. Combined waiting has a timeout that cancels futures and fails construction.

### Q6: What about partial failures, recognition errors, or source conflicts?

ASR isolates failures by slice and OCR by frame, retaining successes. One failed branch preserves the other; both failing terminates. Agent output must reflect available sources: ASR-only cannot claim slide access; OCR-only cannot invent speech.

ASR can misread homophones, names, and abbreviations; OCR can misread spaces, repeated characters, and layouts. Cleaned text can support retrieval/generation but must not replace original evidence. Preserve timestamps and frames for verification.

If speech says Monday and slides Wednesday, retain both and report the conflict with citations. The current system cannot repair every audiovisual offset, only reduce timing confidence. Future options include sampled offset estimation and sentence-level ASR.

Compare against ASR-only on slide/code/demo-heavy videos. Measure visual-concept recall, coverage, timestamps, claim support, OCR calls, duplication, construction latency, and context length. No formal results justify improvement percentages.

# 3. Hierarchical Summaries, Hybrid Retrieval, and Checkpoints

## Long-Video Retrieval and Agent Integration

### Q1: Why not send the full VideoContext, and how is it layered?

Two-hour ASR/OCR output is large. Full input repeatedly consumes tokens and distracts from the current goal; follow-ups repeat the same material.

Summaries guide retrieval; original text provides proof. Five-minute chunks contain original segments, summaries, keywords, and embeddings. Search compressed representations, then expand matching ASR/OCR and timestamps for the Agent. Lossy summaries are not final factual evidence.

Videos shorter than five minutes use original segments without extra summary/embedding calls. Long-video input has a 24000-character budget; skip later evidence when it would exceed that budget.

### Q2: How do five-minute chunks and keyword/embedding retrieval work?

Aggregate VideoContext into fixed five-minute intervals: one-minute chunks fragment concepts and create too many records, while fifteen-minute hits include excessive unrelated content. This is a course-video engineering tradeoff, not a standard; reevaluate for other video types.

Generate each chunk summary and keywords, then embed both. Embed the user goal, retrieve candidates in Qdrant restricted to the current mediaId, and blend semantic and keyword scores with weights 0.7 and 0.3. Select Top3.

Embeddings connect differently worded concepts such as recursive efficiency and recursive time complexity; keywords preserve exact terms such as B+ trees, HashMap, function names, numbers, and chapters. Current matching is lightweight containment for dozens of chunks per video, not full-text search. Consider BM25, OpenSearch, and reranking when cross-video scale warrants them.

### Q3: Can retrieval before Planner cause omissions?

Planner reading the full video is costly and distracting, but planning from a goal alone may invent irrelevant tasks. Version one uses goal-level coarse retrieval so Planner sees both the goal and some relevant evidence.

Initial retrieval may favor one part of a goal. Critic corrects this: missingRequirements triggers replanning, unsupportedClaims becomes new queries, and requiredTimestamps loads originals directly. Merge previous evidence, targeted segments, and new hits for the next round.

A fuller design could give Planner a lightweight overview and retrieve separately for each task, at the cost of more queries and orchestration. With at most five tasks, the current minimal loop uses goal-level retrieval and Critic-directed refresh.

### Q4: What if summaries omit information, TopK misses, or vector services fail?

Summary loss is the main risk. Keywords and vectors complement each other; requiredTimestamps bypasses summaries to load original segments; unsupportedClaims, missingRequirements, and feedback become new retrieval queries.

Automatic TopK expansion for low scores and neighboring-chunk loading are not implemented. They are future options when low scores or cross-chunk concepts justify a wider candidate set.

Embedding failure yields empty vectors while retaining summaries/keywords. Qdrant write/query failure falls back to in-memory cosine/keyword ranking; absent vectors still permit keywords. Summary failure falls back to truncated original text. These preserve execution but may reduce quality, so traces count fallbacks.

## Checkpoint Persistence and Recovery

### Q5: How do checkpoints differ from MQ retries, idempotency, and caches?

MQ retries provide another execution opportunity; idempotency prevents duplicate effects; caching speeds reads; checkpoints determine where within a task to resume. Their responsibilities differ.

Video-level checkpoints contain VideoContext, five-minute chunks, summaries, keywords, and embeddings, reusable across goals. Goal-level checkpoints contain Plan, Executor draft, CriticState, and Result, isolated by userGoal/goalDigest.

Notes and procedures for one video share ASR/OCR/indexes, not plans/results. Follow-up questions create goal-specific state without rebuilding video-level assets or uploading again.

### Q6: How are checkpoints persisted and resumed?

MySQL is recovery truth; Redis is a seven-day hot cache. Transactionally upsert output and stage, then update Redis after commit. Read Redis first, falling back to MySQL and refilling absent/corrupt cache. Redis loss affects speed, not permanent task recovery.

Saved VideoContext skips ASR/OCR; chunks skip summaries/embeddings; Plan starts Executor; a draft resumes Critic. Failed Critic uses feedback/timestamps to refresh evidence; Result restores completion.

Individual ASR slices and OCR frames isolate failures within a build rather than each receiving persistent checkpoints. Version one prioritizes expensive outputs at clear stage boundaries; finer recovery can follow when very long videos make partial failures costly.

Persist state and output together: PLAN_COMPLETED without Plan is invalid. Database-before-cache reduces false completion; recovery validates plan/result structure. Prompt, schema, and embedding upgrades need selective invalidation. Current keys do not encode all model/prompt versions.

Compare full-context versus hybrid retrieval using Recall@K, evidence support, tokens, and latency. Inject failures after VideoContext, chunks, Plan, Executor, and Critic to inspect recovery points and repeated calls. Traces expose scores, context length, checkpoint hits, and timing, but formal experiments are not yet available.

# 4. Chunked and Resumable Uploads

## Protocol, State, and Merging

### Q1: Why are ordinary uploads unsuitable, and what is the flow?

Videos range from hundreds of MB to several GB. Late failure in one HTTP request forces a restart and ties up a connection. Chunking confines failure to blocks while preserving completed work.

Initialize with filename and chunk count. The backend validates type, user, and count, generates uploadId, and stores filename/count/userId in Redis for one day. Chunks carry uploadId, index, and count.

Validate nonempty chunks, the 5MB limit, index range, and ownership; write MinIO before adding successful indexes to a Redis Set. After reconnecting, resend only missing indexes. complete merges in order, computes MD5, saves media, and cleans temporary state.

### Q2: Why uploadId, and where does MD5 fit?

The server-generated uploadId is the upload key, not a browser-computed full-file MD5. Initialization avoids reading a GB-scale file first and does not treat user hashes as authorization or unique task identity.

DigestOutputStream computes MD5 while merging, avoiding a second scan. contentHash supports identification, processing reuse, and Agent idempotency.

This documented version provides post-merge processing deduplication, not cross-user instant uploads. It lacks frontend/server chunk-hash comparison. Integrity depends on chunk count, ordered reads, and storage success; stronger verification can add client chunk/full-file hashes.

### Q3: Why MinIO before Redis, and how are order and idempotency maintained?

A Redis index means the chunk is stored. Recording first could mark a failed storage write complete. If MinIO succeeds but Redis fails, retry writes the same deterministic uploadId/chunkIndex object rather than a new logical chunk.

complete acquires an uploadId merge lock and checks completedKey. If completed, verify ownership and return the existing media. Otherwise check Set count, read chunks 0 to N-1 into a temporary file while hashing, upload it, save media/completedKey, and remove chunks.

The lock handles concurrent completion; completedKey handles later repeats. This merges through a local file, not MinIO composeObject, consuming disk/network I/O but keeping demo-scale logic direct.

## Weak Networks, Failures, and Security

### Q4: What happens at 99% disconnection, Redis failure, or merge crashes?

Successful chunks stay in MinIO and indexes in Redis. Query the original uploadId and send only missing chunks. Resumption requires the one-day session to remain valid; expired sessions reinitialize, so resumption is not indefinite.

Redis outages fail requests rather than bypass ownership/state checks. Total Redis loss does not trigger a MinIO scan to reconstruct progress. Abandoned sessions may leave objects; production should configure lifecycle cleanup for `chunk-uploads/`.

A crash after object upload but before database insertion may orphan objects; after insertion but before completedKey it may repeat merging. No distributed transaction spans MinIO/MySQL/Redis. Deterministic paths, unique business keys, scans, and compensation are preferable production safeguards.

### Q5: How are abuse, unauthorized access, and oversized files prevented, and resumption verified?

uploadId is not authorization. Metadata stores userId, checked for progress, chunk writes, and merging; completed media ownership is checked again. Strip filename paths, restrict extensions, require UUID IDs, and validate indexes/counts/sizes server-side.

This version caps chunks at 5MB and count at 410, about 2GB. These protect request counts, local disk, and demo resources; they are not MinIO limits or arbitrary 10GB support. Larger files require coordinated protocol, disk-budget, and merging changes.

Disconnect at 30%, 70%, and 99% and measure retransmitted bytes and final MD5. Test duplicates, missing chunks, concurrent complete, Redis outages, and MinIO failures. Without measurements, claim only that weak-network recovery resends missing chunks.

# 5. RocketMQ Scheduling and Redisson + MD5 Idempotency

## Queue Choice and Task Entry

### Q1: Why RocketMQ instead of a local pool, Kafka, or RabbitMQ?

FFmpeg, ASR, OCR, embeddings, and LLM rounds exceed normal HTTP duration. Synchronous work occupies web threads and lacks durable handoff. Local pools move work off request threads but retain it in one process, complicating restart recovery and independent scaling.

RocketMQ supplies durable task entry and redelivery. The web layer checks ownership, registers active work, rate-limits, publishes, and returns acceptance; consumers run independently. It improves handoff and recovery, not processing speed itself.

Kafka suits logs and large streams whose throughput is unnecessary here. RabbitMQ could work, but RocketMQ fits retries, failure topics, and the existing Java stack. This reflects current needs and learning costs, not universal superiority.

### Q2: Describe submission through completion

Verify mediaId ownership, read merge-generated contentHash, and compute goalDigest. Use activeKey/SETNX to reject active duplicates, acquire user/global permits, then publish.

Dispatch failure removes activeKey and rolls back staged revisions, avoiding indefinitely processing tasks. Success publishes QUEUED; queue acceptance is not completion.

The consumer validates, locks contentHash+goalDigest, checks media existence, and records attempts. Reuse completed matching work or restore checkpoints, build context, and run AgentLoop. Save results/completedKey and publish terminal state on success.

## Idempotency, Retries, and User State

### Q3: Why is MD5 insufficient, and what do activeKey, locks, and checkpoints do?

MD5 describes content, not intent. Notes and procedures share context/chunks but not plans/results. MD5-only locking incorrectly excludes different goals and risks wrong reuse.

Task keys use contentHash+goalDigest. activeKey deduplicates submissions; Redisson coordinates concurrent deliveries; completedKey finds finished work; checkpoints locate resume points; MySQL holds final state.

Locks constrain current concurrency, not historical completion. Expiring Redis keys are not permanent facts. Stable keys, state checks, checkpoints, and repeatable writes jointly provide idempotency.

### Q4: Why Redisson, how does WatchDog work, and is it absolutely safe?

JVM locks do not span processes. Handwritten SETNX requires ownership, atomic release, and renewal. Existing Redis makes Redisson locks and WatchDog convenient.

No fixed leaseTime is supplied. WatchDog renews while the owning thread lives, fitting unpredictable video-task duration. Exit stops renewal and the lock eventually expires. Check thread ownership before release to avoid unlocking a new owner.

WatchDog reduces premature expiry, not guarantees exactly once. Redis failures, long JVM pauses, and crashes may still cause reruns; database state, checkpoints, and idempotent writes remain necessary.

### Q5: How are duplicates, three failures, and failed messages handled?

At-least-once delivery can repeat after consumption/acknowledgment failures. Duplicates compete for the goal lock and check completedKey/MySQL checkpoints: reuse completion or resume.

Redis counts content-goal attempts. The first two failures retain activeKey, publish RETRYING, and rethrow. At three, stop ordinary retries, record failure, copy the message to the custom failure topic, and publish DEAD_LETTERED.

This is a custom failure topic/ledger, not a full native RocketMQ DLQ operations system. Admins can inspect/replay; production still needs alerts, ownership, and replay controls. Budget exhaustion has a separate terminal state.

### Q6: What about SSE disconnections, backlog, and video deletion?

SSE notifies; MQ/MySQL/checkpoints hold business state. Reconnect with backoff and read current state on subscription. Intermediate events may be missed, final results are retained. Three-second polling in old docs is obsolete.

Distinguish producer spikes, slow consumers, and poison retries. Model quotas/local CPU often dominate; extra consumers may overload dependencies. Inspect queue delay, timing, failures, and provider throttling before scaling, limiting input, or isolating failures.

Check media existence before and after execution. Deletion clears runtime artifacts and prevents publishing valid results. Validate concurrent duplicates, redelivery, and stage failures using calls, result counts, recovery points, and terminal states; do not reuse unverified 60-second-to-50ms claims.

# 6. Redis Rate Limiting and Exponential Backoff

## Quotas and Cost Protection

### Q1: Why rate-limit video Agents, and how is it implemented?

One analysis triggers ASR slices, OCR frames, embeddings, and Planner/Executor/Critic calls. Repeated clicks/scripts consume CPU, quotas, and tokens. Limit before MQ so unwanted work never enters the queue.

Use Redisson RRateLimiter, not handwritten Redis Hash/Lua. Defaults are five requests/user/minute and thirty globally; both permits are required. User limits prevent monopolization, global limits protect total capacity, and all instances share Redis quotas.

This limits requests, not tokens. Five-minute and two-hour videos differ in cost. Strict TPM needs duration/context-weighted consumer quotas; request counts are not exact cost control.

### Q2: Why a token bucket, and what are the dual-limiter boundaries?

Fixed windows may admit two batches at boundaries; leaky buckets queue normal bursts even when idle. Token buckets constrain long-term rates while allowing small interactive bursts when tokens are available.

Acquire user permission before global permission. A failed global acquisition does not refund the user permit, wasting some quota without over-admission. Version one favors simplicity and cost safety; stricter accounting can change order or refund.

Redis failure is fail-closed: reject new paid AI work. The availability cost should be addressed through Redis HA and explicit errors, not inconsistent per-instance buckets.

## API Retries, Task Retries, and Terminal Failures

### Q3: How do provider and RocketMQ retries differ?

API retries handle transient failures of one call without changing task context. ASR tries network/429/5xx up to three times with one- and two-second waits; invalid structured model output gets one JSON retry. The unit is one ASR segment or model node.

Only persistent analysis failure reaches RocketMQ. Redelivery reenters the consumer and skips checkpoints. Bound both layers to prevent multiplicative unbounded retries.

Invalid arguments, authentication, missing models, permissions, and exhausted budgets should not retry. In this document version ASR classification is clearer; broad RuntimeException retries in LLM handling may still repeat permanent failures.

### Q4: What does exponential backoff solve, and what remains?

Immediate retries often precede recovery; fixed delays synchronize large groups. Increasing waits gives networks, services, and quota windows time to recover.

ASR waits one then two seconds and stops after three failures. Thread.sleep occupies a worker; without jitter simultaneous failures may awaken together. Small concurrency tolerates this; add jitter or delayed scheduling at scale.

Older docs confused provider backoff with RocketMQ 10-second/30-second/one-minute delays. Separate short API-local retries, MQ task redelivery, and eventual failure-topic handling.

### Q5: Can retries duplicate billing/results, and what follows three failures?

A provider can finish while its response is lost; retry may charge again. Business keys, checkpoints, and database upsert converge results into one task, but cannot guarantee unique provider charges.

Send taskId/request digests to providers supporting idempotency. Otherwise limit retries, track budgets, and enforce business idempotency. Unique results and unique billed calls are different guarantees.

At the retry limit, write the ledger, publish to the custom topic, and show failure; admins decide replay. Simulate timeouts, 429, 500, authentication, and structural errors, recording calls, waits, redelivery, stages, extra tokens, and threads. Tracing exists but formal experiments do not; invent no success rates.

## Consistent Documentation Claims

Use these implementation facts: uploadId manages uploads; server merging computes MD5; local files merge chunks sequentially; progress uses SSE; OCR uses Tesseract; Qdrant has local fallback; Redisson RRateLimiter enforces quotas; provider/task retries are separate; failures use a custom topic; MySQL is checkpoint truth and Redis hot cache.

Do not describe older frontend full-file MD5, dual-end chunk MD5, MinIO composeObject, three-second polling, implemented PaddleOCR, only in-process vector search, handwritten Lua, automatic native DLQ, universal unique-index guarantees, or unverified 50ms metrics as current behavior.
