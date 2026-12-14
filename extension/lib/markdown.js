/**
 * Convert analysis Markdown into plain data structures.
 *
 * Do not access the DOM or generate HTML strings here. The extension has tabs/storage permissions,
 * making script injection through model-generated HTML more serious than on a normal web page.
 * The rendering layer (markdownView.js) consumes these structures using createElement/textContent,
 * preventing HTML injection by construction.
 */

const THINK_BLOCK = /<think>[\s\S]*?<\/think>/gi
const CLOSE_THINK = '</think>'
// Match only unlinked timestamps to avoid wrapping existing links such as [00:30](...) again.
const BARE_TIMESTAMP = /\[((?:\d+:)?\d+:\d{2})\](?!\()/g
const TIMESTAMP_HREF = /^#video-t=(\d+)$/
const HEADING = /^(#{1,6})\s+(.*)$/
const FENCE = /^```(\w*)\s*$/
const QUOTE_LINE = /^>\s?(.*)$/
const LIST_ITEM = /^\s*(?:[-*+]|\d+[.)])\s+(.*)$/
const ORDERED_ITEM = /^\s*\d+[.)]\s+/
const HORIZONTAL_RULE = /^(?:-{3,}|\*{3,}|_{3,})$/
// Order matters: match ** before * so bold is not parsed as two italic markers.
const INLINE =
  /(\*\*([^*]+)\*\*)|(\*([^*]+)\*)|(`([^`]+)`)|(\[([^\]]*)\]\(([^)\s]+)\))|(\[((?:\d+:)?\d+:\d{2})\](?!\())/g

/** Remove residual model <think> blocks; use an explicit placeholder when no visible content remains. */
export function stripThink(markdown) {
  const source = String(markdown ?? '')
  const withoutBlocks = source.replace(THINK_BLOCK, '')
  const cleaned = withoutBlocks.includes(CLOSE_THINK)
    ? withoutBlocks.split(CLOSE_THINK).pop()
    : withoutBlocks
  const visible = cleaned.replace(/<think>[\s\S]*$/i, '')
  return visible.trim() ? visible : 'No displayable content was generated'
}

/** Convert [00:30] to [00:30](#video-t=30), following the web convention for timestamp buttons. */
export function linkifyTimestamps(markdown) {
  return String(markdown ?? '').replace(BARE_TIMESTAMP, (match, label) => {
    const seconds = toSeconds(label)
    return Number.isFinite(seconds) ? `[${label}](#video-t=${seconds})` : match
  })
}

/** Convert mm:ss or h:mm:ss timestamp labels to seconds. */
export function toSeconds(label) {
  const value = String(label)
  if (!/^(?:\d+:)?\d+:\d{2}$/.test(value)) return NaN
  const parts = value.split(':').map(Number)
  if (parts.at(-1) >= 60 || (parts.length === 3 && parts[1] >= 60)) return NaN
  const seconds =
    parts.length === 3 ? parts[0] * 3600 + parts[1] * 60 + parts[2] : parts[0] * 60 + parts[1]
  return Number.isSafeInteger(seconds) ? seconds : NaN
}

/** Parse inline elements into flat tokens; nesting is unnecessary for backend output. */
export function parseInline(text) {
  const source = String(text ?? '')
  const tokens = []
  let cursor = 0

  for (const match of source.matchAll(INLINE)) {
    if (match.index > cursor)
      tokens.push({ type: 'text', value: source.slice(cursor, match.index) })
    tokens.push(inlineTokenOf(match))
    cursor = match.index + match[0].length
  }
  if (cursor < source.length) tokens.push({ type: 'text', value: source.slice(cursor) })
  return tokens
}

function inlineTokenOf(match) {
  const [, , strong, , emphasis, , code, , label, href, bareTimestamp, bareLabel] = match
  if (strong !== undefined) return { type: 'strong', value: strong }
  if (emphasis !== undefined) return { type: 'em', value: emphasis }
  if (code !== undefined) return { type: 'code', value: code }
  if (bareTimestamp !== undefined) {
    const seconds = toSeconds(bareLabel)
    return Number.isFinite(seconds)
      ? { type: 'timestamp', seconds, label: bareLabel }
      : { type: 'text', value: bareTimestamp }
  }
  const timestamp = TIMESTAMP_HREF.exec(href || '')
  return timestamp && Number.isSafeInteger(Number(timestamp[1]))
    ? { type: 'timestamp', seconds: Number(timestamp[1]), label }
    : { type: 'link', href, label }
}

/** Parse Markdown into blocks: headings, lists, quotes, fenced code, rules, and paragraphs. */
export function parseBlocks(markdown) {
  // Parse timestamps inline; preserve original text in inline and fenced code.
  const lines = stripThink(markdown).split(/\r?\n/)
  const blocks = []
  let index = 0

  while (index < lines.length) {
    const line = lines[index]
    if (!line.trim()) {
      index += 1
      continue
    }
    const [block, next] = readBlock(lines, index)
    blocks.push(block)
    index = next
  }
  return blocks
}

/** Dispatch by line prefix; each read* returns [block, nextLineIndex]. */
function readBlock(lines, index) {
  const line = lines[index]
  if (FENCE.test(line.trim())) return readFence(lines, index)
  if (HORIZONTAL_RULE.test(line.trim())) return [{ type: 'hr' }, index + 1]

  const heading = HEADING.exec(line)
  if (heading) {
    return [
      { type: 'heading', level: heading[1].length, tokens: parseInline(heading[2]) },
      index + 1,
    ]
  }
  if (QUOTE_LINE.test(line)) return readQuote(lines, index)
  if (LIST_ITEM.test(line)) return readList(lines, index)
  return readParagraph(lines, index)
}

function readFence(lines, index) {
  const info = FENCE.exec(lines[index].trim())[1]
  const body = []
  let cursor = index + 1
  while (cursor < lines.length && !FENCE.test(lines[cursor].trim())) {
    body.push(lines[cursor])
    cursor += 1
  }
  // Treat unclosed fences as continuing to the end, preserving their content.
  return [
    { type: 'code', language: info || '', text: body.join('\n') },
    Math.min(cursor + 1, lines.length),
  ]
}

function readQuote(lines, index) {
  const body = []
  let cursor = index
  while (cursor < lines.length && QUOTE_LINE.test(lines[cursor])) {
    body.push(QUOTE_LINE.exec(lines[cursor])[1])
    cursor += 1
  }
  return [{ type: 'quote', tokens: parseInline(body.join(' ').trim()) }, cursor]
}

function readList(lines, index) {
  const ordered = ORDERED_ITEM.test(lines[index])
  const items = []
  let cursor = index
  while (cursor < lines.length) {
    const item = LIST_ITEM.exec(lines[cursor])
    if (!item) break
    // Start a new list when the item type changes; do not mix ordered and unordered items.
    if (ORDERED_ITEM.test(lines[cursor]) !== ordered) break
    items.push(parseInline(item[1].trim()))
    cursor += 1
  }
  return [{ type: 'list', ordered, items }, cursor]
}

function readParagraph(lines, index) {
  const body = []
  let cursor = index
  while (cursor < lines.length && lines[cursor].trim() && !startsNewBlock(lines[cursor])) {
    body.push(lines[cursor].trim())
    cursor += 1
  }
  return [{ type: 'paragraph', tokens: parseInline(body.join(' ')) }, cursor]
}

function startsNewBlock(line) {
  const trimmed = line.trim()
  return (
    FENCE.test(trimmed) ||
    HORIZONTAL_RULE.test(trimmed) ||
    HEADING.test(line) ||
    QUOTE_LINE.test(line) ||
    LIST_ITEM.test(line)
  )
}

/**
 * Split blocks into cards at second- and third-level headings. Content before the first heading goes into intro for result-notice quotes;
 * each heading and its following content form a card.
 *
 * The backend also uses ## for document titles. A heading with no body is a document title rather than a section;
 * mark it titleOnly so the renderer displays a title instead of an empty card.
 */
export function groupSections(blocks) {
  const intro = []
  const sections = []
  let current = null

  for (const block of blocks) {
    const isSectionHeading = block.type === 'heading' && block.level >= 2 && block.level <= 3
    if (isSectionHeading) {
      current = { title: block, blocks: [] }
      sections.push(current)
      continue
    }
    if (current) current.blocks.push(block)
    else intro.push(block)
  }
  return {
    intro,
    sections: sections.map((section) => ({ ...section, titleOnly: section.blocks.length === 0 })),
  }
}
