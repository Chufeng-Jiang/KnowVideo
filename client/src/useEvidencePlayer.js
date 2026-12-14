import { watch } from 'vue'
import { apiRequest, captureAuthSession } from './api.js'

export function useEvidencePlayer({
  sidebar,
  videoPlayer,
  showMsg,
  demo = false,
  request = apiRequest,
  captureSession = captureAuthSession,
}) {
  let pendingSeek = null
  let disposed = false
  const details = new Map()

  const cancelSeek = () => {
    pendingSeek?.abort()
    pendingSeek = null
  }

  const cancelDetails = () => {
    for (const [hit, controller] of details) {
      controller.abort()
      hit.fetching = false
    }
    details.clear()
  }

  const resetEvidencePlayer = () => {
    cancelSeek()
    cancelDetails()
  }

  const stopPlayerWatch = watch(
    () => [
      sidebar.value,
      sidebar.value.mediaId,
      sidebar.value.visible,
      sidebar.value.type,
      sidebar.value.playbackUrl,
      videoPlayer.value,
    ],
    cancelSeek,
    { flush: 'sync' },
  )
  const stopDetailWatch = watch(
    () => [
      sidebar.value,
      sidebar.value.mediaId,
      sidebar.value.visible,
      sidebar.value.type,
      sidebar.value.evidenceResults,
    ],
    cancelDetails,
    { flush: 'sync' },
  )

  const seekVideo = (seconds) => {
    cancelSeek()
    if (disposed || !sidebar.value.visible || !Number.isFinite(seconds)) return
    const player = videoPlayer.value
    if (!player) {
      if (sidebar.value.playbackError)
        showMsg('The original video failed to load. Click Reload before seeking', true)
      else if (sidebar.value.playbackLoading)
        showMsg('The original video is still loading. Try this timestamp again shortly')
      else showMsg('The original video is unavailable for playback; seeking is disabled', true)
      return
    }
    if (player.readyState === 0) {
      pendingSeek = new AbortController()
      const panel = sidebar.value
      const mediaId = panel.mediaId
      player.addEventListener(
        'loadedmetadata',
        () => {
          if (
            panel === sidebar.value &&
            panel.visible &&
            player === videoPlayer.value &&
            mediaId === panel.mediaId
          )
            seekVideo(seconds)
        },
        { once: true, signal: pendingSeek.signal },
      )
      return
    }
    const maxTime = Number.isFinite(player.duration)
      ? Math.max(0, player.duration - 0.1)
      : Number.MAX_SAFE_INTEGER
    try {
      player.currentTime = Math.min(Math.max(0, seconds), maxTime)
      Promise.resolve(player.play()).catch(() => {})
      player.scrollIntoView({ behavior: 'smooth', block: 'nearest' })
    } catch {
      showMsg('Unable to seek in this video. Please reload it and try again', true)
    }
  }

  const seekEvidence = (event) => {
    const target = event.target?.closest ? event.target : event.target?.parentElement
    const link = target?.closest('a[href^="#video-t="]')
    if (!link) return
    event.preventDefault()
    seekVideo(Number(link.getAttribute('href').split('=')[1]))
  }

  const focusEvidence = async (hit) => {
    if (disposed || !sidebar.value.visible || !sidebar.value.evidenceResults.includes(hit)) return
    seekVideo(Number(hit.startMs) / 1000)
    if (hit.expanded || details.has(hit)) return
    const panel = sidebar.value
    const id = panel.mediaId
    const controller = new AbortController()
    const isCurrentSession = captureSession()
    const isCurrent = () =>
      !disposed &&
      !controller.signal.aborted &&
      details.get(hit) === controller &&
      sidebar.value === panel &&
      panel.visible &&
      panel.mediaId === id &&
      panel.evidenceResults.includes(hit) &&
      isCurrentSession()
    details.set(hit, controller)
    hit.fetching = true
    try {
      let detail = hit
      if (!demo) {
        const response = await request(
          '/analysis/evidence-detail?' + new URLSearchParams({ id, startMs: hit.startMs }),
          { signal: controller.signal },
        )
        if (!response.ok) return
        detail = await response.json()
      }
      if (isCurrent())
        hit.expanded = [detail.transcript, ...(detail.ocrTexts || [])].filter(Boolean).join('\n')
    } catch {
      // Keep the original snippet available when detail retrieval fails.
    } finally {
      if (details.get(hit) === controller) {
        details.delete(hit)
        hit.fetching = false
      }
    }
  }

  const disposeEvidencePlayer = () => {
    disposed = true
    stopPlayerWatch()
    stopDetailWatch()
    resetEvidencePlayer()
  }

  return { seekVideo, seekEvidence, focusEvidence, resetEvidencePlayer, disposeEvidencePlayer }
}

export function formatEvidenceTime(timestampMs) {
  const value = Number(timestampMs)
  const seconds = Number.isFinite(value) ? Math.max(0, Math.floor(value / 1000)) : 0
  const hours = Math.floor(seconds / 3600)
  const minutes = Math.floor((seconds % 3600) / 60)
  const time = String(minutes).padStart(2, '0') + ':' + String(seconds % 60).padStart(2, '0')
  return hours ? String(hours).padStart(2, '0') + ':' + time : time
}
