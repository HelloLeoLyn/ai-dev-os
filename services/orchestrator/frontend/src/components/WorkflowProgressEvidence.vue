<script setup lang="ts">
import type { ProgressEvidence } from '../api/recovery'
import { formatDuration, timeAgo } from '../services/recoveryView'

defineProps<{
  evidence: ProgressEvidence
}>()
</script>

<template>
  <section v-if="evidence" class="workflow-evidence" aria-label="Progress Evidence">
    <p class="page-eyebrow">Progress Evidence</p>
    <dl class="evidence-grid">
      <div v-if="evidence.startedAt">
        <dt>Started</dt>
        <dd>{{ timeAgo(evidence.startedAt) }}</dd>
      </div>
      <div v-if="evidence.lastProgressAt">
        <dt>Last progress</dt>
        <dd>{{ timeAgo(evidence.lastProgressAt) }}</dd>
      </div>
      <div v-if="evidence.lastHeartbeatAt">
        <dt>Last heartbeat</dt>
        <dd>{{ timeAgo(evidence.lastHeartbeatAt) }}</dd>
      </div>
      <div v-if="evidence.expectedTimeout">
        <dt>Expected timeout</dt>
        <dd>{{ formatDuration(evidence.expectedTimeout) }}</dd>
      </div>
      <div v-if="evidence.maxAttempts > 0">
        <dt>Attempt</dt>
        <dd>{{ evidence.attempt }} / {{ evidence.maxAttempts }}</dd>
      </div>
      <div v-if="evidence.externalState">
        <dt>External state</dt>
        <dd><code>{{ evidence.externalState }}</code></dd>
      </div>
      <div v-if="evidence.progressSource">
        <dt>Progress source</dt>
        <dd>{{ evidence.progressSource }}</dd>
      </div>
      <div v-if="evidence.lastError" class="last-error">
        <dt>Last error</dt>
        <dd><code>{{ evidence.lastError }}</code></dd>
      </div>
    </dl>
  </section>
</template>

<style scoped>
.workflow-evidence {
  margin: 0.9rem 0;
  padding: 0.9rem;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-small);
}
.evidence-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
  gap: 0.5rem;
  margin: 0.4rem 0 0;
}
.evidence-grid div {
  padding: 0.5rem;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-small);
}
.evidence-grid dt {
  color: var(--color-text-muted);
  font-size: 0.72rem;
  text-transform: uppercase;
}
.evidence-grid dd {
  margin: 0.15rem 0 0;
  overflow-wrap: anywhere;
}
.last-error {
  grid-column: 1 / -1;
}
</style>
