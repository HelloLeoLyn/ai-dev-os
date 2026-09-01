import { describe, expect, it } from 'vitest'
import { readFileSync } from 'node:fs'
import {
  ACTION_LABELS,
  PROGRESS_STATE_META,
  primaryAction,
  secondaryActions,
  timelineStatus,
} from '../services/recoveryView'
import type { AllowedAction, RecoveryActionType, RecoveryProjection } from '../api/recovery'

/**
 * UI-V1 targeted tests（FAST，无 DOM）：
 * - recoveryView（纯逻辑）直接单测：Primary Action 规则 / Timeline 状态 / 状态语义
 * - SFC 源码检查：fail-closed 文案 / after-projection 更新 / 禁止直接调用旧 API
 */
const viewSource = readFileSync(new URL('../views/TaskExecutionView.vue', import.meta.url), 'utf8')
const controlSource = readFileSync(
  new URL('../components/WorkflowControlCenter.vue', import.meta.url), 'utf8',
)
const actionsSource = readFileSync(
  new URL('../components/WorkflowActions.vue', import.meta.url), 'utf8',
)

function projection(overrides: Partial<RecoveryProjection>): RecoveryProjection {
  return {
    taskId: 't-1',
    currentStage: 'CODE_GENERATION',
    currentStatus: 'RUNNING', blockerCode: null, category: null, sanitizedSummary: null,
    exceptionType: null, rootCause: null, recoveryMode: 'WAIT',
    progressState: 'RUNNING',
    blocker: null,
    allowedActions: [],
    progressEvidence: {
      startedAt: null,
      lastProgressAt: null,
      lastHeartbeatAt: null,
      expectedTimeout: null,
      attempt: 0,
      maxAttempts: 0,
      externalState: null,
      lastError: null,
      progressSource: null,
    },
    recoveryPoint: {
      stage: 'CODE_GENERATION',
      resumeFrom: null,
      completedStages: [],
      willRerunStages: [],
    },
    generatedAt: new Date().toISOString(),
    ...overrides,
  }
}

function act(action: RecoveryActionType, enabled = true, implemented = true): AllowedAction {
  return { action, enabled, implemented, reason: '', requiresApproval: false, destructive: false }
}

const passive = [act('WAIT'), act('REFRESH'), act('VIEW_DETAILS')]

// ==================== 1. 正常 Coding：RUNNING，无 Retry ====================

describe('1. running coding has no retry', () => {
  it('RUNNING 投影不产生任何 retry 动作', () => {
    const p = projection({
      currentStage: 'CODE_GENERATION',
      progressState: 'RUNNING',
      allowedActions: [...passive, act('CANCEL')],
    })
    expect(primaryAction(p)).toBeNull()
    const secondary = secondaryActions(p, null).map(a => a.action)
    expect(secondary).not.toContain('RETRY')
    expect(secondary).not.toContain('RETRY_PUSH')
    expect(secondary).not.toContain('RETRY_VALIDATION')
    expect(secondary).not.toContain('RESUME')
  })

  it('状态语义是 Running（正常色，不是失败）', () => {
    expect(PROGRESS_STATE_META.RUNNING.label).toBe('Running')
    expect(PROGRESS_STATE_META.RUNNING.tone).not.toBe('danger')
  })

  it('timeline 当前 stage 为 ACTIVE', () => {
    const p = projection({ currentStage: 'CODE_GENERATION', progressState: 'RUNNING' })
    expect(timelineStatus('CODE_GENERATION', p)).toBe('ACTIVE')
  })
})

// ==================== 2. Review：WAITING_HUMAN 显示人工动作 ====================

describe('2. review waiting shows human action', () => {
  it('REVIEW WAITING_HUMAN -> Primary 为 Start Review / Approve Change（后端互斥输出）', () => {
    // CREATED：只输出 START_REVIEW
    const created = projection({
      currentStage: 'REVIEW',
      progressState: 'WAITING_HUMAN',
      allowedActions: [act('START_REVIEW'), ...passive],
    })
    expect(primaryAction(created)?.action).toBe('START_REVIEW')
    expect(ACTION_LABELS.START_REVIEW).toBe('Start Review')
    // REVIEWING：只输出 APPROVE_CHANGE + REJECT
    const reviewing = projection({
      currentStage: 'REVIEW',
      progressState: 'WAITING_HUMAN',
      allowedActions: [act('APPROVE_CHANGE'), act('REJECT'), ...passive],
    })
    expect(primaryAction(reviewing)?.action).toBe('APPROVE_CHANGE')
    expect(ACTION_LABELS.APPROVE_CHANGE).toBe('Approve Change')
    // 视觉：approval 类动作必须标 Human approval required
    expect(actionsSource).toContain('Human approval required')
  })

  it('WAITING_HUMAN 状态语义为 Action required', () => {
    expect(PROGRESS_STATE_META.WAITING_HUMAN.label).toBe('Action required')
    expect(PROGRESS_STATE_META.WAITING_HUMAN.tone).toBe('warning')
  })
})

// ==================== 3. Validation failed：只显示 Retry Validation ====================

describe('3. validation failure shows only retry validation', () => {
  it('VALIDATION FAILED_RECOVERABLE -> Primary 只有 RETRY_VALIDATION', () => {
    const p = projection({
      currentStage: 'VALIDATION',
      progressState: 'FAILED_RECOVERABLE',
      allowedActions: [act('VIEW_DETAILS'), act('REFRESH'), act('RETRY_VALIDATION'), act('CANCEL')],
      recoveryPoint: {
        stage: 'VALIDATION', resumeFrom: 'VALIDATION',
        completedStages: ['PLANNING', 'EXECUTION', 'REVIEW', 'PROMOTION', 'CHANGE'],
        willRerunStages: ['VALIDATION', 'QUALITY_GATE', 'COMMIT', 'REMOTE_PUSH', 'PULL_REQUEST', 'CI'],
      },
    })
    const primary = primaryAction(p)
    expect(primary?.action).toBe('RETRY_VALIDATION')
    expect(ACTION_LABELS.RETRY_VALIDATION).toBe('Retry Validation')
    // 不存在 RETRY_DELIVERY 动作类型——UI 无法显示 "Retry Delivery"
    expect(Object.values(ACTION_LABELS)).not.toContain('Retry Delivery')
    expect(primaryAction(p)?.action).not.toBe('RESUME')
  })

  it('视图动作统一走 Dispatcher（不直接调 validation/advance/resume）', () => {
    expect(viewSource).toContain('executeRecoveryAction')
    expect(viewSource).toContain('recovery-actions')
  })
})

// ==================== 4. Remote Push Approval：显式 Approve Remote Push ====================

describe('4. remote push approval shows explicit approval', () => {
  it('REMOTE_PUSH WAITING_HUMAN -> Primary 为 APPROVE_REMOTE_PUSH', () => {
    const p = projection({
      currentStage: 'REMOTE_PUSH',
      progressState: 'WAITING_HUMAN',
      allowedActions: [act('APPROVE_REMOTE_PUSH'), act('REJECT'), ...passive],
    })
    expect(primaryAction(p)?.action).toBe('APPROVE_REMOTE_PUSH')
    expect(ACTION_LABELS.APPROVE_REMOTE_PUSH).toBe('Approve Remote Push')
    const secondary = secondaryActions(p, primaryAction(p)).map(a => a.action)
    expect(secondary).toContain('REJECT')
  })
})

// ==================== 5. PUSHING running：不是失败 ====================

describe('5. pushing running is not failure', () => {
  it('REMOTE_PUSH RUNNING -> 无 Retry、状态为 Running', () => {
    const p = projection({
      currentStage: 'REMOTE_PUSH',
      progressState: 'RUNNING',
      allowedActions: [act('WAIT'), act('REFRESH'), act('VIEW_DETAILS'), act('CANCEL')],
    })
    expect(primaryAction(p)).toBeNull()
    expect(PROGRESS_STATE_META.RUNNING.label).toBe('Running')
    expect(timelineStatus('REMOTE_PUSH', p)).toBe('ACTIVE')
  })
})

// ==================== 6. SUSPECTED_STALL：无 Retry ====================

describe('6. suspected stall has no retry', () => {
  it('SUSPECTED_STALL -> 只有 WAIT/REFRESH/VIEW_DETAILS，禁止 Retry', () => {
    const p = projection({
      currentStage: 'REMOTE_PUSH',
      progressState: 'SUSPECTED_STALL',
      allowedActions: [act('WAIT'), act('REFRESH'), act('VIEW_DETAILS'), act('CANCEL')],
      blocker: {
        code: 'PUSH_STALLED', category: 'DELIVERY', summary: 'Push stalled',
        detail: '', sourceStage: 'REMOTE_PUSH', failureClass: 'TRANSIENT', retryable: true,
        errorCode: null, recoveryAction: null, occurredAt: null,
        exceptionType: null, rootCause: '',
      },
    })
    expect(PROGRESS_STATE_META.SUSPECTED_STALL.label).toBe('Possibly stalled')
    expect(PROGRESS_STATE_META.SUSPECTED_STALL.tone).toBe('warning')
    const primary = primaryAction(p)
    expect(primary).toBeNull()
    const actions = [...(primary ? [primary] : []), ...secondaryActions(p, primary)].map(a => a.action)
    expect(actions).not.toContain('RETRY')
    expect(actions).not.toContain('RETRY_PUSH')
    expect(timelineStatus('REMOTE_PUSH', p)).toBe('WARNING')
  })
})

// ==================== 7. PUSH_TIMEOUT：只显示 Retry Push ====================

describe('7. push timeout shows only retry push', () => {
  it('PUSH_TIMEOUT -> Primary 为 RETRY_PUSH；RESUME 不出现', () => {
    const p = projection({
      currentStage: 'REMOTE_PUSH',
      progressState: 'FAILED_RECOVERABLE',
      allowedActions: [act('VIEW_DETAILS'), act('REFRESH'), act('RETRY_PUSH'), act('CANCEL')],
      recoveryPoint: {
        stage: 'REMOTE_PUSH', resumeFrom: 'REMOTE_PUSH',
        completedStages: ['CHANGE', 'VALIDATION', 'QUALITY_GATE', 'COMMIT'],
        willRerunStages: ['REMOTE_PUSH', 'PULL_REQUEST', 'CI'],
      },
    })
    const primary = primaryAction(p)
    expect(primary?.action).toBe('RETRY_PUSH')
    expect(ACTION_LABELS.RETRY_PUSH).toBe('Retry Push')
    expect(primary?.action).not.toBe('RESUME')
    // Recovery Point：Commit preserved 文案在 Control Center
    expect(controlSource).toContain("Preserved (won't rerun)")
  })

  it('控制中心 Recovery Point 展示 Resume from / Preserved / Will continue', () => {
    expect(controlSource).toContain('Resume from')
    expect(controlSource).toContain('Will continue / rerun')
  })
})

// ==================== 8. CI ACTIVE：无 Retry ====================

describe('8. ci active has no retry', () => {
  it('CI WAITING_EXTERNAL -> 无 Retry（RECHECK_CI 未实现）', () => {
    const p = projection({
      currentStage: 'CI',
      progressState: 'WAITING_EXTERNAL',
      allowedActions: [
        act('WAIT'), act('REFRESH'), act('VIEW_DETAILS'),
        act('RECHECK_CI', false, false), act('CANCEL'),
      ],
    })
    expect(primaryAction(p)).toBeNull()
    const actions = secondaryActions(p, null).map(a => a.action)
    expect(actions).not.toContain('RETRY')
    expect(actions).not.toContain('RECHECK_CI') // implemented=false 被过滤
    expect(PROGRESS_STATE_META.WAITING_EXTERNAL.label).toBe('Waiting for external system')
    expect(timelineStatus('CI', p)).toBe('WAITING')
  })
})

// ==================== 9. COMPLETE：无恢复动作 ====================

describe('9. completed has no recovery action', () => {
  it('COMPLETED -> 无 Primary / Secondary', () => {
    const p = projection({
      currentStage: 'COMPLETE',
      progressState: 'COMPLETED',
      allowedActions: [],
      recoveryPoint: {
        stage: 'COMPLETE', resumeFrom: null,
        completedStages: ['CHANGE', 'VALIDATION', 'QUALITY_GATE', 'COMMIT', 'REMOTE_PUSH', 'PULL_REQUEST', 'CI'],
        willRerunStages: [],
      },
    })
    expect(primaryAction(p)).toBeNull()
    expect(secondaryActions(p, null)).toHaveLength(0)
    expect(PROGRESS_STATE_META.COMPLETED.label).toBe('Completed')
  })
})

// ==================== 10. Projection API failure：fail-closed ====================

describe('10. projection failure fails closed', () => {
  it('API 失败显示 Workflow state unavailable + Retry Refresh，不猜恢复动作', () => {
    expect(controlSource).toContain('Workflow state unavailable')
    expect(controlSource).toContain('Retry Refresh')
    expect(controlSource).not.toContain('Retry Delivery')
  })

  it('动作失败后重新同步最新 projection，不 fallback 到旧逻辑', () => {
    expect(viewSource).toContain('void loadProjection(true)')
    // runRecoveryAction 只走 Dispatcher，绝不直接调旧 authority
    const start = viewSource.indexOf('async function runRecoveryAction')
    const end = viewSource.indexOf('onMounted', start)
    const body = viewSource.slice(start, end > 0 ? end : start + 1200)
    expect(body).toContain('executeRecoveryAction')
    expect(body).not.toContain('kickDelivery')
    expect(body).not.toContain('resumeDelivery')
    expect(body).not.toContain('advanceDelivery')
    expect(body).not.toContain('pushRemote')
  })
})

// ==================== 额外检查：action POST 后直接用 after 更新 UI ====================

describe('action POST updates UI from after projection', () => {
  it('TaskExecutionView 用 result.after 直接更新 projection，不依赖整页 reload', () => {
    expect(viewSource).toContain('projection.value = result.after')
    expect(viewSource).toContain('await executeRecoveryAction(taskId, action)')
    // 按钮 loading 只覆盖 action 请求本身（finally 清空）
    expect(viewSource).toContain('busyAction.value = null')
  })

  it('WAITING_HUMAN 不做高频 poll（§十八）', () => {
    expect(viewSource).toContain("projection.value?.progressState === 'WAITING_HUMAN'")
  })
})

// ==================== WORKFLOW-TIMELINE-FACT-CONSISTENCY-FIX：事实驱动 timeline ====================

describe('timeline fact consistency: 未发生阶段不伪装 COMPLETED', () => {
  // CASE 1：Task SUCCESS + ChangeSet CREATED + 无 Validation/Commit/Push/PR/CI
  it('CASE 1: 只有前置事实的阶段 COMPLETED，后续无事实阶段 SKIPPED', () => {
    const p = projection({
      currentStage: 'COMPLETE',
      progressState: 'COMPLETED',
      allowedActions: [],
      recoveryPoint: {
        stage: 'COMPLETE', resumeFrom: null,
        completedStages: ['PLANNING', 'PLAN_APPROVAL', 'WORKSPACE_PREPARATION', 'CODE_GENERATION', 'EXECUTION', 'CHANGE'],
        willRerunStages: [],
      },
    })
    // 有真实事实的前置阶段 → COMPLETED
    expect(timelineStatus('PLANNING', p)).toBe('COMPLETED')
    expect(timelineStatus('EXECUTION', p)).toBe('COMPLETED')
    expect(timelineStatus('CHANGE', p)).toBe('COMPLETED')
    // 无 ValidationRun → Validation 不能 COMPLETED
    expect(timelineStatus('VALIDATION', p)).toBe('SKIPPED')
    expect(timelineStatus('QUALITY_GATE', p)).toBe('SKIPPED')
    // 无 CommitRecord → Commit 不能 COMPLETED
    expect(timelineStatus('COMMIT', p)).toBe('SKIPPED')
    // 无成功 Push → Remote Push 不能 COMPLETED
    expect(timelineStatus('REMOTE_PUSH', p)).toBe('SKIPPED')
    // 无 PR → Pull Request 不能 COMPLETED
    expect(timelineStatus('PULL_REQUEST', p)).toBe('SKIPPED')
    // 无 CI Run → CI 不能 COMPLETED
    expect(timelineStatus('CI', p)).toBe('SKIPPED')
    // 无 DeliveryPipeline COMPLETE → Complete 不能显示为完整 Delivery 完成
    expect(timelineStatus('COMPLETE', p)).toBe('SKIPPED')
  })

  // CASE 2：完整 DeliveryPipeline COMPLETE → 对应阶段正常 COMPLETED
  it('CASE 2: 完整 delivery 链（含 CI）→ 各阶段 COMPLETED', () => {
    const p = projection({
      currentStage: 'COMPLETE',
      progressState: 'COMPLETED',
      allowedActions: [],
      recoveryPoint: {
        stage: 'COMPLETE', resumeFrom: null,
        completedStages: ['CHANGE', 'VALIDATION', 'QUALITY_GATE', 'COMMIT', 'REMOTE_PUSH', 'PULL_REQUEST', 'CI'],
        willRerunStages: [],
      },
    })
    expect(timelineStatus('VALIDATION', p)).toBe('COMPLETED')
    expect(timelineStatus('QUALITY_GATE', p)).toBe('COMPLETED')
    expect(timelineStatus('COMMIT', p)).toBe('COMPLETED')
    expect(timelineStatus('REMOTE_PUSH', p)).toBe('COMPLETED')
    expect(timelineStatus('PULL_REQUEST', p)).toBe('COMPLETED')
    expect(timelineStatus('CI', p)).toBe('COMPLETED')
    // COMPLETE 当前阶段：completedStages 含 CI → 完整完成
    expect(timelineStatus('COMPLETE', p)).toBe('COMPLETED')
  })

  // CASE 3：明确 SKIPPED / NOT_APPLICABLE → 显示 SKIPPED，不伪装 COMPLETED
  it('CASE 3: 终态无任何事实的阶段显示 SKIPPED', () => {
    const p = projection({
      currentStage: 'COMPLETE',
      progressState: 'COMPLETED',
      allowedActions: [],
      recoveryPoint: {
        stage: 'COMPLETE', resumeFrom: null,
        completedStages: [],
        willRerunStages: [],
      },
    })
    expect(timelineStatus('VALIDATION', p)).toBe('SKIPPED')
    expect(timelineStatus('COMMIT', p)).toBe('SKIPPED')
    expect(timelineStatus('CI', p)).toBe('SKIPPED')
    expect(timelineStatus('COMPLETE', p)).toBe('SKIPPED')
  })
})
