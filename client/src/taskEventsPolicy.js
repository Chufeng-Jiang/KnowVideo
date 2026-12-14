/**
 * Do not retry 4xx errors except timeouts and rate limits; reconnect with backoff for network and server errors.
 */
export function isTerminalStatus(status) {
  return status >= 400 && status < 500 && status !== 408 && status !== 429
}
