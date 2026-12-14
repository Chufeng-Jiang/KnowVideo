import test from 'node:test'
import assert from 'node:assert/strict'
import { ref } from 'vue'
import { useMediaLibrary } from './useMediaLibrary.js'

const response = (data) => ({ ok: true, status: 200, json: async () => data })
function setup(t, request, options = {}) {
  const currentUser = ref({ id: 1 })
  const library = useMediaLibrary({
    currentUser,
    request,
    captureSession: () => () => true,
    ...options,
  })
  t.after(() => library.disposeLibrary())
  return { ...library, currentUser }
}

test('superseding requests abort old work and reject late responses', async (t) => {
  const pending = []
  const lib = setup(t, (url, options) => {
    const task = Promise.withResolvers()
    pending.push({ ...task, url, ...options })
    return task.promise
  })
  const old = lib.fetchList()
  const latest = lib.fetchList()
  assert.equal(pending[0].signal.aborted, true)
  pending[1].resolve(response([{ id: 2, filename: 'new.mp4' }]))
  await latest
  pending[0].resolve(response([{ id: 1, filename: 'old.mp4' }]))
  await old
  assert.deepEqual(
    lib.list.value.map((x) => x.id),
    [2],
  )
  assert.equal(lib.listLoading.value, false)
})

test('search changes invalidate immediately and debounce to the final query', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  const calls = []
  const pending = Promise.withResolvers()
  const lib = setup(t, (url, options) => {
    calls.push({ url, ...options })
    return calls.length === 1 ? pending.promise : Promise.resolve(response([]))
  })
  const old = lib.fetchList()
  lib.searchQuery.value = 'first'
  assert.equal(calls[0].signal.aborted, true)
  lib.searchQuery.value = 'final'
  pending.resolve(response([{ id: 1, filename: 'first.mp4' }]))
  await old
  assert.deepEqual(lib.list.value, [])
  t.mock.timers.tick(249)
  assert.equal(calls.length, 1)
  t.mock.timers.tick(1)
  await Promise.resolve()
  assert.equal(calls.length, 2)
  assert.equal(new URL(calls[1].url, 'http://test').searchParams.get('query'), 'final')
})

test('reset and dispose cancel scheduled searches and in-flight requests', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  const pending = Promise.withResolvers()
  const calls = []
  const lib = setup(t, (url, options) => {
    calls.push(options)
    return pending.promise
  })
  const run = lib.fetchList()
  lib.searchQuery.value = 'pending'
  lib.resetLibrary()
  t.mock.timers.tick(500)
  pending.resolve(response([{ id: 9 }]))
  await run
  assert.equal(calls.length, 1)
  assert.equal(calls[0].signal.aborted, true)
  assert.deepEqual(lib.list.value, [])
  assert.equal(lib.hasMore.value, false)
  assert.equal(lib.listLoading.value, false)
  lib.searchQuery.value = 'disposed'
  lib.disposeLibrary()
  t.mock.timers.tick(500)
  await lib.fetchList()
  assert.equal(calls.length, 1)
})

test('pagination uses the last ID, prevents overlap and ignores duplicate clicks', async (t) => {
  const calls = []
  const pending = Promise.withResolvers()
  const lib = setup(t, (url) => {
    calls.push(url)
    return calls.length === 1
      ? Promise.resolve(response(Array.from({ length: 24 }, (_, i) => ({ id: 100 - i }))))
      : pending.promise
  })
  await lib.fetchList()
  assert.equal(lib.hasMore.value, true)
  const more = lib.fetchList({ more: true })
  await lib.fetchList({ more: true })
  assert.equal(calls.length, 2)
  assert.equal(new URL(calls[1], 'http://test').searchParams.get('before'), '77')
  pending.resolve(response([{ id: 77 }, { id: 76 }]))
  await more
  assert.equal(lib.list.value.length, 25)
  assert.equal(lib.hasMore.value, false)
})

test('a different auth session cannot populate the library', async (t) => {
  let active = true
  const pending = Promise.withResolvers()
  const lib = setup(t, () => pending.promise, { captureSession: () => () => active })
  const run = lib.fetchList()
  active = false
  lib.currentUser.value = { id: 2 }
  lib.resetLibrary()
  pending.resolve(response([{ id: 99 }]))
  await run
  assert.deepEqual(lib.list.value, [])
  assert.equal(lib.listError.value, '')
})

test('malformed responses show an error and a later retry can recover', async (t) => {
  let data = {}
  const notices = []
  const lib = setup(t, async () => response(data), { showMsg: (text) => notices.push(text) })
  await lib.fetchList({ notify: true })
  assert.notEqual(lib.listError.value, '')
  assert.equal(notices.length, 1)
  assert.equal(lib.listLoading.value, false)
  data = [{ id: 1 }]
  await lib.fetchList()
  assert.equal(lib.listError.value, '')
  assert.equal(lib.list.value.length, 1)
})
