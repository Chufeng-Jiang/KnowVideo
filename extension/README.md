# KnowVedio Chrome Extension (Skeleton)

Send a browser video page to KnowVedio Video Agent with one click and view progress and conclusions in the sidebar. The extension is a thin client reusing the existing Spring Boot backend.

## Features

- Sign in (register on the web app at `http://localhost:5173`)
- Capture the current video URL from Bilibili video pages and `b23.tv`, YouTube `watch`/`shorts`/`live`/`embed`, and `youtu.be`; otherwise paste any HTTP/HTTPS URL manually and let backend yt-dlp determine support
- Analysis goal and mode (`AUTO` calls `/analysis/route` for intent detection, falling back to General on failure)
- Live SSE progress: parse audio/visuals, retrieve evidence, plan tasks, generate results, verify; a timeline shows four states for each stage
- Structured result cards for conclusions, evidence, and suggestions, with separate warning notices
- Clickable `[00:30]` timestamps seek the current tab (full Bilibili video URLs and YouTube supported; `b23.tv` is submission-only because its video ID cannot be resolved locally)
- HTTP 401 returns to sign-in; SSE reconnects with exponential backoff up to three times

Not yet supported: local chunked uploads from the web app, follow-up questions, timestamp seeking through `b23.tv`, Markdown tables, and nested lists.

## Load the Extension

1. Use Chrome 114 or newer, open `chrome://extensions`, and enable Developer mode
2. Click Load unpacked and select this `extension/` directory
3. Start the backend (`./scripts/dev-up.sh`, then `./mvnw spring-boot:run` in `server/`; check with `curl http://localhost:9090/health`)
4. Click the KnowVedio toolbar icon on a Bilibili or YouTube video page; the sidebar prefills the URL

## Configuration

| Requirement | Location |
| :--- | :--- |
| Backend address | First `host_permissions` entry in `manifest.json` (default `http://127.0.0.1:9090`; reload at `chrome://extensions` after editing) |
| Additional site recognition | `lib/urlParser.js` |

`host_permissions` permits `http://127.0.0.1:9090/*`, so extension-page requests bypass CORS without backend changes. Backend and registration URLs come from `host_permissions` and `homepage_url` in manifest.json. Reload after editing.

## Directory Structure

```
extension/
├── manifest.json       # MV3: tabs/sidePanel/storage permissions, no content script
├── background.js       # Register toolbar-click sidebar opening only
├── sidepanel.html/css  # Sidebar UI: sign-in, submission, and progress
├── sidepanel.js        # Main logic: API envelope, submission, SSE consumption
├── lib/
│   ├── config.js       # API_BASE constant
│   ├── urlParser.js    # Site recognition (pure functions)
│   ├── sseParser.js    # Incremental SSE framing (pure functions)
│   ├── stageProgress.js # Map backend TaskStage to the five-stage timeline
│   ├── markdown.js     # Safe Markdown parsing (pure functions)
│   └── markdownView.js # DOM API result rendering
├── tests/              # node:test unit tests
└── package.json        # {"type":"module"} enables ESM for node --test
```

## Tests

```bash
cd extension
node --test
```

Requires Node 22+, matching the frontend requirement.

## Manual Acceptance Checklist

- [ ] All `node --test` tests pass
- [ ] Open while signed out: sign-in form appears; incorrect password displays the backend message
- [ ] Successful sign-in prefills the current video URL; capture on a non-video page requests manual input
- [ ] Five stages activate in order; COMPLETED displays results; Back allows another submission
- [ ] Resubmit the same video and goal: resume existing progress without an error (409 path)
- [ ] Submit with backend stopped: connection error appears; restart restores operation
- [ ] Expired session (backend token cleared) returns to the sign-in form
