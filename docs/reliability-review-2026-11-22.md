# Full Review and Reliability Fixes (2026-11-22)

Starting from merged `28a1702`, branch `codex/reliability-review-20261122` rechecks web, extension, API, authentication, uploads, consumption, checkpoints, transcription/retrieval/Agent, tools, and release configuration, focusing on shared state, compensation, and lifecycles. Preserve features, schemas, dependencies, formatting, and architecture rules.

Only concrete reproducible issues and implemented fixes are listed. Broad review is not formal proof against every external-service/failure combination.

## Fixes and Evidence

| Severity | Trigger and impact | Final fix and regression |
| --- | --- | --- |
| P1 | Merge could read a chunk while retry replaced it; late writes recreated cleaned objects. | Upload holds an uploadId shared read lock; merge holds its write lock. Recheck completion inside. Two-thread tests block merge behind upload and reject writes after completion during lock waits. Parallel chunks remain allowed. |
| P1 | A fast consumer completed before send returned, then dispatch emitted QUEUED and regressed state; admin replay had the same race. | Emit QUEUED before MQ, DISPATCH_FAILED on send failure. Notification failure does not cancel dispatch or misclassify sent messages. Regressions cover early completion, replay ordering, and failed dispatch. |
| P1 | Case-insensitive database usernames but case-sensitive Redis failure keys allowed quota resets through casing. | Lowercase failure keys only with Locale.ROOT; retain username display/query/session behavior. The ninth alternating-case failure returns 429; success clears the same key. Legacy short passwords still sign in and upgrade hashes. |
| P2 | INCR followed by failed EXPIRE could permanently throttle an account. | Lua atomically increments and sets expiry, repairing existing no-TTL counters. Preserve the ten-minute policy. Contract tests check one script call and 600-second parameter; no real Redis fault injection. |
| P2 | Canceling queued ASR/OCR futures skipped Callable finally/latch countdown and retained directories. | BranchTask counts queued cancellations immediately but running work only after actual exit. Test queued/repeated cancellation, interruption-resistant work, and normal/error exit to prevent premature cleanup. |
| P2 | Bean destruction neither blocked new native tools nor stopped running ones. | Track owned processes under the same critical section as shutdown/start registration. PreDestroy closes admission and terminates processes; run releases capacity. Real Java subprocess tests verify exit/nonzero result/rejection, not cleanup after forced JVM kill. |
| P2 | Initial media lookup outside try/finally left trace state after database errors. | Move lookup into cleanup/error handling; do not recreate failure checkpoints for deleted media. Test query failure and missing media with flush/clear. |
| P2 | Two mutually linked causes could loop forever during failure-ledger extraction. | Bound cause traversal to sixteen levels. A real cyclic-cause test completes and retains type/reason. |
| P2 | Lexical audio_%03d ordering put 1000 before 101; position-based timestamps shifted sparse files. | Filter audio files, sort numeric indexes, and derive timestamps from original numbers. Test 099/100/101/1000 plus nonaudio files, sparse timing, and calls. |
| P2 | Old evidence searches could overwrite a same-media revision or changed session. | Invalidate searches/release busy state when analysis/revision starts; callbacks check workspace version, auth session, and request identity. Delayed responses verify both races. |

AuthService also enforces the existing HTTP DTO 128-character password cap. This is service consistency, not a newly discovered remote vulnerability.

## Validation

149 local tests pass: backend 66, web 29, extension 54, adding twenty. Maven verify covers tests/architecture/JAR/Spotless; frontend build, Prettier, Compose, and patch checks pass. Injected-error logs are expected; final statistics determine success. GitHub runs independent CI on push, PR, and merged main.

New cases target cancellation lifecycle, authentication quotas, event causality, file timelines, upload exclusion, trace cleanup, and late responses. Passing tests do not prove real Redis locks, providers, or cross-store transactions.

## Deployment and Remaining Boundaries

Upload/merge now share `lock:upload:state:<uploadId>` read/write locking. Drain old in-flight API requests and coordinate rollout to avoid mixed lock protocols. Database, object names, metadata, receipts, and session keys remain unchanged; no migration or data deletion is needed. Old case-specific failure counters expire naturally.

Each in-flight chunk adds a Redis read-lock operation for consistency while preserving parallel chunks. The goal is correct ordering and reduced failure/resource leakage, not lower latency everywhere.

Lock tests combine mocked Redisson with real local read/write locks; Lua uses contract tests. No real multi-instance store/MQ/vector faults or ASR/LLM were exercised. Process lifecycle uses real Java children; long audio uses numbered files, not hours of recognition. UI changes concern async state only and use delayed-request tests.

No cross-store transaction/outbox, durable SSE log, or global exactly-once guarantee was added. Object cleanup, expired-upload lifecycle, deletion races, and historical storage permissions still need deployment policies. Forced exit, network isolation, and provider quotas remain runtime boundaries.
