<template>
  <div
    :ref="panelRef"
    class="sidebar-panel"
    :class="{ 'is-open': sidebar.visible }"
    :inert="!sidebar.visible"
    role="dialog"
    aria-modal="true"
    tabindex="-1"
    :aria-label="sidebar.title || 'Task details'"
    @keydown="trapPanelFocus($event, $event.currentTarget)"
  >
    <div class="sidebar-header">
      <div class="sidebar-title">
        <span class="icon" v-if="sidebar.type === 'ai'">
          <svg
            width="24"
            height="24"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="1.5"
            stroke-linecap="round"
            stroke-linejoin="round"
          >
            <path d="M2 12h2"></path>
            <path d="M20 12h2"></path>
            <path d="M12 2v2"></path>
            <path d="M12 20v2"></path>
            <path d="M20.2 6.47l-1.4 1.4"></path>
            <path d="M15.9 5.35l-1.4-1.4"></path>
            <path d="M9 11a3 3 0 1 0 6 0a3 3 0 0 0-6 0"></path>
          </svg>
        </span>
        <span class="icon" v-else>
          <svg
            width="24"
            height="24"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="1.5"
            stroke-linecap="round"
            stroke-linejoin="round"
          >
            <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"></path>
            <polyline points="14 2 14 8 20 8"></polyline>
            <line x1="16" y1="13" x2="8" y2="13"></line>
            <line x1="16" y1="17" x2="8" y2="17"></line>
            <polyline points="10 9 9 9 8 9"></polyline>
          </svg>
        </span>
        {{ sidebar.title }}
      </div>
      <button class="close-btn" @click="closeSidebar" aria-label="Close analysis panel">×</button>
    </div>
    <div :ref="bodyRef" class="sidebar-body">
      <div v-if="sidebar.type === 'ai'" class="video-evidence">
        <video
          v-if="sidebar.playbackUrl"
          :ref="playerRef"
          :src="sidebar.playbackUrl"
          controls
          playsinline
          preload="metadata"
          @error="handlePlaybackError"
        ></video>
        <div v-else-if="sidebar.playbackLoading" class="video-evidence-loading">
          Loading original video...
        </div>
        <div v-else-if="sidebar.playbackError" class="video-evidence-error" role="alert">
          <span>{{ sidebar.playbackError }}</span>
          <button type="button" @click="retryPlayback">Reload</button>
        </div>
        <p v-if="sidebar.playbackUrl">
          Click a timestamp in the results to jump to that point in the video
        </p>
      </div>
      <div v-if="sidebar.type === 'ai' && sidebar.mode === 'compose'" class="agent-composer">
        <p class="agent-caption">Choose an analysis mode (determines the output format)</p>
        <div class="goal-presets agent-mode-row">
          <button
            v-for="m in analysisModes"
            :key="m.value"
            :class="{ active: sidebar.analysisMode === m.value }"
            @click="sidebar.analysisMode = m.value"
          >
            <strong>{{ m.title }}</strong>
            <span>{{ m.description }}</span>
          </button>
        </div>
        <p class="agent-caption">Tell the Agent what you want to produce from this video</p>
        <p v-if="sidebar.error" class="inline-error" role="alert">{{ sidebar.error }}</p>
        <textarea
          v-model="sidebar.goal"
          aria-label="Analysis goal"
          maxlength="500"
          placeholder="For example: summarize the key points with timestamped evidence and actionable suggestions (Ctrl / ⌘ + Enter to submit)"
          @keydown.ctrl.enter.prevent="submitAgent"
          @keydown.meta.enter.prevent="submitAgent"
        ></textarea>
        <p v-if="sidebar.goal.length > 400" class="field-counter">
          {{ sidebar.goal.length }} / 500 characters
        </p>
        <div class="goal-presets">
          <button
            v-for="preset in goalPresets"
            :key="preset.title"
            :class="{ active: sidebar.goal === preset.prompt }"
            @click="sidebar.goal = preset.prompt"
          >
            <strong>{{ preset.title }}</strong>
            <span>{{ preset.description }}</span>
          </button>
        </div>
        <button class="agent-run-btn" :disabled="!sidebar.goal.trim()" @click="submitAgent">
          {{ sidebar.error ? 'Analyze again' : 'Start analysis' }}
        </button>
      </div>

      <div v-else-if="sidebar.loading" class="agent-running">
        <div class="loading-state">
          <div class="quantum-loader small"></div>
          <p aria-live="polite">{{ loadingHeadline }}</p>
          <p v-if="sidebar.streamOffline" class="stream-offline" role="status">
            Disconnected. Reconnecting (attempt {{ sidebar.streamRetry }}) · The task is still
            running on the server
          </p>
          <p class="loading-hint">
            You can close this panel. The task will continue in the background and notify you when
            complete
          </p>
        </div>
        <div v-if="sidebar.plan?.tasks?.length" class="agent-meta-block">
          <span class="meta-label">Task plan</span>
          <ol>
            <li v-for="task in sidebar.plan.tasks" :key="task">{{ task }}</li>
          </ol>
        </div>
        <AgentDiagnostics title="Completed stages" :trace-stages="traceStages" />
      </div>

      <div v-else>
        <div v-if="sidebar.type === 'ai'">
          <p v-if="sidebar.error" class="inline-error" role="alert">{{ sidebar.error }}</p>
          <div class="result-actions">
            <button type="button" @click="startNewAnalysis">Change output</button>
            <button type="button" :disabled="!sidebar.content" @click="copyResult">
              Copy results
            </button>
            <button type="button" :disabled="!sidebar.content" @click="downloadResult">
              Export Markdown
            </button>
          </div>
          <div class="evidence-search">
            <div class="evidence-search-form">
              <input
                v-model="sidebar.evidenceQuery"
                aria-label="Search video evidence"
                maxlength="500"
                placeholder="Find slides, subtitles, code, or an explanation"
                @keyup.enter="searchEvidence"
              />
              <button
                type="button"
                :disabled="sidebar.evidenceLoading || !sidebar.evidenceQuery.trim()"
                @click="searchEvidence"
              >
                {{ sidebar.evidenceLoading ? 'Searching' : 'Find evidence' }}
              </button>
            </div>
            <p v-if="sidebar.evidenceError" class="evidence-search-error" aria-live="polite">
              {{ sidebar.evidenceError }}
            </p>
            <div
              v-if="sidebar.evidenceResults.length"
              class="evidence-search-results"
              aria-live="polite"
            >
              <button
                v-for="hit in sidebar.evidenceResults"
                :key="`${hit.startMs}-${hit.endMs}`"
                type="button"
                :title="hit.snippet || 'No text available for this segment'"
                @click="focusEvidence(hit)"
              >
                <strong>{{ formatEvidenceTime(hit.startMs) }}</strong>
                <small>{{ hit.source || 'Video evidence' }}</small>
                <span>{{ hit.snippet || 'No text available for this segment' }}</span>
                <span v-if="hit.expanded" class="evidence-full">{{ hit.expanded }}</span>
              </button>
            </div>
          </div>
          <div class="markdown-content" v-html="renderedMarkdown" @click="seekEvidence"></div>
          <details v-if="sidebar.plan?.tasks?.length || traceStages.length" class="agent-inspector">
            <summary>Analysis details</summary>
            <div class="agent-inspector-content">
              <div v-if="sidebar.plan?.tasks?.length" class="agent-meta-block">
                <span class="meta-label">Planner tasks</span>
                <div v-if="sidebar.editingPlan" class="plan-editor">
                  <div v-for="(_, index) in sidebar.planDraft" :key="index" class="plan-editor-row">
                    <input
                      v-model="sidebar.planDraft[index]"
                      maxlength="500"
                      :aria-label="`Task ${index + 1}`"
                    />
                    <button type="button" title="Delete task" @click="removePlanTask(index)">
                      ×
                    </button>
                  </div>
                  <button v-if="sidebar.planDraft.length < 5" type="button" @click="addPlanTask">
                    Add task
                  </button>
                  <div class="plan-editor-actions">
                    <button type="button" @click="cancelPlanEdit">Cancel</button>
                    <button type="button" :disabled="sidebar.rerunLoading" @click="rerunWithPlan">
                      {{ sidebar.rerunLoading ? 'Submitting' : 'Rerun with new plan' }}
                    </button>
                  </div>
                </div>
                <template v-else>
                  <ol>
                    <li v-for="task in sidebar.plan.tasks" :key="task">{{ task }}</li>
                  </ol>
                  <button type="button" class="plan-edit-trigger" @click="startPlanEdit">
                    Edit plan
                  </button>
                </template>
              </div>
              <AgentDiagnostics :trace-stages="traceStages" :evaluation="sidebar.evaluation" />
            </div>
          </details>
          <div class="follow-up-box">
            <textarea
              v-model="sidebar.followUp"
              aria-label="Ask a follow-up question about the video"
              maxlength="500"
              placeholder="Ask a follow-up question about the video... (Ctrl / ⌘ + Enter to send)"
              @keydown.ctrl.enter.prevent="submitFollowUp"
              @keydown.meta.enter.prevent="submitFollowUp"
            ></textarea>
            <button
              :disabled="sidebar.followUpLoading || !sidebar.followUp.trim()"
              @click="submitFollowUp"
            >
              {{ sidebar.followUpLoading ? 'Analyzing' : 'Follow-up' }}
            </button>
          </div>
          <div class="feedback-row">
            <span>Was this result helpful?</span>
            <button
              :disabled="sidebar.feedbackLoading"
              :class="{ active: sidebar.feedback === 1 }"
              :aria-pressed="sidebar.feedback === 1"
              @click="sendFeedback(1)"
              title="Helpful"
            >
              Like
            </button>
            <button
              :disabled="sidebar.feedbackLoading"
              :class="{ active: sidebar.feedback === -1 }"
              :aria-pressed="sidebar.feedback === -1"
              @click="sendFeedback(-1)"
              title="Needs improvement"
            >
              Dislike
            </button>
          </div>
        </div>
        <div v-else class="text-content">
          <p v-if="sidebar.error" class="inline-error" role="alert">{{ sidebar.error }}</p>
          <template v-if="sidebar.content">
            <div class="result-actions">
              <button type="button" @click="copyResult">Copy full text</button>
              <button type="button" @click="downloadResult">Export text</button>
            </div>
            <p class="text-meta">{{ transcriptMeta }}</p>
            <pre>{{ sidebar.content }}</pre>
          </template>
          <p v-else-if="!sidebar.error" class="text-meta">
            No transcript is available for this video yet.
          </p>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import AgentDiagnostics from './AgentDiagnostics.vue'
import { formatEvidenceTime } from '../useEvidencePlayer.js'
defineProps({
  sidebar: { type: Object, required: true },
  analysisModes: { type: Array, required: true },
  goalPresets: { type: Array, required: true },
  traceStages: { type: Array, required: true },
  loadingHeadline: { type: String, required: true },
  renderedMarkdown: { type: String, required: true },
  transcriptMeta: { type: String, required: true },
  closeSidebar: { type: Function, required: true },
  handlePlaybackError: { type: Function, required: true },
  retryPlayback: { type: Function, required: true },
  submitAgent: { type: Function, required: true },
  startNewAnalysis: { type: Function, required: true },
  copyResult: { type: Function, required: true },
  downloadResult: { type: Function, required: true },
  searchEvidence: { type: Function, required: true },
  focusEvidence: { type: Function, required: true },
  seekEvidence: { type: Function, required: true },
  removePlanTask: { type: Function, required: true },
  addPlanTask: { type: Function, required: true },
  cancelPlanEdit: { type: Function, required: true },
  rerunWithPlan: { type: Function, required: true },
  startPlanEdit: { type: Function, required: true },
  submitFollowUp: { type: Function, required: true },
  sendFeedback: { type: Function, required: true },
  trapPanelFocus: { type: Function, required: true },
  panelRef: { type: Function, required: true },
  bodyRef: { type: Function, required: true },
  playerRef: { type: Function, required: true },
})
</script>
