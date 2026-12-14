export const DEFAULT_GOAL =
  'Understand the core video content, extract key conclusions, and provide timestamped evidence and actionable suggestions'

export function createSidebarState() {
  return {
    visible: false,
    type: 'ai',
    mode: 'compose',
    title: '',
    content: '',
    error: '',
    loading: false,
    statusMessage: '',
    streamOffline: false,
    streamRetry: 0,
    mediaId: null,
    goal: DEFAULT_GOAL,
    analysisMode: 'GENERAL',
    playbackUrl: '',
    playbackLoading: false,
    playbackError: '',
    followUp: '',
    followUpLoading: false,
    evidenceQuery: '',
    evidenceLoading: false,
    evidenceResults: [],
    evidenceError: '',
    plan: null,
    trace: null,
    evaluation: null,
    feedback: null,
    feedbackLoading: false,
    editingPlan: false,
    planDraft: [],
    rerunLoading: false,
  }
}

/**
 * Main task transitions own mode/loading/error/status and connection indicators.
 * Playback, evidence search, feedback and follow-up retain independent busy states.
 * Closing a panel only changes visibility: server tasks can continue in the background.
 */
export function transitionWorkspace(state, event, details = {}) {
  if (!['compose', 'running', 'completed', 'failed'].includes(event)) {
    throw new Error('Unknown workspace transition: ' + event)
  }
  if (Object.hasOwn(details, 'content')) state.content = details.content
  state.loading = event === 'running'
  state.mode =
    event === 'compose' || (event === 'failed' && (details.retryCompose || !state.content))
      ? 'compose'
      : 'result'
  state.error = event === 'failed' ? details.error || 'Task failed. Please try again' : ''
  state.statusMessage = event === 'running' ? details.message || '' : ''
  state.streamOffline = false
  state.streamRetry = 0
}

export function resetAnalysisDetails(state) {
  Object.assign(state, {
    plan: null,
    trace: null,
    evaluation: null,
    feedback: null,
    followUp: '',
    followUpLoading: false,
    feedbackLoading: false,
    editingPlan: false,
    planDraft: [],
    rerunLoading: false,
  })
}
