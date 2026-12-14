import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { createRenderer, h, nextTick, ref } from 'vue'
import { compileScript, parse } from 'vue/compiler-sfc'
import { createSidebarState } from './workspaceState.js'

async function componentModule(url) {
  const source = await readFile(url, 'utf8')
  const { descriptor } = parse(source)
  let compiled = compileScript(descriptor, { id: url.pathname, inlineTemplate: true }).content
  const imports = [...compiled.matchAll(/from (['"])([^'"]+)\1/g)]
  for (const match of imports) {
    const specifier = match[2]
    const resolved = specifier.endsWith('.vue')
      ? await componentModule(new URL(specifier, url))
      : specifier.startsWith('.')
        ? new URL(specifier, url).href
        : import.meta.resolve(specifier)
    compiled = compiled.replace(match[0], 'from ' + JSON.stringify(resolved))
  }
  return 'data:text/javascript;base64,' + Buffer.from(compiled).toString('base64')
}
const { default: AnalysisPanel } = await import(
  await componentModule(new URL('./components/AnalysisPanel.vue', import.meta.url))
)

// A Vue host renderer exercises real component updates without a browser or extra test dependency.
function host() {
  const element = (type, text = '') => ({
    type,
    text,
    tagName: type.toUpperCase(),
    props: {},
    children: [],
    parent: null,
    addEventListener() {},
    removeEventListener() {},
  })
  const remove = (node) => {
    if (node.parent) node.parent.children.splice(node.parent.children.indexOf(node), 1)
  }
  const insert = (node, parent, anchor = null) => {
    remove(node)
    node.parent = parent
    const index = anchor ? parent.children.indexOf(anchor) : -1
    parent.children.splice(index < 0 ? parent.children.length : index, 0, node)
  }
  const renderer = createRenderer({
    createElement: element,
    createText: (text) => element('text', text),
    createComment: (text) => element('comment', text),
    setText: (node, text) => {
      node.text = text
    },
    setElementText: (node, text) => {
      node.text = text
      node.children = []
    },
    patchProp: (node, key, previous, value) => {
      node.props[key] = value
    },
    parentNode: (node) => node.parent,
    nextSibling: (node) => node.parent?.children[node.parent.children.indexOf(node) + 1] || null,
    setScopeId: () => {},
    insertStaticContent: (content, parent, anchor) => {
      const node = element('static', content)
      insert(node, parent, anchor)
      return [node, node]
    },
    insert,
    remove,
  })
  return { ...renderer, root: element('root') }
}

const descendants = (node) => [node, ...node.children.flatMap(descendants)]

test('analysis panel preserves actions, busy states, video refs and parent focus handling', async () => {
  const state = ref({
    ...createSidebarState(),
    visible: true,
    title: 'Analysis',
    playbackUrl: 'video',
  })
  const calls = []
  const refs = {}
  const props = {
    analysisModes: [],
    goalPresets: [],
    traceStages: [],
    loadingHeadline: 'Running',
    renderedMarkdown: '<p>Report</p>',
    transcriptMeta: '',
    panelRef: (node) => {
      refs.panel = node
    },
    bodyRef: (node) => {
      refs.body = node
    },
    playerRef: (node) => {
      refs.player = node
    },
  }
  for (const action of [
    'closeSidebar',
    'handlePlaybackError',
    'retryPlayback',
    'submitAgent',
    'startNewAnalysis',
    'copyResult',
    'downloadResult',
    'searchEvidence',
    'focusEvidence',
    'seekEvidence',
    'removePlanTask',
    'addPlanTask',
    'cancelPlanEdit',
    'rerunWithPlan',
    'startPlanEdit',
    'submitFollowUp',
    'sendFeedback',
    'trapPanelFocus',
  ])
    props[action] = (...args) => calls.push([action, ...args])
  const { createApp, root } = host()
  const app = createApp({ render: () => h(AnalysisPanel, { ...props, sidebar: state.value }) })
  app.mount(root)
  assert.equal(refs.panel.props.role, 'dialog')
  assert.equal(refs.player.props.src, 'video')
  assert.equal(refs.body.props.class, 'sidebar-body')
  const event = { currentTarget: refs.panel }
  refs.panel.props.onKeydown(event)
  assert.deepEqual(calls.pop(), ['trapPanelFocus', event, refs.panel])
  const button = (label) =>
    descendants(root).find((node) => node.type === 'button' && node.text.trim() === label)
  button('Start analysis').props.onClick()
  assert.deepEqual(calls.pop(), ['submitAgent'])
  state.value.mode = 'result'
  state.value.content = 'Report'
  state.value.followUp = 'Question'
  state.value.followUpLoading = true
  await nextTick()
  button('Copy results').props.onClick()
  assert.deepEqual(calls.pop(), ['copyResult'])
  assert.equal(button('Analyzing').props.disabled, true)
  state.value.playbackUrl = ''
  state.value.playbackError = 'Expired'
  await nextTick()
  assert.equal(refs.player, null)
  button('Reload').props.onClick()
  assert.deepEqual(calls.pop(), ['retryPlayback'])
  app.unmount()
  assert.equal(refs.panel, null)
  assert.equal(refs.body, null)
})
