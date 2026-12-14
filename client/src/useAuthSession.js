import { ref } from 'vue'
import { apiRequest, clearAuthToken, hasAuthToken, setAuthToken } from './api.js'
import { createRequestScope } from './requestScope.js'

export function useAuthSession({
  currentUser,
  demo = false,
  showMsg,
  fetchList,
  resetApplication,
  onOpen = () => {},
  onClose = () => {},
  request = apiRequest,
}) {
  const requests = createRequestScope()
  const invalidateAuth = () => {
    requests.cancel()
    authLoading.value = false
  }
  const showAuthModal = ref(false)
  const authMode = ref('login')
  const authLoading = ref(false)
  const authMessage = ref('')
  const authError = ref(false)
  const authForm = ref({ username: '', password: '', nickname: '' })
  const openAuthModal = () => {
    if (showAuthModal.value) return
    onOpen()
    showAuthModal.value = true
    authMessage.value = ''
    authError.value = false
    authForm.value = { username: '', password: '', nickname: '' }
  }
  const closeAuthModal = () => {
    invalidateAuth()
    showAuthModal.value = false
    onClose()
  }
  const switchAuthMode = ({ keepMessage = false } = {}) => {
    invalidateAuth()
    authError.value = false
    authMode.value = authMode.value === 'login' ? 'register' : 'login'
    if (!keepMessage) authMessage.value = ''
  }
  const handleAuth = async () => {
    if (authLoading.value) return
    if (!authForm.value.username || !authForm.value.password) {
      authMessage.value = 'Please enter your username and password'
      authError.value = true
      return
    }
    authLoading.value = true
    authMessage.value = ''
    const pending = requests.begin()
    const mode = authMode.value
    const endpoint = mode === 'login' ? '/user/login' : '/user/register'
    try {
      const res = await request(endpoint, {
        method: 'POST',
        signal: pending.signal,
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(authForm.value),
      })
      if (!pending.isCurrent()) return
      if (!res.ok) {
        const message = await res.text()
        if (!pending.isCurrent()) return
        authMessage.value = message || `Request failed (HTTP ${res.status})`
        authError.value = true
        return
      }
      const data = await res.json().catch(() => null)
      if (!pending.isCurrent()) return
      if (!data?.userInfo) {
        authMessage.value = 'Unexpected server response. Please try again later'
        authError.value = true
        return
      }
      if (mode === 'login') {
        setAuthToken(data.token)
        currentUser.value = data.userInfo
        localStorage.setItem('user', JSON.stringify(data.userInfo))
        closeAuthModal()
        showMsg(`Welcome back, ${data.userInfo.nickname}`)
        fetchList({ notify: true })
      } else {
        authMessage.value =
          'Registration complete. Your credentials are filled in; click Sign in to continue'
        authError.value = false
        switchAuthMode({ keepMessage: true })
      }
    } catch (e) {
      if (!pending.isCurrent()) return
      console.error(e)
      authMessage.value = e?.message || 'Network connection error'
      authError.value = true
    } finally {
      if (pending.isCurrent()) authLoading.value = false
      pending.finish()
    }
  }
  /** Use the same cleanup for sign-out and session expiry to keep cleared fields consistent. */
  const onExternalSession = (event) => {
    if (!['authToken', 'user', null].includes(event.key) || demo) return
    resetSessionState(false)
    const saved = localStorage.getItem('user')
    if (saved && hasAuthToken()) {
      try {
        currentUser.value = JSON.parse(saved)
        closeAuthModal()
        void fetchList()
      } catch {}
    }
  }
  const resetSessionState = (removeUser = true) => {
    resetApplication()
    invalidateAuth()
    currentUser.value = null
    if (removeUser) localStorage.removeItem('user')
  }

  const logout = () => {
    if (hasAuthToken()) {
      request('/user/logout', { method: 'POST' }).catch(() => {})
    }
    resetSessionState()
    clearAuthToken()
    showMsg('Signed out')
  }

  const handleAuthExpired = () => {
    resetSessionState()
    showMsg('Your session has expired. Please sign in again', true)
    openAuthModal()
  }

  const loadStoredUser = () => {
    const savedUser = localStorage.getItem('user')
    if (savedUser && hasAuthToken()) {
      try {
        currentUser.value = JSON.parse(savedUser)
      } catch (e) {}
    }
  }
  const disposeAuth = () => {
    requests.dispose()
    authLoading.value = false
  }
  return {
    showAuthModal,
    authMode,
    authLoading,
    authMessage,
    authError,
    authForm,
    openAuthModal,
    closeAuthModal,
    switchAuthMode,
    handleAuth,
    onExternalSession,
    logout,
    handleAuthExpired,
    loadStoredUser,
    disposeAuth,
  }
}
