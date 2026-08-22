<script setup lang="ts">
import type { CurrentBlocker } from '../api/recovery'
import { STAGE_LABELS } from '../services/recoveryView'

defineProps<{
  blocker: CurrentBlocker
}>()
</script>

<template>
  <section class="workflow-blocker" aria-label="Blocker">
    <p class="page-eyebrow">Blocker</p>
    <div class="blocker-head">
      <h3 class="blocker-summary">{{ blocker.summary }}</h3>
      <el-tag size="small" type="danger">{{ blocker.code }}</el-tag>
    </div>
    <dl class="blocker-grid">
      <div>
        <dt>Source stage</dt>
        <dd>{{ STAGE_LABELS[blocker.sourceStage] ?? blocker.sourceStage }}</dd>
      </div>
      <div>
        <dt>Category</dt>
        <dd>{{ blocker.category }}</dd>
      </div>
      <div>
        <dt>Recovery</dt>
        <dd>{{ blocker.retryable ? 'Recovery available' : 'Manual intervention required' }}</dd>
      </div>
    </dl>
    <details class="blocker-detail">
      <summary>Details</summary>
      <pre>{{ blocker.detail }}</pre>
    </details>
  </section>
</template>

<style scoped>
.workflow-blocker {
  margin: 0.9rem 0;
  padding: 0.9rem;
  border: 1px solid var(--color-danger);
  border-radius: var(--radius-small);
  background: rgb(255 0 0 / 4%);
}
.blocker-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 0.75rem;
  flex-wrap: wrap;
}
.blocker-summary {
  margin: 0;
}
.blocker-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: 0.5rem;
  margin: 0.6rem 0 0;
}
.blocker-grid dt {
  color: var(--color-text-muted);
  font-size: 0.72rem;
  text-transform: uppercase;
}
.blocker-grid dd {
  margin: 0.15rem 0 0;
}
.blocker-detail {
  margin-top: 0.6rem;
}
.blocker-detail pre {
  max-height: 10rem;
  overflow: auto;
  padding: 0.6rem;
  border-radius: var(--radius-small);
  background: #080d19;
  white-space: pre-wrap;
}
</style>
