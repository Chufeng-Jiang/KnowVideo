import assert from 'node:assert/strict'
import test from 'node:test'
import { createRequestScope } from './requestScope.js'

test('superseding a request aborts it and rejects results even when transport ignores abort', () => {
  const scope = createRequestScope()
  const old = scope.begin()
  const current = scope.begin()
  assert.equal(old.signal.aborted, true)
  assert.equal(old.isCurrent(), false)
  old.finish()
  assert.equal(current.isCurrent(), true)
  scope.cancel()
  assert.equal(current.signal.aborted, true)
  assert.equal(current.isCurrent(), false)
})

test('finished requests release the controller but still become stale after reset or disposal', () => {
  const scope = createRequestScope()
  const finished = scope.begin()
  finished.finish()
  assert.equal(finished.isCurrent(), true)
  scope.cancel()
  assert.equal(finished.isCurrent(), false)
  const pending = scope.begin()
  scope.dispose()
  assert.equal(pending.signal.aborted, true)
  assert.equal(pending.isCurrent(), false)
  assert.throws(() => scope.begin(), /disposed/)
})
