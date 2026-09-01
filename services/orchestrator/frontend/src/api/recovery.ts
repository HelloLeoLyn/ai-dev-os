import { apiClient } from './client'

/**
 * Recovery Projection / Action Dispatcher API（UI-V1 唯一数据与动作 authority）。
 *
 * UI 不再从 Task.status / DeliveryPipeline.status / FailureDiagnosis / Approval.status
 * 分别推导主状态；也不再直接调用 delivery/resume、delivery/advance、validation retry、
 * push、approval API。所有动作统一走 Dispatcher：
 *   POST /api/tasks/{taskId}/recovery-actions/{action}
 */

export type ProgressState =
  | 'RUNNING'
  | 'WAITING_SYSTEM'
  | 'WAITING_HUMAN'
  | 'WAITING_EXTERNAL'
  | 'SUSPECTED_STALL'
  | 'BLOCKED'
  | 'FAILED_RECOVERABLE'
  | 'FAILED_TERMINAL'
  | 'COMPLETED'

export type RecoveryActionType =
  | 'WAIT'
  | 'REFRESH'
  | 'VIEW_DETAILS'
  | 'APPROVE'
  | 'REJECT'
  | 'RETRY'
  | 'RESUME'
  | 'RETRY_VALIDATION'
  | 'RETRY_COMMIT'
  | 'RETRY_PUSH'
  | 'RETRY_PR'
  | 'RECHECK_CI'
  | 'CANCEL'
  | 'START_REVIEW'
  | 'PROMOTE'
  | 'RETRY_PROMOTION'
  | 'REPLAN'
  | 'APPROVE_PLAN'
  | 'APPROVE_CHANGE'
  | 'APPROVE_QUALITY_GATE'
  | 'APPROVE_REMOTE_PUSH'

export type Stage =
  | 'PLANNING'
  | 'PLAN_APPROVAL'
  | 'WORKSPACE_PREPARATION'
  | 'CODE_GENERATION'
  | 'EXECUTION'
  | 'REVIEW'
  | 'PROMOTION'
  | 'CHANGE'
  | 'VALIDATION'
  | 'QUALITY_GATE'
  | 'COMMIT'
  | 'REMOTE_PUSH'
  | 'PULL_REQUEST'
  | 'CI'
  | 'COMPLETE'

export interface AllowedAction {
  action: RecoveryActionType
  enabled: boolean
  reason: string
  requiresApproval: boolean
  destructive: boolean
  implemented: boolean
}

export interface CurrentBlocker {
  code: string
  category: string
  summary: string
  detail: string
  sourceStage: Stage
  failureClass: string | null
  retryable: boolean
  // FAILURE-DIAGNOSTICS-V1：原始错误码 / 确定性处理建议 / 失败发生时间
  errorCode: string | null
  recoveryAction: string | null
  occurredAt: string | null
  exceptionType: string | null
  rootCause: string | null
}

export type RecoveryMode = 'NONE' | 'WAIT' | 'APPROVAL' | 'RETRY' | 'MANUAL' | 'STOP'

export interface ProgressEvidence {
  startedAt: string | null
  lastProgressAt: string | null
  lastHeartbeatAt: string | null
  expectedTimeout: string | null
  attempt: number
  maxAttempts: number
  externalState: string | null
  lastError: string | null
  progressSource: string | null
}

export interface RecoveryPoint {
  stage: Stage
  resumeFrom: Stage | null
  completedStages: Stage[]
  willRerunStages: Stage[]
  skippedStages?: Stage[]
}

export interface RecoveryProjection {
  taskId: string
  currentStage: Stage
  currentStatus: ProgressState
  blockerCode: string | null
  category: string | null
  sanitizedSummary: string | null
  exceptionType: string | null
  rootCause: string | null
  recoveryMode: RecoveryMode
  progressState: ProgressState
  blocker: CurrentBlocker | null
  allowedActions: AllowedAction[]
  progressEvidence: ProgressEvidence
  recoveryPoint: RecoveryPoint
  generatedAt: string
}

export interface ActionExecutionResult {
  taskId: string
  action: RecoveryActionType
  accepted: boolean
  executed: boolean
  message: string
  before: RecoveryProjection
  after: RecoveryProjection
  authority: string
  correlationId: string | null
}

export async function getRecoveryProjection(taskId: string): Promise<RecoveryProjection> {
  return apiClient.get<RecoveryProjection>(`/api/tasks/${taskId}/recovery-projection`)
}

export async function executeRecoveryAction(
  taskId: string,
  action: RecoveryActionType,
): Promise<ActionExecutionResult> {
  return apiClient.post<ActionExecutionResult>(
    `/api/tasks/${taskId}/recovery-actions/${action}`,
  )
}
