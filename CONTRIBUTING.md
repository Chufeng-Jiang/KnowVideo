# Development and Maintenance

Preserve existing functionality, data ownership, and failure recovery. Trace callers and shared state before optimizing, and use reproducible inputs to verify results and costs. New abstractions should address genuinely duplicated responsibilities; do not add interfaces, factories, or forwarding layers for a single implementation.

## Local startup

From a WSL terminal, run `bash scripts/dev-start.sh` from the repository root.
The script selects the installed Ubuntu JDK 21, checks dependencies and credentials
using `dev-up.sh`, starts the backend and frontend in the background, and verifies
the frontend API proxy. Existing healthy listeners belonging to this checkout are
reused; unknown port owners are reported without stopping them. Re-run the script
to check and start missing services. It does not rebuild an already running backend.

Open http://127.0.0.1:5173 after the success message. Logs are in
`.dev/logs/backend.log` and `.dev/logs/frontend.log`. First startup, or changes to
the frontend package manifests, run `npm ci`. Configure credentials in the root
`.env` first; all other prerequisites are the same as `scripts/dev-up.sh`.
Startup failures leave successfully started services running for diagnosis.

Stop the frontend/backend and local Whisper with `bash scripts/dev-stop.sh`. Add `--all` to also
stop Docker services while retaining data, or `--dry-run` to preview the targets.
The stop script checks process commands and working directories, including servers
reused by the startup script, rather than trusting potentially stale PID files.
It waits up to 40 seconds for graceful shutdown and reports remaining processes.

## Model Provider Setup

For local speech transcription, see [Local Whisper](docs/local-whisper.md).
Chat, text embeddings, and speech transcription use OpenRouter by default. See [OpenRouter integration](docs/openrouter.md)
for environment variables, credentials, startup, and existing-vector migration.
All three capabilities share OPENROUTER_API_KEY. Keep the credential on the backend.

## Directories and Dependency Direction

- `controller` handles HTTP parameters, authentication/ownership, and responses. It calls application services rather than accessing Mappers or checkpoint repositories directly.
- `service` handles orchestration and business policies; `repository` manages checkpoint persistence and hot caching; `mapper` handles database access.
- `dto` and `entity` must not depend on orchestration or HTTP controllers; infrastructure must not depend on controllers. Use constructor injection.
- `utils/MediaProcessRunner` centralizes admission, timeouts, thread options, and cleanup for external media processes. Callers own commands, files, and business recovery.
- The Vue workspace manages analysis state; `components/MediaCard.vue` handles independent card presentation through props and events. The extension retains its browser runtime boundary.

`ArchitectureTest` enforces these Java dependency directions. Do not hide business code in generic helpers to bypass the rules.

## Formatting and Validation

Use JDK 21 and Node.js 22. Java uses a pinned Google Java Format version. The frontend and extension share the root Prettier configuration: UTF-8, spaces, and LF; keep CRLF for Windows `.cmd` files.

Run in `server`:

```bash
./mvnw spotless:apply
./mvnw verify
```

Run in `client`; formatting also covers `extension`:

```bash
npm ci
npm run format
npm run format:check
npm test
npm run build
```

Run `node --test` in `extension`. CI runs full backend verification, web and extension tests, formatting, and deployment configuration checks. Initial formatter or packaging-plugin downloads increase build time, not application runtime overhead.

## Concurrency and Resources

Task identity consists of media record, goal, and mode; the content fingerprint defines only computation reuse. Check caches, acquire the shared lock, then recheck persisted results. Release only locks owned by the current execution on failure or interruption. Instance-local semaphores limit local processes and cannot replace cross-instance Redis coordination.

Native-tool queueing and execution both have deadlines; ASR/OCR loops must respond to interruption. Preserve bounded executor queues, rejection policies, and shutdown waits; allow idle core threads to expire. Measure CPU, memory, disk, and provider quotas before increasing worker counts. Exclude `text/event-stream` from JSON compression to avoid buffering SSE progress.

## Files and Commits

Commit source, tests, dependency lockfiles, migrations, startup configuration, and necessary documentation. Do not commit `node_modules`, `target`, `dist`, logs, real `.env` files, credentials, or local service data. Tests and Maven Wrapper belong to the project and must not be deleted as unused files. Before deleting resources, search README files, code, tests, configuration, and dynamic references and explain the basis; Git preserves recovery history.

Separate functional/performance changes from bulk formatting commits. PRs must state triggers, final behavior, validation evidence, and unverified boundaries. Do not present local microbenchmarks as real-model end-to-end speedups.
