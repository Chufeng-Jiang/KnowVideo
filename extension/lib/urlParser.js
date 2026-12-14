/**
 * Normalize text to an absolute URL; return null if parsing fails.
 * Parse existing HTTP/HTTPS prefixes as supplied; otherwise try adding https://.
 * Require a dot in the hostname (or localhost) to avoid treating arbitrary text as a host.
 */
function toUrl(raw) {
  const text = String(raw || '').trim()
  if (!text) return null
  const candidates = [text]
  if (!/^https?:\/\//i.test(text)) candidates.push(`https://${text}`)
  for (const candidate of candidates) {
    try {
      const url = new URL(candidate)
      const isHttp = url.protocol === 'http:' || url.protocol === 'https:'
      const looksLikeHost = url.hostname.includes('.') || url.hostname === 'localhost'
      if (isHttp && looksLikeHost) return url
    } catch {
      // Try the next candidate.
    }
  }
  return null
}

const BILI_HOST = /(?:^|\.)(?:bilibili\.com|b23\.tv)$/
const YOUTUBE_HOST = /(?:^|\.)youtube\.com$/

/**
 * Strictly identify whether the current tab is a video page suitable for backend yt-dlp.
 * Return { ok: true, url } or { ok: false }; preserve original query parameters,
 * leaving quality, video parts, and other options to backend yt-dlp.
 */
export function parseVideoUrl(rawUrl) {
  const url = toUrl(rawUrl)
  if (!url) return { ok: false }

  if (
    url.hostname.endsWith('b23.tv') &&
    BILI_HOST.test(url.hostname) &&
    /^\/[\w-]+\/?$/.test(url.pathname)
  )
    return { ok: true, url: url.href }
  return videoKey(url.href) ? { ok: true, url: url.href } : { ok: false }
}

/**
 * Manual-paste fallback: yt-dlp supports many sites, so only validate HTTP/HTTPS here,
 * without a site allowlist.
 */
export function isValidHttpUrl(rawUrl) {
  return normalizeHttpUrl(rawUrl) !== null
}

/** Validate and submit the same normalized URL so protocol-less input is not submitted unchanged. */
export function normalizeHttpUrl(rawUrl) {
  return toUrl(rawUrl)?.href ?? null
}

/**
 * Video identity: normalize different forms of the same video URL into one key.
 * Return null when identity is uncertain; callers must refuse the action to avoid seeking in an unrelated page.
 * b23.tv short links require a network request to expand; leave their identity unresolved here.
 */
export function videoKey(rawUrl) {
  const url = toUrl(rawUrl)
  if (!url) return null

  if (BILI_HOST.test(url.hostname)) {
    if (url.hostname.endsWith('b23.tv')) return null
    const match = /^\/video\/((?:BV[\w]+)|(?:av\d+))\/?$/i.exec(url.pathname)
    const part = Number(url.searchParams.get('p') || 1)
    if (!match || !Number.isSafeInteger(part) || part < 1) return null
    // BV IDs are case-sensitive and video parts differ; ignore only tracking and time parameters.
    const id = match[1].slice(0, 2).toLowerCase() + match[1].slice(2)
    return `bilibili:${id}:p${part}`
  }
  if (YOUTUBE_HOST.test(url.hostname)) {
    const id =
      url.pathname === '/watch'
        ? url.searchParams.get('v')
        : /^\/(?:shorts|live|embed)\/([\w-]+)\/?$/.exec(url.pathname)?.[1]
    return id && /^[\w-]+$/.test(id) ? `youtube:${id}` : null
  }
  if (url.hostname === 'youtu.be') {
    const id = /^\/([\w-]+)\/?$/.exec(url.pathname)?.[1]
    return id && /^[\w-]+$/.test(id) ? `youtube:${id}` : null
  }
  return null
}

/** Compare video identities; return false if either cannot be determined. */
export function isSameVideo(left, right) {
  const leftKey = videoKey(left)
  return leftKey !== null && leftKey === videoKey(right)
}

/**
 * Add a playback start time. Bilibili and YouTube use t, but YouTube requires a unit suffix.
 * Return null on parsing failure; callers should skip seeking.
 */
export function withTimestamp(rawUrl, seconds) {
  const url = toUrl(rawUrl)
  if (!url || !Number.isFinite(seconds) || Math.abs(seconds) > Number.MAX_SAFE_INTEGER) return null
  const offset = Math.max(0, Math.floor(seconds))
  const needsUnit = YOUTUBE_HOST.test(url.hostname) || url.hostname === 'youtu.be'
  url.searchParams.set('t', needsUnit ? `${offset}s` : String(offset))
  return url.href
}
