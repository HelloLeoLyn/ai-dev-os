<script setup lang="ts">
import type { PlanRunStepView } from '../views/AgentFlowView.vue'

const props = defineProps<{
  steps: PlanRunStepView[] | null
}>()

function statusTone(status: string): 'success' | 'danger' | 'info' | 'warning' {
  switch (status) {
    case 'SUCCESS':
      return 'success'
    case 'FAILED':
      return 'danger'
    case 'RUNNING':
    case 'WAITING_APPROVAL':
      return 'warning'
    default:
      return 'info'
  }
}

function iconFor(agentName: string): string {
  const name = (agentName || '').toLowerCase()
  if (name.includes('hermes') || name.includes('planner') || name.includes('analyst')) return '🧭'
  if (name.includes('codex') || name.includes('coder')) return '💻'
  if (name.includes('openclaw') || name.includes('browser')) return '🌐'
  if (name.includes('test') || name.includes('tester')) return '✅'
  if (name.includes('repair')) return '🔧'
  return '⚙️'
}
</script>

<template>
  <div class="flow">
    <template v-for="(step, index) in props.steps ?? []" :key="step.id">
      <div
        class="flow-node"
        :class="{
          'flow-node--idle': step.status === 'PLANNED' || step.status === 'PENDING',
          'flow-node--failed': step.status === 'FAILED',
          'flow-node--success': step.status === 'SUCCESS',
        }"
      >
        <div class="flow-node__icon">{{ iconFor(step.agentName) }}</div>
        <div class="flow-node__body">
          <div class="flow-node__header">
            <span class="flow-node__name">{{ step.agentName }}</span>
            <el-tag :type="statusTone(step.status)" effect="dark" size="small">
              {{ step.status }}
            </el-tag>
          </div>
          <p class="flow-node__role">{{ step.executionType }} · {{ step.name }}</p>
          <p v-if="step.error" class="flow-node__result">{{ step.error }}</p>
        </div>
      </div>
      <div v-if="index < (props.steps?.length ?? 0) - 1" class="flow-arrow">↓</div>
    </template>
    <el-empty v-if="!props.steps || props.steps.length === 0" description="暂无步骤" />
  </div>
</template>

<style scoped>
.flow {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: 0.25rem;
}

.flow-node {
  display: flex;
  align-items: center;
  gap: 0.75rem;
  padding: 0.75rem 1rem;
  border: 1px solid var(--color-border, #e4e7ed);
  border-radius: 0.5rem;
  background: var(--color-surface, #ffffff);
  transition: border-color 0.2s;
}

.flow-node--success {
  border-color: var(--color-success, #67c23a);
}

.flow-node--failed {
  border-color: var(--color-danger, #f56c6c);
}

.flow-node--idle {
  opacity: 0.55;
}

.flow-node__icon {
  font-size: 1.5rem;
  width: 2rem;
  text-align: center;
}

.flow-node__body {
  flex: 1;
  min-width: 0;
}

.flow-node__header {
  display: flex;
  align-items: center;
  gap: 0.5rem;
}

.flow-node__name {
  font-weight: 600;
}

.flow-node__role {
  margin: 0.25rem 0 0;
  color: var(--color-text-muted, #909399);
  font-size: 0.8rem;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.flow-node__result {
  margin: 0.25rem 0 0;
  color: var(--color-danger, #f56c6c);
  font-size: 0.75rem;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.flow-arrow {
  text-align: center;
  color: var(--color-text-muted, #909399);
  line-height: 1;
}
</style>
