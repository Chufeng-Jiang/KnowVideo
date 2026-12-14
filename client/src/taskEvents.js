import { apiRequest, captureAuthSession } from './api.js'
import { consumeTaskStream } from '../../extension/lib/sseParser.js'
import { isTerminalStatus } from './taskEventsPolicy.js'

/**
 * SSE connection pool for background tasks.
 * onActiveChange tells UI elements such as library cards which videos have running tasks,
 * so progress remains visible after the sidebar closes.
 */
export function createTaskStreams({ onActiveChange = () => {} } = {}) {
  const streams = new Map()
  const keyOf = (id, type, scope = '') => `${type}:${id}:${scope}`
  const publish = () =>
    onActiveChange([...streams.values()].map(({ id, type, scope }) => ({ id, type, scope })))

  const stop = (id, type, scope = '') => {
    const key = keyOf(id, type, scope)
    const entry = streams.get(key)
    if (!entry) return
    entry.controller.abort()
    streams.delete(key)
    publish()
  }

  const stopAll = () => {
    if (!streams.size) return
    for (const { controller } of streams.values()) controller.abort()
    streams.clear()
    publish()
  }

  const stopMedia = (id) => {
    let changed = false
    for (const [key, entry] of streams.entries()) {
      if (String(entry.id) !== String(id)) continue
      entry.controller.abort()
      streams.delete(key)
      changed = true
    }
    if (changed) publish()
  }

  const start = (id, type, scope, path, onEvent, onError) => {
    const key = keyOf(id, type, scope)
    streams.get(key)?.controller.abort()
    const controller = new AbortController()
    const isCurrentSession = captureAuthSession()
    streams.set(key, { controller, id, type, scope })
    publish()
    let reconnectAttempt = 0
    let previousStage
    const isActive = () =>
      !controller.signal.aborted &&
      streams.get(key)?.controller === controller &&
      isCurrentSession()

    const release = () => {
      if (streams.get(key)?.controller !== controller) return
      streams.delete(key)
      publish()
    }

    const run = async () => {
      while (isActive()) {
        try {
          const response = await apiRequest(path, {
            headers: { Accept: 'text/event-stream' },
            signal: controller.signal,
            timeoutMs: 30 * 60 * 1000,
          })
          if (!isActive()) {
            await response.body?.cancel().catch(() => {})
            release()
            return
          }
          if (!response.ok) {
            const error = new Error(
              (await response.text()) || `Event stream connection failed (HTTP ${response.status})`,
            )
            error.status = response.status
            if (!isActive()) break
            // Missing resources, access denial, and invalid parameters cannot recover through reconnection.
            // Release the connection and report a terminal error rather than reconnecting indefinitely.
            if (isTerminalStatus(response.status)) {
              release()
              onError?.(error, reconnectAttempt + 1, true)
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
            async (event) => {
              if (!isActive()) return
              if (event.stage && previousStage && event.stage !== previousStage)
                reconnectAttempt = 0
              if (event.stage) previousStage = event.stage
              await onEvent(event, controller.signal)
            },
            controller.signal,
          )
          if (terminal) {
            release()
            return
          }
          if (isActive()) throw new Error('Event stream disconnected. Reconnecting')
        } catch (error) {
          if (!isActive()) {
            release()
            return
          }
          onError?.(error, reconnectAttempt + 1)
        }
        if (!isActive()) break
        const delay = Math.min(15_000, 1_000 * 2 ** reconnectAttempt++)
        await waitForRetry(delay, controller.signal)
      }
      release()
    }

    run().catch((error) => {
      if (!isActive()) {
        release()
        return
      }
      // The reconnect loop terminated unexpectedly; report a terminal error because it cannot recover.
      release()
      onError?.(error, reconnectAttempt + 1, true)
    })
  }

  return {
    has: (id, type, scope = '') => streams.has(keyOf(id, type, scope)),
    hasMedia: (id) => [...streams.values()].some((entry) => String(entry.id) === String(id)),
    start,
    stop,
    stopMedia,
    stopAll,
  }
}

function waitForRetry(delay, signal) {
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
