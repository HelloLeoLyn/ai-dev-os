import { describe, expect, it } from 'vitest'
import { readFileSync } from 'node:fs'
import { ACTION_LABELS, primaryAction } from '../services/recoveryView'
import type { AllowedAction, RecoveryProjection, RecoveryActionType } from '../api/recovery'

const source = readFileSync(new URL('./TaskExecutionView.vue', import.meta.url), 'utf8')

function act(action: RecoveryActionType, enabled = true, implemented = true): AllowedAction {
  return { action, enabled, implemented, reason: '', requiresApproval: false, destructive: false }
}

function projection(overrides: Partial<RecoveryProjection>): RecoveryProjection {
  return {
    taskId: 't-1', currentStage: 'VALIDATION', currentStatus: 'FAILED_RECOVERABLE',
    blockerCode: null, category: null, sanitizedSummary: null, exceptionType: null,
    rootCause: null, recoveryMode: 'RETRY', progressState: 'FAILED_RECOVERABLE',
    blocker: null, allowedActions: [],
    progressEvidence: { startedAt: null, lastProgressAt: null, lastHeartbeatAt: null,
      expectedTimeout: null, attempt: 0, maxAttempts: 0, externalState: null,
      lastError: null, progressSource: null },
    recoveryPoint: { stage: 'VALIDATION', resumeFrom: 'VALIDATION', completedStages: [],
      willRerunStages: [] },
    generatedAt: new Date().toISOString(),
    ...overrides,
  }
}

/**
 * Validation rerun UX（UI-V1 更新版）：
 * 不再直接调 validation API（startDeliveryValidation / evaluateDeliveryGate 已移除）；
 * 重跑验证 = Dispatcher 的 RETRY_VALIDATION（后端 DeliveryPipelineService.retryValidation）。
 */
describe('validation rerun UX (UI-V1)', () => {
  it('A: 无直接 Run Validation 按钮（旧直连入口已移除）', () => {
    expect(source).not.toContain('runDeliveryValidation')
    expect(source).not.toContain('startDeliveryValidation')
    expect(source).not.toContain("'Run Validation'")
  })

  it('B: FAILED run -> Control Center Primary 为 Retry Validation（Dispatcher 动作）', () => {
    const p = projection({
      allowedActions: [act('VIEW_DETAILS'), act('REFRESH'), act('RETRY_VALIDATION'), act('CANCEL')],
    })
    expect(primaryAction(p)?.action).toBe('RETRY_VALIDATION')
    expect(ACTION_LABELS.RETRY_VALIDATION).toBe('Retry Validation')
    // 视图里动作统一经 executeRecoveryAction
    expect(source).toContain('executeRecoveryAction')
  })

  it('C: SUCCESS 无 gate -> 由 projection 决定下一步（不靠前端重建状态机）', () => {
    expect(source).not.toContain('evaluateDeliveryGate')
    // gate 决策 legacy 仍保留在 Advanced Details（decideDeliveryGate）
    expect(source).toContain('decideDeliveryGate')
  })

  it('D: REQUIRE_APPROVAL -> APPROVE_QUALITY_GATE（显式动作，Human approval required）', () => {
    expect(ACTION_LABELS.APPROVE_QUALITY_GATE).toBe('Approve Quality Gate')
    expect(source).toContain('decideDeliveryGate(true)')
    expect(source).toContain('decideDeliveryGate(false)')
  })

  it('E: 最新 gate 按 createdAt 选择（loadExecutionState 保留）', () => {
    expect(source).toContain('b.createdAt.localeCompare(a.createdAt))[0]')
  })

  it('F: 最新 delivery validation run 按 startedAt 选择', () => {
    expect(source).toContain("validationRuns.filter(run => run.delivery).sort((a, b) => b.startedAt.localeCompare(a.startedAt))[0] ?? null")
  })
})
