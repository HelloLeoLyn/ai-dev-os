<script setup lang="ts">
import type { AllowedAction, RecoveryActionType, RecoveryProjection } from '../api/recovery'
import { ACTION_LABELS, isApprovalAction } from '../services/recoveryView'

defineProps<{
  projection: RecoveryProjection | null
  primary: AllowedAction | null
  secondary: AllowedAction[]
  busyAction: RecoveryActionType | null
}>()

const emit = defineEmits<{
  action: [action: RecoveryActionType]
}>()

function tone(action: AllowedAction): 'primary' | 'default' | 'danger' {
  if (action.destructive) {
    return 'danger'
  }
  return action.action.startsWith('APPROVE_') || action.action === 'APPROVE'
    || action.action.startsWith('RETRY') || action.action === 'RESUME'
    || action.action === 'PROMOTE' || action.action === 'START_REVIEW'
    ? 'primary' : 'default'
}
</script>

<template>
  <section class="workflow-actions" aria-label="Workflow Actions">
    <template v-if="primary">
      <p class="page-eyebrow">Next action</p>
      <div class="primary-row">
        <el-button
          type="primary"
          size="large"
          :loading="busyAction === primary.action"
          @click="emit('action', primary.action)"
        >
          {{ ACTION_LABELS[primary.action] }}
        </el-button>
        <el-tag v-if="isApprovalAction(primary)" type="warning" size="small">
          Human approval required
        </el-tag>
        <span v-if="primary.reason" class="action-reason">{{ primary.reason }}</span>
      </div>
    </template>
    <div v-if="secondary.length" class="secondary-row">
      <el-button
        v-for="action in secondary"
        :key="action.action"
        :type="tone(action)"
        :loading="busyAction === action.action"
        :disabled="busyAction !== null && busyAction !== action.action"
        @click="emit('action', action.action)"
      >
        {{ ACTION_LABELS[action.action] }}
      </el-button>
    </div>
  </section>
</template>

<style scoped>
.workflow-actions {
  margin-top: 1rem;
}
.primary-row {
  display: flex;
  align-items: center;
  gap: 0.75rem;
  flex-wrap: wrap;
}
.action-reason {
  color: var(--color-text-muted);
  font-size: 0.85rem;
}
.secondary-row {
  display: flex;
  flex-wrap: wrap;
  gap: 0.5rem;
  margin-top: 0.6rem;
}
</style>
