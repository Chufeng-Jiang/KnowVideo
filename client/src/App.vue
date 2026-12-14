<template>
  <div class="app-stage">
    <div class="ambient-noise"></div>
    <div class="ambient-glow"></div>

    <header class="navbar">
      <div class="nav-content">
        <div class="brand">
          <span class="brand-do">Know</span>
          <span class="brand-video">Vedio</span>
          <span class="beta-badge">PRO</span>
        </div>

        <div class="nav-controls">
          <button v-if="!currentUser" class="auth-btn" @click="openAuthModal">
            <span class="btn-icon">
              <svg
                width="16"
                height="16"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="2"
                stroke-linecap="round"
                stroke-linejoin="round"
              >
                <path d="M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2"></path>
                <circle cx="12" cy="7" r="4"></circle>
              </svg>
            </span>
            Sign in / Sign up
          </button>

          <div v-else class="user-profile">
            <span class="user-name">:: {{ currentUser.nickname }} ::</span>
            <button class="logout-btn" @click="logout" title="Sign out" aria-label="Sign out">
              <svg
                width="16"
                height="16"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="2"
              >
                <path d="M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4"></path>
                <polyline points="16 17 21 12 16 7"></polyline>
                <line x1="21" y1="12" x2="9" y2="12"></line>
              </svg>
            </button>
          </div>

          <div
            class="status-pill"
            :class="{ 'is-active': uploading }"
            role="status"
            aria-live="polite"
          >
            <div class="status-dot"></div>
            <span class="status-text">{{ systemStatusText }}</span>
          </div>
        </div>
      </div>
    </header>

    <main class="main-container">
      <section class="hero-section">
        <h1 class="slogan-main">DECODE YOUR VIDEO</h1>
        <p class="slogan-sub">Reimagine video · Powered by AI</p>

        <UploadPanel
          v-model="videoUrl"
          :uploading="uploading"
          :upload-progress="uploadProgress"
          :cancellable="!!uploadAbort"
          :resume-hint="resumeHint"
          @select="startUpload"
          @import-url="handleUrlUpload"
          @cancel="cancelUpload"
          @resume="resumeUpload"
          @discard="discardResumableUpload"
        />
        <transition name="toast-pop">
          <div
            v-if="message"
            class="notification-bar"
            :class="{ error: messageIsError }"
            :role="messageIsError ? 'alert' : 'status'"
            :aria-live="messageIsError ? 'assertive' : 'polite'"
            :title="messageIsError ? 'Click to dismiss this message' : null"
            @click="dismissMessage"
          >
            {{ message }}
          </div>
        </transition>
      </section>

      <button v-if="audioDownload" class="cyber-btn" @click="audioDownload.abort()">
        Cancel audio download {{ audioBytes ? formatBytes(audioBytes) : '' }}
      </button>
      <section v-if="list.length > 0 || searchQuery" class="workspace-section">
        <div class="section-header">
          <div class="library-title">
            <h3>Video library</h3>
            <div class="count-chip">{{ list.length }} videos loaded</div>
          </div>
          <label class="library-search">
            <svg
              width="17"
              height="17"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="2"
              stroke-linecap="round"
            >
              <circle cx="11" cy="11" r="8"></circle>
              <line x1="21" y1="21" x2="16.65" y2="16.65"></line>
            </svg>
            <input
              v-model="searchQuery"
              type="search"
              placeholder="Search videos by name"
              aria-label="Search videos by name"
            />
          </label>
        </div>
        <div class="card-grid">
          <MediaCard
            v-for="item in visibleList"
            :key="item.id"
            :item="item"
            :task="activeTaskByMedia.get(String(item.id))"
            :deleting="deletingId === item.id"
            @delete="deleteItem"
            @download="downloadAudio"
            @transcribe="transcribe"
            @analyze="openAgent"
          />
        </div>
        <button
          v-if="hasMore"
          class="cyber-btn"
          type="button"
          :disabled="listLoading"
          @click="fetchList({ more: true })"
        >
          Load more
        </button>
        <div v-if="visibleList.length === 0" class="library-empty">
          <p>No results for “{{ searchQuery }}”</p>
          <button type="button" @click="searchQuery = ''">Clear search</button>
        </div>
      </section>

      <div
        v-if="currentUser && (listError || (!list.length && !searchQuery))"
        class="library-empty"
        role="status"
      >
        <p>
          {{
            listLoading
              ? 'Loading video library…'
              : listError ||
                'No videos yet. Upload a local file or paste a video URL to start analyzing.'
          }}
        </p>
        <button
          v-if="listError"
          type="button"
          :disabled="listLoading"
          @click="fetchList({ notify: true })"
        >
          Reload
        </button>
      </div>

      <div class="sidebar-backdrop" v-if="sidebar.visible" @click="closeSidebar"></div>
      <AnalysisPanel
        :sidebar="sidebar"
        :analysis-modes="analysisModes"
        :goal-presets="goalPresets"
        :trace-stages="traceStages"
        :loading-headline="loadingHeadline"
        :rendered-markdown="renderedMarkdown"
        :transcript-meta="transcriptMeta"
        :close-sidebar="closeSidebar"
        :handle-playback-error="handlePlaybackError"
        :retry-playback="retryPlayback"
        :submit-agent="submitAgent"
        :start-new-analysis="startNewAnalysis"
        :copy-result="copyResult"
        :download-result="downloadResult"
        :search-evidence="searchEvidence"
        :focus-evidence="focusEvidence"
        :seek-evidence="seekEvidence"
        :remove-plan-task="removePlanTask"
        :add-plan-task="addPlanTask"
        :cancel-plan-edit="cancelPlanEdit"
        :rerun-with-plan="rerunWithPlan"
        :start-plan-edit="startPlanEdit"
        :submit-follow-up="submitFollowUp"
        :send-feedback="sendFeedback"
        :trap-panel-focus="trapPanelFocus"
        :panel-ref="setPanelElement"
        :body-ref="setBodyElement"
        :player-ref="setPlayerElement"
      />

      <AuthDialog
        v-if="showAuthModal"
        v-model="authForm"
        :auth-mode="authMode"
        :auth-error="authError"
        :auth-message="authMessage"
        :auth-loading="authLoading"
        :trap-panel-focus="trapPanelFocus"
        @close="closeAuthModal"
        @submit="handleAuth"
        @switch="switchAuthMode()"
      />
    </main>
  </div>
</template>

<script setup>
import { useEvidencePlayer } from './useEvidencePlayer.js'
import { useMediaLibrary } from './useMediaLibrary.js'
import { useAudioDownload } from './useAudioDownload.js'
import { formatBytes } from './chunkUpload.js'
import UploadPanel from './components/UploadPanel.vue'
import AnalysisPanel from './components/AnalysisPanel.vue'
import { useReportExport } from './useReportExport.js'
import { useAuthSession } from './useAuthSession.js'
import { useVideoUpload } from './useVideoUpload.js'
import AuthDialog from './components/AuthDialog.vue'
import { computed, nextTick, ref, watch, onMounted, onUnmounted } from 'vue'
import { apiRequest, captureAuthSession } from './api'
import { DEMO_ITEM } from './demoData'
import { createTaskStreams } from './taskEvents'
import { useAnalysisWorkspace } from './useAnalysisWorkspace'
import MediaCard from './components/MediaCard.vue'

// --- Variable definitions ---
const DEMO_MODE = new URLSearchParams(window.location.search).has('demo')
const MESSAGE_TIMEOUT_MS = 4000
const message = ref('')
const messageIsError = ref(false)
const videoPlayer = ref(null)
const sidebarPanel = ref(null)
const sidebarBody = ref(null)
const setPanelElement = (element) => {
  sidebarPanel.value = element
}
const setBodyElement = (element) => {
  sidebarBody.value = element
}
const setPlayerElement = (element) => {
  videoPlayer.value = element
}

const deletingId = ref(null)
const isOffline = ref(typeof navigator !== 'undefined' && navigator.onLine === false)
const activeTasks = ref([])
const elapsedSeconds = ref(0)
const currentUser = ref(null)
const {
  list,
  listLoading,
  listError,
  searchQuery,
  visibleList,
  hasMore,
  fetchList,
  invalidateList,
  resetLibrary,
  disposeLibrary,
} = useMediaLibrary({
  currentUser,
  demo: DEMO_MODE,
  showMsg: (...args) => showMsg(...args),
})

const taskStreams = createTaskStreams({
  onActiveChange: (tasks) => {
    activeTasks.value = tasks
  },
})
let messageTimer = null
let elapsedTimer = null
let focusBeforeAuth = null
let focusBeforeSidebar = null

// --- Status display ---
const activeTaskByMedia = computed(() => {
  const tasks = new Map()
  for (const task of activeTasks.value) {
    const key = String(task.id)
    if (!tasks.has(key)) tasks.set(key, task)
  }
  return tasks
})

const systemStatusText = computed(() => {
  if (isOffline.value) return 'Offline'
  if (uploading.value) {
    return uploadProgress.value.percent !== null
      ? `Uploading ${uploadProgress.value.percent}%`
      : 'Processing'
  }
  if (activeTasks.value.length) return `Background tasks: ${activeTasks.value.length}`
  return 'System ready'
})

const elapsedLabel = computed(() => {
  const total = elapsedSeconds.value
  if (total < 1) return ''
  const minutes = String(Math.floor(total / 60)).padStart(2, '0')
  return `${minutes}:${String(total % 60).padStart(2, '0')}`
})

const loadingHeadline = computed(() => {
  const fallback =
    sidebar.value.type === 'ai' ? 'Agent is analyzing video evidence' : 'Transcribing video audio'
  const headline = sidebar.value.statusMessage || fallback
  // Show elapsed waiting time: when resuming a task, the timer starts when the panel opens.
  return elapsedLabel.value ? `${headline} · Waiting ${elapsedLabel.value}` : headline
})

const transcriptMeta = computed(() => {
  const length = sidebar.value.content?.length || 0
  if (!length) return ''
  return `${length.toLocaleString('en-US')} characters`
})

const {
  videoUrl,
  uploading,
  uploadProgress,
  resumeHint,
  uploadAbort,
  startUpload,
  cancelUpload,
  resumeUpload,
  discardResumableUpload,
  handleUrlUpload,
  resetUpload,
} = useVideoUpload({
  currentUser,
  demo: DEMO_MODE,
  showMsg: (...args) => showMsg(...args),
  fetchList: (options) => fetchList(options),
  openAuthModal: () => openAuthModal(),
  openAgent: (media) => openAgent(media),
})

/** Dismiss success notices automatically; keep errors visible until dismissed so failure details remain available. */
const showMsg = (msg, isError = false) => {
  clearTimeout(messageTimer)
  messageTimer = null
  message.value = msg
  messageIsError.value = isError
  if (isError) return
  messageTimer = setTimeout(() => {
    if (message.value !== msg) return
    message.value = ''
    messageIsError.value = false
  }, MESSAGE_TIMEOUT_MS)
}

const dismissMessage = () => {
  if (!messageIsError.value) return
  clearTimeout(messageTimer)
  messageTimer = null
  message.value = ''
  messageIsError.value = false
}

const {
  sidebar,
  goalPresets,
  analysisModes,
  traceStages,
  renderedMarkdown,
  transcribe,
  closeSidebar,
  openAgent,
  submitAgent,
  startNewAnalysis,
  showDemoResult,
  startPlanEdit,
  cancelPlanEdit,
  addPlanTask,
  removePlanTask,
  rerunWithPlan,
  submitFollowUp,
  searchEvidence,
  sendFeedback,
  retryPlayback,
  handlePlaybackError,
  resetWorkspace,
  discardMediaWorkspace,
} = useAnalysisWorkspace({
  demoMode: DEMO_MODE,
  taskStreams,
  showMessage: showMsg,
  refreshMediaList: fetchList,
  findMediaItem: (id) => list.value.find((item) => item.id === id),
  onAnswerAppended: () => scrollToLatestAnswer(),
})

/** Scroll to the appended follow-up answer so users can see the response. */
const scrollToLatestAnswer = async () => {
  await nextTick()
  const container = sidebarBody.value?.querySelector('.markdown-content')
  if (!container) return
  const headings = container.querySelectorAll('h2, h3')
  const anchor = headings.length ? headings[headings.length - 1] : container.lastElementChild
  anchor?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}

const { seekEvidence, focusEvidence, resetEvidencePlayer, disposeEvidencePlayer } =
  useEvidencePlayer({ sidebar, videoPlayer, showMsg, demo: DEMO_MODE })

const { copyResult, downloadResult } = useReportExport({ sidebar, showMsg })

const deleteItem = async (item) => {
  if (DEMO_MODE) {
    list.value = list.value.filter((i) => i.id !== item.id)
    discardMediaWorkspace(item.id)
    showMsg('Demo task removed')
    return
  }
  if (deletingId.value) return
  const runningTask = activeTaskByMedia.value.get(String(item.id))
  const warning = runningTask
    ? '\n\nNote: this video has a task running in the background. Deleting it will discard the result.'
    : ''
  if (!confirm(`Permanently delete "${item.filename}"? ${warning}`)) return
  deletingId.value = item.id
  const isCurrentSession = captureAuthSession()
  try {
    const res = await apiRequest(`/media/delete?id=${item.id}`, { method: 'DELETE' })
    const text = await res.text()
    if (!isCurrentSession()) return
    if (res.ok) {
      invalidateList()
      showMsg(`Deleted ${item.filename}`)
      list.value = list.value.filter((i) => i.id !== item.id)
      discardMediaWorkspace(item.id)
    } else {
      showMsg('❌ ' + text, true)
    }
  } catch (e) {
    if (!isCurrentSession()) return
    showMsg('❌ Delete request failed', true)
  } finally {
    if (isCurrentSession()) deletingId.value = null
  }
}

const { audioBytes, audioDownload, downloadAudio } = useAudioDownload(showMsg, DEMO_MODE)
const restoreFocus = (element) => {
  if (element?.isConnected && typeof element.focus === 'function') element.focus()
}

const closeActiveOverlay = () => {
  if (showAuthModal.value) closeAuthModal()
  else if (sidebar.value.visible) closeSidebar()
}
const handleKeydown = (event) => {
  if (event.key === 'Escape') closeActiveOverlay()
}

/** Trap Tab focus inside the dialog so keyboard users cannot reach the obscured background. */
const trapPanelFocus = (event, panel) => {
  if (event.key !== 'Tab' || !panel) return
  const focusable = [
    ...panel.querySelectorAll(
      'button, input, textarea, select, a[href], summary, [tabindex]:not([tabindex="-1"])',
    ),
  ].filter((element) => !element.disabled && element.offsetParent !== null)
  if (!focusable.length) return
  const first = focusable[0]
  const last = focusable[focusable.length - 1]
  const active = document.activeElement
  if (event.shiftKey && (active === first || active === panel || !panel.contains(active))) {
    event.preventDefault()
    last.focus()
  } else if (!event.shiftKey && active === last) {
    event.preventDefault()
    first.focus()
  }
}

const {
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
} = useAuthSession({
  currentUser,
  demo: DEMO_MODE,
  showMsg,
  fetchList,
  resetApplication: () => {
    resetEvidencePlayer()
    audioDownload.value?.abort()
    resetUpload()
    resetLibrary()
    deletingId.value = null
    taskStreams.stopAll()
    resetWorkspace()
  },
  onOpen: () => {
    focusBeforeAuth = document.activeElement
  },
  onClose: () => {
    restoreFocus(focusBeforeAuth)
    focusBeforeAuth = null
  },
})

const handleOnline = () => {
  isOffline.value = false
  showMsg('Connection restored. Syncing the latest status')
  if (currentUser.value) fetchList()
}

const handleOffline = () => {
  isOffline.value = true
  showMsg('Offline: uploads retry automatically; background tasks resume when connected', true)
}

// Ask the browser to confirm closing the tab during an upload.
const handleBeforeUnload = (event) => {
  if (!uploading.value) return
  event.preventDefault()
  event.returnValue = ''
}

// Mark open overlays; background scrolling is locked only on narrow screens (see styles).
const overlayOpen = computed(() => sidebar.value.visible || showAuthModal.value)
watch(overlayOpen, (open) => {
  document.body.classList.toggle('overlay-open', open)
})

watch(
  () => sidebar.value.visible,
  async (visible) => {
    if (visible) {
      focusBeforeSidebar = document.activeElement
      await nextTick()
      sidebarPanel.value?.focus()
      return
    }
    restoreFocus(focusBeforeSidebar)
    focusBeforeSidebar = null
  },
)

// Show elapsed time so users can distinguish a long task from a stalled interface.
watch(
  () => sidebar.value.loading,
  (loading) => {
    clearInterval(elapsedTimer)
    elapsedTimer = null
    elapsedSeconds.value = 0
    if (!loading) return
    const startedAt = Date.now()
    elapsedTimer = setInterval(() => {
      elapsedSeconds.value = Math.floor((Date.now() - startedAt) / 1000)
    }, 1000)
  },
)

onMounted(() => {
  window.addEventListener('storage', onExternalSession)
  window.addEventListener('auth-expired', handleAuthExpired)
  window.addEventListener('keydown', handleKeydown)
  window.addEventListener('online', handleOnline)
  window.addEventListener('offline', handleOffline)
  window.addEventListener('beforeunload', handleBeforeUnload)
  if (DEMO_MODE) {
    currentUser.value = { id: 1, nickname: 'Agent Demo' }
    list.value = [DEMO_ITEM]
    openAgent(DEMO_ITEM)
    showDemoResult()
    return
  }
  loadStoredUser()
  fetchList({ notify: Boolean(currentUser.value) })
})
onUnmounted(() => {
  disposeLibrary()
  audioDownload.value?.abort()
  disposeEvidencePlayer()
  resetUpload()
  disposeAuth()
  resetWorkspace()
  window.removeEventListener('storage', onExternalSession)
  window.removeEventListener('auth-expired', handleAuthExpired)
  window.removeEventListener('keydown', handleKeydown)
  window.removeEventListener('online', handleOnline)
  window.removeEventListener('offline', handleOffline)
  window.removeEventListener('beforeunload', handleBeforeUnload)
  clearTimeout(messageTimer)
  clearInterval(elapsedTimer)
  document.body.classList.remove('overlay-open')
  taskStreams.stopAll()
})
</script>

<style>
/* Fonts load through nonblocking links in index.html instead of render-blocking @import rules */

:root {
  --bg-deep: #0b0c10;
  --bg-card: #121418;
  --accent-lime: #c5f946;
  --accent-purple: #8a2be2;
  --text-main: #e0e0e0;
  --text-sub: #71757a;
  --text-inverse: #0b0c10;
  --border-tech: #2a2d35;
  --shadow-float: 0 10px 30px -10px rgba(0, 0, 0, 0.7);
  --shadow-glow-lime: 0 0 20px rgba(197, 249, 70, 0.2);
}

* {
  box-sizing: border-box;
  margin: 0;
  padding: 0;
}

html,
body,
#app {
  margin: 0 !important;
  padding: 0 !important;
  width: 100vw !important;
  max-width: 100vw !important;
  min-height: 100vh !important;
  overflow-x: hidden;
  background-color: var(--bg-deep);
}

.app-stage {
  position: relative;
  z-index: 1;
  width: 100%;
  min-height: 100vh;
  color: var(--text-main);
  font-family: 'Space Grotesk', 'Noto Sans SC', monospace;
}

.ambient-noise {
  position: fixed;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  background-image: url("data:image/svg+xml,%3Csvg viewBox='0 0 200 200' xmlns='http://www.w3.org/2000/svg'%3E%3Cfilter id='noiseFilter'%3E%3CfeTurbulence type='fractalNoise' baseFrequency='0.65' numOctaves='3' stitchTiles='stitch'/%3E%3C/filter%3E%3Crect width='100%25' height='100%25' filter='url(%23noiseFilter)' opacity='0.05'/%3E%3C/svg%3E");
  pointer-events: none;
  z-index: -1;
}
.ambient-glow {
  position: fixed;
  top: -20%;
  left: 20%;
  width: 60vw;
  height: 60vh;
  background: radial-gradient(circle, rgba(197, 249, 70, 0.08) 0%, rgba(11, 12, 16, 0) 70%);
  pointer-events: none;
  z-index: -2;
}

/* Navigation */
.navbar {
  position: sticky;
  top: 0;
  z-index: 100;
  width: 100%;
  padding: 1.2rem 0;
  background: rgba(11, 12, 16, 0.85);
  backdrop-filter: blur(12px);
  border-bottom: 1px solid var(--border-tech);
}
.nav-content {
  max-width: 1400px;
  margin: 0 auto;
  padding: 0 2rem;
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.brand {
  display: flex;
  align-items: baseline;
  gap: 2px;
}
.brand-do {
  font-family: 'Dela Gothic One', sans-serif;
  font-size: 1.8rem;
  color: var(--text-main);
  letter-spacing: -1px;
}
.brand-video {
  font-family: 'Space Grotesk', sans-serif;
  font-size: 1.8rem;
  font-weight: 300;
}
.beta-badge {
  font-size: 0.7rem;
  font-weight: 700;
  background: var(--accent-lime);
  color: var(--text-inverse);
  padding: 2px 6px;
  border-radius: 2px;
  margin-left: 8px;
  transform: translateY(-4px);
  box-shadow: 0 0 5px var(--accent-lime);
}

.nav-controls {
  display: flex;
  align-items: center;
  gap: 15px;
}
.auth-btn {
  background: transparent;
  border: 1px solid var(--border-tech);
  color: var(--accent-lime);
  padding: 6px 16px;
  border-radius: 4px;
  font-family: 'Noto Sans SC', sans-serif;
  font-weight: 700;
  cursor: pointer;
  display: flex;
  align-items: center;
  gap: 8px;
  transition: all 0.3s;
  font-size: 0.85rem;
}
.auth-btn:hover {
  background: rgba(197, 249, 70, 0.1);
  border-color: var(--accent-lime);
  box-shadow: 0 0 10px rgba(197, 249, 70, 0.2);
}
.user-profile {
  display: flex;
  align-items: center;
  gap: 10px;
  font-family: monospace;
  font-size: 0.9rem;
  color: var(--text-main);
}
.user-name {
  color: var(--accent-lime);
}
.logout-btn {
  background: none;
  border: none;
  color: var(--text-sub);
  cursor: pointer;
  padding: 4px;
  display: flex;
  align-items: center;
  transition: color 0.3s;
}
.logout-btn:hover {
  color: #ff4757;
}

.status-pill {
  display: flex;
  align-items: center;
  gap: 8px;
  background: var(--bg-card);
  padding: 6px 12px;
  border-radius: 4px;
  border: 1px solid var(--border-tech);
  font-size: 0.8rem;
  color: var(--text-sub);
}
.status-dot {
  width: 6px;
  height: 6px;
  background: var(--accent-lime);
  border-radius: 50%;
}
.status-pill.is-active .status-dot {
  animation: pulse-lime 1.5s infinite alternate;
}

/* Hero */
.main-container {
  max-width: 1200px;
  margin: 0 auto;
  padding: 4rem 2rem;
}
.hero-section {
  text-align: center;
  margin-bottom: 6rem;
  animation: slideUpFade 0.8s forwards;
}
.slogan-main {
  font-family: 'Syncopate', sans-serif;
  font-size: clamp(2.5rem, 6vw, 4.5rem);
  font-weight: 700;
  margin-bottom: 0.5rem;
  text-shadow: 0 0 20px rgba(197, 249, 70, 0.2);
}
.slogan-sub {
  font-size: 1.1rem;
  color: var(--text-sub);
  letter-spacing: 2px;
  margin-bottom: 3rem;
}

/* === [START] Core refactor: Upload Wrapper (Physical Skew) === */
.upload-wrapper {
  max-width: 800px;
  margin: 0 auto;
  perspective: 1000px;
  opacity: 0;
  animation: slideUpFade 0.8s 0.2s forwards;
}

.upload-magnet {
  position: relative;
  height: 300px;
  background: var(--bg-card);
  border-radius: 16px;
  box-shadow: var(--shadow-float);
  border: 2px solid var(--border-tech);
  overflow: hidden; /* Hide overflow */
  transition: all 0.3s;
}
.upload-magnet:hover {
  border-color: var(--accent-lime);
  box-shadow: var(--shadow-glow-lime);
  transform: translateY(-5px);
}

/* Container layout */
.split-container {
  display: flex;
  height: 100%;
  width: 100%;
  position: relative;
  overflow: hidden;
}

/* Left and right panels (physical skew) */
.skew-pane {
  flex: 1;
  height: 100%;
  position: relative;
  cursor: pointer;
  background: rgba(11, 12, 16, 0.5); /* Default dark background */
  transition: all 0.4s ease;
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 1;
  /* Apply skew directly to the container instead of clip-path */
  transform: skewX(-10deg);
}

/* Widen both panels to cover the edges */
.pane-local {
  margin-left: -20px;
  padding-right: 20px;
  border-right: 2px solid var(--accent-lime);
}
.pane-url {
  margin-right: -20px;
  padding-left: 20px;
}

/* On hover, change only the background; avoid glow bleeding outside the panel */
.skew-pane:hover {
  background: rgba(197, 249, 70, 0.05); /* Faint green background confined to the skewed panel */
  z-index: 10;
}

/* Center gap */
.split-gap {
  width: 4px;
  background: transparent;
  transform: skewX(-10deg);
}

/* Restore content alignment */
.pane-content {
  /* Apply the opposite skew to keep text upright */
  transform: skewX(10deg);
  display: flex;
  flex-direction: column;
  align-items: center;
  z-index: 2;
  transition: transform 0.3s;
}
.skew-pane:hover .pane-content {
  transform: skewX(10deg) scale(1.05);
}

/* Dim the inactive panel */
.split-container:has(.skew-pane:hover) .skew-pane:not(:hover) {
  opacity: 0.3;
  filter: grayscale(1);
}

.magnet-icon {
  color: var(--accent-lime);
  margin-bottom: 1rem;
  filter: drop-shadow(0 0 5px var(--accent-lime));
}
.magnet-title {
  font-size: 1.4rem;
  font-weight: 700;
  letter-spacing: 1px;
  margin-bottom: 5px;
  font-family: 'Dela Gothic One', sans-serif;
}
.magnet-desc {
  font-size: 0.8rem;
  color: var(--text-sub);
  font-family: monospace;
}

/* URL input (restore alignment) */
.url-input-box {
  display: flex;
  margin-top: 15px;
  border-bottom: 2px solid var(--border-tech);
  transition: all 0.3s;
  position: relative;
  z-index: 30;
}
.skew-pane:hover .url-input-box {
  border-color: var(--accent-lime);
}
.url-input-box input {
  background: transparent;
  border: none;
  outline: none;
  color: var(--text-main);
  font-family: monospace;
  padding: 8px 5px;
  width: 180px;
  font-size: 0.9rem;
}
.url-go-btn {
  background: transparent;
  border: none;
  color: var(--accent-lime);
  cursor: pointer;
  padding: 0 8px;
  opacity: 0.7;
  transition: all 0.3s;
}
.url-go-btn:hover {
  opacity: 1;
  transform: translateX(3px);
}

/* Processing state */
.magnet-content.busy {
  height: 100%;
  width: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  background: var(--bg-card);
  position: relative;
  z-index: 50;
}
.busy-text {
  margin-top: 15px;
  color: var(--accent-lime);
  font-family: monospace;
  animation: pulse-lime 2s infinite;
}
.busy-file {
  max-width: 80%;
  margin-top: 8px;
  color: var(--text-sub);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.upload-progress {
  width: min(320px, 72%);
  height: 4px;
  margin-top: 20px;
  background: var(--border-tech);
  overflow: hidden;
}
.upload-progress span {
  display: block;
  height: 100%;
  background: var(--accent-lime);
  transition: width 0.25s ease;
}
.busy-stat {
  max-width: 82%;
  margin-top: 10px;
  color: var(--text-sub);
  font-family: monospace;
  font-size: 0.78rem;
  text-align: center;
}
.busy-warning {
  max-width: 82%;
  margin-top: 8px;
  color: #ff9aa4;
  font-family: monospace;
  font-size: 0.78rem;
  text-align: center;
}
.busy-actions {
  margin-top: 16px;
}
.busy-actions button {
  border: 1px solid var(--border-tech);
  border-radius: 4px;
  background: transparent;
  color: var(--text-sub);
  padding: 7px 14px;
  font-size: 0.8rem;
  cursor: pointer;
  transition: all 0.3s;
}
.busy-actions button:hover {
  border-color: #ff4757;
  color: #ff7c88;
}
/* === [END] End refactor === */

.upload-resume {
  margin-top: 16px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 12px 16px;
  background: var(--bg-card);
  border: 1px solid var(--border-tech);
  border-left: 2px solid var(--accent-lime);
  color: var(--text-sub);
  font-size: 0.85rem;
  text-align: left;
}
.upload-resume button {
  border: 1px solid var(--border-tech);
  border-radius: 4px;
  background: transparent;
  color: var(--accent-lime);
  padding: 6px 12px;
  cursor: pointer;
}
.upload-resume button:hover {
  border-color: var(--accent-lime);
  background: rgba(197, 249, 70, 0.08);
}

.notification-bar {
  margin-top: 2rem;
  display: inline-block;
  background: var(--accent-lime);
  color: var(--text-inverse);
  padding: 10px 24px;
  font-weight: 700;
  border-radius: 4px;
  clip-path: polygon(5% 0%, 100% 0%, 95% 100%, 0% 100%);
}
.notification-bar.error {
  background: #ff4757;
  color: #fff;
  cursor: pointer;
}

.quantum-loader {
  width: 50px;
  height: 50px;
  border: 4px solid var(--border-tech);
  border-top-color: var(--accent-lime);
  border-radius: 50%;
  animation: spin 0.8s linear infinite;
  margin-bottom: 1rem;
  box-shadow: 0 0 10px var(--accent-lime);
}
.quantum-loader.small {
  width: 30px;
  height: 30px;
  margin: 0 auto;
}

/* Workspace */
.workspace-section {
  opacity: 0;
  animation: slideUpFade 0.8s 0.4s forwards;
}
.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  margin-bottom: 2rem;
  border-bottom: 2px solid var(--border-tech);
  padding-bottom: 12px;
}
.library-title {
  display: flex;
  align-items: center;
  gap: 12px;
}
.section-header h3 {
  font-size: 1.5rem;
  font-weight: 700;
}
.count-chip {
  background: var(--border-tech);
  padding: 4px 10px;
  border-radius: 4px;
  font-size: 0.75rem;
  font-family: monospace;
}
.library-search {
  width: min(320px, 42vw);
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 8px 11px;
  border: 1px solid var(--border-tech);
  background: #090a0d;
  color: var(--text-sub);
}
.library-search:focus-within {
  border-color: var(--accent-lime);
  color: var(--accent-lime);
}
.library-search input {
  width: 100%;
  border: 0;
  outline: 0;
  background: transparent;
  color: var(--text-main);
  font: inherit;
}
.library-empty {
  padding: 52px 20px;
  text-align: center;
  color: var(--text-sub);
  border: 1px dashed var(--border-tech);
}
.library-empty button {
  margin-top: 12px;
  border: 0;
  background: transparent;
  color: var(--accent-lime);
  cursor: pointer;
}
.card-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(300px, 1fr));
  gap: 20px;
}

/* Sidebar */
.sidebar-backdrop {
  position: fixed;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  background: rgba(0, 0, 0, 0.6);
  backdrop-filter: blur(4px);
  z-index: 998;
}
.sidebar-panel {
  position: fixed;
  top: 0;
  right: -920px;
  width: 880px;
  max-width: calc(100vw - 24px);
  height: 100%;
  background: var(--bg-card);
  border-left: 2px solid var(--accent-lime);
  z-index: 999;
  transition: right 0.4s cubic-bezier(0.19, 1, 0.22, 1);
  display: flex;
  flex-direction: column;
  box-shadow: -10px 0 40px rgba(0, 0, 0, 0.8);
}
.sidebar-panel.is-open {
  right: 0;
}
.sidebar-header {
  padding: 20px 30px;
  border-bottom: 1px solid var(--border-tech);
  display: flex;
  justify-content: space-between;
  align-items: center;
  background: rgba(11, 12, 16, 0.9);
}
.sidebar-title {
  font-size: 1.4rem;
  font-weight: 700;
  color: var(--text-main);
  display: flex;
  align-items: center;
  gap: 10px;
}
.icon {
  color: var(--accent-lime);
  display: flex;
  align-items: center;
}
.close-btn {
  width: 40px;
  height: 40px;
  background: none;
  border: none;
  color: var(--text-sub);
  cursor: pointer;
  transition: color 0.3s;
  font-size: 1.35rem;
}
.close-btn:hover {
  color: var(--accent-lime);
}
.sidebar-body {
  flex: 1;
  overflow-y: auto;
  padding: 30px;
}
.loading-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  height: 100%;
  color: var(--text-sub);
  gap: 20px;
}
.markdown-content,
.text-content {
  line-height: 1.8;
  color: var(--text-main);
  font-size: 0.95rem;
}
.text-content pre {
  white-space: pre-wrap;
  font-family: monospace;
  background: #000;
  padding: 15px;
  border-radius: 8px;
  border: 1px solid var(--border-tech);
  color: #ccc;
}
.text-meta {
  margin-bottom: 10px;
  color: var(--text-sub);
  font-family: monospace;
  font-size: 0.8rem;
}
.markdown-content h1,
.markdown-content h2,
.markdown-content h3 {
  color: var(--accent-lime);
  margin-top: 1.5em;
  margin-bottom: 0.5em;
  font-family: 'Space Grotesk', sans-serif;
}
.markdown-content h1 {
  border-bottom: 1px solid var(--border-tech);
  padding-bottom: 10px;
}
.markdown-content ul {
  padding-left: 20px;
}
.markdown-content li {
  margin-bottom: 8px;
  color: #d4d4d8;
}
.markdown-content strong {
  color: var(--accent-lime);
  font-weight: 700;
}
.markdown-content p {
  margin-bottom: 1em;
}
.markdown-content a[href^='#video-t='] {
  display: inline-block;
  padding: 1px 6px;
  border: 1px solid rgba(197, 249, 70, 0.45);
  color: var(--accent-lime);
  text-decoration: none;
  font-family: monospace;
}
.markdown-content a[href^='#video-t=']:hover {
  background: var(--accent-lime);
  color: var(--text-inverse);
}
.result-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-bottom: 18px;
}
.result-actions button {
  border: 1px solid var(--border-tech);
  background: transparent;
  color: var(--text-sub);
  padding: 8px 10px;
  cursor: pointer;
}
.result-actions button:hover:not(:disabled) {
  border-color: var(--accent-lime);
  color: var(--accent-lime);
}
.result-actions button:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

/* Agent workspace */
.video-evidence {
  margin: -30px -30px 28px;
  background: #050607;
  border-bottom: 1px solid var(--border-tech);
}
.video-evidence video {
  display: block;
  width: 100%;
  max-height: 420px;
  aspect-ratio: 16 / 9;
  background: #000;
  object-fit: contain;
}
.video-evidence p,
.video-evidence-loading {
  padding: 10px 30px;
  color: var(--text-sub);
  font-size: 0.8rem;
}
.video-evidence-loading {
  min-height: 110px;
  display: grid;
  place-items: center;
}
.video-evidence-error {
  min-height: 110px;
  padding: 18px 30px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
  color: #ff9aa4;
}
.video-evidence-error button {
  border: 1px solid #ff4757;
  background: transparent;
  color: #ff9aa4;
  padding: 6px 10px;
  border-radius: 4px;
  cursor: pointer;
}
.agent-composer {
  display: flex;
  flex-direction: column;
  gap: 18px;
}
.agent-caption {
  color: var(--text-sub);
  line-height: 1.7;
}
.inline-error {
  padding: 11px 12px;
  border-left: 2px solid #ff4757;
  background: rgba(255, 71, 87, 0.08);
  color: #ff9aa4;
  line-height: 1.5;
}
.agent-composer textarea,
.follow-up-box textarea {
  width: 100%;
  min-height: 130px;
  resize: vertical;
  background: #090a0d;
  color: var(--text-main);
  border: 1px solid var(--border-tech);
  border-radius: 6px;
  padding: 14px;
  line-height: 1.6;
  outline: none;
}
.agent-composer textarea:focus,
.follow-up-box textarea:focus {
  border-color: var(--accent-lime);
}
.field-counter {
  color: var(--text-sub);
  font-family: monospace;
  font-size: 0.76rem;
  text-align: right;
}
.goal-presets {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}
.goal-presets button,
.feedback-row button {
  border: 1px solid var(--border-tech);
  border-radius: 4px;
  background: transparent;
  color: var(--text-sub);
  padding: 7px 10px;
  cursor: pointer;
}
.goal-presets button {
  min-height: 82px;
  padding: 12px;
  text-align: left;
}
.goal-presets strong,
.goal-presets span {
  display: block;
}
.goal-presets strong {
  margin-bottom: 6px;
  color: var(--text-main);
}
.goal-presets span {
  font-size: 0.76rem;
  line-height: 1.45;
}
.goal-presets button:hover,
.goal-presets button.active,
.feedback-row button:hover,
.feedback-row button.active {
  color: var(--accent-lime);
  border-color: var(--accent-lime);
  background: rgba(197, 249, 70, 0.08);
}
.goal-presets button:hover strong,
.goal-presets button.active strong {
  color: var(--accent-lime);
}
.agent-run-btn {
  border: 0;
  border-radius: 4px;
  padding: 13px 18px;
  background: var(--accent-lime);
  color: var(--text-inverse);
  font-weight: 700;
  cursor: pointer;
}
.agent-run-btn:disabled,
.follow-up-box button:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}
.evidence-search {
  margin: 18px 0 24px;
}
.evidence-search-form {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 8px;
}
.evidence-search-form input {
  min-width: 0;
  border: 1px solid var(--border-tech);
  border-radius: 4px;
  background: #090a0d;
  color: var(--text-main);
  padding: 10px 12px;
  outline: none;
}
.evidence-search-form input:focus {
  border-color: var(--accent-lime);
}
.evidence-search-form button,
.evidence-search-results button {
  border: 1px solid var(--border-tech);
  border-radius: 4px;
  background: transparent;
  color: var(--text-sub);
  padding: 9px 11px;
  cursor: pointer;
}
.evidence-search-form button:hover,
.evidence-search-results button:hover {
  border-color: var(--accent-lime);
  color: var(--accent-lime);
}
.evidence-search-form button:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}
.evidence-search-error {
  margin-top: 8px;
  color: #ff9aa4;
  font-size: 0.82rem;
}
.evidence-search-results {
  display: grid;
  gap: 6px;
  margin-top: 8px;
}
.evidence-search-results button {
  display: grid;
  grid-template-columns: 58px 70px minmax(0, 1fr);
  gap: 10px;
  text-align: left;
}
.evidence-search-results span.evidence-full {
  grid-column: 1/-1;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  max-height: 12rem;
  overflow: auto;
}
.evidence-search-results strong {
  color: var(--accent-lime);
}
.evidence-search-results small {
  color: var(--accent-purple);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.evidence-search-results span {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.agent-running {
  display: flex;
  flex-direction: column;
  gap: 20px;
}
.agent-running .loading-state {
  min-height: 210px;
  height: auto;
}
.loading-state p {
  max-width: 34rem;
  text-align: center;
}
.stream-offline {
  color: #ff9aa4;
  font-family: monospace;
  font-size: 0.82rem;
}
.loading-hint {
  color: var(--text-sub);
  font-size: 0.8rem;
  opacity: 0.85;
}
.agent-inspector {
  margin-top: 28px;
  border-top: 1px solid var(--border-tech);
  padding-top: 16px;
}
.agent-inspector summary {
  color: var(--text-sub);
  cursor: pointer;
  font-weight: 600;
  padding: 8px 0;
}
.agent-inspector summary:hover {
  color: var(--accent-lime);
}
.agent-inspector-content {
  padding-top: 14px;
}
.agent-meta-block {
  margin-bottom: 18px;
  padding: 14px;
  background: #0c0e12;
  border-left: 2px solid var(--accent-lime);
}
.meta-label {
  display: block;
  color: var(--accent-lime);
  font-size: 0.78rem;
  font-weight: 700;
  margin-bottom: 10px;
}
.agent-meta-block ol {
  padding-left: 20px;
  color: #c9cbd0;
}
.agent-meta-block li {
  margin: 7px 0;
}
.plan-editor {
  display: grid;
  gap: 8px;
  margin-top: 12px;
}
.plan-editor-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 34px;
  gap: 8px;
}
.plan-editor input {
  min-width: 0;
  border: 1px solid var(--border-tech);
  background: #090b0e;
  color: var(--text-main);
  padding: 9px 10px;
}
.plan-editor button,
.plan-edit-trigger {
  border: 1px solid var(--border-tech);
  background: transparent;
  color: var(--text-sub);
  padding: 7px 10px;
  cursor: pointer;
}
.plan-editor button:hover,
.plan-edit-trigger:hover {
  color: var(--accent-lime);
  border-color: var(--accent-lime);
}
.plan-editor-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
.plan-edit-trigger {
  margin-top: 8px;
}
.stage-list {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.stage-list span,
.quality-row span {
  border: 1px solid var(--border-tech);
  border-radius: 4px;
  padding: 6px 8px;
  color: var(--text-sub);
  font-size: 0.78rem;
}
.quality-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.follow-up-box {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 10px;
  margin-top: 24px;
}
.follow-up-box textarea {
  min-height: 76px;
}
.follow-up-box button {
  align-self: stretch;
  min-width: 76px;
  border: 1px solid var(--accent-lime);
  border-radius: 4px;
  background: rgba(197, 249, 70, 0.08);
  color: var(--accent-lime);
  cursor: pointer;
}
.feedback-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 18px;
  color: var(--text-sub);
  font-size: 0.85rem;
}

/* Sign-in dialog */
.auth-backdrop {
  position: fixed;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  background: rgba(0, 0, 0, 0.8);
  backdrop-filter: blur(5px);
  z-index: 2000;
  display: flex;
  justify-content: center;
  align-items: center;
}
.auth-panel {
  width: 400px;
  max-width: 90vw;
  background: var(--bg-card);
  border: 1px solid var(--border-tech);
  border-top: 2px solid var(--accent-lime);
  box-shadow: 0 20px 50px rgba(0, 0, 0, 0.8);
  display: flex;
  flex-direction: column;
  animation: slideUpFade 0.3s forwards;
}
.auth-header {
  padding: 20px;
  border-bottom: 1px solid var(--border-tech);
  display: flex;
  justify-content: space-between;
  align-items: center;
  background: rgba(11, 12, 16, 0.9);
}
.auth-title {
  font-family: 'Noto Sans SC', sans-serif;
  font-size: 1.2rem;
  color: var(--text-main);
  font-weight: 700;
  letter-spacing: 1px;
}
.auth-body {
  padding: 30px;
}
.input-group {
  margin-bottom: 20px;
}
.input-group label {
  display: block;
  font-family: 'Noto Sans SC', monospace;
  color: var(--text-sub);
  font-size: 0.75rem;
  margin-bottom: 8px;
  letter-spacing: 1px;
}
.input-group input {
  width: 100%;
  background: #000;
  border: 1px solid var(--border-tech);
  padding: 12px;
  color: var(--text-main);
  font-family: monospace;
  font-size: 1rem;
  outline: none;
  transition: all 0.3s;
}
.input-group input:focus {
  border-color: var(--accent-lime);
  box-shadow: 0 0 10px rgba(197, 249, 70, 0.2);
}
.cyber-btn {
  width: 100%;
  background: var(--text-main);
  color: var(--bg-deep);
  border: none;
  padding: 12px;
  font-weight: 700;
  font-family: 'Noto Sans SC', sans-serif;
  cursor: pointer;
  transition: all 0.3s;
  clip-path: polygon(5% 0%, 100% 0%, 95% 100%, 0% 100%);
  margin-bottom: 20px;
}
.cyber-btn:hover:not(:disabled) {
  background: var(--accent-lime);
  color: var(--text-inverse);
  box-shadow: 0 0 20px rgba(197, 249, 70, 0.4);
}
.cyber-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
.auth-toggle {
  text-align: center;
  font-size: 0.85rem;
  font-family: 'Noto Sans SC', sans-serif;
  color: var(--text-sub);
}
.toggle-link {
  background: none;
  border: none;
  color: var(--accent-lime);
  cursor: pointer;
  font-weight: 700;
  margin-left: 5px;
  text-decoration: underline;
}
.toggle-link:hover {
  color: #fff;
}
.auth-msg {
  margin-top: 15px;
  text-align: center;
  font-family: 'Noto Sans SC', monospace;
  font-size: 0.8rem;
  color: var(--accent-lime);
}
.auth-msg.error {
  color: #ff4757;
}

.url-input-box input:disabled,
.url-go-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

@media (max-width: 720px) {
  .navbar {
    padding: 0.8rem 0;
  }
  .nav-content {
    padding: 0 1rem;
  }
  .brand-do,
  .brand-video {
    font-size: 1.25rem;
  }
  .status-pill {
    display: none;
  }
  .auth-btn {
    padding: 6px 10px;
  }
  .main-container {
    padding: 2.5rem 1rem;
  }
  .hero-section {
    margin-bottom: 3rem;
  }
  .slogan-main {
    font-size: 2rem;
  }
  .slogan-sub {
    margin-bottom: 2rem;
  }
  .upload-magnet {
    height: auto;
    min-height: 420px;
    border-radius: 8px;
  }
  .split-container {
    flex-direction: column;
  }
  .skew-pane,
  .pane-local,
  .pane-url {
    min-height: 210px;
    margin: 0;
    padding: 0;
    transform: none;
  }
  .pane-local {
    border-right: 0;
    border-bottom: 1px solid var(--accent-lime);
  }
  .pane-content,
  .skew-pane:hover .pane-content {
    transform: none;
  }
  .split-gap {
    display: none;
  }
  .card-grid {
    grid-template-columns: 1fr;
  }
  .section-header {
    align-items: stretch;
    flex-direction: column;
  }
  .library-search {
    width: 100%;
  }
  .sidebar-panel {
    width: 100%;
    max-width: 100vw;
    right: -100vw;
  }
  .sidebar-header {
    padding: 16px 18px;
  }
  .sidebar-title {
    font-size: 1rem;
    max-width: calc(100vw - 70px);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .sidebar-body {
    padding: 20px 16px;
  }
  .video-evidence {
    margin: -20px -16px 22px;
  }
  .video-evidence p,
  .video-evidence-loading {
    padding-left: 16px;
    padding-right: 16px;
  }
  .goal-presets {
    grid-template-columns: 1fr;
  }
  .goal-presets button {
    min-height: 68px;
  }
  .result-actions {
    justify-content: stretch;
  }
  .result-actions button {
    flex: 1;
    padding: 9px 4px;
    font-size: 0.76rem;
  }
  .evidence-search-form {
    grid-template-columns: 1fr;
  }
  .evidence-search-results button {
    grid-template-columns: 56px minmax(0, 1fr);
  }
  .evidence-search-results small {
    display: none;
  }
  .follow-up-box {
    grid-template-columns: 1fr;
  }
  .follow-up-box button {
    min-height: 44px;
  }
  .upload-resume {
    flex-direction: column;
    align-items: stretch;
    text-align: center;
  }
  .upload-resume button {
    min-height: 40px;
  }
  .busy-stat,
  .busy-warning {
    max-width: 92%;
  }
  /*
    Lock background scrolling when the mobile sidebar fills the screen.
    Apply only on narrow screens: overlay scrollbars do not cause horizontal layout shifts.
    Desktop scrollbars occupy layout space; avoid locking them to prevent a roughly 15px shift.
  */
  body.overlay-open {
    overflow: hidden;
  }
}

@media (prefers-reduced-motion: reduce) {
  *,
  *::before,
  *::after {
    animation-duration: 0.01ms !important;
    animation-iteration-count: 1 !important;
    scroll-behavior: auto !important;
    transition-duration: 0.01ms !important;
  }
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}
@keyframes slideUpFade {
  from {
    opacity: 0;
    transform: translateY(40px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}
@keyframes pulse-lime {
  0% {
    opacity: 0.5;
    box-shadow: 0 0 5px var(--accent-lime);
  }
  100% {
    opacity: 1;
    box-shadow: 0 0 15px var(--accent-lime);
  }
}
@keyframes blink {
  50% {
    opacity: 0.5;
  }
}
</style>
