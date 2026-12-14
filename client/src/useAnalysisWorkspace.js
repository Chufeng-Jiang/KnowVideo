import {
  DEFAULT_GOAL,
  createSidebarState,
  transitionWorkspace,
  resetAnalysisDetails,
} from './workspaceState.js'
import { createRequestScope } from './requestScope.js'
import { useVideoPlayback } from './useVideoPlayback.js'
import { computed, ref, watch } from 'vue'
import { API_BASE, apiRequest, captureAuthSession } from './api.js'
import { DEMO_EVALUATION, DEMO_ITEM, DEMO_PLAN, DEMO_RESULT, DEMO_TRACE } from './demoData.js'
import { renderMarkdown } from './markdown.js'

// Analysis modes map directly to the backend AnalysisMode enum; value is sent as the mode parameter.
// AUTO is a frontend-only option: call /analysis/route before submission to resolve a concrete mode.
// Never send AUTO to keyed backend endpoints, ensuring consistent keys for reads and writes.
const ANALYSIS_MODES = [
  { value: 'AUTO', title: 'Auto', description: 'AI selects a mode based on your goal' },
  {
    value: 'GENERAL',
    title: 'General',
    description: 'Conclusions · Timestamped evidence · Suggestions',
  },
  {
    value: 'LEARNING',
    title: 'Learning',
    description: 'Topic outline · Key concepts · Self-test questions',
  },
  { value: 'REVIEW', title: 'Review', description: 'Logical gaps · Overstatements · Omissions' },
  { value: 'CREATION', title: 'Creation', description: 'Highlights · Titles · Narration scripts' },
]
const GOAL_PRESETS = [
  {
    title: 'Study notes',
    description: 'Chapters, concepts, and review suggestions',
    prompt:
      'Generate structured study notes with chapter-by-chapter concepts, key timestamps, and review suggestions',
  },
  {
    title: 'Meeting minutes',
    description: 'Decisions, disagreements, and action items',
    prompt:
      'Generate meeting minutes with main topics, decisions, disagreements, action items, and corresponding timestamps',
  },
  {
    title: 'Instruction manual',
    description: 'Steps, conditions, and error handling',
    prompt:
      'Generate an actionable manual with prerequisites, procedures, precautions, error handling, and corresponding timestamps',
  },
]
const STAGE_LABELS = {
  VIDEO_CONTEXT: 'Parse audio and visuals',
  RETRIEVAL: 'Retrieve relevant evidence',
  PLANNER: 'Plan analysis tasks',
  EXECUTOR: 'Generate structured results',
  CRITIC: 'Verify claims against evidence',
}

export function useAnalysisWorkspace({
  demoMode,
  taskStreams,
  showMessage,
  refreshMediaList,
  findMediaItem,
  onAnswerAppended = () => {},
}) {
  const sidebar = ref(createSidebarState())
  const transition = (event, details) => transitionWorkspace(sidebar.value, event, details)
  const { loadPlayback, retryPlayback, handlePlaybackError, cancelPlayback } = useVideoPlayback({
    sidebar,
  })
  const evidenceRequests = createRequestScope()
  const cancelEvidenceSearch = () => {
    evidenceRequests.cancel()
    sidebar.value.evidenceLoading = false
  }
  watch(
    () => sidebar.value.evidenceQuery,
    () => {
      cancelEvidenceSearch()
      sidebar.value.evidenceResults = []
      sidebar.value.evidenceError = ''
      sidebar.value.evidenceLoading = false
    },
    { flush: 'sync' },
  )
  let historyRequestVersion = 0
  let metadataRequestVersion = 0
  // Keep a generation for view reuse: the same video/goal can be opened twice
  // while an earlier request is still in flight.
  let workspaceVersion = 0
  const captureWorkspace = () => {
    const version = workspaceVersion
    const isCurrentSession = captureAuthSession()
    return () => version === workspaceVersion && isCurrentSession()
  }
  const traceStages = computed(() =>
    Object.entries(sidebar.value.trace?.stageDurationMs || {}).map(([stage, duration]) => [
      STAGE_LABELS[stage] || stage,
      formatDuration(duration),
    ]),
  )
  const renderedMarkdown = computed(() => renderMarkdown(sidebar.value.content))
  const isCurrentWorkspace = (id, type, goal = null, analysisMode = null) =>
    sidebar.value.mediaId === id &&
    sidebar.value.type === type &&
    (goal === null || sidebar.value.goal === goal) &&
    (analysisMode === null || sidebar.value.analysisMode === analysisMode)

  const openSidebar = (type, title) => {
    cancelEvidenceSearch()
    workspaceVersion += 1
    historyRequestVersion += 1
    sidebar.value.visible = true
    sidebar.value.type = type
    sidebar.value.title = title
    transition('running', { content: '' })
  }

  const closeSidebar = () => {
    if (sidebar.value.type === 'ai' && sidebar.value.mediaId) {
      // Persist goal and mode together: both identify the task and must be restored together.
      // Using a different mode to query status would hide previous results from non-general modes.
      saveGoalDraft(sidebar.value.mediaId, sidebar.value.goal)
      saveModeDraft(sidebar.value.mediaId, sidebar.value.analysisMode)
    }
    cancelEvidenceSearch()
    historyRequestVersion += 1
    sidebar.value.evidenceLoading = false
    sidebar.value.visible = false
  }

  const refreshAgentMeta = async (
    id,
    goal,
    includeEvaluation,
    analysisMode = sidebar.value.analysisMode || 'GENERAL',
  ) => {
    const isCurrent = captureWorkspace()
    const version = ++metadataRequestVersion
    const params = new URLSearchParams({ id: String(id), goal, mode: analysisMode })
    const requests = [
      apiRequest(`/analysis/agent-plan?${params}`),
      apiRequest(`/analysis/agent-trace?${params}`),
    ]
    if (includeEvaluation) requests.push(apiRequest(`/analysis/agent-evaluation?${params}`))

    const settled = await Promise.allSettled(requests)
    const [plan, trace, evaluation] = await Promise.all(settled.map(readSettledJson))
    if (
      !isCurrent() ||
      version !== metadataRequestVersion ||
      !isCurrentWorkspace(id, 'ai', goal, analysisMode)
    )
      return
    if (plan && !sidebar.value.editingPlan) sidebar.value.plan = plan
    if (trace) sidebar.value.trace = trace
    if (includeEvaluation && evaluation) sidebar.value.evaluation = evaluation
  }

  const startTaskStream = (id, type, goal = '', analysisMode = 'GENERAL') => {
    const isCurrentSession = captureAuthSession()
    const resolvedMode = analysisMode || 'GENERAL'
    const scope = type === 'ai' ? analysisScope(goal, resolvedMode) : ''
    const isCurrentTask = () =>
      isCurrentSession() &&
      isCurrentWorkspace(
        id,
        type,
        type === 'ai' ? goal : null,
        type === 'ai' ? resolvedMode : null,
      ) &&
      (type !== 'ai' || sidebar.value.mode === 'result')
    const taskLabel = type === 'ai' ? 'AI analysis' : 'Text extraction'
    const finish = async (result, failed = false, signal, previous) => {
      if (!isCurrentSession() || signal?.aborted) return
      const watching = sidebar.value.visible && isCurrentTask()
      if (watching) {
        transition(failed ? 'failed' : 'completed', {
          content: failed ? previous || sidebar.value.content : result,
          error: result,
        })
        if (type === 'ai' && !failed) void refreshAgentMeta(id, goal, true, resolvedMode)
      }
      if (!isCurrentSession() || signal?.aborted) return
      // Include the filename so users can identify completed tasks after switching videos.
      const filename = watching ? '' : findMediaItem(id)?.filename || ''
      const suffix = filename ? ` · ${filename}` : ''
      showMessage(
        failed
          ? `${taskLabel} failed${suffix}: ${result || 'Please try again later'}`
          : `${taskLabel} completed${suffix}`,
        failed,
      )
    }

    const params = new URLSearchParams({ id: String(id) })
    if (type === 'ai') {
      params.set('goal', goal)
      params.set('mode', resolvedMode)
    }
    const path =
      type === 'ai'
        ? `/analysis/analysis-events?${params}`
        : `/analysis/transcription-events?${params}`

    taskStreams.start(
      id,
      type,
      scope,
      path,
      async (status, signal) => {
        if (!isCurrentSession() || signal?.aborted) return
        if (isCurrentTask()) {
          // Any received event confirms connectivity; clear the reconnecting notice.
          sidebar.value.streamOffline = false
          sidebar.value.streamRetry = 0
          if (status.message && (status.state === 'PROCESSING' || status.state === 'QUEUED')) {
            sidebar.value.statusMessage = status.message
          }
        }
        if (
          type === 'ai' &&
          status.stage === 'PLAN_COMPLETED' &&
          status.state === 'PROCESSING' &&
          isCurrentTask()
        ) {
          void refreshAgentMeta(id, goal, false, resolvedMode)
        }
        if (!isCurrentSession() || signal?.aborted) return
        if (status.state === 'COMPLETED') {
          await finish(status.result || (type === 'ai' ? 'Analysis complete' : ''), false, signal)
          if (isCurrentSession()) void refreshMediaList()
        } else if (status.state === 'FAILED') {
          await finish(status.message || 'Task execution failed', true, signal, status.result)
        }
      },
      (error, attempt, terminal = false) => {
        // isCurrentTask prevents errors from old tasks from affecting the UI after switching videos or closing the panel.
        if (terminal) {
          console.warn('task event stream stopped', error)
          if (!isCurrentTask()) return
          transition('failed', {
            error: error?.message || 'The task event stream disconnected. Please try again later',
            retryCompose: type === 'ai',
          })
          return
        }
        console.warn('task event stream reconnecting', error)
        if (!isCurrentTask()) return
        sidebar.value.streamOffline = true
        sidebar.value.streamRetry = attempt || 1
      },
    )
  }

  const transcribe = async (id) => {
    const item = findMediaItem(id)
    if (demoMode) {
      openSidebar('text', 'ASR transcript')
      transition('completed', { content: item?.transcriptText || DEMO_ITEM.transcriptText })
      return
    }
    const panelTitle = item?.filename
      ? `Full text extraction · ${item.filename}`
      : 'Full text extraction'
    if (taskStreams.has(id, 'text')) {
      openSidebar('text', panelTitle)
      sidebar.value.mediaId = id
      sidebar.value.statusMessage =
        'Text extraction continues in the background; progress will sync automatically'
      return
    }

    openSidebar('text', panelTitle)
    sidebar.value.mediaId = id
    const isCurrent = captureWorkspace()
    const isCurrentSession = captureAuthSession()
    sidebar.value.statusMessage = 'Extraction submitted. Transcribing audio'
    try {
      const current = await apiRequest(`/analysis/transcription-status?id=${id}`)
      if (!current.ok) throw new Error(await current.text())
      const currentStatus = await current.json()
      if (!isCurrentSession()) return
      if (
        currentStatus.state === 'FAILED' &&
        currentStatus.result &&
        isCurrent() &&
        isCurrentWorkspace(id, 'text')
      )
        sidebar.value.content = currentStatus.result
      if (currentStatus.state === 'COMPLETED') {
        if (isCurrent() && isCurrentWorkspace(id, 'text')) {
          transition('completed', { content: currentStatus.result || '' })
        }
        return
      }
      if (currentStatus.state === 'QUEUED' || currentStatus.state === 'PROCESSING') {
        if (isCurrent() && isCurrentWorkspace(id, 'text') && currentStatus.message) {
          sidebar.value.statusMessage = currentStatus.message
        }
        startTaskStream(id, 'text')
        return
      }
      const response = await apiRequest(`/analysis/transcribe?id=${id}`, { method: 'POST' })
      if (!response.ok) throw new Error(await response.text())
      if (!isCurrentSession()) return
      startTaskStream(id, 'text')
    } catch (error) {
      if (isCurrent() && isCurrentWorkspace(id, 'text')) {
        transition('failed', {
          content: '',
          error: error.message || 'Text extraction failed. Please try again later',
        })
      }
    }
  }

  const analyze = async (id, goal, mode = 'GENERAL') => {
    const isCurrentSession = captureAuthSession()
    const isCurrent = captureWorkspace()
    const resolvedMode = mode || 'GENERAL'
    const scope = analysisScope(goal, resolvedMode)
    if (taskStreams.has(id, 'ai', scope)) {
      transition('running', {
        message: 'Analysis for this goal is already running. Resuming progress tracking',
      })
      return
    }

    transition('running', {
      content: '',
      message: 'Task submitted. Waiting to enter the Agent pipeline',
    })
    try {
      const params = new URLSearchParams({ id: String(id), goal, mode: resolvedMode })
      const response = await apiRequest(`/analysis/ai?${params}`, { method: 'POST' })
      const message = await response.text()
      if (!isCurrentSession()) return
      if (response.status === 409) {
        startTaskStream(id, 'ai', goal, resolvedMode)
        refreshAgentMeta(id, goal, false, resolvedMode)
        return
      }
      if (!response.ok) {
        if (isCurrent() && isCurrentWorkspace(id, 'ai', goal, resolvedMode)) {
          showMessage(message, true)
          transition('failed', { error: message, retryCompose: true })
        }
        return
      }
      startTaskStream(id, 'ai', goal, resolvedMode)
      refreshAgentMeta(id, goal, false, resolvedMode)
    } catch (error) {
      if (isCurrent() && isCurrentWorkspace(id, 'ai', goal, resolvedMode)) {
        transition('failed', { error: error.message || String(error), retryCompose: true })
      }
    }
  }

  const openAgent = async (item) => {
    workspaceVersion += 1
    const historyVersion = ++historyRequestVersion
    const isCurrent = captureWorkspace()
    cancelEvidenceSearch()
    const goal = loadGoalDraft(item.id)
    // Restore the previous mode, which identifies the task together with goal; default to General.
    const analysisMode = loadModeDraft(item.id)
    sidebar.value = {
      ...createSidebarState(),
      visible: true,
      title: `Video Agent · ${item.filename}`,
      mediaId: item.id,
      goal,
      analysisMode,
    }
    if (demoMode) return

    loadPlayback(item.id)
    try {
      const params = new URLSearchParams({
        id: String(item.id),
        goal,
        mode: sidebar.value.analysisMode || 'GENERAL',
      })
      const response = await apiRequest(`/analysis/analysis-status?${params}`)
      if (!response.ok) {
        const detail = await response.text()
        throw new Error(detail || 'Failed to load previous analysis status')
      }
      const status = await response.json()
      if (
        !isCurrent() ||
        historyVersion !== historyRequestVersion ||
        sidebar.value.mediaId !== item.id ||
        sidebar.value.goal !== goal ||
        sidebar.value.analysisMode !== analysisMode
      )
        return

      if (status.state === 'COMPLETED') {
        transition('completed', { content: status.result || '' })
        await refreshAgentMeta(item.id, goal, true, analysisMode)
      } else if (status.state === 'QUEUED' || status.state === 'PROCESSING') {
        transition('running', {
          message: status.message || 'Resuming the previous unfinished analysis',
        })
        startTaskStream(item.id, 'ai', goal, analysisMode)
        await refreshAgentMeta(item.id, goal, false, analysisMode)
      } else if (status.state === 'FAILED') {
        transition('failed', {
          content: status.result || '',
          error: status.message || 'The previous analysis did not finish. You can submit again',
        })
      }
    } catch (error) {
      console.warn('Previous analysis unavailable', error)
      if (
        isCurrent() &&
        historyVersion === historyRequestVersion &&
        sidebar.value.mediaId === item.id &&
        sidebar.value.goal === goal &&
        sidebar.value.analysisMode === analysisMode
      ) {
        transition('failed', {
          error: error.message || 'Failed to load previous analysis status. You can submit again',
        })
      }
    }
  }

  const showDemoResult = () => {
    transition('completed', { content: DEMO_RESULT })
    if (!sidebar.value.plan) sidebar.value.plan = DEMO_PLAN
    sidebar.value.trace = DEMO_TRACE
    sidebar.value.evaluation = DEMO_EVALUATION
  }

  // AUTO intent routing: the backend AI resolves a mode using the goal text. apiRequest unwraps the envelope.
  // response.json() returns { mode, reason }. The caller handles failures; this function only sends the request.
  const routeMode = async (goal) => {
    const response = await apiRequest('/analysis/route', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ goal }),
    })
    if (!response.ok) throw new Error(await response.text())
    return response.json()
  }

  const submitAgent = async () => {
    const goal = sidebar.value.goal.trim()
    if (!goal || sidebar.value.loading) return
    historyRequestVersion += 1
    workspaceVersion += 1
    metadataRequestVersion += 1
    const isCurrent = captureWorkspace()
    const mediaId = sidebar.value.mediaId
    cancelEvidenceSearch()
    sidebar.value.evidenceLoading = false
    sidebar.value.evidenceResults = []
    sidebar.value.evidenceError = ''
    // Use the same normalized goal for the backend, SSE scope, and async callbacks to avoid mismatches from whitespace.
    sidebar.value.goal = goal
    transition('compose')
    saveGoalDraft(mediaId, goal)
    resetAnalysisDetails(sidebar.value)
    if (demoMode) {
      transition('running')
      sidebar.value.plan = DEMO_PLAN
      sidebar.value.trace = DEMO_TRACE
      setTimeout(() => {
        if (isCurrent()) showDemoResult()
      }, 450)
      return
    }
    let mode = sidebar.value.analysisMode || 'GENERAL'
    if (mode === 'AUTO') {
      // Resolve AUTO before submission and store the result in sidebar.analysisMode.
      // Use that mode for status queries, reruns, and metadata refreshes so keys match the submitted task.
      transition('running', { content: '', message: 'Identifying analysis intent…' })
      let decision = null
      try {
        decision = await routeMode(goal)
      } catch (error) {
        console.warn('intent routing failed', error)
      }
      // Routing is asynchronous; apply its result only if the user has not switched videos or goals.
      if (!isCurrent() || sidebar.value.mediaId !== mediaId || sidebar.value.goal.trim() !== goal)
        return
      if (decision && decision.mode) {
        mode = decision.mode
        showMessage(`AI selected ${modeTitle(mode)} mode: ${decision.reason || ''}`.trim())
      } else {
        mode = 'GENERAL'
        showMessage('Intent detection is unavailable. Using General mode', true)
      }
      sidebar.value.analysisMode = mode
    }
    // Remember the resolved mode so reopening the panel retrieves the correct results.
    saveModeDraft(mediaId, mode)
    await analyze(mediaId, goal, mode)
  }

  const startNewAnalysis = () => {
    historyRequestVersion += 1
    workspaceVersion += 1
    transition('compose')
  }

  const startPlanEdit = () => {
    sidebar.value.planDraft = [...(sidebar.value.plan?.tasks || [])]
    sidebar.value.editingPlan = true
  }

  const cancelPlanEdit = () => {
    sidebar.value.editingPlan = false
    sidebar.value.planDraft = []
  }

  const addPlanTask = () => {
    if (sidebar.value.planDraft.length < 5) sidebar.value.planDraft.push('')
  }

  const removePlanTask = (index) => {
    if (sidebar.value.planDraft.length > 1) sidebar.value.planDraft.splice(index, 1)
  }

  const rerunWithPlan = async () => {
    if (sidebar.value.rerunLoading) return
    const tasks = sidebar.value.planDraft.map((task) => task.trim()).filter(Boolean)
    if (!tasks.length || tasks.length > 5) {
      showMessage('The plan must contain 1 to 5 valid tasks', true)
      return
    }
    // A revised plan is a new generation even when media, goal and mode are unchanged.
    workspaceVersion += 1
    historyRequestVersion += 1
    metadataRequestVersion += 1
    const isCurrent = captureWorkspace()
    const isCurrentSession = captureAuthSession()
    sidebar.value.followUpLoading = false
    sidebar.value.feedbackLoading = false
    cancelEvidenceSearch()
    sidebar.value.evidenceLoading = false
    sidebar.value.evidenceResults = []
    sidebar.value.evidenceError = ''
    if (demoMode) {
      sidebar.value.plan = { ...DEMO_PLAN, tasks }
      cancelPlanEdit()
      transition('running')
      setTimeout(() => {
        if (isCurrent()) showDemoResult()
      }, 450)
      return
    }

    const mediaId = sidebar.value.mediaId
    const goal = sidebar.value.goal
    const analysisMode = sidebar.value.analysisMode || 'GENERAL'
    sidebar.value.rerunLoading = true
    try {
      const reviseParams = new URLSearchParams({ mode: analysisMode })
      const response = await apiRequest(`/analysis/agent-revise?${reviseParams}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          mediaId,
          goal,
          correctedTasks: tasks,
          comment: 'Rerun after the user edited the Planner tasks',
        }),
      })
      const message = await response.text()
      if (!response.ok) throw new Error(message || 'Resubmission failed')
      if (!isCurrentSession()) return
      if (isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode)) {
        sidebar.value.plan = { ...sidebar.value.plan, tasks }
        cancelPlanEdit()
        metadataRequestVersion += 1
        sidebar.value.trace = null
        sidebar.value.evaluation = null
        sidebar.value.feedback = null
        transition('running', { message: 'Submitted the new plan. Rerunning analysis' })
      }
      startTaskStream(mediaId, 'ai', goal, analysisMode)
    } catch (error) {
      if (isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode)) {
        showMessage(error.message || 'Resubmission failed', true)
      }
    } finally {
      if (isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode))
        sidebar.value.rerunLoading = false
    }
  }

  const submitFollowUp = async () => {
    const isCurrent = captureWorkspace()
    const question = sidebar.value.followUp.trim()
    if (
      !question ||
      sidebar.value.followUpLoading ||
      sidebar.value.loading ||
      sidebar.value.rerunLoading
    )
      return
    if (demoMode) {
      sidebar.value.content += `\n\n## Follow-up\n${question}\n\nAs explained at 08:42, the iterative approach uses an explicit stack for pending nodes. Time complexity remains O(n), with O(h) extra space.`
      if (sidebar.value.followUp.trim() === question) sidebar.value.followUp = ''
      onAnswerAppended()
      return
    }

    const mediaId = sidebar.value.mediaId
    const goal = sidebar.value.goal
    const analysisMode = sidebar.value.analysisMode || 'GENERAL'
    sidebar.value.followUpLoading = true
    try {
      const response = await apiRequest('/analysis/follow-up', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ id: mediaId, question, goal, mode: analysisMode }),
        timeoutMs: 120000,
      })
      const answer = await response.text()
      if (!response.ok) throw new Error(answer || 'Follow-up failed')
      if (isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode)) {
        sidebar.value.content += `\n\n## Follow-up\n${question}\n\n${answer}`
        if (sidebar.value.followUp.trim() === question) sidebar.value.followUp = ''
        // Scroll to the answer appended at the end so users can see the response.
        onAnswerAppended()
      }
    } catch (error) {
      if (isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode)) {
        showMessage(`❌ ${error.message}`, true)
      }
    } finally {
      if (isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode))
        sidebar.value.followUpLoading = false
    }
  }

  const searchEvidence = async () => {
    const query = sidebar.value.evidenceQuery.trim()
    if (!query || !sidebar.value.visible || sidebar.value.evidenceLoading) return
    cancelEvidenceSearch()
    const pending = evidenceRequests.begin()
    const mediaId = sidebar.value.mediaId
    const isCurrent = captureWorkspace()
    const canApply = () => isCurrent() && pending.isCurrent() && sidebar.value.mediaId === mediaId
    sidebar.value.evidenceLoading = true
    sidebar.value.evidenceError = ''
    sidebar.value.evidenceResults = []
    try {
      if (demoMode) {
        const demoResults = [
          {
            startMs: 522000,
            endMs: 582000,
            source: 'ASR+OCR',
            snippet:
              'Iterative traversal stores pending nodes in an explicit stack. The video shows preorder traversal.',
            transcript: 'Iterative traversal stores pending nodes in an explicit stack.',
            ocrTexts: ['Preorder traversal: root, left subtree, right subtree'],
          },
        ]
        if (canApply()) {
          sidebar.value.evidenceResults = demoResults
        }
        return
      }
      const params = new URLSearchParams({
        id: String(mediaId),
        query,
      })
      const response = await apiRequest(`/analysis/evidence-search?${params}`, {
        signal: pending.signal,
      })
      if (!response.ok) {
        const detail = await response.text()
        throw new Error(detail || 'Video evidence search failed')
      }
      const results = await response.json()
      if (!canApply()) return
      sidebar.value.evidenceResults = Array.isArray(results) ? results : []
      if (!sidebar.value.evidenceResults.length) {
        sidebar.value.evidenceError = 'No matching video evidence found'
      }
    } catch (error) {
      if (!canApply()) return
      sidebar.value.evidenceResults = []
      sidebar.value.evidenceError = error.message || 'Video evidence search failed'
    } finally {
      if (canApply()) sidebar.value.evidenceLoading = false
      pending.finish()
    }
  }

  const sendFeedback = async (rating) => {
    const isCurrent = captureWorkspace()
    if (sidebar.value.feedbackLoading || sidebar.value.feedback === rating) return
    if (demoMode) {
      sidebar.value.feedback = rating
      showMessage('Demo feedback recorded')
      return
    }
    const mediaId = sidebar.value.mediaId
    const goal = sidebar.value.goal
    const analysisMode = sidebar.value.analysisMode || 'GENERAL'
    sidebar.value.feedbackLoading = true
    try {
      const response = await apiRequest('/analysis/agent-feedback', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ mediaId, goal, mode: analysisMode, rating }),
      })
      if (!response.ok) throw new Error(await response.text())
      if (isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode)) {
        sidebar.value.feedback = rating
        showMessage('Feedback recorded')
      }
    } catch (error) {
      if (isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode)) {
        showMessage(`❌ ${error.message}`, true)
      }
    } finally {
      if (isCurrent() && isCurrentWorkspace(mediaId, 'ai', goal, analysisMode))
        sidebar.value.feedbackLoading = false
    }
  }

  const resetWorkspace = () => {
    cancelPlayback()
    workspaceVersion += 1
    historyRequestVersion += 1
    cancelEvidenceSearch()
    sidebar.value = createSidebarState()
  }

  const discardMediaWorkspace = (mediaId) => {
    taskStreams.stopMedia(mediaId)
    try {
      localStorage.removeItem(goalDraftKey(mediaId))
      localStorage.removeItem(modeDraftKey(mediaId))
    } catch {
      // Storage being unavailable should not block media deletion.
    }
    if (sidebar.value.mediaId === mediaId) resetWorkspace()
  }

  return {
    sidebar,
    goalPresets: GOAL_PRESETS,
    analysisModes: ANALYSIS_MODES,
    traceStages,
    renderedMarkdown,
    transcribe,
    closeSidebar,
    openAgent,
    submitAgent,
    startNewAnalysis,
    showDemoResult,
    startPlanEdit,
    cancelPlanEdit,
    addPlanTask,
    removePlanTask,
    rerunWithPlan,
    submitFollowUp,
    searchEvidence,
    sendFeedback,
    retryPlayback,
    handlePlaybackError,
    resetWorkspace,
    discardMediaWorkspace,
  }
}

async function readSettledJson(result) {
  if (result.status !== 'fulfilled' || !result.value.ok) return null
  try {
    return await result.value.json()
  } catch (error) {
    console.warn('Agent metadata response is invalid', error)
    return null
  }
}

function modeTitle(value) {
  return ANALYSIS_MODES.find((m) => m.value === value)?.title || value
}

function analysisScope(goal, mode) {
  return `${mode || 'GENERAL'}:${goal}`
}

function formatDuration(value) {
  const milliseconds = Number(value) || 0
  if (milliseconds < 1000) return `${Math.round(milliseconds)} ms`
  return `${(milliseconds / 1000).toFixed(milliseconds < 10_000 ? 1 : 0)} s`
}

function draftOwner() {
  try {
    return (
      encodeURIComponent(API_BASE) +
      ':' +
      (JSON.parse(localStorage.getItem('user') || '{}')?.id || 'guest')
    )
  } catch {
    return 'guest'
  }
}
function goalDraftKey(mediaId) {
  return `knowvedio:goal:${draftOwner()}:${mediaId}`
}

function loadGoalDraft(mediaId) {
  try {
    return localStorage.getItem(goalDraftKey(mediaId)) || DEFAULT_GOAL
  } catch {
    return DEFAULT_GOAL
  }
}

function saveGoalDraft(mediaId, goal) {
  if (!mediaId || !goal?.trim()) return
  try {
    localStorage.setItem(goalDraftKey(mediaId), goal.trim())
  } catch {
    // Private browsing can disable storage; the current session still works.
  }
}

function modeDraftKey(mediaId) {
  return `knowvedio:mode:${draftOwner()}:${mediaId}`
}

function loadModeDraft(mediaId) {
  try {
    return localStorage.getItem(modeDraftKey(mediaId)) || 'GENERAL'
  } catch {
    return 'GENERAL'
  }
}

// Persist only concrete modes. AUTO is temporary and must be resolved before saving a draft.
// Otherwise reopening queries AUTO (interpreted as GENERAL by the backend) and misses the actual results.
function saveModeDraft(mediaId, mode) {
  if (!mediaId || !mode || mode === 'AUTO') return
  try {
    localStorage.setItem(modeDraftKey(mediaId), mode)
  } catch {
    // Private browsing can disable storage; the current session still works.
  }
}
