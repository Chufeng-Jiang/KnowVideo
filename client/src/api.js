export const API_BASE = (import.meta.env?.VITE_API_BASE_URL || '').replace(/\/$/, '')
const TOKEN_KEY = 'authToken'
let sessionRevision = 0

/** Capture both local login changes and tokens changed by another tab. */
export function captureAuthSession() {
  const token = localStorage.getItem(TOKEN_KEY)
  const revision = sessionRevision
  return () => revision === sessionRevision && token === localStorage.getItem(TOKEN_KEY)
}

export function hasAuthToken() {
  return Boolean(localStorage.getItem(TOKEN_KEY))
}

export function setAuthToken(token) {
  if (!token) throw new Error('The sign-in endpoint returned no valid token')
  localStorage.setItem(TOKEN_KEY, token)
  sessionRevision += 1
}

export function clearAuthToken() {
  localStorage.removeItem(TOKEN_KEY)
  sessionRevision += 1
}

/**
 * Backend responses use { code, message, data } (code === 0 means success; business codes are in the body,
 * while HTTP status describes transport semantics). Unwrap the envelope centrally for callers:
 *
 *   res.json()  ->  data from the envelope (arrays, objects, and strings returned unchanged)
 *   res.text()  ->  data as text on success; message on failure,
 *                   so existing `throw new Error(await res.text())` calls receive a readable message
 *   res.ok / res.status / res.headers  ->  preserve HTTP semantics (202 Accepted is still ok)
 *
 * Only unwrap application/json responses. SSE (text/event-stream; taskEvents.js relies on
 * streaming response.body) and other non-JSON responses such as audio downloads must pass through unchanged.
 * Consuming the body here would break streaming.
 */
// Identify envelopes by code + message, without requiring data, which is always null on errors.
// If the backend adopts non_null serialization and omits data, requiring it would pass error responses
// through unchanged and expose raw JSON to users.
function isEnvelope(payload) {
  return (
    payload !== null &&
    typeof payload === 'object' &&
    !Array.isArray(payload) &&
    typeof payload.code === 'number' &&
    'message' in payload
  )
}

/** Convert data to text: keep strings, map null to an empty string, and serialize other values. */
function dataAsText(data) {
  if (data === null || data === undefined) return ''
  return typeof data === 'string' ? data : JSON.stringify(data)
}

function unwrap(response, envelope) {
  const payload = envelope.data ?? null

  return {
    ok: response.ok,
    status: response.status,
    statusText: response.statusText,
    headers: response.headers,
    redirected: response.redirected,
    url: response.url,
    json: async () => payload,
    text: async () => (response.ok ? dataAsText(payload) : envelope.message || ''),
  }
}

export async function apiRequest(path, options = {}) {
  const headers = new Headers(options.headers || {})
  const token = localStorage.getItem(TOKEN_KEY)
  const isCurrentSession = captureAuthSession()
  if (token) headers.set('Authorization', `Bearer ${token}`)

  const { timeoutMs = 30_000, ...request } = options
  const deadline = AbortSignal.timeout(timeoutMs)
  const signal = options.signal ? AbortSignal.any([options.signal, deadline]) : deadline
  let response
  try {
    response = await fetch(`${API_BASE}${path}`, { ...request, headers, signal })
  } catch (error) {
    if (deadline.aborted) throw new Error('Request timed out. Please try again later')
    if (error?.name === 'AbortError') throw error
    throw new Error(
      'Cannot connect to the backend. Check that it is running and its address is configured correctly',
      { cause: error },
    )
  }
  if (response.status === 401 && token && isCurrentSession() && !path.startsWith('/user/')) {
    clearAuthToken()
    window.dispatchEvent(new Event('auth-expired'))
  }

  // Pass non-JSON responses (SSE, audio streams, empty responses) through without consuming the body.
  const contentType = response.headers.get('content-type') || ''
  if (!contentType.includes('application/json')) return response

  const rawText = await response.text()
  let envelope
  try {
    envelope = JSON.parse(rawText)
  } catch {}
  if (!isEnvelope(envelope))
    return new Response(rawText, {
      headers: response.headers,
      status: response.status,
      statusText: response.statusText,
    })
  return unwrap(response, envelope)
}
