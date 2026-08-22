<script setup lang="ts">
import { computed } from 'vue'
import type { RecoveryProjection } from '../api/recovery'
import { STAGE_LABELS, STAGE_ORDER, timelineStatus } from '../services/recoveryView'

const props = defineProps<{
  projection: RecoveryProjection | null
}>()

const stages = computed(() =>
  STAGE_ORDER.map(stage => ({
    stage,
    label: STAGE_LABELS[stage],
    status: timelineStatus(stage, props.projection),
    current: props.projection?.currentStage === stage,
  })),
)
</script>

<template>
  <section class="workflow-timeline" aria-label="Workflow Timeline">
    <p class="page-eyebrow">Workflow Timeline</p>
    <ol class="timeline" aria-label="Workflow stages">
      <li
        v-for="item in stages"
        :key="item.stage"
        :class="['timeline-stage', `is-${item.status.toLowerCase()}`, { current: item.current }]"
        :aria-current="item.current ? 'step' : undefined"
      >
        <span class="stage-label">{{ item.label }}</span>
        <span class="stage-status">{{ item.status.replace('_', ' ') }}</span>
      </li>
    </ol>
  </section>
</template>

<style scoped>
.workflow-timeline {
  margin: 1rem 0;
  padding: 0.9rem;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-small);
}
.timeline {
  display: flex;
  flex-wrap: wrap;
  gap: 0.5rem;
  list-style: none;
  margin: 0.5rem 0 0;
  padding: 0;
}
.timeline-stage {
  display: flex;
  flex-direction: column;
  gap: 0.2rem;
  min-width: 6.5rem;
  padding: 0.55rem 0.7rem;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-small);
  background: rgb(255 255 255 / 2%);
}
.stage-label {
  font-size: 0.72rem;
  text-transform: uppercase;
  color: var(--color-text-muted);
}
.stage-status {
  font-size: 0.8rem;
}
.timeline-stage.current {
  outline: 2px solid var(--color-primary-strong);
}
.timeline-stage.is-completed {
  border-color: var(--color-success);
}
.timeline-stage.is-completed .stage-status {
  color: var(--color-success);
}
.timeline-stage.is-skipped {
  border-color: var(--color-border);
  background: rgb(255 255 255 / 1%);
}
.timeline-stage.is-skipped .stage-status {
  color: var(--color-text-muted);
}
.timeline-stage.is-waiting {
  border-color: var(--color-warning);
}
.timeline-stage.is-warning {
  border-color: var(--color-warning);
  background: rgb(255 165 0 / 8%);
}
.timeline-stage.is-failed {
  border-color: var(--color-danger);
  background: rgb(255 0 0 / 5%);
}
.timeline-stage.is-failed .stage-status {
  color: var(--color-danger);
}
.timeline-stage.is-active .stage-status {
  color: var(--color-primary-strong);
}
</style>
