<template>
  <div v-if="traceStages.length" class="agent-meta-block">
    <span class="meta-label">{{ title }}</span>
    <div class="stage-list">
      <span v-for="stage in traceStages" :key="stage[0]">{{ stage[0] }} · {{ stage[1] }}</span>
    </div>
  </div>
  <div v-if="evaluation && Object.keys(evaluation).length" class="quality-row">
    <span
      >Structure complete: {{ evaluation.structuredValid ? 'Passed' : 'Needs improvement' }}</span
    >
    <span
      >Citation match
      {{ formatPercent(evaluation.citationMatchRate ?? evaluation.evidenceSupportRate) }}</span
    >
    <span
      >Critic
      {{
        evaluation.criticPassed
          ? 'Passed'
          : evaluation.criticStatus === 'PENDING'
            ? 'Pending verification'
            : 'Failed; please verify'
      }}</span
    >

    <span v-if="evaluation.semanticStatus" role="status">{{
      status[evaluation.semanticStatus] || 'Semantic verification pending'
    }}</span>
    <span v-if="evaluation.contradictedClaims"
      >Contradictions: {{ evaluation.contradictedClaims }}</span
    >
    <span v-if="evaluation.unverifiedClaims">Unverified: {{ evaluation.unverifiedClaims }}</span>
    <span v-if="evaluation.missingClaims">Missing citations: {{ evaluation.missingClaims }}</span>
  </div>
</template>
<script setup>
defineProps({
  title: { type: String, default: 'Execution trace' },
  traceStages: { type: Array, required: true },
  evaluation: Object,
})
const status = {
  MODEL_REVIEWED: 'Paraphrased claims were reviewed by the model; manual review is recommended',
  DIRECT_QUOTE: 'All claims are direct quotations',
  CONTRADICTED: 'Claims conflict with their citations',
  MISSING: 'Claims lack citations',
  UNVERIFIED: 'Paraphrased claims require verification',
}
const formatPercent = (value) => `${Math.round((Number(value) || 0) * 100)}%`
</script>
