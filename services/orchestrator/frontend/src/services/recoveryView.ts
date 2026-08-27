import type {
  AllowedAction,
  ProgressState,
  RecoveryActionType,
  RecoveryProjection,
  Stage,
} from '../api/recovery'

/**
 * Recovery View 纯逻辑层（UI-V1）。
 *
 * 原则：前端不重建第二套状态机；所有状态/动作语义只从 RecoveryProjection 推导。
 * 只做展示层选择（timeline 状态、primary/secondary 动作、标签、格式化）。
 */

export const STAGE_ORDER: Stage[] = [
  'PLANNING',
  'PLAN_APPROVAL',
  'WORKSPACE_PREPARATION',
  'CODE_GENERATION',
  'EXECUTION',
  'REVIEW',
  'PROMOTION',
  'CHANGE',
  'VALIDATION',
  'QUALITY_GATE',
  'COMMIT',
  'REMOTE_PUSH',
  'PULL_REQUEST',
  'CI',
  'COMPLETE',
]

export const STAGE_LABELS: Record<Stage, string> = {
  PLANNING: 'Planning',
  PLAN_APPROVAL: 'Plan Approval',
  WORKSPACE_PREPARATION: 'Workspace',
  CODE_GENERATION: 'Code Generation',
  EXECUTION: 'Execution',
  REVIEW: 'Review',
  PROMOTION: 'Promotion',
  CHANGE: 'Change',
  VALIDATION: 'Validation',
  QUALITY_GATE: 'Quality Gate',
  COMMIT: 'Commit',
  REMOTE_PUSH: 'Remote Push',
  PULL_REQUEST: 'Pull Request',
  CI: 'CI',
  COMPLETE: 'Complete',
}

export type TimelineStatus =
  | 'COMPLETED'
  | 'ACTIVE'
  | 'WAITING'
  | 'WARNING'
  | 'FAILED'
  | 'SKIPPED'
  | 'NOT_STARTED'

/**
 * Timeline 阶段状态（事实驱动，UI-V1）。
 *
 * 规则：
 * 1. 只有 RecoveryPoint.completedStages（后端按真实成功实体推导）包含的阶段才显示 COMPLETED。
 * 2. 当前阶段按 ProgressState 映射；COMPLETE 终态阶段只有 delivery 链真实完整
 *    （completedStages 含 CI 等 delivery 实体）才显示 COMPLETED，否则视为未发生/被跳过。
 * 3. 任务终态（COMPLETED）但某阶段无完成事实 → SKIPPED（未发生/被跳过），绝不伪装 COMPLETED。
 * 4. 禁止根据 Task SUCCESS 推导“当前阶段之前全部 completed”。
 */
export function timelineStatus(stage: Stage, projection: RecoveryProjection | null): TimelineStatus {
  if (!projection) {
	return 'NOT_STARTED'
  }
	if (projection.recoveryPoint.skippedStages?.includes(stage)) {
		return 'SKIPPED'
	}
  // 1. 真实完成事实优先：completedStages 只含真实发生/成功的实体
  if (projection.recoveryPoint.completedStages.includes(stage)) {
    return 'COMPLETED'
  }
  // 2. 当前阶段按 progressState 映射
  if (stage === projection.currentStage) {
    switch (projection.progressState) {
      case 'RUNNING':
        return 'ACTIVE'
      case 'WAITING_SYSTEM':
      case 'WAITING_HUMAN':
      case 'WAITING_EXTERNAL':
        return 'WAITING'
      case 'SUSPECTED_STALL':
        return 'WARNING'
      case 'BLOCKED':
      case 'FAILED_RECOVERABLE':
      case 'FAILED_TERMINAL':
        return 'FAILED'
      case 'COMPLETED':
        // COMPLETE 终态：只有 delivery 链真实完整（completedStages 含 CI）才算完整完成；
        // 无 DeliveryPipeline COMPLETE 事实时（如 Task SUCCESS 但无 delivery 实体）
        // 不能显示为完整 Delivery 完成 → SKIPPED。
        if (stage === 'COMPLETE') {
          return projection.recoveryPoint.completedStages.includes('CI')
            ? 'COMPLETED'
            : 'SKIPPED'
        }
        return 'COMPLETED'
    }
  }
  // 3. 任务终态但该阶段无完成事实 → 未发生/被跳过，不伪装 COMPLETED
  if (projection.progressState === 'COMPLETED') {
    return 'SKIPPED'
  }
  return 'NOT_STARTED'
}

export interface ProgressStateMeta {
  label: string
  tone: 'info' | 'success' | 'warning' | 'danger' | 'primary'
}

export const PROGRESS_STATE_META: Record<ProgressState, ProgressStateMeta> = {
  RUNNING: { label: 'Running', tone: 'info' },
  WAITING_SYSTEM: { label: 'Waiting for system', tone: 'info' },
  WAITING_HUMAN: { label: 'Action required', tone: 'warning' },
  WAITING_EXTERNAL: { label: 'Waiting for external system', tone: 'info' },
  SUSPECTED_STALL: { label: 'Possibly stalled', tone: 'warning' },
  BLOCKED: { label: 'Blocked', tone: 'danger' },
  FAILED_RECOVERABLE: { label: 'Failed — Recoverable', tone: 'danger' },
  FAILED_TERMINAL: { label: 'Failed — Human intervention required', tone: 'danger' },
  COMPLETED: { label: 'Completed', tone: 'success' },
}

/** 具体恢复/审批动作优先于 generic RESUME（V1-C/D 语义）。 */
const SPECIFIC_PRIMARY: RecoveryActionType[] = [
  'RETRY_VALIDATION',
  'RETRY_PUSH',
  'RETRY',
  'APPROVE_PLAN',
  'APPROVE_CHANGE',
  'APPROVE_QUALITY_GATE',
  'APPROVE_REMOTE_PUSH',
  'PROMOTE',
  'START_REVIEW',
]

export function isActionEnabled(action: AllowedAction | undefined): action is AllowedAction {
  return Boolean(action && action.implemented && action.enabled)
}

/** 同一时间最多 1 个 Primary Action：具体动作优先；generic RESUME 只能兜底。 */
export function primaryAction(projection: RecoveryProjection | null): AllowedAction | null {
  if (!projection) {
    return null
  }
  for (const type of SPECIFIC_PRIMARY) {
    const action = projection.allowedActions.find(candidate => candidate.action === type)
    if (isActionEnabled(action)) {
      return action
    }
  }
  const resume = projection.allowedActions.find(candidate => candidate.action === 'RESUME')
  if (isActionEnabled(resume)) {
    return resume
  }
  return null
}

/** Secondary：enabled+implemented 且不是 primary 的动作（WAIT/REFRESH/VIEW_DETAILS/REJECT/CANCEL）。 */
export function secondaryActions(
  projection: RecoveryProjection | null,
  primary: AllowedAction | null,
): AllowedAction[] {
  if (!projection) {
    return []
  }
  return projection.allowedActions.filter(
    candidate => candidate !== primary && isActionEnabled(candidate),
  )
}

export const ACTION_LABELS: Record<RecoveryActionType, string> = {
  WAIT: 'Wait',
  REFRESH: 'Refresh',
  VIEW_DETAILS: 'View Details',
  APPROVE: 'Approve',
  REJECT: 'Reject',
  RETRY: 'Retry',
  RESUME: 'Resume',
  RETRY_VALIDATION: 'Retry Validation',
  RETRY_COMMIT: 'Retry Commit',
  RETRY_PUSH: 'Retry Push',
  RETRY_PR: 'Retry PR',
  RECHECK_CI: 'Recheck CI',
  CANCEL: 'Cancel Task',
  START_REVIEW: 'Start Review',
  PROMOTE: 'Promote',
  RETRY_PROMOTION: 'Retry Promotion',
  REPLAN: 'Replan',
  APPROVE_PLAN: 'Approve Plan',
  APPROVE_CHANGE: 'Approve Change',
  APPROVE_QUALITY_GATE: 'Approve Quality Gate',
  APPROVE_REMOTE_PUSH: 'Approve Remote Push',
}

/** requiresApproval 的动作必须在视觉上明确 Human approval required。 */
export function isApprovalAction(action: AllowedAction): boolean {
  return action.requiresApproval || action.action.startsWith('APPROVE_')
}

/** ISO 时间 → "x 秒/分钟/小时前"，null 返回 '—'。 */
export function timeAgo(iso: string | null | undefined): string {
  if (!iso) {
    return '—'
  }
  const then = new Date(iso).getTime()
  if (Number.isNaN(then)) {
    return iso
  }
  const seconds = Math.max(0, Math.round((Date.now() - then) / 1000))
  if (seconds < 5) {
    return 'just now'
  }
  if (seconds < 60) {
    return `${seconds}s ago`
  }
  const minutes = Math.round(seconds / 60)
  if (minutes < 60) {
    return `${minutes}m ago`
  }
  const hours = Math.round(minutes / 60)
  if (hours < 24) {
    return `${hours}h ago`
  }
  return `${Math.round(hours / 24)}d ago`
}

/** ISO-8601 Duration（如 PT60S）→ 可读文本。 */
export function formatDuration(value: string | null | undefined): string {
  if (!value) {
    return '—'
  }
  const match = /^PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?$/.exec(value)
  if (!match) {
    return value
  }
  const hours = match[1] ? Number(match[1]) : 0
  const minutes = match[2] ? Number(match[2]) : 0
  const seconds = match[3] ? Number(match[3]) : 0
  if (hours > 0) {
    return `${hours}h ${minutes}m`
  }
  if (minutes > 0) {
    return `${minutes}m ${seconds}s`
  }
  return `${seconds}s`
}
