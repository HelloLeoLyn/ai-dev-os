import { apiClient } from './client'

export interface ExecutionState {
  runId: string
  totalAttempts: number
  aiAttempts: number
  toolAttempts: number
  repairAttempts: number
  replanAttempts: number
  consecutiveFailures: number
  interventionStatus: string
  lastFailureClass: string | null
  lastSeverity: string | null
  lastResponse: string | null
  lastAttempt: number
  lastMaxAttempts: number
  lastReason: string | null
  recommendedAction: string | null
}

export type InterventionAction = 'RETRY' | 'REPLAN' | 'ABORT'

export function getExecutionState(runId: string): Promise<ExecutionState> {
  return apiClient.get(`/api/plan-runs/${encodeURIComponent(runId)}/execution-state`)
}

export function intervene(runId: string, action: InterventionAction, comment?: string): Promise<unknown> {
  return apiClient.post(`/api/plan-runs/${encodeURIComponent(runId)}/intervention`, { action, comment })
}

// PHASE-1A：canonical PlanRun 只读展示（AgentFlowView 迁移后使用）
export interface PlanRunStepDefinition {
  id: string
  name: string
  executionType?: string | null
  assignment?: { agentName?: string | null } | null
}

export interface PlanRunPlan {
  id: string
  goal: string
  status: string
  steps?: PlanRunStepDefinition[] | null
}

export interface PlanRunStepRun {
  stepId: string
  status: string
  error?: string | null
}

export interface PlanRun {
  id: string
  originalTaskId?: string | null
  plan?: PlanRunPlan | null
  steps?: PlanRunStepRun[] | null
  status: string
  error?: string | null
}

export function getPlanRun(runId: string): Promise<PlanRun> {
  return apiClient.get(`/api/plan-runs/${encodeURIComponent(runId)}`)
}
