import assert from 'node:assert/strict'
import { test } from 'node:test'
import {
  groupSections,
  linkifyTimestamps,
  parseBlocks,
  parseInline,
  stripThink,
  toSeconds,
} from '../lib/markdown.js'

test('stripThink removes paired reasoning blocks', () => {
  assert.equal(stripThink('<think>Consider this</think>Visible content'), 'Visible content')
})

test('stripThink handles stray closing tags', () => {
  assert.equal(stripThink('Reasoning</think>Visible content'), 'Visible content')
})

test('stripThink hides unclosed reasoning', () => {
  assert.equal(stripThink('<think>Incomplete content'), 'No displayable content was generated')
})

test('stripThink uses an empty state for reasoning-only content', () => {
  assert.equal(stripThink('<think>Reasoning only</think>'), 'No displayable content was generated')
})

test('stripThink preserves content without tags', () => {
  assert.equal(stripThink('Plain content'), 'Plain content')
})

test('toSeconds supports mm:ss and h:mm:ss', () => {
  assert.equal(toSeconds('00:30'), 30)
  assert.equal(toSeconds('02:05'), 125)
  assert.equal(toSeconds('1:02:03'), 3723)
})

test('timestamps do not rewrite code or allow impossible seconds', () => {
  const blocks = parseBlocks('```text\n[00:30]\n```\n\n`[00:30]` and [00:30]')
  assert.equal(blocks[0].text, '[00:30]')
  assert.deepEqual(blocks[1].tokens, [
    { type: 'code', value: '[00:30]' },
    { type: 'text', value: ' and ' },
    { type: 'timestamp', seconds: 30, label: '00:30' },
  ])
  assert.equal(Number.isNaN(toSeconds('02:99')), true)
  assert.equal(linkifyTimestamps('[02:99]'), '[02:99]')
})

test('linkifyTimestamps converts bare timestamps to links', () => {
  assert.equal(
    linkifyTimestamps('[00:30] What I am holding'),
    '[00:30](#video-t=30) What I am holding',
  )
})

test('linkifyTimestamps preserves existing links', () => {
  const source = '[00:30](#video-t=30)'
  assert.equal(linkifyTimestamps(source), source)
})

test('parseInline handles bold, code, and timestamps', () => {
  assert.deepEqual(parseInline('**Key point** and `code` at [00:30](#video-t=30)'), [
    { type: 'strong', value: 'Key point' },
    { type: 'text', value: ' and ' },
    { type: 'code', value: 'code' },
    { type: 'text', value: ' at ' },
    { type: 'timestamp', seconds: 30, label: '00:30' },
  ])
})

test('parseInline recognizes ordinary links', () => {
  assert.deepEqual(parseInline('[Official site](https://example.com)'), [
    { type: 'link', href: 'https://example.com', label: 'Official site' },
  ])
})

test('parseInline returns a single token for plain text', () => {
  assert.deepEqual(parseInline('Plain text'), [{ type: 'text', value: 'Plain text' }])
})

test('parseBlocks recognizes heading levels', () => {
  const blocks = parseBlocks('# Level one\n\n## Level two\n\n### Level three')
  assert.deepEqual(
    blocks.map((block) => [block.type, block.level]),
    [
      ['heading', 1],
      ['heading', 2],
      ['heading', 3],
    ],
  )
})

test('parseBlocks distinguishes ordered and unordered lists', () => {
  const blocks = parseBlocks('- Alpha\n- Beta\n\n1. Gamma\n2. Delta')
  assert.equal(blocks.length, 2)
  assert.equal(blocks[0].ordered, false)
  assert.equal(blocks[1].ordered, true)
  assert.deepEqual(blocks[0].items, [
    [{ type: 'text', value: 'Alpha' }],
    [{ type: 'text', value: 'Beta' }],
  ])
})

test('parseBlocks merges multiline quotes', () => {
  const [block] = parseBlocks('> First line\n> Second line')
  assert.equal(block.type, 'quote')
  assert.deepEqual(block.tokens, [{ type: 'text', value: 'First line Second line' }])
})

test('parseBlocks parses fenced code', () => {
  const [block] = parseBlocks('```js\nconst a = 1\n```')
  assert.deepEqual(block, { type: 'code', language: 'js', text: 'const a = 1' })
})

test('parseBlocks reads unclosed fences to the end', () => {
  const [block] = parseBlocks('```\nUnclosed content')
  assert.equal(block.type, 'code')
  assert.equal(block.text, 'Unclosed content')
})

test('parseBlocks recognizes horizontal rules', () => {
  assert.deepEqual(parseBlocks('---'), [{ type: 'hr' }])
})

test('parseBlocks merges consecutive text lines', () => {
  const blocks = parseBlocks('First line\nSecond line')
  assert.equal(blocks.length, 1)
  assert.deepEqual(blocks[0].tokens, [{ type: 'text', value: 'First line Second line' }])
})

test('groupSections places content before headings in intro', () => {
  const { intro, sections } = groupSections(parseBlocks('> Notice\n\n## Key conclusions\n- Alpha'))
  assert.equal(intro.length, 1)
  assert.equal(intro[0].type, 'quote')
  assert.equal(sections.length, 1)
  assert.deepEqual(sections[0].title.tokens, [{ type: 'text', value: 'Key conclusions' }])
})

test('groupSections splits cards at second- and third-level headings', () => {
  const { sections } = groupSections(parseBlocks('## Alpha\n- 1\n\n## Beta\n- 2\n\n### Gamma\n- 3'))
  assert.deepEqual(
    sections.map((section) => section.title.tokens[0].value),
    ['Alpha', 'Beta', 'Gamma'],
  )
  assert.equal(sections[2].blocks.length, 1)
})

test('groupSections keeps level-one headings in intro', () => {
  const { intro, sections } = groupSections(parseBlocks('# Main title\n\n## Card'))
  assert.equal(intro[0].type, 'heading')
  assert.equal(sections.length, 1)
})

// The backend also uses ## for document titles; headings without bodies must not create empty cards.
test('groupSections marks headings without bodies as titleOnly', () => {
  const { sections } = groupSections(
    parseBlocks('## Apple Event Highlights\n\n## Key conclusions\n- Alpha'),
  )
  assert.equal(sections[0].titleOnly, true)
  assert.equal(sections[1].titleOnly, false)
})

test('100 minute timestamps remain clickable', () => {
  assert.equal(parseInline('[100:00]')[0].type, 'timestamp')
})
