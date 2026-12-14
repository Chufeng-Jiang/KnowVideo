import { createRequestScope } from './requestScope.js'
import { watch } from 'vue'
import { apiRequest, captureAuthSession } from './api.js'

export function useVideoPlayback({
  sidebar,
  request = apiRequest,
  captureSession = captureAuthSession,
}) {
  let active = null
  const requests = createRequestScope()

  const cancelPlayback = () => {
    requests.cancel()
    if (active) {
      active.panel.playbackLoading = false
      active = null
    }
  }

  watch(
    () => [sidebar.value, sidebar.value.mediaId, sidebar.value.visible, sidebar.value.type],
    cancelPlayback,
    { flush: 'sync' },
  )

  const loadPlayback = async (id) => {
    cancelPlayback()
    const panel = sidebar.value
    if (!panel.visible || panel.type !== 'ai' || panel.mediaId !== id) return
    const pending = requests.begin()
    const isCurrentSession = captureSession()
    const isCurrent = () =>
      pending.isCurrent() &&
      sidebar.value === panel &&
      panel.visible &&
      panel.mediaId === id &&
      isCurrentSession()
    active = { pending, panel }
    panel.playbackLoading = true
    panel.playbackError = ''
    try {
      const response = await request('/media/playback?' + new URLSearchParams({ id }), {
        signal: pending.signal,
      })
      const url = await response.text()
      if (!isCurrent()) return
      if (!response.ok) throw new Error(url || 'Failed to load video')
      panel.playbackUrl = url
    } catch (error) {
      if (!isCurrent() || error?.name === 'AbortError') return
      panel.playbackUrl = ''
      panel.playbackError = error.message || 'The original video is temporarily unavailable'
    } finally {
      if (active?.pending === pending) {
        panel.playbackLoading = false
        active = null
        pending.finish()
      }
    }
  }

  const retryPlayback = () => {
    if (sidebar.value.mediaId && !sidebar.value.playbackLoading) {
      return loadPlayback(sidebar.value.mediaId)
    }
  }

  const handlePlaybackError = () => {
    if (!sidebar.value.playbackUrl) return
    sidebar.value.playbackUrl = ''
    sidebar.value.playbackError =
      'Video playback failed. The URL may be unavailable or the codec unsupported by this browser. Reload the video; for URL imports, try importing it again.'
  }

  return { loadPlayback, retryPlayback, handlePlaybackError, cancelPlayback }
}
