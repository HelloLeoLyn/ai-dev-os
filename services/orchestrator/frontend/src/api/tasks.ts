import { apiClient } from './client'
import type { CreateTaskRequest, TaskRecord } from '../types/task'
import type { FailureDiagnosis } from './diagnosis'

export interface TaskDetailResponse {
  task: TaskRecord
  diagnosis: FailureDiagnosis | null
}

export function getTasks(): Promise<TaskRecord[]> {
  return apiClient.get<TaskRecord[]>('/api/tasks')
}

export function createTask(task: CreateTaskRequest): Promise<TaskRecord> {
  return apiClient.post<TaskRecord>('/api/tasks', task)
}

export function getTask(taskId: string): Promise<TaskRecord> {
  return apiClient.get<TaskRecord>(`/api/tasks/${encodeURIComponent(taskId)}`)
}

/** FAILURE-DIAGNOSTICS-V1：Task 详情聚合（Task + 完整失败诊断一次返回）。 */
export function getTaskDetails(taskId: string): Promise<TaskDetailResponse> {
  return apiClient.get<TaskDetailResponse>(`/api/tasks/${encodeURIComponent(taskId)}/details`)
}

// V1-FINAL-CLOSEOUT：用户主动取消非终态 Task（幂等）
export function cancelTask(taskId: string): Promise<TaskRecord> {
  return apiClient.post<TaskRecord>(`/api/tasks/${encodeURIComponent(taskId)}/cancel`)
}
