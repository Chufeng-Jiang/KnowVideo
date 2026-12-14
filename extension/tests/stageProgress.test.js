import assert from 'node:assert/strict'
import { test } from 'node:test'
import { ANALYSIS_STAGES, analysisStageLabelOf, analysisStageOf } from '../lib/stageProgress.js'

test('sidebar displays five fixed product stages', () => {
  assert.deepEqual(
    ANALYSIS_STAGES.map(([key]) => key),
    ['VIDEO_CONTEXT', 'RETRIEVAL', 'PLANNER', 'EXECUTOR', 'CRITIC'],
  )
})

test('maps emitted backend TaskStage values', () => {
  const expected = {
    VIDEO_CONTEXT: 'VIDEO_CONTEXT',
    CONTEXT_COMPLETED: 'VIDEO_CONTEXT',
    CHUNKS_COMPLETED: 'RETRIEVAL',
    RETRIEVAL: 'RETRIEVAL',
    AGENT_LOOP: 'PLANNER',
    PLAN_COMPLETED: 'PLANNER',
    EXECUTOR_STARTED: 'EXECUTOR',
    EXECUTOR_COMPLETED: 'EXECUTOR',
    CRITIC_STARTED: 'CRITIC',
    CRITIC_PASSED: 'CRITIC',
    CRITIC_RETRY_REQUIRED: 'CRITIC',
    EVIDENCE_REFRESHED: 'CRITIC',
    ANALYSIS_COMPLETED: 'CRITIC',
    ANALYSIS_COMPLETED_WITH_WARNINGS: 'CRITIC',
    COMPLETED: 'CRITIC',
    COMPLETED_REUSED: 'CRITIC',
  }

  for (const [serverStage, uiStage] of Object.entries(expected)) {
    assert.equal(analysisStageOf(serverStage), uiStage, serverStage)
  }
})

test('unknown, failure, and retry states preserve the last stage', () => {
  for (const stage of [null, '', 'QUEUED', 'RETRYING', 'FAILED', 'DEAD_LETTERED', 'UNKNOWN']) {
    assert.equal(analysisStageOf(stage), null, String(stage))
  }
})

test('top status labels use the same stage mapping', () => {
  assert.equal(analysisStageLabelOf('PLAN_COMPLETED'), 'Plan analysis tasks')
  assert.equal(analysisStageLabelOf('CRITIC_RETRY_REQUIRED'), 'Verify claims against evidence')
  assert.equal(analysisStageLabelOf('RETRYING'), null)
})
