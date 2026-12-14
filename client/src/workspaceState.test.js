import assert from 'node:assert/strict'
import test from 'node:test'
import { createSidebarState, transitionWorkspace, resetAnalysisDetails } from './workspaceState.js'

test('failure and retry clear stale main-task flags without losing independent playback state', () => {
  const state = createSidebarState()
  state.playbackUrl = 'video'
  state.evidenceLoading = true
  transitionWorkspace(state, 'running', { message: 'Queued' })
  state.streamOffline = true
  state.streamRetry = 3
  transitionWorkspace(state, 'failed', { error: 'Disconnected' })
  assert.equal(state.mode, 'compose')
  assert.equal(state.loading, false)
  assert.equal(state.statusMessage, '')
  assert.equal(state.streamOffline, false)
  assert.equal(state.streamRetry, 0)
  transitionWorkspace(state, 'running', { message: 'Retrying' })
  assert.equal(state.mode, 'result')
  assert.equal(state.error, '')
  assert.equal(state.loading, true)
  assert.equal(state.playbackUrl, 'video')
  assert.equal(state.evidenceLoading, true)
})

test('failed reruns retain readable prior results and explicit retry can reopen composer', () => {
  const state = createSidebarState()
  transitionWorkspace(state, 'completed', { content: 'Previous report' })
  transitionWorkspace(state, 'failed', { error: 'Rerun failed' })
  assert.equal(state.mode, 'result')
  assert.equal(state.content, 'Previous report')
  transitionWorkspace(state, 'failed', { error: 'Submit failed', retryCompose: true })
  assert.equal(state.mode, 'compose')
  transitionWorkspace(state, 'completed', { content: 'New report' })
  assert.equal(state.error, '')
  assert.equal(state.content, 'New report')
  assert.throws(() => transitionWorkspace(state, 'invalid'), /Unknown/)
})

test('resetting analysis details isolates the next goal without resetting media playback', () => {
  const state = createSidebarState()
  Object.assign(state, {
    plan: { tasks: ['old'] },
    feedback: 1,
    followUpLoading: true,
    playbackUrl: 'video',
  })
  resetAnalysisDetails(state)
  assert.equal(state.plan, null)
  assert.equal(state.feedback, null)
  assert.equal(state.followUpLoading, false)
  assert.equal(state.playbackUrl, 'video')
})
