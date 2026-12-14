import test from 'node:test'
import assert from 'node:assert/strict'
import { ref, effectScope } from 'vue'
import { useVideoPlayback } from './useVideoPlayback.js'
function setup(t, request) {
  const sidebar = ref({
    mediaId: 7,
    visible: true,
    type: 'ai',
    playbackUrl: '',
    playbackError: '',
    playbackLoading: false,
  })
  const scope = effectScope()
  const api = scope.run(() =>
    useVideoPlayback({ sidebar, request, captureSession: () => () => true }),
  )
  t.after(() => {
    api.cancelPlayback()
    scope.stop()
  })
  return { ...api, sidebar }
}
const result = (url) => ({ ok: true, text: async () => url })
test('the latest playback request wins for the same panel', async (t) => {
  const calls = []
  const p = setup(t, (_, o) => {
    const task = Promise.withResolvers()
    calls.push({ ...task, ...o })
    return task.promise
  })
  const old = p.loadPlayback(7)
  const latest = p.loadPlayback(7)
  assert.equal(calls[0].signal.aborted, true)
  calls[1].resolve(result('/latest'))
  await latest
  calls[0].resolve(result('/old'))
  await old
  assert.equal(p.sidebar.value.playbackUrl, '/latest')
  assert.equal(p.sidebar.value.playbackLoading, false)
})
test('closing aborts loading and ignores late addresses after reopening', async (t) => {
  const pending = Promise.withResolvers()
  let signal
  const p = setup(t, (_, o) => {
    signal = o.signal
    return pending.promise
  })
  const done = p.loadPlayback(7)
  p.sidebar.value.visible = false
  assert.equal(signal.aborted, true)
  assert.equal(p.sidebar.value.playbackLoading, false)
  p.sidebar.value.visible = true
  pending.resolve(result('/late'))
  await done
  assert.equal(p.sidebar.value.playbackUrl, '')
  assert.equal(p.sidebar.value.playbackError, '')
})
test('media switching invalidates old requests and retries recover failures', async (t) => {
  const pending = Promise.withResolvers()
  let calls = 0
  let signal
  const p = setup(t, (_, o) => {
    calls++
    signal = o.signal
    if (calls === 1) return pending.promise
    if (calls === 2) return Promise.resolve({ ok: false, text: async () => 'Unavailable' })
    return Promise.resolve(result('/recovered'))
  })
  const old = p.loadPlayback(7)
  p.sidebar.value.mediaId = 8
  assert.equal(signal.aborted, true)
  pending.resolve(result('/old'))
  await old
  await p.retryPlayback()
  assert.equal(p.sidebar.value.playbackError, 'Unavailable')
  await p.retryPlayback()
  assert.equal(p.sidebar.value.playbackUrl, '/recovered')
  assert.equal(p.sidebar.value.playbackError, '')
})
