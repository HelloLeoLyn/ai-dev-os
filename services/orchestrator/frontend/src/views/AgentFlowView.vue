<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import AgentSubnav from '../components/AgentSubnav.vue'

import { getTask } from '../api/tasks'
import { getPlanRun, type PlanRun, type PlanRunStepDefinition } from '../api/planRuns'
import AgentFlowGraph from '../components/AgentFlowGraph.vue'

// PHASE-1A：AgentFlow 视图迁移到 canonical 主链——不再提供“运行协作流程”
// （POST /api/agent-plans 已删除），只读展示 Task 的 canonical PlanRun 步骤。
export interface PlanRunStepView {
  id: string
  name: string
  agentName: string
  executionType: string
  status: string
  error?: string | null
}

const taskId = ref('')
const taskStatus = ref('')
const runStatus = ref('')
const steps = ref<PlanRunStepView[] | null>(null)
const loading = ref(false)
const errorMessage = ref<string | null>(null)

function mergeSteps(planRun: PlanRun): PlanRunStepView[] {
  const definitions: PlanRunStepDefinition[] = planRun.plan?.steps ?? []
  return definitions.map((definition) => {
    const run = planRun.steps?.find((candidate) => candidate.stepId === definition.id)
    return {
      id: definition.id,
      name: definition.name,
      agentName: definition.assignment?.agentName ?? '—',
      executionType: definition.executionType ?? '—',
      status: run?.status ?? 'PLANNED',
      error: run?.error ?? null,
    }
  })
}

async function refresh(): Promise<void> {
  if (!taskId.value.trim()) {
    ElMessage.warning('请输入 Task ID。')
    return
  }
  loading.value = true
  errorMessage.value = null
  try {
    const task = await getTask(taskId.value.trim())
    taskStatus.value = task.status
    const runId = task.planRunId
    if (!runId) {
      steps.value = null
      runStatus.value = ''
      errorMessage.value = `任务 ${task.status}，尚无 PlanRun（审批通过后自动执行）。`
      return
    }
    const planRun = await getPlanRun(runId)
    runStatus.value = planRun.status
    steps.value = mergeSteps(planRun)
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '无法加载 PlanRun。'
  } finally {
    loading.value = false
  }
}

</script>

<template>
  <section class="page-stack">
    <header class="page-header">
      <div>
        <p class="page-eyebrow">Agent Collaboration</p>
        <h1>Agent Flow</h1>
        <p class="page-description">
          canonical 主链执行：Task → Plan → Approval → PlanRun → Execution → Delivery。任务审批后自动执行。
        </p>
      </div>
      <el-tag type="info" effect="dark">{{ steps?.length ?? 0 }} steps</el-tag>
    </header>
    <AgentSubnav />

    <el-card shadow="never" class="run-card">
      <template #header>
        <span class="card-title">查看 PlanRun</span>
      </template>
      <el-form label-position="top" @submit.prevent="refresh">
        <el-row :gutter="16">
          <el-col :xs="24" :sm="10">
            <el-form-item label="Task ID" required>
              <el-input v-model="taskId" placeholder="例如 task-xxx" :disabled="loading" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="4" class="actions">
            <el-button type="primary" :loading="loading" native-type="submit">
              刷新
            </el-button>
          </el-col>
          <el-col :xs="24" :sm="10">
            <el-form-item v-if="taskStatus" label="Task 状态">
              <el-tag :type="taskStatus === 'SUCCESS' || taskStatus === 'COMPLETED' ? 'success' : taskStatus === 'FAILED' ? 'danger' : 'warning'" effect="dark">
                {{ taskStatus }}
              </el-tag>
              <el-tag v-if="runStatus" type="info" effect="plain" style="margin-left: 0.5rem">
                PlanRun {{ runStatus }}
              </el-tag>
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
    </el-card>

    <el-card v-if="errorMessage" shadow="never">
      <p class="page-state page-state--error">{{ errorMessage }}</p>
    </el-card>

    <el-row v-else :gutter="16">
      <el-col :xs="24" :lg="10">
        <el-card shadow="never">
          <template #header>
            <span class="card-title">执行流程图</span>
          </template>
          <AgentFlowGraph :steps="steps" />
        </el-card>
      </el-col>
      <el-col :xs="24" :lg="14">
        <el-card shadow="never">
          <template #header>
            <span class="card-title">PlanRun 步骤</span>
          </template>
          <el-table v-if="steps && steps.length > 0" :data="steps" stripe>
            <el-table-column prop="id" label="Step" min-width="70" />
            <el-table-column prop="agentName" label="Agent" min-width="110">
              <template #default="{ row }: { row: PlanRunStepView }">
                <code>{{ row.agentName }}</code>
              </template>
            </el-table-column>
            <el-table-column prop="executionType" label="类型" min-width="110" />
            <el-table-column prop="status" label="状态" min-width="110">
              <template #default="{ row }: { row: PlanRunStepView }">
                <el-tag
                  :type="
                    row.status === 'SUCCESS'
                      ? 'success'
                      : row.status === 'FAILED'
                        ? 'danger'
                        : row.status === 'RUNNING' || row.status === 'WAITING_APPROVAL'
                          ? 'warning'
                          : 'info'
                  "
                  effect="dark"
                  size="small"
                >
                  {{ row.status }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="error" label="错误" min-width="180" show-overflow-tooltip>
              <template #default="{ row }: { row: PlanRunStepView }">
                {{ row.error || '—' }}
              </template>
            </el-table-column>
          </el-table>
          <el-empty v-else description="暂无步骤，输入 Task ID 并点击刷新。" />
        </el-card>
      </el-col>
    </el-row>
  </section>
</template>

<style scoped>
.run-card {
  margin-bottom: 1rem;
}

.card-title {
  font-weight: 700;
}

.full-width {
  width: 100%;
}

.actions {
  display: flex;
  align-items: flex-end;
  gap: 0.5rem;
  padding-bottom: 0.25rem;
}

.page-state {
  color: var(--color-text-muted);
  text-align: center;
}

.page-state--error {
  color: var(--color-danger);
}
</style>
