import assert from 'node:assert/strict'
import test, { beforeEach } from 'node:test'
import { ref } from 'vue'
import { useAuthSession } from './useAuthSession.js'
import { hasAuthToken, setAuthToken, clearAuthToken } from './api.js'

beforeEach(() => {
  const values = new Map()
  globalThis.localStorage = {
    getItem: (key) => values.get(key) ?? null,
    setItem: (key, value) => values.set(key, value),
    removeItem: (key) => values.delete(key),
  }
  clearAuthToken()
})

function setup(request) {
  const currentUser = ref(null)
  const events = []
  const session = useAuthSession({
    currentUser,
    request,
    showMsg: (message) => events.push(message),
    fetchList: () => events.push('refresh'),
    resetApplication: () => events.push('reset'),
    onOpen: () => events.push('capture focus'),
    onClose: () => events.push('restore focus'),
  })
  session.openAuthModal()
  session.authForm.value = { username: 'user', password: 'password', nickname: 'User' }
  return { ...session, currentUser, events }
}

for (const action of ['closeAuthModal', 'switchAuthMode', 'disposeAuth', 'logout']) {
  test('late login cannot restore a session after ' + action, async () => {
    let resolve
    let signal
    const session = setup((url, options) => {
      signal = options.signal
      return new Promise((done) => {
        resolve = done
      })
    })
    const pending = session.handleAuth()
    session[action]()
    assert.equal(signal.aborted, true)
    resolve(Response.json({ token: 'late', userInfo: { id: 9 } }))
    await pending
    assert.equal(session.currentUser.value, null)
    assert.equal(hasAuthToken(), false)
    assert.equal(session.authLoading.value, false)
    assert.equal(session.events.includes('refresh'), false)
  })
}

test('registration preserves credentials then successful login stores session and restores focus', async () => {
  const requests = []
  const session = setup(async (url) => {
    requests.push(url)
    return Response.json({ token: 'token', userInfo: { id: 7, nickname: 'User' } })
  })
  session.switchAuthMode()
  await session.handleAuth()
  assert.equal(session.authMode.value, 'login')
  assert.equal(session.authLoading.value, false)
  assert.equal(session.authForm.value.username, 'user')
  assert.match(session.authMessage.value, /Registration complete/)
  assert.equal(hasAuthToken(), false)
  await session.handleAuth()
  assert.equal(session.currentUser.value.id, 7)
  assert.equal(hasAuthToken(), true)
  assert.equal(session.showAuthModal.value, false)
  assert.deepEqual(requests, ['/user/register', '/user/login'])
  assert.ok(session.events.includes('restore focus'))
  assert.ok(session.events.includes('refresh'))
})

test('external account changes reset old workspace and invalidate pending login', async () => {
  let resolve
  const session = setup(
    () =>
      new Promise((done) => {
        resolve = done
      }),
  )
  const pending = session.handleAuth()
  setAuthToken('external')
  localStorage.setItem('user', JSON.stringify({ id: 8 }))
  session.onExternalSession({ key: 'user' })
  resolve(Response.json({ token: 'old', userInfo: { id: 7 } }))
  await pending
  assert.equal(session.currentUser.value.id, 8)
  assert.deepEqual(session.events.slice(1), ['reset', 'restore focus', 'refresh'])
})
