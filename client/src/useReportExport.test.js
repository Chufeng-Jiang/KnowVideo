import assert from 'node:assert/strict'
import test from 'node:test'
import { ref } from 'vue'
import { useReportExport } from './useReportExport.js'

test('clipboard fallback removes its temporary element when copying throws', async (t) => {
  let removed = false
  t.mock.method(globalThis, 'setTimeout', () => 0)
  const oldDocument = globalThis.document
  globalThis.document = {
    createElement: () => ({
      style: {},
      setAttribute() {},
      select() {},
      remove() {
        removed = true
      },
    }),
    body: { appendChild() {} },
    execCommand() {
      throw new Error('copy unavailable')
    },
  }
  t.after(() => {
    globalThis.document = oldDocument
  })
  const messages = []
  const report = useReportExport({
    sidebar: ref({ type: 'ai', content: 'report' }),
    showMsg: (...args) => messages.push(args),
  })
  await report.copyResult()
  assert.equal(removed, true)
  assert.equal(messages[0][1], true)
})

test('exports sanitize filenames, preserve text and release blob URLs', async (t) => {
  const oldDocument = globalThis.document
  let anchor
  let blob
  let removed = false
  let revoked
  const timers = []
  t.mock.method(URL, 'createObjectURL', (value) => {
    blob = value
    return 'blob:report'
  })
  t.mock.method(URL, 'revokeObjectURL', (url) => {
    revoked = url
  })
  t.mock.method(globalThis, 'setTimeout', (callback) => {
    timers.push(callback)
  })
  globalThis.document = {
    createElement: () => {
      anchor = {
        click() {},
        remove() {
          removed = true
        },
      }
      return anchor
    },
    body: { appendChild() {} },
  }
  t.after(() => {
    globalThis.document = oldDocument
  })
  const sidebar = ref({ type: 'ai', title: 'Video Agent · lecture:one.mp4', content: '# Report' })
  const report = useReportExport({ sidebar, showMsg() {} })
  report.downloadResult()
  assert.equal(anchor.download, 'lecture_one.md')
  assert.equal(await blob.text(), '# Report')
  assert.match(blob.type, /markdown/)
  assert.equal(removed, true)
  assert.equal(revoked, undefined)
  timers.shift()()
  assert.equal(revoked, 'blob:report')
  sidebar.value.type = 'text'
  report.downloadResult()
  assert.equal(anchor.download, 'lecture_one.txt')
  assert.match(blob.type, /text\/plain/)
  timers.shift()()
})
