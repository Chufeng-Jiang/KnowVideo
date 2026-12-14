import { ref, computed } from 'vue'
import { apiRequest, captureAuthSession } from './api.js'
import { importVideo } from '../../extension/lib/linkImport.js'
import {
  abandonUpload,
  formatBytes,
  formatDurationText,
  hasUploadProgress,
  uploadVideoInChunks,
  validateVideoFile,
} from './chunkUpload.js'

export function useVideoUpload({
  currentUser,
  showMsg,
  openAuthModal,
  fetchList,
  openAgent,
  demo = false,
}) {
  const file = ref(null)
  const videoUrl = ref('')
  const uploading = ref(false)
  const uploadProgress = ref({
    label: 'Preparing upload',
    filename: '',
    percent: null,
    detail: '',
    warning: '',
  })
  const uploadAbort = ref(null)
  const resumableFile = ref(null)
  const resumableChunks = ref({ done: 0, total: 0 })
  let uploadRequestVersion = 0
  let lastUploadProgress = {}
  const resumeHint = computed(() => {
    const target = resumableFile.value
    if (!target) return ''
    const { done, total } = resumableChunks.value
    const progress = total
      ? `${Math.round((done / total) * 100)}% complete`
      : 'Upload progress saved'
    return `${target.name} ${progress}; you can resume this upload`
  })
  /** Single entry point: validate authentication, format, and size before entering the uploading state. */
  const startUpload = async (selectedFile, extraFileCount = 0) => {
    if (uploading.value) {
      showMsg('An upload is already in progress. Wait for it to finish', true)
      return
    }
    if (!currentUser.value) {
      showMsg('⚠️ Access restricted: please sign in first', true)
      openAuthModal()
      return
    }
    if (!selectedFile) return
    const invalid = validateVideoFile(selectedFile)
    if (invalid) {
      showMsg(`⚠️ ${invalid}`, true)
      return
    }
    if (extraFileCount > 0) {
      showMsg(
        `One video at a time. Selected ${selectedFile.name}; ignored ${extraFileCount} other files`,
      )
    }
    file.value = selectedFile
    videoUrl.value = ''
    await uploadFile()
  }

  const buildUploadWarning = (progress) => {
    if (progress.retryingCount) {
      return `Unstable connection. Retrying ${progress.retryingCount} chunks (attempt ${progress.retryAttempt}/${progress.retryMaxAttempts})`
    }
    if (progress.resumedChunks) {
      return `Resumed: skipped ${progress.resumedChunks} completed chunks`
    }
    return ''
  }

  const applyUploadProgress = (progress) => {
    lastUploadProgress = progress
    const merging = progress.phase === 'merging'
    const detail = [`${formatBytes(progress.uploadedBytes)} / ${formatBytes(progress.totalBytes)}`]
    detail.push(`Chunks ${progress.completedChunks}/${progress.totalChunks}`)
    if (!merging && progress.bytesPerSecond) {
      detail.push(`${formatBytes(progress.bytesPerSecond)}/s`)
      const eta = formatDurationText(progress.etaSeconds)
      if (eta) detail.push(`About ${eta} remaining`)
    }
    uploadProgress.value = {
      label: merging ? 'All chunks received. Merging on the server' : 'Uploading securely',
      filename: file.value?.name || uploadProgress.value.filename,
      percent: progress.percent,
      detail: detail.join(' · '),
      warning: buildUploadWarning(progress),
    }
  }

  const rememberResumableUpload = (target) => {
    if (!target || !hasUploadProgress(target, currentUser.value?.id)) {
      resumableFile.value = null
      return
    }
    resumableFile.value = target
    resumableChunks.value = {
      done: lastUploadProgress.completedChunks || 0,
      total: lastUploadProgress.totalChunks || 0,
    }
  }

  const uploadFile = async () => {
    const target = file.value
    if (!target) return
    if (demo) {
      file.value = null
      showMsg('Demo mode: simulated chunked upload complete')
      return
    }

    const controller = new AbortController()
    const requestVersion = ++uploadRequestVersion
    const isCurrentSession = captureAuthSession()
    const isCurrentUpload = () => requestVersion === uploadRequestVersion && isCurrentSession()
    uploadAbort.value = controller
    uploading.value = true
    resumableFile.value = null
    lastUploadProgress = {}
    const uploadUserId = currentUser.value?.id
    uploadProgress.value = {
      label: hasUploadProgress(target, uploadUserId)
        ? 'Checking uploaded chunks'
        : 'Preparing chunked upload',
      filename: target.name,
      percent: 0,
      detail: `0 B / ${formatBytes(target.size)}`,
      warning: '',
    }

    try {
      const uploadedMedia = await uploadVideoInChunks(
        target,
        (progress) => {
          if (isCurrentUpload()) applyUploadProgress(progress)
        },
        controller.signal,
        uploadUserId,
      )
      if (!isCurrentUpload()) return
      resumableFile.value = null
      showMsg(`✅ ${target.name} upload complete`)
      await fetchList({ notify: true })
      if (!isCurrentUpload()) return
      openAgent(uploadedMedia)
    } catch (error) {
      if (!isCurrentUpload()) return
      rememberResumableUpload(target)
      if (error?.aborted) {
        showMsg(
          resumableFile.value
            ? 'Upload canceled. Progress saved; click Resume upload to continue'
            : 'Upload canceled',
        )
        return
      }
      console.error(error)
      showMsg(
        resumableFile.value
          ? `❌ Upload interrupted: ${error.message} (progress saved; you can resume)`
          : `❌ Upload failed: ${error.message}`,
        true,
      )
    } finally {
      if (isCurrentUpload()) {
        uploading.value = false
        uploadAbort.value = null
        file.value = null
      }
    }
  }

  const cancelUpload = () => {
    if (!uploadAbort.value) return
    uploadProgress.value = { ...uploadProgress.value, label: 'Canceling upload', warning: '' }
    uploadAbort.value.abort()
  }

  const resumeUpload = async () => {
    const target = resumableFile.value
    if (!target || uploading.value) return
    file.value = target
    await uploadFile()
  }

  const discardResumableUpload = async () => {
    const target = resumableFile.value
    if (!target || uploading.value) return
    const version = uploadRequestVersion
    const current = captureAuthSession()
    const active = () =>
      version === uploadRequestVersion && current() && target === resumableFile.value
    try {
      await abandonUpload(target, currentUser.value?.id)
      if (!active()) return
    } catch (error) {
      if (!active()) return
      showMsg(error.message, true)
      return
    }
    resumableFile.value = null
    resumableChunks.value = { done: 0, total: 0 }
    showMsg('Saved upload progress cleared. The next upload will start over')
  }

  const handleUrlUpload = async () => {
    const normalizedUrl = videoUrl.value.trim()
    if (!normalizedUrl) return
    if (uploading.value) {
      showMsg('An upload is already in progress. Wait for it to finish', true)
      return
    }
    if (demo) {
      videoUrl.value = ''
      showMsg('Demo mode: simulated URL import complete')
      return
    }

    if (!currentUser.value) {
      showMsg('⚠️ Access restricted: please sign in first', true)
      openAuthModal()
      return
    }

    let parsedUrl
    try {
      parsedUrl = new URL(normalizedUrl)
    } catch {
      parsedUrl = null
    }
    if (!parsedUrl || !['http:', 'https:'].includes(parsedUrl.protocol)) {
      showMsg('⚠️ Please enter a valid HTTP/HTTPS URL', true)
      return
    }

    uploading.value = true
    const requestVersion = ++uploadRequestVersion
    const isCurrentSession = captureAuthSession()
    const isCurrentUpload = () => requestVersion === uploadRequestVersion && isCurrentSession()
    uploadProgress.value = {
      label: 'Importing video URL',
      filename: parsedUrl.hostname,
      percent: null,
      detail: 'The server is fetching the video; duration depends on the source site',
      warning: '',
    }
    showMsg('Resolving the URL and downloading (low bitrate mode)...')

    const formData = new FormData()
    formData.append('url', normalizedUrl)

    try {
      const uploadedMedia = await importVideo(
        async (path, options) => {
          const res = await apiRequest(path, options)
          if (!res.ok) throw new Error(await res.text())
          return await res.json()
        },
        formData,
        isCurrentUpload,
      )
      if (!isCurrentUpload()) return

      showMsg('✅ Imported video added to the library')
      videoUrl.value = ''
      await fetchList({ notify: true })
      if (!isCurrentUpload()) return
      openAgent(uploadedMedia)
    } catch (error) {
      if (!isCurrentUpload()) return
      console.error(error)
      let errMsg = error.message
      if (errMsg.includes('Unsupported URL')) errMsg = 'URLs from this platform are not supported'
      showMsg('❌ Import failed: ' + errMsg, true)
    } finally {
      if (isCurrentUpload()) uploading.value = false
    }
  }

  function resetUpload() {
    uploadRequestVersion += 1
    uploadAbort.value?.abort()
    uploadAbort.value = null
    videoUrl.value = ''
    file.value = null
    resumableFile.value = null
    resumableChunks.value = { done: 0, total: 0 }
    uploading.value = false
    lastUploadProgress = {}
    uploadProgress.value = {
      label: 'Preparing upload',
      filename: '',
      percent: null,
      detail: '',
      warning: '',
    }
  }
  return {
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
  }
}
