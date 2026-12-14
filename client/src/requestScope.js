/**
 * Owns cancellation and stale-response protection for one replaceable request.
 * Callers retain their media, workspace and authentication identity checks.
 */
export function createRequestScope() {
  let generation = 0
  let controller = null
  let disposed = false
  const cancel = () => {
    generation += 1
    controller?.abort()
    controller = null
  }
  return {
    cancel,
    begin() {
      if (disposed) throw new Error('Request scope has been disposed')
      cancel()
      const version = generation
      const active = new AbortController()
      controller = active
      return {
        signal: active.signal,
        isCurrent: () => !disposed && version === generation && !active.signal.aborted,
        finish() {
          if (controller === active) controller = null
        },
      }
    },
    dispose() {
      disposed = true
      cancel()
    },
  }
}
