import { apiRequest } from './api.js'

const CHUNK_SIZE = 5 * 1024 * 1024
const UPLOAD_CONCURRENCY = 3
const CHUNK_MAX_ATTEMPTS = 4
const CHUNK_RETRY_BASE_MS = 800
const CHUNK_RETRY_CEILING_MS = 8_000
const SPEED_WINDOW_MS = 8_000
const SPEED_MIN_SAMPLE_MS = 1_500

export const MAX_UPLOAD_BYTES = 2048 * 1024 * 1024

/** Thrown when the user cancels an upload, allowing callers to distinguish cancellation from failure. */
export class UploadAbortedError extends Error {
  constructor(message = 'Upload canceled') {
    super(message)
    this.name = 'UploadAbortedError'
    this.aborted = true
  }
}

export function formatBytes(bytes) {
  const value = Number(bytes) || 0
  if (value < 1024) return `${value} B`
  const units = ['KB', 'MB', 'GB', 'TB']
  let scaled = value / 1024
  let unitIndex = 0
  while (scaled >= 1024 && unitIndex < units.length - 1) {
    scaled /= 1024
    unitIndex += 1
  }
  return `${scaled >= 10 ? Math.round(scaled) : scaled.toFixed(1)} ${units[unitIndex]}`
}

export function formatDurationText(seconds) {
  if (!Number.isFinite(seconds) || seconds <= 0) return ''
  const total = Math.round(seconds)
  if (total < 60) return `${total} s`
  const minutes = Math.floor(total / 60)
  if (minutes < 60) return `${minutes} min ${String(total % 60).padStart(2, '0')} s`
  return `${Math.floor(minutes / 60)} h ${String(minutes % 60).padStart(2, '0')} min`
}

/** Validate the selected file before entering the uploading state. */
export function validateVideoFile(file) {
  if (!file) return 'Please select a video file first'
  if (!/\.(mp4|mov|mkv|avi|webm|m4v)$/i.test(file.name || '')) {
    return 'Only MP4, MOV, MKV, AVI, WEBM, and M4V videos are supported'
  }
  if (!file.size)
    return 'This file is empty. It may be damaged or still syncing; please select it again'
  if (file.size > MAX_UPLOAD_BYTES) {
    return `File size ${formatBytes(file.size)} exceeds the ${formatBytes(MAX_UPLOAD_BYTES)} limit. Compress or split it first`
  }
  return ''
}

function storageKey(file, userId) {
  return `upload:${userId ?? 'anonymous'}:${file.name}:${file.size}:${file.lastModified}`
}

function legacyStorageKey(file) {
  return `upload:${file.name}:${file.size}:${file.lastModified}`
}

function readLegacyUploadId(file) {
  try {
    return localStorage.getItem(legacyStorageKey(file))
  } catch {
    return null
  }
}

function forgetLegacyUpload(file) {
  try {
    localStorage.removeItem(legacyStorageKey(file))
  } catch {
    /* Storage is optional. */
  }
}

function readStoredUploadId(file, userId) {
  try {
    return localStorage.getItem(storageKey(file, userId))
  } catch {
    // Fall back to a regular upload when localStorage is unavailable in private mode.
    return null
  }
}

function writeStoredUploadId(file, uploadId, userId) {
  try {
    localStorage.setItem(storageKey(file, userId), uploadId)
    return true
  } catch {
    // Failure to store resume credentials does not affect this upload, but prevents resuming after a failure.
    return false
  }
}

export function forgetUploadProgress(file, userId) {
  if (!file) return
  try {
    localStorage.removeItem(storageKey(file, userId))
    localStorage.removeItem(storageKey(file, userId) + ':fingerprint')
  } catch {
    // Likewise, ignore unavailable storage.
  }
}

export function hasUploadProgress(file, userId) {
  return Boolean(file && readStoredUploadId(file, userId))
}

/**
 * Chunked uploads with resumable progress.
 * - Retry failed chunks with exponential backoff instead of immediately failing the entire upload.
 * - Support AbortSignal cancellation and retain resume credentials after cancellation.
 * - onProgress reports byte progress, current speed, and estimated time remaining.
 */
export async function uploadVideoInChunks(file, onProgress = () => {}, signal, userId) {
  const invalid = validateVideoFile(file)
  if (invalid) throw new Error(invalid)
  throwIfAborted(signal)

  const totalBytes = file.size
  const totalChunks = Math.ceil(totalBytes / CHUNK_SIZE)
  const { uploadId, uploadedChunks } = await resolveUploadSession(file, totalChunks, signal, userId)

  const pendingChunks = []
  let uploadedBytes = 0
  for (let index = 0; index < totalChunks; index += 1) {
    if (uploadedChunks.has(index)) uploadedBytes += chunkSize(file, index)
    else pendingChunks.push(index)
  }

  const resumedBytes = uploadedBytes
  const resumedChunks = totalChunks - pendingChunks.length
  const meter = createSpeedMeter()
  const retrying = new Map()
  let completedChunks = resumedChunks

  const emit = (phase) => {
    const transferred = uploadedBytes - resumedBytes
    const speed = meter.speed(transferred)
    const remainingBytes = Math.max(0, totalBytes - uploadedBytes)
    const attempts = [...retrying.values()]
    onProgress({
      phase,
      completedChunks,
      totalChunks,
      uploadedBytes,
      totalBytes,
      resumedBytes,
      resumedChunks,
      percent: totalBytes ? Math.min(100, Math.round((uploadedBytes / totalBytes) * 100)) : 0,
      bytesPerSecond: speed,
      etaSeconds: speed && remainingBytes ? remainingBytes / speed : null,
      retryingCount: attempts.length,
      retryAttempt: attempts.length ? Math.max(...attempts) : 0,
      retryMaxAttempts: CHUNK_MAX_ATTEMPTS,
    })
  }

  emit(resumedChunks ? 'resuming' : 'uploading')

  let cursor = 0
  let fatalError = null
  const worker = async () => {
    while (!fatalError && cursor < pendingChunks.length) {
      if (signal?.aborted) {
        fatalError = new UploadAbortedError()
        return
      }
      const index = pendingChunks[cursor++]
      try {
        await uploadChunkWithRetry(file, uploadId, index, totalChunks, signal, (attempt) => {
          retrying.set(index, attempt)
          emit('uploading')
        })
        retrying.delete(index)
        uploadedBytes += chunkSize(file, index)
        completedChunks += 1
        meter.record(uploadedBytes - resumedBytes)
        emit('uploading')
      } catch (error) {
        retrying.delete(index)
        fatalError ??= error
      }
    }
  }

  const workerCount = pendingChunks.length ? Math.min(UPLOAD_CONCURRENCY, pendingChunks.length) : 0
  await Promise.all(Array.from({ length: workerCount }, worker))
  if (fatalError) throw fatalError
  throwIfAborted(signal)

  emit('merging')
  const params = new URLSearchParams({ uploadId })
  const response = await uploadRequest(`/media/complete-upload?${params}`, {
    method: 'POST',
    signal,
  })
  if (!response.ok) {
    throwIfAborted(signal)
    throw new Error(
      (await readErrorText(response)) || 'Chunk merge failed. Select the same file again to resume',
    )
  }
  const media = await response.json()
  forgetUploadProgress(file, userId)
  return media
}

/**
 * Discard local progress only when the server explicitly reports missing, expired, or malformed credentials.
 * The backend returns 400 for both cases (see requireUpload / validateUploadId in ChunkUploadService):
 *   "uploadId does not exist or has expired" / "invalid uploadId"
 */
function isDeadUploadSession(status, detail) {
  if (status === 410) return true
  if (status !== 400) return false
  const text = (detail || '').toLowerCase()
  return (
    text.includes('does not exist') ||
    text.includes('has expired') ||
    text.includes('invalid uploadid')
  )
}

async function resolveUploadSession(file, totalChunks, signal, userId) {
  const fingerprint = await fileIdentity(file, signal)
  let scopedUploadId = readStoredUploadId(file, userId)
  try {
    const previous = localStorage.getItem(storageKey(file, userId) + ':fingerprint')
    if (previous && previous !== fingerprint) scopedUploadId = null
  } catch {}
  const legacyUploadId = scopedUploadId ? null : readLegacyUploadId(file)
  const storedUploadId = scopedUploadId || legacyUploadId
  if (storedUploadId) {
    let response
    try {
      const params = new URLSearchParams({ uploadId: storedUploadId, fingerprint })
      response = await uploadRequest(`/media/upload-status?${params}`, { signal })
    } catch (error) {
      if (isAbortError(error, signal)) throw new UploadAbortedError()
      // Disconnection or timeout means progress is unknown, not invalid. Retain credentials and stop this attempt.
      // Otherwise the user must restart from zero when connectivity returns, wasting completed chunks.
      throw new Error(
        'Network error: upload progress cannot be confirmed. Resume progress is saved; try again later',
      )
    }

    if (response.ok) {
      const indexes = await response.json()
      throwIfAborted(signal)
      // Only migrate old, unscoped progress after the server has verified ownership.
      if (legacyUploadId) {
        if (writeStoredUploadId(file, storedUploadId, userId)) forgetLegacyUpload(file)
      }
      const uploadedChunks = new Set(
        (Array.isArray(indexes) ? indexes : [])
          .filter((index) => typeof index === 'number' || /^\d+$/.test(String(index)))
          .map(Number)
          .filter((index) => Number.isInteger(index) && index >= 0 && index < totalChunks),
      )
      return { uploadId: storedUploadId, uploadedChunks }
    }

    const detail = await readErrorText(response)
    const belongsToAnotherUser = Boolean(legacyUploadId) && response.status === 403
    if (!belongsToAnotherUser && !isDeadUploadSession(response.status, detail)) {
      // 401 / 403 / 429 / 5xx: credentials may still be valid; retain them for a later retry.
      const error = new Error(
        detail ||
          `Cannot confirm upload progress (HTTP ${response.status}). Resume progress is saved; try again later`,
      )
      error.status = response.status
      throw error
    }
    if (legacyUploadId) {
      // Leave another account's legacy progress available for that account.
      if (!belongsToAnotherUser) forgetLegacyUpload(file)
    } else {
      forgetUploadProgress(file, userId)
    }
  }

  const uploadId = await initializeUpload(file.name, totalChunks, signal, file.size, fingerprint)
  throwIfAborted(signal)
  if (writeStoredUploadId(file, uploadId, userId)) {
    try {
      localStorage.setItem(storageKey(file, userId) + ':fingerprint', fingerprint)
    } catch {}
  }
  return { uploadId, uploadedChunks: new Set() }
}

async function fileIdentity(file, signal) {
  if (!globalThis.crypto?.subtle) {
    throw new Error(
      'The browser cannot compute the file digest. Open this page over HTTPS or localhost',
    )
  }
  const hashes = new Uint8Array(Math.ceil(file.size / CHUNK_SIZE) * 32)
  for (let offset = 0; offset < file.size; offset += CHUNK_SIZE) {
    throwIfAborted(signal)
    const bytes = await file.slice(offset, offset + CHUNK_SIZE).arrayBuffer()
    hashes.set(
      new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)),
      (offset / CHUNK_SIZE) * 32,
    )
  }
  return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', hashes)), (b) =>
    b.toString(16).padStart(2, '0'),
  ).join('')
}
export async function abandonUpload(file, userId) {
  const uploadId = readStoredUploadId(file, userId)
  if (uploadId) {
    const r = await apiRequest('/media/upload-session?' + new URLSearchParams({ uploadId }), {
      method: 'DELETE',
    })
    if (!r.ok && r.status !== 410) throw Error(await r.text())
  }
  forgetUploadProgress(file, userId)
}
async function initializeUpload(filename, totalChunks, signal, size, fingerprint) {
  const params = new URLSearchParams({
    filename,
    totalChunks: String(totalChunks),
    size: String(size),
    fingerprint,
  })
  const response = await uploadRequest(`/media/init-upload?${params}`, {
    method: 'POST',
    signal,
  })
  const body = (await response.text()).trim()
  if (!response.ok || !body)
    throw new Error(body || 'Upload initialization failed. Please try again later')
  return body
}

async function uploadChunkWithRetry(file, uploadId, chunkIndex, totalChunks, signal, onRetry) {
  let lastError = null
  for (let attempt = 1; attempt <= CHUNK_MAX_ATTEMPTS; attempt += 1) {
    throwIfAborted(signal)
    try {
      await uploadChunk(file, uploadId, chunkIndex, totalChunks, signal)
      return
    } catch (error) {
      if (isAbortError(error, signal)) throw new UploadAbortedError()
      lastError = error
      if (attempt === CHUNK_MAX_ATTEMPTS || !isRetriable(error)) break
      onRetry(attempt)
      await sleep(retryDelay(attempt), signal)
    }
  }
  throw new Error(
    `Chunk ${chunkIndex + 1}/${totalChunks} upload failed: ${lastError?.message || 'Network error'}`,
  )
}

async function uploadChunk(file, uploadId, chunkIndex, totalChunks, signal) {
  const [start, end] = chunkBounds(file, chunkIndex)
  const formData = new FormData()
  formData.append('uploadId', uploadId)
  formData.append('chunkIndex', String(chunkIndex))
  formData.append('totalChunks', String(totalChunks))
  formData.append('file', file.slice(start, end))

  const response = await uploadRequest('/media/upload-chunk', {
    method: 'POST',
    body: formData,
    signal,
  })
  if (response.ok) return
  const error = new Error(
    (await readErrorText(response)) || 'The server did not receive this chunk',
  )
  error.status = response.status
  throw error
}

/** Retry only transient network or server failures, not invalid parameters or authentication errors. */
function isRetriable(error) {
  const status = error?.status
  if (status === undefined) return true
  if (status === 408 || status === 429) return true
  return status >= 500
}

function retryDelay(attempt) {
  const base = Math.min(CHUNK_RETRY_CEILING_MS, CHUNK_RETRY_BASE_MS * 2 ** (attempt - 1))
  return Math.round(base * (0.75 + Math.random() * 0.5))
}

function chunkBounds(file, chunkIndex) {
  return [chunkIndex * CHUNK_SIZE, Math.min(file.size, (chunkIndex + 1) * CHUNK_SIZE)]
}

function chunkSize(file, chunkIndex) {
  const [start, end] = chunkBounds(file, chunkIndex)
  return end - start
}

/** Measure speed with a sliding window to avoid optimistic estimates based on whole-transfer averages. */
function createSpeedMeter() {
  const samples = [{ at: performance.now(), bytes: 0 }]
  return {
    record(bytes) {
      const at = performance.now()
      samples.push({ at, bytes })
      while (samples.length > 2 && at - samples[0].at > SPEED_WINDOW_MS) samples.shift()
    },
    speed(currentBytes) {
      const now = performance.now()
      if (now - samples.at(-1).at > SPEED_WINDOW_MS) return null
      const first = samples.find((sample) => now - sample.at <= SPEED_WINDOW_MS)
      if (!first) return null
      const elapsed = now - first.at
      if (elapsed < SPEED_MIN_SAMPLE_MS) return null
      const bytes = currentBytes - first.bytes
      if (bytes <= 0) return null
      return bytes / (elapsed / 1000)
    },
  }
}

async function readErrorText(response) {
  try {
    return (await response.text()).trim()
  } catch {
    return ''
  }
}

function throwIfAborted(signal) {
  if (signal?.aborted) throw new UploadAbortedError()
}

function isAbortError(error, signal) {
  return Boolean(signal?.aborted) || error?.name === 'AbortError' || error?.aborted === true
}

async function uploadRequest(path, options) {
  try {
    return await apiRequest(path, options)
  } catch (error) {
    if (isAbortError(error, options.signal)) throw new UploadAbortedError()
    throw error
  }
}

function sleep(ms, signal) {
  return new Promise((resolve, reject) => {
    if (signal?.aborted) {
      reject(new UploadAbortedError())
      return
    }
    const cleanup = () => signal?.removeEventListener('abort', onAbort)
    const onAbort = () => {
      clearTimeout(timer)
      cleanup()
      reject(new UploadAbortedError())
    }
    const timer = setTimeout(() => {
      cleanup()
      resolve()
    }, ms)
    signal?.addEventListener('abort', onAbort, { once: true })
  })
}
