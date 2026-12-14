import { ref } from 'vue'
import { apiRequest } from './api.js'
export function useAudioDownload(showMsg, DEMO_MODE) {
  const audioBytes = ref(0)
  const audioDownload = ref(null)
  const downloadAudio = async (item) => {
    if (DEMO_MODE) {
      showMsg(`Demo mode: audio for ${item.filename} is ready`)
      return
    }
    let fileName = item.filename || 'audio.mp3'
    fileName = fileName.replace(/\.[^/.]+$/, '') + '.mp3'
    audioDownload.value?.abort()
    audioBytes.value = 0
    const controller = new AbortController()
    audioDownload.value = controller
    try {
      const handle = window.showSaveFilePicker
        ? await window.showSaveFilePicker({ suggestedName: fileName })
        : null
      showMsg('Transcoding and downloading...')
      const res = await apiRequest(`/analysis/download?id=${item.id}`, {
        signal: controller.signal,
        timeoutMs: 600000,
      })
      // On failure the backend returns a JSON envelope; api.js unwraps message for text().
      // Read and propagate it to distinguish missing videos, access denial, and transcoding failures.
      if (!res.ok) throw new Error((await res.text()) || 'Please try again later')
      if (handle && res.body) {
        const progress = new TransformStream({
          transform(chunk, writer) {
            audioBytes.value += chunk.byteLength
            writer.enqueue(chunk)
          },
        })
        await res.body
          .pipeThrough(progress)
          .pipeTo(await handle.createWritable(), { signal: controller.signal })
        showMsg('Download complete')
        return
      }
      const blob = await res.blob()
      controller.signal.throwIfAborted()
      const downloadUrl = window.URL.createObjectURL(blob)
      const link = document.createElement('a')
      link.href = downloadUrl
      link.download = fileName
      document.body.appendChild(link)
      link.click()
      document.body.removeChild(link)
      window.URL.revokeObjectURL(downloadUrl)
      showMsg('✅ Download complete')
    } catch (e) {
      if (e.name !== 'AbortError')
        showMsg('Audio download failed: ' + (e?.message || 'Please try again later'), true)
    } finally {
      if (audioDownload.value === controller) audioDownload.value = null
    }
  }

  return { audioBytes, audioDownload, downloadAudio }
}
