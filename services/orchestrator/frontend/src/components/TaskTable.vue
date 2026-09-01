<script setup lang="ts">
import type { TaskRecord } from '../types/task'
import type { PlanApprovalStatus } from '../types/planApproval'
import type { RecoveryProjection } from '../api/recovery'
import { STAGE_LABELS } from '../services/recoveryView'
import StatusBadge from './StatusBadge.vue'

defineProps<{
  tasks: TaskRecord[]
  loading?: boolean
  selectedTaskId?: string | null
  approvalStatuses?: Record<string, PlanApprovalStatus | null>
  projections?: Record<string, RecoveryProjection>
}>()

const emit = defineEmits<{
  select: [task: TaskRecord]
}>()

function formatDate(value: string): string {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString()
}

function status(task: TaskRecord, projections?: Record<string, RecoveryProjection>): string {
  return projections?.[task.taskId]?.currentStatus || task.status
}
</script>

<template>
  <el-table
    :data="tasks"
    v-loading="loading"
    stripe
    empty-text="暂无任务"
    highlight-current-row
    :current-row-key="selectedTaskId"
    row-key="taskId"
    @current-change="(row: TaskRecord | null) => row && emit('select', row)"
  >
    <el-table-column prop="name" label="Task" min-width="260">
      <template #default="{ row }: { row: TaskRecord }">
        <span class="task-name">{{ row.name || row.taskId }}</span>
      </template>
    </el-table-column>
    <el-table-column label="Current Stage" min-width="175">
      <template #default="{ row }: { row: TaskRecord }"><strong>{{ projections?.[row.taskId] ? STAGE_LABELS[projections[row.taskId].currentStage] : '—' }}</strong><small class="status-copy">{{ projections?.[row.taskId]?.sanitizedSummary || projections?.[row.taskId]?.currentStatus || 'Projection unavailable' }}</small></template>
    </el-table-column>
    <el-table-column label="Approval" width="125"><template #default="{ row }: { row: TaskRecord }"><StatusBadge v-if="approvalStatuses?.[row.taskId]" :status="approvalStatuses[row.taskId]!" size="small" /><span v-else>—</span></template></el-table-column>
    <el-table-column label="Status" width="112">
      <template #default="{ row }: { row: TaskRecord }">
        <StatusBadge :status="status(row, projections)" size="small" />
        <small v-if="status(row, projections) === 'RUNNING'" class="status-copy">执行中...</small>
        <small v-else-if="projections?.[row.taskId]?.blockerCode" class="status-copy status-copy--error">{{ projections[row.taskId].blockerCode }}</small>
        <RouterLink v-else-if="status(row, projections) === 'COMPLETED'" class="result-link" :to="`/tasks/${encodeURIComponent(row.taskId)}/execution`" @click.stop>查看结果 →</RouterLink>
        <RouterLink v-else-if="['FAILED_RECOVERABLE', 'FAILED_TERMINAL', 'BLOCKED'].includes(status(row, projections))" class="result-link result-link--error" :to="`/tasks/${encodeURIComponent(row.taskId)}/execution`" @click.stop>查看 Execution →</RouterLink>
      </template>
    </el-table-column>
    <el-table-column prop="projectId" label="Project" min-width="130" show-overflow-tooltip />
    <el-table-column label="Mode" width="112">
      <template #default="{ row }: { row: TaskRecord }">
        <StatusBadge :status="row.executionMode" size="small" />
      </template>
    </el-table-column>
    <el-table-column label="Created" min-width="150">
      <template #default="{ row }: { row: TaskRecord }">
        {{ formatDate(row.createdAt) }}
      </template>
    </el-table-column>
    <el-table-column label="Updated" min-width="150"><template #default="{ row }: { row: TaskRecord }">{{ formatDate(row.updatedAt) }}</template></el-table-column>
  </el-table>
</template>

<style scoped>
.task-name {
  font-weight: 600;
}

.status-copy, .result-link { display: block; max-width: 10rem; margin-top: .35rem; color: var(--color-text-muted); font-size: .72rem; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.status-copy--error, .result-link--error { color: var(--color-danger); }
.result-link { color: var(--color-primary-strong); text-decoration: none; }

:deep(.el-table) {
  width: 100%;
}
</style>
