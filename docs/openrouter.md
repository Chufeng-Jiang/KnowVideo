# OpenRouter Integration

OpenRouter is the default provider for video analysis, planning, verification, follow-up
questions, intent classification, summaries, text embeddings, and speech transcription.
All model calls share OPENROUTER_API_KEY; OCR continues to run locally.

## Configuration

Copy the root .env.example to .env if it does not already exist. Fill in the database,
Redis, MinIO, Qdrant, and provider credentials. Keep the file local and do not commit it.

```dotenv
OPENROUTER_API_KEY=
OPENROUTER_BASE_URL=https://openrouter.ai/api/v1
OPENROUTER_LLM_MODEL=deepseek/deepseek-v3.2
OPENROUTER_EMBEDDING_MODEL=baai/bge-m3
OPENROUTER_QDRANT_COLLECTION=video_chunks_openrouter
EMBEDDING_REVISION=openrouter-1
OPENROUTER_ASR_MODEL=openai/whisper-large-v3-turbo
```

Create your OpenRouter key in [key management](https://openrouter.ai/settings/keys).
The values above are model IDs, not provider-specific aliases from another gateway.
The selected chat model must support tool calling. Structured responses are parsed and
validated locally, with a bounded JSON-format retry; the implementation does not assume
that every routed provider supports strict JSON Schema output.

No provider-specific Spring profile is required. Remove the previous gateway profile
from SPRING_PROFILES_ACTIVE and remove obsolete provider variables from your deployment.
The active variables for chat, embedding, speech, and collection selection are the
OPENROUTER_* variables above. Remove previous provider keys and ASR_URL/ASR_MODEL overrides;
ASR now derives its endpoint from OPENROUTER_BASE_URL. Legacy model and collection variables
no longer select the provider. Existing LLM_TIMEOUT_SECONDS,
LLM_INPUT_PRICE_PER_MILLION, LLM_OUTPUT_PRICE_PER_MILLION, and Agent budget settings remain
supported. Unit prices must reflect your selected model/provider when cost budgets are enabled.

Export the configuration before launching the backend:

```bash
set -a
source .env
set +a
cd server
./mvnw spring-boot:run
```

Use JDK 21 or newer. The infrastructure helper scripts/dev-up.sh checks that OPENROUTER_API_KEY
is present before starting the development stack. The Spring properties under
ai.llm configure chat; ai.embedding configures vectors; ai.asr configures transcription.
Never put the API key in VITE_* variables, extension files, or frontend code.

## Request behavior

- Chat uses POST /api/v1/chat/completions through the existing LangChain4j OpenAI client.
- Embeddings use POST /api/v1/embeddings with encoding_format=float.
- Speech uses POST /api/v1/audio/transcriptions with multipart file/model fields and response_format=json.
- All three capabilities authenticate with OPENROUTER_API_KEY.
- Audio is still split into 60-second MP3 files. Evidence timestamps retain the existing
  minute-level boundaries; this migration does not add word-level timestamps.
- Changing OPENROUTER_ASR_MODEL changes the partial-transcript cache key. Existing complete
  transcripts/video contexts remain reusable and are not automatically transcribed again.
- Time limits, bounded retries, token/cost budgets, tool allowlists, and evidence checks
  remain active. An authentication error is not retried as a transient model failure.
- HTTP-Referer and X-Title attribution headers are optional and are not required by this integration.

## Existing videos and vectors

The default collection is video_chunks_openrouter. Do not point it at an old collection
during migration. The new model ID and embedding revision create a distinct checkpoint
schema, so old cached vectors and old pending repair markers are not reused.

New analysis or evidence retrieval for an existing video builds new chunks/vectors as
needed from its reusable video context. Previously completed analysis reports remain
available and are not automatically regenerated or charged again. To generate a report
with the new provider, submit a new goal or use the existing plan-revision rerun flow.
Old vectors/checkpoints remain available for rollback; this change does not delete
database records or Qdrant collections.

When selecting another embedding model or dimension, choose another
OPENROUTER_QDRANT_COLLECTION and bump EMBEDDING_REVISION. Existing videos are rebuilt on
demand; there is no automatic bulk reindexing job in this migration.

## Verification and troubleshooting

Start with a new video, then test analysis, a follow-up question, and evidence search.
Use a video longer than five minutes to exercise chunk embeddings and Qdrant indexing.

- 401: check that OPENROUTER_API_KEY is valid and exported to the backend.
- 402: check account credit and key spending limits.
- 400/404 or no compatible provider: confirm the model ID, tool support, and your account's routing restrictions.
- 429: check account/provider rate limits; the existing retry policy is bounded.
- ASR failures: confirm that the selected OPENROUTER_ASR_MODEL is available to your key and accepts MP3 transcription.
- Vector dimension mismatch: use a new collection and embedding revision; do not mix vectors.

Local regression tests exercise actual HTTP serialization, structured answer parsing,
tool-call round trips, float embeddings, multipart speech uploads, shared credentials,
invalid responses, retry classification, and cancellation
against a local mock endpoint. They do not prove live account access or model quality.

## Official references

- [OpenRouter API](https://openrouter.ai/docs/api/reference/overview)
- [Tool calling](https://openrouter.ai/docs/guides/features/tool-calling)
- [Embedding API](https://openrouter.ai/docs/api/api-reference/embeddings/create-embeddings)
- [Default chat model](https://openrouter.ai/deepseek/deepseek-v3.2)
- [Default embedding model](https://openrouter.ai/baai/bge-m3)

- [Speech-to-text API](https://openrouter.ai/docs/guides/overview/multimodal/stt)
- [Default speech model](https://openrouter.ai/openai/whisper-large-v3-turbo)
