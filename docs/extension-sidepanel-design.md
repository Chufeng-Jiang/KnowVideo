# Chrome Extension Sidebar Redesign

> 2026-09-10 · Status: approved, implementation in progress

## Background

The sidebar currently puts analysis results directly into `<pre>` through `textContent`, exposing raw
Markdown (`##`, `-`, and `**`). The extension README also lists Markdown rendering as unsupported.
The sign-in, input, and progress views use light styling inconsistent with the dark technical style of the web app.

## Goals

1. Display formatted structured results instead of raw text
2. Align all four views with the dark web design
3. Keep important notices, such as Critic verification warnings, visible

Out of scope: backend changes, web-app changes, and adding a build step.

## Key Decisions

### Decision 1: Custom Structured Rendering Without marked

The web app uses marked plus an allowlist sanitizer (`client/src/markdown.js`). The extension takes a different approach because:

- **Different security model.** The extension has `tabs` / `storage` permissions, increasing the consequences of script injection.
  The web renderer parses with `innerHTML` and then filters DOM nodes against an allowlist, relying on correct filtering.
  The extension builds nodes using `createElement` and `textContent`, **never touching
  `innerHTML`**, preventing HTML injection by construction.
- **No dependencies.** The extension currently has no dependencies or build step. Adding marked would require vendoring a 50KB file
  or introducing a bundler.
- **Domain-specific rendering.** Sections such as key conclusions, evidence, and suggestions become cards, while `[00:30]`
  becomes a clickable timestamp button. A generic Markdown renderer complicates this behavior.

Tradeoff: tables and nested lists are unsupported. Current backend output does not need them; add support when required.

### Decision 2: Separate Pure Logic from DOM Rendering

Follow the existing extension structure (`lib/` for pure logic and `tests/` using `node:test`):

- `lib/markdown.js`: pure functions over plain data, covered by unit tests
- `lib/markdownView.js`: DOM rendering dependent on `document`, without unit tests

## Module Design

### lib/markdown.js

```js
stripThink(text)        // Remove residual LLM <think> blocks, matching web behavior
linkifyTimestamps(text) // [00:30] -> [00:30](#video-t=30), following the web convention
parseInline(text)       // -> InlineToken[] for bold, italic, inline code, and links
parseBlocks(markdown)   // -> Block[] for document structure
groupSections(blocks)   // -> { intro, sections }, splitting cards at level-two/three headings
```

Block types:

| type | Fields |
| :--- | :--- |
| `heading` | `level`, `tokens` |
| `paragraph` | `tokens` |
| `list` | `ordered`, `items` (each item is `InlineToken[]`) |
| `quote` | `tokens` |
| `code` | `text` |
| `hr` | — |

Inline types: `text` / `strong` / `em` / `code` / `link` / `timestamp`.
`timestamp` is parsed from `[00:30](#video-t=30)` and contains a `seconds` field.

### lib/markdownView.js

```js
renderResult(blocks, { onSeek }) // → DocumentFragment
```

Render each `groupSections` section as a card with an accent line, heading, and content.
Render intro quotes beginning with `>` as warning callouts for result notices.

### Timestamp Seeking

When the user clicks `[00:30]`:

1. Read the active tab and use `parseVideoUrl` to verify it is the analyzed video by comparing normalized URLs
2. If it matches, call `chrome.tabs.update(tabId, { url: targetWithTimeParameter })`
3. Otherwise display a notice that the tab is not the analyzed video and do not navigate

Parameter mapping: Bilibili uses `?t=seconds`; YouTube uses `?t=secondss` (a numeric value followed by `s`). Both accept `t`.

A `b23.tv` short-link identifier cannot be converted to a BV ID locally, so short links support submission only. Seeking requires
a full Bilibili video URL containing a BV ID in the current input or tab.

## Tests

`tests/markdown.test.js` covers every export of `lib/markdown.js`:

- `stripThink`: paired tags, closing-only tags, and no tags
- `linkifyTimestamps`: `[00:30]`, `[1:02:03]`, and preservation of existing `[00:30](...)` links
- `parseInline`: mixed bold, italic, inline code, links, and timestamps
- `parseBlocks`: heading levels, ordered/unordered lists, quotes, fenced code, rules, and paragraphs
- `groupSections`: card splitting and intro content before headings

The DOM renderer requires a browser and is covered by manual validation rather than unit tests.

## Acceptance

- All `node --test` tests pass
- Reload the extension and analyze the same video: results appear as cards rather than raw Markdown
- Timestamps seek correctly; clicking from an unrelated video page shows a notice instead of navigating
