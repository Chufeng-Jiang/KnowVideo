/**
 * Adapt backend TaskStage values to the five-stage sidebar timeline.
 *
 * The backend sends finer-grained states for checkpoints, retries, and observability, such as
 * PLAN_COMPLETED / EXECUTOR_STARTED / CRITIC_RETRY_REQUIRED. The sidebar displays only
 * five stable product stages. Centralize the mapping so the UI does not depend on raw backend enum values.
 */
export const ANALYSIS_STAGES = Object.freeze([
  Object.freeze(['VIDEO_CONTEXT', 'Parse audio and visuals']),
  Object.freeze(['RETRIEVAL', 'Retrieve relevant evidence']),
  Object.freeze(['PLANNER', 'Plan analysis tasks']),
  Object.freeze(['EXECUTOR', 'Generate structured results']),
  Object.freeze(['CRITIC', 'Verify claims against evidence']),
])

const SERVER_STAGE_TO_UI_STAGE = new Map([
  ['VIDEO_CONTEXT', 'VIDEO_CONTEXT'],
  ['CONTEXT_COMPLETED', 'VIDEO_CONTEXT'],
  ['CHUNKS_COMPLETED', 'RETRIEVAL'],
  ['RETRIEVAL', 'RETRIEVAL'],
  ['AGENT_LOOP', 'PLANNER'],
  ['PLAN_COMPLETED', 'PLANNER'],
  ['EXECUTOR_STARTED', 'EXECUTOR'],
  ['EXECUTOR_COMPLETED', 'EXECUTOR'],
  ['CRITIC_STARTED', 'CRITIC'],
  ['CRITIC_PASSED', 'CRITIC'],
  ['CRITIC_RETRY_REQUIRED', 'CRITIC'],
  ['EVIDENCE_REFRESHED', 'CRITIC'],
  ['ANALYSIS_COMPLETED', 'CRITIC'],
  ['ANALYSIS_COMPLETED_WITH_WARNINGS', 'CRITIC'],
  ['COMPLETED', 'CRITIC'],
  ['COMPLETED_REUSED', 'CRITIC'],
])

/** Return null for unknown or non-analysis stages; callers should retain the last known stage. */
export function analysisStageOf(serverStage) {
  return SERVER_STAGE_TO_UI_STAGE.get(serverStage) || null
}

export function analysisStageLabelOf(serverStage) {
  const uiStage = analysisStageOf(serverStage)
  return ANALYSIS_STAGES.find(([stage]) => stage === uiStage)?.[1] || null
}
