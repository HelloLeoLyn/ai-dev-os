import { ref } from 'vue'
import { getPlanApproval } from '../api/planApprovals'
import { getTaskDetails } from '../api/tasks'
import type { PlanApprovalRequest } from '../types/planApproval'
import type { TaskRecord } from '../types/task'

export async function getTaskApproval(task: TaskRecord): Promise<PlanApprovalRequest | null> {
  return task.approvalId ? getPlanApproval(task.approvalId) : null
}

export function useTaskContext() {
  const task = ref<TaskRecord | null>(null)
  const approval = ref<PlanApprovalRequest | null>(null)
  const loading = ref(false)
  const errorMessage = ref<string | null>(null)

  async function load(taskId: string): Promise<void> {
    loading.value = true
    errorMessage.value = null
    try {
      // FAILURE-DIAGNOSTICS-V1：详情聚合端点一次返回 Task + 失败诊断。
      const details = await getTaskDetails(taskId)
      task.value = details.task
      approval.value = await getTaskApproval(details.task)
    } catch (error) {
      task.value = null
      approval.value = null
      errorMessage.value = error instanceof Error ? error.message : 'Unable to load task.'
    } finally {
      loading.value = false
    }
  }

  return { task, approval, loading, errorMessage, load }
}
