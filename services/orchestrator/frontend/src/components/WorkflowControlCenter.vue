<script setup lang="ts">
import { computed } from 'vue'
import type { RecoveryActionType, RecoveryProjection } from '../api/recovery'
import { PROGRESS_STATE_META, STAGE_LABELS, primaryAction, secondaryActions } from '../services/recoveryView'
import WorkflowBlocker from './WorkflowBlocker.vue'
import WorkflowProgressEvidence from './WorkflowProgressEvidence.vue'
import WorkflowActions from './WorkflowActions.vue'

const props = defineProps<{
  projection: RecoveryProjection | null
  loading: boolean
  error: string | null
  busyAction: RecoveryActionType | null
}>()

const emit = defineEmits<{
  action: [action: RecoveryActionType]
  refresh: []
}>()

const stateMeta = computed(() =>
  props.projection ? PROGRESS_STATE_META[props.projection.progressState] : null,
)
const primary = computed(() => primaryAction(props.projection))
const secondary = computed(() => secondaryActions(props.projection, primary.value))
const stageLabel = computed(() =>
  props.projection ? STAGE_LABELS[props.projection.currentStage] ?? props.projection.currentStage : '',
)
</script>

<template>
  <section class="workflow-control" aria-label="Workflow Control Center">
    <template v-if="error && !projection">
      <p class="page-eyebrow">Workflow</p>
      <h2 class="unavailable">Workflow state unavailable</h2>
      <p class="muted">{{ error }}</p>
      <el-button :loading="loading" @click="emit('refresh')">Retry Refresh</el-button>
    </template>

    <template v-else-if="projection">
      <div class="control-header">
        <div>
          <p class="page-eyebrow">Current Stage</p>
          <h2 class="stage-title">
            {{ stageLabel }}
            <code class="stage-code">{{ projection.currentStage }}</code>
          </h2>
        </div>
        <el-tag v-if="stateMeta" :type="stateMeta.tone" size="large" effect="dark" class="state-tag">
          {{ stateMeta.label }}
        </el-tag>
      </div>

      <p v-if="projection.progressEvidence.externalState" class="activity muted">
        Current activity: <code>{{ projection.progressEvidence.externalState }}</code>
      </p>

      <WorkflowBlocker v-if="projection.blocker" :blocker="projection.blocker" />

      <!-- Recovery Point：失败/阻塞/疑似卡住时才需要显示 -->
      <section
        v-if="['FAILED_RECOVERABLE', 'FAILED_TERMINAL', 'BLOCKED', 'SUSPECTED_STALL'].includes(projection.progressState)"
        class="recovery-point"
        aria-label="Recovery Point"
      >
        <p class="page-eyebrow">Recovery Point</p>
        <dl class="recovery-grid">
          <div v-if="projection.recoveryPoint.resumeFrom">
            <dt>Resume from</dt>
            <dd>
              <code>{{ STAGE_LABELS[projection.recoveryPoint.resumeFrom] }}</code>
            </dd>
          </div>
          <div v-if="projection.recoveryPoint.completedStages.length">
            <dt>Preserved (won't rerun)</dt>
            <dd class="stage-tags">
              <el-tag v-for="stage in projection.recoveryPoint.completedStages" :key="stage" size="small" type="success">
                {{ STAGE_LABELS[stage] }}
              </el-tag>
            </dd>
          </div>
          <div v-if="projection.recoveryPoint.willRerunStages.length">
            <dt>Will continue / rerun</dt>
            <dd class="stage-tags">
              <el-tag v-for="stage in projection.recoveryPoint.willRerunStages" :key="stage" size="small">
                {{ STAGE_LABELS[stage] }}
              </el-tag>
            </dd>
          </div>
        </dl>
        <p v-if="projection.recoveryPoint.completedStages.includes('COMMIT')" class="preserved-note">
          Commit preserved — retry will not re-run earlier work.
        </p>
      </section>

      <WorkflowProgressEvidence :evidence="projection.progressEvidence" />

      <WorkflowActions
        :projection="projection"
        :primary="primary"
        :secondary="secondary"
        :busy-action="busyAction"
        @action="emit('action', $event)"
      />
    </template>

    <el-skeleton v-else :rows="4" animated />
  </section>
</template>

<style scoped>
.workflow-control {
  padding: 1.2rem;
  margin: 1rem 0;
  border: 2px solid var(--color-primary-strong);
  border-radius: var(--radius-small);
}
.control-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 1rem;
  flex-wrap: wrap;
}
.stage-title {
  margin: 0.2rem 0 0.8rem;
}
.stage-code {
  font-size: 0.75rem;
  margin-left: 0.5rem;
  color: var(--color-text-muted);
}
.state-tag {
  white-space: normal;
  height: auto;
}
.activity {
  margin: 0.4rem 0 0.8rem;
}
.unavailable {
  color: var(--color-warning);
  margin: 0.2rem 0 0.6rem;
}
.muted {
  color: var(--color-text-muted);
}
.recovery-point {
  margin: 0.9rem 0;
  padding: 0.9rem;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-small);
}
.recovery-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 0.75rem;
  margin: 0;
}
.recovery-grid div {
  padding: 0.7rem;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-small);
}
.recovery-grid dt {
  color: var(--color-text-muted);
  font-size: 0.75rem;
  text-transform: uppercase;
}
.recovery-grid dd {
  margin: 0.3rem 0 0;
  overflow-wrap: anywhere;
}
.stage-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 0.3rem;
}
.preserved-note {
  margin: 0.6rem 0 0;
  color: var(--color-success);
  font-size: 0.85rem;
}
</style>
