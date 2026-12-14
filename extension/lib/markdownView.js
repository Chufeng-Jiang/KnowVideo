/**
 * Render data structures from markdown.js into DOM nodes.
 *
 * Use createElement/textContent throughout; never concatenate HTML strings or use innerHTML.
 * Unlike the web renderer (marked plus allowlist filtering),
 * this approach prevents HTML injection by construction rather than relying on sanitization rules.
 */

import { groupSections, parseBlocks } from './markdown.js'

/**
 * Render analysis results.
 * @param {string} markdown Original result text from the backend
 * @param {{ onSeek?: (seconds: number) => void, document?: Document }} options
 * @returns {DocumentFragment}
 */
export function renderResult(markdown, { onSeek, document: doc = document } = {}) {
  const context = { doc, onSeek }
  const fragment = doc.createDocumentFragment()
  const { intro, sections } = groupSections(parseBlocks(markdown))

  for (const block of intro) fragment.append(renderBlock(block, context, { inIntro: true }))
  for (const section of sections) {
    fragment.append(
      section.titleOnly ? renderDocumentTitle(section, context) : renderCard(section, context),
    )
  }
  return fragment
}

/** A heading without a body is the document title; render it without an empty card. */
function renderDocumentTitle(section, context) {
  const heading = context.doc.createElement('h1')
  heading.className = 'result-title'
  heading.append(...renderInline(section.title.tokens, context))
  return heading
}

/** Section card: accent line, heading, and content. */
function renderCard(section, context) {
  const card = context.doc.createElement('section')
  card.className = 'card'

  const title = context.doc.createElement('h2')
  title.className = 'card-title'
  title.append(...renderInline(section.title.tokens, context))
  card.append(title)

  const body = context.doc.createElement('div')
  body.className = 'card-body'
  for (const block of section.blocks) body.append(renderBlock(block, context, { inIntro: false }))
  card.append(body)
  return card
}

function renderBlock(block, context, { inIntro }) {
  const { doc } = context
  switch (block.type) {
    // Level-one headings appear at the start as document titles, not cards.
    case 'heading': {
      const heading = doc.createElement(block.level === 1 ? 'h1' : 'h3')
      heading.className = block.level === 1 ? 'result-title' : 'sub-title'
      heading.append(...renderInline(block.tokens, context))
      return heading
    }
    case 'list': {
      const list = doc.createElement(block.ordered ? 'ol' : 'ul')
      for (const item of block.items) {
        const li = doc.createElement('li')
        li.append(...renderInline(item, context))
        list.append(li)
      }
      return list
    }
    // Render quoted result notices as callouts so verification warnings remain visible.
    case 'quote': {
      const callout = doc.createElement('div')
      callout.className = inIntro ? 'callout' : 'quote'
      callout.append(...renderInline(block.tokens, context))
      return callout
    }
    case 'code': {
      const pre = doc.createElement('pre')
      pre.className = 'code'
      const code = doc.createElement('code')
      code.textContent = block.text
      pre.append(code)
      return pre
    }
    case 'hr':
      return doc.createElement('hr')
    default: {
      const paragraph = doc.createElement('p')
      paragraph.append(...renderInline(block.tokens, context))
      return paragraph
    }
  }
}

function renderInline(tokens, context) {
  return tokens.map((token) => renderToken(token, context))
}

function renderToken(token, context) {
  const { doc, onSeek } = context
  switch (token.type) {
    case 'strong': {
      const strong = doc.createElement('strong')
      strong.textContent = token.value
      return strong
    }
    case 'em': {
      const emphasis = doc.createElement('em')
      emphasis.textContent = token.value
      return emphasis
    }
    case 'code': {
      const code = doc.createElement('code')
      code.textContent = token.value
      return code
    }
    // Use a button for timestamps: seeking is an action, not link navigation.
    case 'timestamp': {
      const button = doc.createElement('button')
      button.type = 'button'
      button.className = 'timestamp'
      button.dataset.seconds = String(token.seconds)
      button.textContent = token.label
      button.title = `Jump to ${token.label} in the video`
      if (onSeek) button.addEventListener('click', () => onSeek(token.seconds))
      else button.disabled = true
      return button
    }
    case 'link': {
      const link = doc.createElement('a')
      link.textContent = token.label
      // Allow only HTTP(S); model output may contain pseudo-protocols such as javascript:.
      if (/^https?:\/\//i.test(token.href || '')) {
        link.href = token.href
        link.target = '_blank'
        link.rel = 'noopener noreferrer'
      }
      return link
    }
    default: {
      const span = doc.createElement('span')
      span.textContent = token.value
      return span
    }
  }
}
