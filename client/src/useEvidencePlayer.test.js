import test from 'node:test'
import assert from 'node:assert/strict'
import { ref, shallowRef } from 'vue'
import { useEvidencePlayer, formatEvidenceTime } from './useEvidencePlayer.js'
class Player extends EventTarget {
  readyState = 1
  duration = 100
  currentTime = 0
  plays = 0
  play() {
    this.plays++
    return Promise.resolve()
  }
  scrollIntoView() {}
}
function setup(t, options = {}) {
  const sidebar = ref({
    visible: true,
    type: 'ai',
    mediaId: 7,
    playbackUrl: '/video',
    evidenceResults: [{ startMs: 15000, snippet: 'original' }],
  })
  const videoPlayer = shallowRef(new Player())
  const api = useEvidencePlayer({
    sidebar,
    videoPlayer,
    showMsg() {},
    captureSession: () => () => true,
    ...options,
  })
  t.after(api.disposeEvidencePlayer)
  return { ...api, sidebar, videoPlayer }
}
test('only the latest pending seek runs after metadata arrives', (t) => {
  const p = setup(t)
  p.videoPlayer.value.readyState = 0
  p.seekVideo(12)
  p.seekVideo(40)
  p.videoPlayer.value.readyState = 1
  p.videoPlayer.value.dispatchEvent(new Event('loadedmetadata'))
  assert.equal(p.videoPlayer.value.currentTime, 40)
  assert.equal(p.videoPlayer.value.plays, 1)
})
test('closing and reopening cannot revive a pending seek', (t) => {
  const p = setup(t)
  p.videoPlayer.value.readyState = 0
  p.seekVideo(30)
  p.sidebar.value.visible = false
  p.sidebar.value.visible = true
  p.videoPlayer.value.readyState = 1
  p.videoPlayer.value.dispatchEvent(new Event('loadedmetadata'))
  assert.equal(p.videoPlayer.value.plays, 0)
})
test('source and player changes cancel pending metadata listeners', (t) => {
  const p = setup(t)
  const old = p.videoPlayer.value
  old.readyState = 0
  p.seekVideo(30)
  p.sidebar.value.playbackUrl = '/replacement'
  old.readyState = 1
  old.dispatchEvent(new Event('loadedmetadata'))
  assert.equal(old.plays, 0)
  old.readyState = 0
  p.seekVideo(50)
  p.videoPlayer.value = new Player()
  old.readyState = 1
  old.dispatchEvent(new Event('loadedmetadata'))
  assert.equal(old.plays, 0)
  assert.equal(p.videoPlayer.value.plays, 0)
})
test('seeks clamp timestamps and ignore invalid numbers', (t) => {
  const p = setup(t)
  p.seekVideo(-20)
  assert.equal(p.videoPlayer.value.currentTime, 0)
  p.seekVideo(500)
  assert.equal(p.videoPlayer.value.currentTime, 99.9)
  p.seekVideo(NaN)
  assert.equal(p.videoPlayer.value.plays, 2)
  assert.equal(formatEvidenceTime(6000000), '01:40:00')
  assert.equal(formatEvidenceTime(Infinity), '00:00')
})
test('detail requests deduplicate clicks and reuse expanded text', async (t) => {
  const pending = Promise.withResolvers()
  let calls = 0
  const p = setup(t, {
    request: () => {
      calls++
      return pending.promise
    },
  })
  const hit = p.sidebar.value.evidenceResults[0]
  const done = p.focusEvidence(hit)
  await p.focusEvidence(hit)
  assert.equal(calls, 1)
  pending.resolve({ ok: true, json: async () => ({ transcript: 'speech', ocrTexts: ['slide'] }) })
  await done
  assert.equal(hit.expanded, 'speech\nslide')
  assert.equal(hit.fetching, false)
  await p.focusEvidence(hit)
  assert.equal(calls, 1)
})
test('replaced results abort detail requests and reject late text', async (t) => {
  const pending = Promise.withResolvers()
  let signal
  const p = setup(t, {
    request: (_, o) => {
      signal = o.signal
      return pending.promise
    },
  })
  const old = p.sidebar.value.evidenceResults[0]
  const done = p.focusEvidence(old)
  p.sidebar.value.evidenceResults = [{ startMs: 15000 }]
  assert.equal(signal.aborted, true)
  assert.equal(old.fetching, false)
  pending.resolve({ ok: true, json: async () => ({ transcript: 'late' }) })
  await done
  assert.equal(old.expanded, undefined)
  assert.equal(p.sidebar.value.evidenceResults[0].expanded, undefined)
})
test('dispose aborts details and prevents future work', async (t) => {
  const pending = Promise.withResolvers()
  let signal
  let calls = 0
  const p = setup(t, {
    request: (_, o) => {
      calls++
      signal = o.signal
      return pending.promise
    },
  })
  const hit = p.sidebar.value.evidenceResults[0]
  const done = p.focusEvidence(hit)
  p.disposeEvidencePlayer()
  assert.equal(signal.aborted, true)
  pending.resolve({ ok: true, json: async () => ({ transcript: 'late' }) })
  await done
  await p.focusEvidence(hit)
  p.seekVideo(80)
  assert.equal(hit.expanded, undefined)
  assert.equal(calls, 1)
  assert.equal(p.videoPlayer.value.currentTime, 15)
})
test('failed details retain the snippet and permit retry', async (t) => {
  let ok = false
  const p = setup(t, {
    request: async () => ({ ok, json: async () => ({ transcript: 'recovered' }) }),
  })
  const hit = p.sidebar.value.evidenceResults[0]
  await p.focusEvidence(hit)
  assert.equal(hit.snippet, 'original')
  assert.equal(hit.fetching, false)
  ok = true
  await p.focusEvidence(hit)
  assert.equal(hit.expanded, 'recovered')
})
