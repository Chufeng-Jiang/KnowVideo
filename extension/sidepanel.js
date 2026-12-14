import { importVideo } from './lib/linkImport.js'
import { API_BASE, WEB_HOME } from './lib/config.js'
import { normalizeHttpUrl, isSameVideo, parseVideoUrl, withTimestamp } from './lib/urlParser.js'
import { consumeTaskStream } from './lib/sseParser.js'
import { renderResult } from './lib/markdownView.js'
import { ANALYSIS_STAGES, analysisStageLabelOf, analysisStageOf } from './lib/stageProgress.js'

const TASK_KEY = 'activeAnalysis'
const store = chrome.storage.session || chrome.storage.local
let importedMedia
async function forgetTask() {
  await store.remove(TASK_KEY)
}
const TOKEN_KEY = 'authToken'
const DEFAULT_GOAL =
  'Understand the core video content, extract key conclusions, and provide timestamped evidence and actionable suggestions'
const MAX_RECONNECT = 3
const STAGES = ANALYSIS_STAGES

const $ = (id) => document.getElementById(id)
const els = {
  topStatus: $('top-status'),
  notice: $('notice'),
  loginView: $('login-view'),
  loginForm: $('login-form'),
  loginUsername: $('login-username'),
  loginPassword: $('login-password'),
  loginSubmit: $('login-submit'),
  readyView: $('ready-view'),
  videoUrl: $('video-url'),
  grabBtn: $('grab-btn'),
  goal: $('goal'),
  mode: $('mode'),
  submitBtn: $('submit-btn'),
  runningView: $('running-view'),
  stageList: $('stage-list'),
  statusMessage: $('status-message'),
  result: $('result'),
  backBtn: $('back-btn'),
}

let onAuthExpired = () => {}
let streamController = null
let noticeTimer = null
let lastProgressStage = null
let operationVersion = 0
let sourceVideoUrl = ''

async function getToken() {
  const data = await chrome.storage.local.get(TOKEN_KEY)
  return data[TOKEN_KEY] || null
}

async function setToken(token) {
  await chrome.storage.local.set({ [TOKEN_KEY]: token })
}

async function clearToken() {
  await chrome.storage.local.remove(TOKEN_KEY)
  importedMedia = null
  await forgetTask()
}

function isEnvelope(payload) {
  return (
    payload !== null &&
    typeof payload === 'object' &&
    !Array.isArray(payload) &&
    typeof payload.code === 'number' &&
    'message' in payload
  )
}

function dataAsText(data) {
  if (data === null || data === undefined) return ''
  return typeof data === 'string' ? data : JSON.stringify(data)
}

function unwrap(response, envelope) {
  const payload = envelope.data ?? null
  return {
    ok: response.ok,
    status: response.status,
    headers: response.headers,
    json: async () => payload,
    text: async () => (response.ok ? dataAsText(payload) : envelope.message || ''),
  }
}

async function apiRequest(path, options = {}) {
  const headers = new Headers(options.headers || {})
  const token = await getToken()
  if (token) headers.set('Authorization', `Bearer ${token}`)

  let response
  try {
    response = await fetch(`${API_BASE}${path}`, {
      ...options,
      headers,
      signal: options.signal ?? AbortSignal.timeout(path.includes('upload-url') ? 600000 : 30000),
    })
  } catch (error) {
    if (error?.name === 'AbortError') throw error
    throw new Error(`Cannot connect to the backend (${API_BASE}). Start the server first`, {
      cause: error,
    })
  }
  if (
    response.status === 401 &&
    token &&
    token === (await getToken()) &&
    !path.startsWith('/user/')
  ) {
    await clearToken()
    onAuthExpired()
  }

  const contentType = response.headers.get('content-type') || ''
  if (!contentType.includes('application/json')) return response

  const text = await response.text()
  let envelope
  try {
    envelope = JSON.parse(text)
  } catch {}
  if (!isEnvelope(envelope))
    return new Response(text, {
      headers: response.headers,
      status: response.status,
      statusText: response.statusText,
    })
  return unwrap(response, envelope)
}

async function requestJson(path, options) {
  const response = await apiRequest(path, options)
  if (!response.ok) {
    const error = new Error((await response.text()) || `Request failed (HTTP ${response.status})`)
    error.status = response.status
    throw error
  }
  return response.json()
}

// Except for timeouts and rate limits, 4xx errors cannot recover through reconnection (same policy as the web client).
function isTerminalStatus(status) {
  return status >= 400 && status < 500 && status !== 408 && status !== 429
}

function showNotice(text, isError = false) {
  clearTimeout(noticeTimer)
  els.notice.textContent = text
  els.notice.classList.toggle('error', isError)
  els.notice.hidden = false
  if (!isError) {
    noticeTimer = setTimeout(() => {
      els.notice.hidden = true
    }, 4000)
  }
}

function showView(name) {
  $('logout').hidden = name === 'login'
  $('reconnect').hidden = true
  els.loginView.hidden = name !== 'login'
  els.readyView.hidden = name !== 'ready'
  els.runningView.hidden = name !== 'running'
}

function setBusy(busy) {
  els.submitBtn.disabled = busy
  els.grabBtn.disabled = busy
  els.loginSubmit.disabled = busy
}

function renderStageList() {
  els.stageList.replaceChildren(
    ...STAGES.map(([key, label]) => {
      const li = document.createElement('li')
      li.dataset.stage = key
      li.textContent = label
      return li
    }),
  )
}

function markStages(currentStage, failed = false) {
  const currentIndex = STAGES.findIndex(([key]) => key === currentStage)
  for (const li of els.stageList.children) {
    const index = STAGES.findIndex(([key]) => key === li.dataset.stage)
    li.classList.toggle('done', !failed && currentIndex >= 0 && index < currentIndex)
    li.classList.toggle('active', !failed && index === currentIndex)
    li.classList.toggle('failed', failed && index === currentIndex)
  }
}

function resetRunningView() {
  els.statusMessage.textContent = ''
  els.result.replaceChildren()
  els.result.className = 'result'
  els.backBtn.hidden = true
  lastProgressStage = null
  markStages(null)
  setTopStatus('')
}

function stopStream() {
  streamController?.abort()
  streamController = null
}

function setTopStatus(text) {
  els.topStatus.textContent = text
}

function finishRunning({ failed, text }) {
  els.result.replaceChildren()
  if (failed) {
    // Backend failure messages are plain text; insert text nodes without Markdown parsing.
    els.result.textContent = text
  } else {
    els.result.append(renderResult(text, { onSeek: seekTo }))
  }
  els.result.className = `result visible${failed ? ' failed' : ''}`
  els.statusMessage.textContent = ''
  els.backBtn.hidden = false
  setBusy(false)
  setTopStatus(failed ? 'Analysis failed' : 'Analysis complete')
}

/**
 * Clicking a result timestamp seeks the current tab to the corresponding video position.
 * First verify that the current tab still shows the analyzed video; the user may have navigated elsewhere.
 * Adding a t parameter to an unrelated page is meaningless and may replace content the user is viewing.
 */
async function seekTo(seconds) {
  try {
    const [tab] = await chrome.tabs.query({ active: true, currentWindow: true })
    if (!tab?.url || !isSameVideo(tab.url, sourceVideoUrl)) {
      showNotice('The current tab is not the analyzed video. Cannot seek', true)
      return
    }
    const target = withTimestamp(tab.url, seconds)
    if (!target) {
      showNotice('Cannot create a timestamp URL for this address', true)
      return
    }
    await chrome.tabs.update(tab.id, { url: target })
  } catch {
    showNotice('Cannot access the current tab. Reopen the video page and try again', true)
  }
}

function handleTaskEvent(event) {
  const { state, stage, message, result } = event
  const progressStage = analysisStageOf(stage)
  if (progressStage) {
    lastProgressStage = progressStage
    markStages(progressStage)
  }
  if (state === 'COMPLETED') {
    for (const li of els.stageList.children) {
      li.classList.remove('active', 'failed')
      li.classList.add('done')
    }
    stopStream()
    finishRunning({
      failed: false,
      text: typeof result === 'string' ? result : JSON.stringify(result, null, 2),
    })
  } else if (state === 'FAILED') {
    if (lastProgressStage) markStages(lastProgressStage, true)
    stopStream()
    finishRunning({ failed: true, text: message || 'Analysis failed. Please try again later' })
  } else {
    els.statusMessage.textContent =
      message || (state === 'QUEUED' ? 'Task accepted and queued…' : 'Analysis in progress…')
    const stageLabel = analysisStageLabelOf(stage)
    setTopStatus(stageLabel || 'Processing…')
  }
}

function sleep(delay, signal) {
  if (signal.aborted) return Promise.resolve()
  return new Promise((resolve) => {
    const timer = setTimeout(finish, delay)
    signal.addEventListener('abort', finish, { once: true })

    function finish() {
      clearTimeout(timer)
      signal.removeEventListener('abort', finish)
      resolve()
    }
  })
}

function startStream(mediaId, goal, mode) {
  stopStream()
  const controller = new AbortController()
  streamController = controller
  const isActive = () => streamController === controller && !controller.signal.aborted
  let attempt = 0,
    previousStage
  const params = new URLSearchParams({ id: String(mediaId), goal, mode })

  const run = async () => {
    while (isActive() && attempt < MAX_RECONNECT) {
      try {
        const response = await apiRequest(`/analysis/analysis-events?${params}`, {
          headers: { Accept: 'text/event-stream' },
          signal: controller.signal,
        })
        if (!isActive()) {
          await response.body?.cancel().catch(() => {})
          return
        }
        if (!response.ok) {
          const error = new Error(
            (await response.text()) || `Event stream connection failed (HTTP ${response.status})`,
          )
          if (!isActive()) return
          if (isTerminalStatus(response.status)) {
            finishRunning({ failed: true, text: error.message })
            return
          }
          throw error
        }
        if (!response.headers.get('content-type')?.match(/^text\/event-stream(?:\s*;|$)/i)) {
          await response.body?.cancel().catch(() => {})
          throw new Error('The server returned no event stream. Check the backend address')
        }
        if (!response.body) throw new Error('The server returned no event stream')
        const terminal = await consumeTaskStream(
          response.body,
          (event) => {
            if (!isActive()) return
            if (previousStage && event.stage && previousStage !== event.stage) attempt = 0
            if (event.stage) previousStage = event.stage
            handleTaskEvent(event)
          },
          controller.signal,
        )
        if (terminal) return
      } catch (error) {
        if (!isActive() || error?.name === 'AbortError') return
      }
      if (!isActive() || ++attempt >= MAX_RECONNECT) break
      const delay = Math.min(15000, 1000 * 2 ** (attempt - 1))
      els.statusMessage.textContent = `Disconnected. Reconnecting in ${Math.round(delay / 1000)} s (attempt ${attempt})…`
      await sleep(delay, controller.signal)
    }
    if (isActive()) {
      els.statusMessage.textContent = 'Disconnected. The background task may still be running'
      setTopStatus('Disconnected')
      $('reconnect').hidden = false
      $('reconnect').onclick = () => {
        $('reconnect').hidden = true
        startStream(mediaId, goal, mode)
      }
      els.backBtn.hidden = false
    }
  }

  run().catch((error) => {
    if (isActive())
      finishRunning({
        failed: true,
        text: error.message || 'Task connection failed. Please try again later',
      })
  })
}

async function prefillFromActiveTab() {
  const [tab] = await chrome.tabs.query({ active: true, currentWindow: true })
  if (!tab?.url) return null
  const parsed = parseVideoUrl(tab.url)
  return parsed.ok ? parsed.url : null
}

async function enterReadyView({ silentPrefill = false } = {}) {
  const version = operationVersion
  const previousUrl = els.videoUrl.value
  showView('ready')
  if (!els.goal.value) els.goal.value = DEFAULT_GOAL
  try {
    const url = await prefillFromActiveTab()
    if (version !== operationVersion || els.readyView.hidden || els.videoUrl.value !== previousUrl)
      return
    if (url) {
      els.videoUrl.value = url
      if (!silentPrefill) showNotice('Captured the current video URL')
    } else if (!silentPrefill) {
      showNotice('Could not identify a video URL on this page. Please paste it manually', true)
    }
  } catch {
    if (version === operationVersion && !silentPrefill) {
      showNotice('Cannot read the current tab. Please paste the video URL manually', true)
    }
  }
}

async function submitAnalysis() {
  if (els.submitBtn.disabled) return
  const url = normalizeHttpUrl(els.videoUrl.value)
  const goal = els.goal.value.trim()
  if (!url) {
    showNotice('Please enter a valid HTTP/HTTPS video URL', true)
    return
  }
  if (!goal) {
    showNotice('Please enter an analysis goal', true)
    return
  }
  if (goal.length > 500) {
    showNotice('Analysis goal must not exceed 500 characters', true)
    return
  }
  const version = ++operationVersion
  sourceVideoUrl = url
  els.videoUrl.value = url
  setBusy(true)
  showView('running')
  resetRunningView()
  setTopStatus('Processing…')
  els.statusMessage.textContent = 'Registering video URL…'
  try {
    const form = new FormData()
    form.append('url', url)
    const media =
      importedMedia?.url === url
        ? importedMedia
        : await importVideo(requestJson, form, () => version === operationVersion)
    if (version !== operationVersion) return
    const mediaId = media?.id
    if (!mediaId) throw new Error('The backend returned no video ID; analysis cannot be submitted')

    importedMedia = { url, id: mediaId }
    await store.set({ [TASK_KEY]: { mediaId, url, goal, pending: true } })
    if (version !== operationVersion) return
    els.statusMessage.textContent = 'Submitting analysis task…'
    let mode = els.mode.value || 'AUTO'
    if (mode === 'AUTO') {
      try {
        const decision = await requestJson('/analysis/route', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ goal }),
        })
        mode = decision?.mode || 'GENERAL'
      } catch (error) {
        if (version !== operationVersion || error.status === 401) return
        // Fall back to General if routing is unavailable, preserving analysis as documented in README.
        mode = 'GENERAL'
      }
    }
    if (version !== operationVersion) return

    const params = new URLSearchParams({ id: String(mediaId), goal, mode })
    const response = await apiRequest(`/analysis/ai?${params}`, { method: 'POST' })
    const message = await response.text()
    if (version !== operationVersion) return
    if (response.ok || response.status === 409) {
      // Use SSE for stages and terminal state for 202 accepted, 200 existing result, and 409 task already running.
      els.statusMessage.textContent = 'Task submitted. Waiting for the Agent pipeline…'
      await store.set({ [TASK_KEY]: { mediaId, url, goal, mode } })
      if (version === operationVersion) startStream(mediaId, goal, mode)
    } else {
      if (response.status === 404) {
        importedMedia = null
        await forgetTask()
      }
      showView('ready')
      setBusy(false)
      showNotice(message || 'Submission failed', true)
    }
  } catch (error) {
    if (version !== operationVersion) return
    showView('ready')
    setBusy(false)
    showNotice(error.message || String(error), true)
  }
}

async function handleLogin(event) {
  event.preventDefault()
  if (els.loginSubmit.disabled) return
  const username = els.loginUsername.value.trim()
  const password = els.loginPassword.value
  if (!username || !password) {
    showNotice('Please enter your username and password', true)
    return
  }
  setBusy(true)
  const version = ++operationVersion
  try {
    const data = await requestJson('/user/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username, password }),
    })
    if (version !== operationVersion) return
    if (!data?.token) throw new Error('The sign-in endpoint returned no valid token')
    await setToken(data.token)
    els.loginPassword.value = ''
    await enterReadyView({ silentPrefill: true })
  } catch (error) {
    showNotice(error.message || String(error), true)
  } finally {
    setBusy(false)
  }
}

async function init() {
  renderStageList()
  $('web-home').href = WEB_HOME
  $('logout').addEventListener('click', async () => {
    operationVersion++
    stopStream()
    const token = await getToken()
    await clearToken()
    if (token)
      void fetch(API_BASE + '/user/logout', {
        method: 'POST',
        headers: { Authorization: 'Bearer ' + token },
      }).catch(() => {})
    setBusy(false)
    resetRunningView()
    els.goal.value = ''
    els.videoUrl.value = ''
    els.loginPassword.value = ''
    setTopStatus('')
    showView('login')
  })
  onAuthExpired = () => {
    operationVersion += 1
    stopStream()
    setBusy(false)
    showView('login')
    showNotice('Your session has expired. Please sign in again', true)
  }

  els.loginForm.addEventListener('submit', handleLogin)
  els.grabBtn.addEventListener('click', () => enterReadyView())
  els.submitBtn.addEventListener('click', submitAnalysis)
  els.backBtn.addEventListener('click', () => {
    void forgetTask()
    operationVersion += 1
    stopStream()
    setBusy(false)
    showView('ready')
  })

  if (await getToken()) {
    const task = (await store.get(TASK_KEY))[TASK_KEY]
    if (task?.mediaId) {
      sourceVideoUrl = task.url
      els.videoUrl.value = task.url
      els.goal.value = task.goal
      importedMedia = { url: task.url, id: task.mediaId }
      if (task.pending) {
        showView('ready')
        return
      }
      els.mode.value = task.mode
      showView('running')
      setBusy(true)
      resetRunningView()
      startStream(task.mediaId, task.goal, task.mode)
      return
    }
    await enterReadyView({ silentPrefill: true })
  } else {
    showView('login')
  }
}

init().catch((error) =>
  showNotice(error.message || 'Initialization failed. Please reopen the extension', true),
)
