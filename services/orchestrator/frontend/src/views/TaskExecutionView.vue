<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import { useTaskContext } from '../composables/useTaskContext'
import { useTaskExecution } from '../composables/useTaskExecution'
import { useTimeline } from '../composables/useTimeline'
import type { ExecutionArtifact, ExecutionRecordDetail } from '../types/execution'
import AsyncState from '../components/AsyncState.vue'
import StatusBadge from '../components/StatusBadge.vue'
import TechnicalId from '../components/TechnicalId.vue'
import TaskWorkspaceHeader from '../components/TaskWorkspaceHeader.vue'
import WorkflowControlCenter from '../components/WorkflowControlCenter.vue'
import WorkflowTimeline from '../components/WorkflowTimeline.vue'
import { projectTaskWorkflow } from '../services/taskWorkflow'
import { getJob } from '../api/jobs'
import { approveCodingApproval, getCodingApprovals, rejectCodingApproval } from '../api/codingApprovals'
import type { CodingApprovalRequest } from '../types/codingApproval'
import type { ExecutionJob } from '../types/job'
import { useTaskNotifications } from '../composables/useTaskNotifications'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getExecutionWorkspace, getExecutionWorkspaceReview, promoteExecutionWorkspace, rejectExecutionWorkspace } from '../api/executions'
import type { ExecutionWorkspaceReview } from '../api/executions'
import type { ExecutionWorkspace } from '../types/executionWorkspace'
import { getRemotePushApprovals, approveRemotePush, rejectRemotePush, pushRemote } from '../api/remotePush'
import type { RemotePushApproval } from '../api/remotePush'
import { getExecutionState, intervene } from '../api/planRuns'
import type { ExecutionState, InterventionAction } from '../api/planRuns'
import { ApiError } from '../api/client'
import { deliveryStages, primaryAction, workflowSummary, recommendedActionLabel, interventionAction, requiresConfirmation, type ExecutionViewInput } from '../services/executionDelivery'
import { getDeliveryPipeline, advanceDelivery, resumeDelivery, type DeliveryPipeline } from '../api/delivery'
import { cancelTask } from '../api/tasks'
import { getDiagnosis, type FailureDiagnosis } from '../api/diagnosis'
import { getTaskChanges, reviewChange, approveChange, rejectChange, retryChangeProjection as retryChangeProjectionApi } from '../api/changes'
import type { ChangeSet } from '../api/changes'
import { getTaskCommits } from '../api/commits'
import type { CommitRecord } from '../api/commits'
import { getTaskValidations, getQualityGates, approveQualityGate, rejectQualityGate } from '../api/validations'
import type { ValidationRun, QualityGateResult } from '../types/validation'
import { getRecoveryProjection, executeRecoveryAction, type RecoveryActionType, type RecoveryProjection } from '../api/recovery'

const route = useRoute()
const taskId = String(route.params.taskId || '')
const context = useTaskContext()
const executions = useTaskExecution()
const taskTimeline = useTimeline()
const artifactVisible = ref(false)
const selectedArtifact = ref<ExecutionArtifact | null>(null)
const jobs = ref<Record<string, ExecutionJob>>({})
const codingApprovals = ref<Record<string, CodingApprovalRequest>>({})
const executionWorkspace = ref<ExecutionWorkspace | null>(null)
const workspaceReview = ref<ExecutionWorkspaceReview | null>(null)
const promotionBusy = ref(false)
const diffVisible = ref(false)
const approvalBusy = ref(false)
const commitRecoverBusy = ref(false)
const taskNotifications = useTaskNotifications()
const remotePushApprovals = ref<RemotePushApproval[]>([])
const changes = ref<ChangeSet[]>([])
const commits = ref<CommitRecord[]>([])
const changeRetrying = ref(false)
const deliveryValidation = ref<ValidationRun | null>(null)
const deliveryGate = ref<QualityGateResult | null>(null)
const deliveryPipeline = ref<DeliveryPipeline | null>(null)
const diagnosis = ref<FailureDiagnosis | null>(null)
const diagnosisDetailsVisible = ref(false)
const validationBusy = ref(false)
const interventionBusy = ref(false)
const executionState = ref<ExecutionState | null>(null)

// FAILURE-DIAGNOSTICS-V1：一键复制完整诊断信息（错误码/根因/证据/阶段）。
async function copyDiagnosis() {
  if (!diagnosis.value) return
  const text = JSON.stringify({
    code: diagnosis.value.code,
    errorCode: diagnosis.value.errorCode,
    exceptionType: diagnosis.value.exceptionType,
    stage: diagnosis.value.stage,
    source: diagnosis.value.source,
    summary: diagnosis.value.summary,
    rootCause: diagnosis.value.rootCause,
    evidence: diagnosis.value.evidence,
    recommendedAction: diagnosis.value.recommendedAction,
    fingerprint: diagnosis.value.fingerprint,
    taskId: diagnosis.value.taskId,
    diagnosedAt: diagnosis.value.diagnosedAt
  }, null, 2)
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success('诊断信息已复制')
  } catch {
    ElMessage.error('复制失败，请手动选择复制')
  }
}
const monitoredTask = taskNotifications.taskState(taskId)
const pendingRecord = computed(() => executions.records.value.slice().reverse().find(record => record.status === 'WAITING_APPROVAL' && record.approvalId && record.jobId && jobs.value[record.jobId]?.status === 'WAITING_APPROVAL' && codingApprovals.value[record.approvalId]?.status === 'PENDING') ?? null)
const pendingApproval = computed(() => pendingRecord.value?.approvalId ? codingApprovals.value[pendingRecord.value.approvalId] ?? null : null)
const approvalHistory = computed(() => Object.values(codingApprovals.value).filter(approval => approval.taskId === taskId && (!latestJob.value?.id || approval.jobId === latestJob.value.id)).sort((a, b) => a.createdAt.localeCompare(b.createdAt)))
const requiresCodingApproval = computed(() => pendingApproval.value?.status === 'PENDING' || pendingApproval.value?.status === 'APPROVED')
const pendingRemotePush = computed(() => remotePushApprovals.value.find(item => item.status === 'PENDING') ?? null)
const efficiency = computed(() => {
  let aiCalls = 0
  let toolCalls = 0
  let aiMs = 0
  let toolMs = 0
  let firstStart: number | null = null
  let lastEnd: number | null = null
  const profilesSeen: string[] = []
  for (const record of executions.records.value) {
    const ai = isAiRecord(record)
    const tool = isToolRecord(record)
    if (ai) aiCalls++
    if (tool) toolCalls++
    if (record.validationProfile) profilesSeen.push(record.validationProfile)
    const start = record.startedAt ? Date.parse(record.startedAt) : Number.NaN
    const end = record.completedAt ? Date.parse(record.completedAt) : start
    if (!Number.isNaN(start) && !Number.isNaN(end)) {
      const ms = Math.max(0, end - start)
      if (ai) aiMs += ms
      if (tool) toolMs += ms
      if (firstStart === null || start < firstStart) firstStart = start
      if (lastEnd === null || end > lastEnd) lastEnd = end
    }
  }
  const wallMs = firstStart !== null && lastEnd !== null ? Math.max(0, lastEnd - firstStart) : 0
  return {
    aiCalls,
    toolCalls,
    aiMs,
    toolMs,
    waitingMs: Math.max(0, wallMs - aiMs - toolMs),
    profile: profilesSeen.length ? [...new Set(profilesSeen)].sort().join('/') : 'FAST',
  }
})
function isAiRecord(record: ExecutionRecordDetail): boolean {
  const name = (record.executorName || '').toLowerCase()
  return name.includes('codex') || name.includes('hermes') || name.includes('openclaw') || name.includes('agent') || Boolean(record.resolvedModelId || record.modelExecutor)
}
function isToolRecord(record: ExecutionRecordDetail): boolean {
  const name = (record.executorName || '').toLowerCase()
  const operation = (record.operation || '').toLowerCase()
  return name === 'deterministic' || record.executionType === 'TOOL_STEP' || record.executionType === 'SYSTEM_STEP' || ['git', 'maven', 'npm', 'shell', 'http_health', 'workspace', 'validation'].includes(operation)
}
const executionTypeLabel = computed(() => {
  const ai = efficiency.value.aiCalls > 0
  const tool = efficiency.value.toolCalls > 0
  if (ai && tool) return 'AI_STEP + TOOL_STEP'
  if (tool) return 'TOOL_STEP / SYSTEM_STEP'
  return 'AI_STEP'
})
function formatMs(ms: number): string {
  if (ms < 1000) return `${ms}ms`
  return `${(ms / 1000).toFixed(1)}s`
}
const nextAction = computed(() => {
  const state = executionState.value
  if (!state) return '—'
  if (state.interventionStatus === 'STOPPED_SYSTEM_FAILURE') return 'System Stopped'
  if (state.interventionStatus === 'HUMAN_GATE') return 'Human Gate'
  if (state.interventionStatus === 'HUMAN_REQUIRED') return 'Human Action Required'
  if (state.interventionStatus === 'LIMIT_REACHED' || state.interventionStatus === 'HUMAN_INTERVENTION_REQUIRED') return 'Human Intervention Required'
  const response = state.lastResponse
  if (response === 'RETRY_TOOL') return `Tool Retry ${state.lastAttempt}/${state.lastMaxAttempts}`
  if (response === 'RETRY_AI') return `AI Repair ${state.lastAttempt}/${state.lastMaxAttempts}`
  if (response === 'REPLAN_AI') return `AI Replan ${state.lastAttempt}/${state.lastMaxAttempts}`
  if (response === 'REQUEST_HUMAN') return 'Human Action Required'
  return 'Continue'
})
const currentFailure = computed(() => executionState.value?.lastFailureClass || 'None')
const currentSeverity = computed(() => executionState.value?.lastSeverity || '—')
const deliveryInput = computed<ExecutionViewInput>(() => ({
  changes: changes.value,
  validation: deliveryValidation.value,
  gate: deliveryGate.value,
  commits: commits.value,
  remotePushApprovals: remotePushApprovals.value,
  codingApprovalPending: pendingApproval.value?.status === 'PENDING',
  executionState: executionState.value,
  workspaceStatus: executionWorkspace.value?.status || 'UNKNOWN',
  workspaceReviewComplete: workspaceReview.value?.completeness === 'COMPLETE',
  taskStatus: context.task.value?.status || 'UNKNOWN',
  delivery: deliveryPipeline.value,
}))
const delivery = computed(() => deliveryStages(deliveryInput.value))
const primary = computed(() => primaryAction(deliveryInput.value))
const summary = computed(() => workflowSummary(deliveryInput.value))
const interventionPrimary = computed(() => interventionAction(summary.value.recommendedAction))
const primaryBusy = computed(() => approvalBusy.value || validationBusy.value
  || promotionBusy.value || commitRecoverBusy.value)
const modelLine = computed(() => {
  const record = executions.records.value.at(-1)
  if (!record) return ''
  return [record.resolvedModelId, record.modelProvider,
    record.modelExecutor || record.executorName].filter(Boolean).join(' · ')
})
function runPrimaryAction(): void {
  const action = primary.value
  if (!action) return
  // DELIVERY-SINGLE-AUTHORITY-V1：Primary Action 只处理 DeliveryPipeline 推导出的动作；
  // 旧 direct-action（Change/Validation/Commit/RemotePush 直连）不再作为主流程入口。
  switch (action.key) {
    case 'APPROVE_WORKSPACE_WRITE': void decideCodingApproval('approve'); break
    case 'APPROVE_GATE': void decideDeliveryGate(true); break
    case 'RETRY_DELIVERY': void kickDelivery(); break
    case 'APPROVE_REMOTE_PUSH': void decideRemotePush('approve'); break
  }
}
async function runIntervention(action: InterventionAction): Promise<void> {
  const runId = context.task.value?.planRunId
  if (!runId || interventionBusy.value) return
  if (requiresConfirmation(action)) {
    try {
      await ElMessageBox.confirm('Abort this plan run? This is a destructive termination and cannot be resumed automatically.', 'Abort Plan Run', { type: 'warning', confirmButtonText: 'Abort', cancelButtonText: 'Cancel' })
    }
    catch { return }
  }
  interventionBusy.value = true
  try {
    await intervene(runId, action)
    await Promise.all([loadExecutionState(), context.load(taskId), taskTimeline.load(taskId)])
  }
  catch (error) {
    ElMessage.error(interventionErrorText(error))
  }
  finally { interventionBusy.value = false }
}
function interventionErrorText(error: unknown): string {
  if (error instanceof ApiError && error.status === 409) {
    const message = error.message
    return message && !message.includes('status 409')
      ? `Intervention rejected: ${message}`
      : 'Intervention rejected: the run is not waiting for intervention or an execution limit was reached.'
  }
  return error instanceof Error ? error.message : 'Intervention failed.'
}
const latestRecord = computed(() => executions.records.value.at(-1) ?? null)
const latestJob = computed(() => latestRecord.value?.jobId ? jobs.value[latestRecord.value.jobId] ?? null : null)
const lastFlowEvent = computed(() => taskTimeline.timeline.value?.events.at(-1) ?? null)
const currentPlanRunStatus = computed(() => taskTimeline.timeline.value?.events
  .slice().reverse().find(event => event.sourceType === 'plan-run' || event.eventType.startsWith('PLAN_RUN_'))?.status || 'Unknown')
const workflow = computed(() => context.task.value ? projectTaskWorkflow(context.task.value, context.approval.value?.status, null, 0, 0, requiresCodingApproval.value) : null)

function openArtifact(artifact: ExecutionArtifact): void { selectedArtifact.value = artifact; artifactVisible.value = true }
function isLong(value: string | null): boolean { return (value?.length ?? 0) > 500 }
function reviewValidationStatus(review: ExecutionWorkspaceReview): string {
  if (review.completeness !== 'COMPLETE') return 'INCOMPLETE'
  if (review.errorCode) return `FAILED (${review.errorCode})`
  if (review.diffCheck !== undefined) {
    return review.changedFiles.length === 0 && review.untrackedFiles.length === 0
      ? 'PASS (NO_CHANGES)' : 'PASS'
  }
  return 'UNKNOWN'
}
async function loadExecutionState(): Promise<void> {
  await executions.load(taskId)
  const latestRecord = executions.records.value.at(-1)
  const runId = latestRecord?.planRunId || context.task.value?.planRunId
  executionState.value = runId ? await getExecutionState(runId).catch(() => null) : null
  const jobIds = [...new Set(executions.records.value.map(record => record.jobId).filter((id): id is string => Boolean(id)))]
  const loadedJobs = await Promise.all(jobIds.map(id => getJob(id)))
  jobs.value = Object.fromEntries(loadedJobs.map(job => [job.id, job]))
  const loadedApprovals = await getCodingApprovals()
  codingApprovals.value = Object.fromEntries(loadedApprovals.filter(item => item.taskId === taskId).map(item => [item.id, item]))
  executionWorkspace.value = await getExecutionWorkspace(taskId).catch(() => null)
  workspaceReview.value = executionWorkspace.value ? await getExecutionWorkspaceReview(taskId).catch(() => null) : null
  remotePushApprovals.value = await getRemotePushApprovals(taskId).catch(() => [])
  changes.value = await getTaskChanges(taskId).catch(() => [])
  commits.value = await getTaskCommits(taskId).catch(() => [])
  const validationRuns = await getTaskValidations(taskId).catch(() => [])
  deliveryValidation.value = validationRuns.filter(run => run.delivery).sort((a, b) => b.startedAt.localeCompare(a.startedAt))[0] ?? null
  deliveryGate.value = deliveryValidation.value ? (await getQualityGates(deliveryValidation.value.validationRunId).catch(() => []))
    .slice().sort((a, b) => b.createdAt.localeCompare(a.createdAt))[0] ?? null : null
  deliveryPipeline.value = await getDeliveryPipeline(taskId).catch(() => null)
  // V1 Failure Diagnosis：无失败时返回 undefined → null
  diagnosis.value = (await getDiagnosis(taskId).catch(() => undefined)) ?? null
}
async function changeAction(id: string, action: 'review'|'approve'|'reject'): Promise<void> {
  try {
    if (action === 'review') await reviewChange(id)
    else if (action === 'approve') await approveChange(id)
    else await rejectChange(id)
    await loadExecutionState()
    await taskTimeline.load(taskId)
  } catch (error) { ElMessage.error(error instanceof Error ? error.message : 'Change action failed.') }
}
async function retryChangeProjection(): Promise<void> {
  if (changeRetrying.value) return
  changeRetrying.value = true
  try { await retryChangeProjectionApi(taskId); await loadExecutionState() }
  catch (error) { ElMessage.error(error instanceof Error ? error.message : 'ChangeSet projection failed.') }
  finally { changeRetrying.value = false }
}
async function decideDeliveryGate(approve: boolean): Promise<void> {
  if (!deliveryGate.value || validationBusy.value) return
  validationBusy.value = true
  try { deliveryGate.value = approve ? await approveQualityGate(deliveryGate.value.gateResultId) : await rejectQualityGate(deliveryGate.value.gateResultId); await loadExecutionState() }
  catch (error) { ElMessage.error(error instanceof Error ? error.message : 'Quality Gate decision failed.') }
  finally { validationBusy.value = false }
}
async function decideRemotePush(action: 'approve' | 'reject'): Promise<void> {
  const approval = pendingRemotePush.value
  if (!approval || approvalBusy.value) return
  approvalBusy.value = true
  try {
    if (action === 'approve') {
      const approved = await approveRemotePush(approval.approvalId)
      await loadExecutionState()
      const autoAdvanced = deliveryPipeline.value
        && (deliveryPipeline.value.remoteBranchId || deliveryPipeline.value.pullRequestId)
      if (!autoAdvanced) {
        await pushRemote(approved.commitId, approved.remote, approved.approvalId)
      }
    }
    else await rejectRemotePush(approval.approvalId)
    await loadExecutionState()
    await taskTimeline.load(taskId)
    ElMessage.success(action === 'approve' ? 'Remote push approved. Push execution may proceed.' : 'Remote push rejected.')
  } catch (error) { ElMessage.error(error instanceof Error ? error.message : 'Remote push approval failed.') }
  finally { approvalBusy.value = false }
}
async function promoteWorkspace(): Promise<void> {
  if (promotionBusy.value || !['COMPLETED', 'PROMOTION_FAILED'].includes(executionWorkspace.value?.status || '') || workspaceReview.value?.completeness !== 'COMPLETE') return
  promotionBusy.value = true
  try { executionWorkspace.value = await promoteExecutionWorkspace(taskId); workspaceReview.value = await getExecutionWorkspaceReview(taskId); ElMessage.success('Changes promoted to source workspace.') }
  catch (error) {
    await Promise.all([
      getExecutionWorkspace(taskId).then(value => { executionWorkspace.value = value }).catch(() => undefined),
      getExecutionWorkspaceReview(taskId).then(value => { workspaceReview.value = value }).catch(() => undefined),
    ])
    ElMessage.error(error instanceof Error ? error.message : 'Promotion failed.')
  }
  finally { promotionBusy.value = false }
}
async function rejectWorkspace(): Promise<void> {
  if (promotionBusy.value || !['COMPLETED', 'PROMOTION_FAILED'].includes(executionWorkspace.value?.status || '')) return
  promotionBusy.value = true
  try { executionWorkspace.value = await rejectExecutionWorkspace(taskId); workspaceReview.value = await getExecutionWorkspaceReview(taskId); ElMessage.success('Changes rejected. Source workspace was not modified.') }
  catch (error) { ElMessage.error(error instanceof Error ? error.message : 'Reject failed.') }
  finally { promotionBusy.value = false }
}
async function decideCodingApproval(action: 'approve' | 'reject'): Promise<void> {
  const approval = pendingApproval.value
  if (!approval || approvalBusy.value) return
  approvalBusy.value = true
  try {
    if (action === 'approve') await approveCodingApproval(approval.id)
    else await rejectCodingApproval(approval.id)
    ElMessage.success(action === 'approve' ? 'Workspace write approved. Execution will resume.' : 'Workspace write rejected.')
    await Promise.all([context.load(taskId), loadExecutionState(), taskTimeline.load(taskId)])
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : 'Coding Approval operation failed.')
  } finally { approvalBusy.value = false }
}
let deliveryKicked = false
// V1-FINAL-CLOSEOUT：Task Cancel（非终态可取消，幂等）
const cancelBusy = ref(false)
const taskCancellable = computed(() => {
  const status = context.task.value?.status
  return Boolean(status && !['SUCCESS', 'COMPLETED', 'FAILED', 'REJECTED', 'CANCELLED'].includes(status))
})
async function cancelCurrentTask(): Promise<void> {
  if (cancelBusy.value || !taskCancellable.value) return
  try {
    await ElMessageBox.confirm('Cancel this task? Execution will stop and the task enters CANCELLED.', 'Cancel Task', { type: 'warning', confirmButtonText: 'Cancel Task', cancelButtonText: 'Keep Running' })
  }
  catch { return }
  cancelBusy.value = true
  try {
    await cancelTask(taskId)
    ElMessage.success('Task cancelled.')
    await Promise.all([context.load(taskId), loadExecutionState(), taskTimeline.load(taskId)])
  }
  catch (error) { ElMessage.error(error instanceof Error ? error.message : 'Cancel failed.') }
  finally { cancelBusy.value = false }
}
async function kickDelivery(): Promise<void> {
  const change = changes.value[0]
  if (!change || !['APPROVED', 'COMMITTED'].includes(change.status)) return
  try {
    // SELF-HOSTING-GATE-BLOCKER-04：FAILED pipeline → 显式 resume（resumeFromFailure + advance）；
    // 非 FAILED → 仍走 advance（幂等推进）。不增加第二个按钮。
    const failed = deliveryPipeline.value?.status === 'FAILED'
    deliveryPipeline.value = failed
      ? await resumeDelivery(taskId)
      : await advanceDelivery(taskId)
    await loadExecutionState()
    await taskTimeline.load(taskId)
  }
  catch { /* pipeline advance is idempotent; UI falls back to derived state */ }
}

// ==================== UI-V1：Recovery Projection 唯一 authority ====================

const projection = ref<RecoveryProjection | null>(null)
const projectionLoading = ref(false)
const projectionError = ref<string | null>(null)
const busyAction = ref<RecoveryActionType | null>(null)
let projectionPollTimer: number | undefined

async function loadProjection(force = false): Promise<void> {
  if (!taskId) return
  // §十八修正：WAITING_HUMAN 只降低 15s 定时 polling 频率（跳过普通轮询）；
  // 任何 force 调用（task 状态迁移 / recovery action 后 / 手动刷新）都必须重新拉取权威投影。
  if (!force && projection.value?.progressState === 'WAITING_HUMAN') return
  projectionLoading.value = true
  try {
    projection.value = await getRecoveryProjection(taskId)
    projectionError.value = null
  } catch (error) {
    projection.value = null
    projectionError.value = error instanceof Error ? error.message : 'Workflow state unavailable'
  } finally {
    projectionLoading.value = false
  }
}

/**
 * §六/§七：所有动作统一走 Dispatcher（POST recovery-actions/{action}）；
 * 成功后直接使用 after projection 更新 Workflow Control Center，不等待整页 reload。
 */
async function runRecoveryAction(action: RecoveryActionType): Promise<void> {
  if (busyAction.value) return
  busyAction.value = action
  try {
    const result = await executeRecoveryAction(taskId, action)
    if (result.after) {
      // 即时 UI 更新（Dispatcher 返回的权威快照）
      projection.value = result.after
    }
    if (!result.accepted || !result.executed) {
      ElMessage.warning(result.message || 'Action not executed')
    } else {
      ElMessage.success(result.message || 'Action executed')
    }
    // 后台刷新 task/details（不阻塞 UI；按钮 loading 只覆盖 action 请求本身）
    void Promise.all([
      loadExecutionState().catch(() => undefined),
      taskTimeline.load(taskId).catch(() => undefined),
      // recovery action 完成后必须 force refresh，确保投影与后端权威状态收敛
      loadProjection(true).catch(() => undefined),
    ]).then(() => undefined)
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : 'Action failed')
    void loadProjection(true)
  } finally {
    busyAction.value = null
  }
}

onMounted(async () => {
  await Promise.all([context.load(taskId), loadExecutionState(), taskTimeline.load(taskId), loadProjection(true)])
  if (context.task.value) taskNotifications.track(context.task.value)
  // V1-DELIVERY-AUTO-ADVANCE-CLOSEOUT：正常自动推进由服务端 DeliveryPipelinePoller 负责，
  // 不再依赖页面加载/刷新触发 kickDelivery（kickDelivery 仍保留给 RETRY_DELIVERY 等手工 recovery）。
  projectionPollTimer = window.setInterval(() => void loadProjection(), 15_000)
})
onUnmounted(() => {
  if (projectionPollTimer !== undefined) {
    window.clearInterval(projectionPollTimer)
  }
})
watch(monitoredTask, () => { void Promise.all([context.load(taskId), loadExecutionState(), taskTimeline.load(taskId), loadProjection(true)]) })
function reload(): void { void Promise.all([context.load(taskId), loadExecutionState(), taskTimeline.load(taskId), loadProjection(true)]) }
</script>

<template><section class="page-stack">
  <AsyncState :loading="context.loading.value || executions.loading.value" :error="context.errorMessage.value || executions.errorMessage.value" :empty="!context.loading.value && !context.task.value" empty-text="Task 不存在" @retry="reload">
  <template v-if="context.task.value">
    <TaskWorkspaceHeader v-if="workflow" :task="context.task.value" :approval="context.approval.value" :workflow="workflow" :projection="projection" :next-action-href="requiresCodingApproval ? '#coding-approval' : undefined" />
    <!-- A. Workflow Control Center（唯一主状态卡，authority = RecoveryProjection） -->
    <WorkflowControlCenter :projection="projection" :loading="projectionLoading" :error="projectionError" :busy-action="busyAction" @action="runRecoveryAction" @refresh="loadProjection(true)" />
    <!-- B. Workflow Timeline（Stage Catalog 全链，一眼看当前位置） -->
    <WorkflowTimeline :projection="projection" />
    <!-- Coding approval（独立概念：workspace write gate，不在 recovery projection 范围） -->
    <section v-if="pendingApproval && pendingRecord" id="coding-approval" class="approval-action" aria-live="polite">
      <p class="page-eyebrow">Action Required</p><h2>Codex needs permission to modify this workspace.</h2>
      <div class="approval-distinction"><span>Plan Approval: <StatusBadge :status="context.approval.value?.status || 'UNKNOWN'" /></span><span>Coding Approval: <StatusBadge :status="pendingApproval.status" /></span></div>
      <dl class="approval-grid"><div><dt>Workspace</dt><dd>{{ pendingApproval.workspace || pendingRecord.workspace || 'Unknown' }}</dd></div><div><dt>Sandbox / execution mode</dt><dd>{{ pendingApproval.sandbox || pendingRecord.sandbox || 'Unknown' }} / {{ context.task.value.executionMode }}</dd></div><div><dt>Reason</dt><dd>{{ pendingApproval.reason || 'Workspace write requested' }}</dd></div><div><dt>Agent</dt><dd>{{ pendingRecord.agentName || 'Unknown' }}</dd></div><div><dt>Job</dt><dd><TechnicalId :value="pendingRecord.jobId" label="Job" /></dd></div></dl>
      <p>Authority: {{ pendingApproval.authority }} · Operation: {{ pendingApproval.operation }}</p><p>This approval resumes the same Job. It does not approve a new Plan or bypass the workspace-write gate.</p>
      <div class="approval-actions"><el-button :loading="approvalBusy" :disabled="pendingApproval.status !== 'PENDING'" @click="decideCodingApproval('approve')">Approve Workspace Write</el-button><el-button :loading="approvalBusy" :disabled="pendingApproval.status !== 'PENDING'" @click="decideCodingApproval('reject')">Reject</el-button></div>
    </section>
    <!-- C. Advanced Details（默认折叠；技术信息保留但不控制主视觉） -->
    <details class="advanced-details" aria-label="Advanced Details"><summary>Advanced Details</summary>
      <details class="execution-details"><summary>Legacy Actions</summary>
        <p style="margin:.3rem 0 .7rem;color:var(--color-text-muted)">旧入口保留但不再控制主视觉。Workflow Control Center 的动作统一走 RecoveryActionDispatcher。</p>
        <div class="approval-actions" style="flex-wrap:wrap;gap:.5rem">
          <el-button v-if="interventionPrimary === 'RETRY'" type="primary" :loading="interventionBusy" @click="runIntervention('RETRY')">Retry</el-button>
          <el-button v-if="interventionPrimary === 'REPLAN'" type="primary" :loading="interventionBusy" @click="runIntervention('REPLAN')">Replan</el-button>
          <el-button v-if="interventionPrimary === 'ABORT'" type="danger" :loading="interventionBusy" @click="runIntervention('ABORT')">Abort</el-button>
          <el-button v-if="primary" :loading="primaryBusy" @click="runPrimaryAction">{{ primary.label }}</el-button>
          <el-button v-if="deliveryGate" :loading="validationBusy" @click="decideDeliveryGate(true)">Approve Quality Gate</el-button>
          <el-button v-if="deliveryGate" :loading="validationBusy" @click="decideDeliveryGate(false)">Reject Quality Gate</el-button>
          <el-button v-if="pendingRemotePush" :loading="approvalBusy" @click="decideRemotePush('approve')">Approve Remote Push (legacy)</el-button>
          <el-button v-if="pendingRemotePush" :loading="approvalBusy" @click="decideRemotePush('reject')">Reject Remote Push (legacy)</el-button>
          <el-button v-if="changes.length && changes[0].status === 'CREATED'" @click="changeAction(changes[0].changeId, 'review')">Start Review (legacy)</el-button>
          <el-button v-if="changes.length && changes[0].status === 'REVIEWING'" @click="changeAction(changes[0].changeId, 'approve')">Approve Change (legacy)</el-button>
          <el-button v-if="changes.length && changes[0].status === 'REVIEWING'" @click="changeAction(changes[0].changeId, 'reject')">Reject Change (legacy)</el-button>
          <el-button :loading="changeRetrying" @click="retryChangeProjection">Retry ChangeSet projection</el-button>
          <el-button v-if="deliveryPipeline?.status === 'FAILED'" @click="kickDelivery">Retry Delivery (legacy)</el-button>
        </div>
      </details>
      <section v-if="diagnosis" class="failure-diagnosis" aria-label="Failure Diagnosis">
        <div class="review-header"><div><p class="page-eyebrow">Failure</p><h2>{{ diagnosis.code }}</h2></div><div style="display:flex;gap:.5rem;align-items:center"><StatusBadge :status="diagnosis.category" /><span v-if="diagnosis.knownFailure" class="known-failure-tag">KNOWN FAILURE · Seen {{ diagnosis.occurrenceCount }} times</span><span v-else class="new-failure-tag">NEW FAILURE</span></div></div>
        <dl class="review-grid">
          <div><dt>Stage</dt><dd>{{ diagnosis.stage }}</dd></div>
          <div><dt>Error</dt><dd><code>{{ diagnosis.errorCode }}</code></dd></div>
          <div v-if="diagnosis.exceptionType"><dt>Exception Type</dt><dd><code>{{ diagnosis.exceptionType }}</code></dd></div>
          <div v-if="diagnosis.recommendedAction"><dt>建议操作</dt><dd>{{ diagnosis.recommendedAction }}</dd></div>
          <div v-if="diagnosis.diagnosedAt"><dt>发生时间</dt><dd>{{ new Date(diagnosis.diagnosedAt).toLocaleString() }}</dd></div>
        </dl>
        <p class="diagnosis-root"><strong>Root Cause:</strong> {{ diagnosis.rootCause }}</p>
        <ul v-if="diagnosis.evidence.length" class="changed-files"><li v-for="item in diagnosis.evidence" :key="item">{{ item }}</li></ul>
        <div class="review-actions" style="margin-top:.5rem">
          <el-button @click="copyDiagnosis">复制错误信息</el-button>
          <el-button @click="diagnosisDetailsVisible = true">Details</el-button>
        </div>
      </section>
      <section v-if="approvalHistory.length" class="approval-history" aria-label="Approval History"><h2>Approval History</h2><ol><li v-for="approval in approvalHistory" :key="approval.id"><strong>{{ approval.operation }}</strong><span>{{ approval.authority }}</span><StatusBadge :status="approval.status" /><TechnicalId :value="approval.id" label="Approval" /></li></ol></section>
      <section v-if="remotePushApprovals.length" class="approval-action remote-push-approval" aria-label="Remote Push Approval"><p class="page-eyebrow">Remote Push</p><h2>{{ pendingRemotePush ? 'Action Required: Approve Remote Push' : 'Remote Push Approval' }}</h2><dl class="approval-grid"><div><dt>Authority</dt><dd>REMOTE</dd></div><div><dt>Operation</dt><dd>PUSH_TASK_BRANCH</dd></div><div><dt>Remote</dt><dd>{{ (pendingRemotePush || remotePushApprovals[remotePushApprovals.length - 1]).remote }}</dd></div><div><dt>Branch</dt><dd><code>{{ (pendingRemotePush || remotePushApprovals[remotePushApprovals.length - 1]).executionBranch }}</code></dd></div><div><dt>Commit</dt><dd><TechnicalId :value="(pendingRemotePush || remotePushApprovals[remotePushApprovals.length - 1]).commitId" label="Commit" /></dd></div><div><dt>Approval Status</dt><dd><StatusBadge :status="(pendingRemotePush || remotePushApprovals[remotePushApprovals.length - 1]).status" /></dd></div></dl><p class="muted" style="color:var(--color-text-muted)">审批操作请使用上方 Workflow Control Center 的 Approve Remote Push。</p></section>
      <details class="execution-details"><summary>Execution Overview</summary><div class="execution-overview"><article><span>PlanRun</span><TechnicalId :value="context.task.value.planRunId" label="PlanRun" /></article><article><span>Current StepRun</span><TechnicalId :value="executions.records.value.at(-1)?.stepRunId" label="StepRun" /></article><article><span>Execution history</span><strong>{{ executions.records.value.length }}</strong></article><article><span>Result</span><StatusBadge :status="context.task.value.status" /></article></div></details>
      <section v-if="executionWorkspace" class="workspace-isolation" aria-label="Workspace Isolation"><h2>Workspace Isolation</h2><p>Execution is isolated from the source workspace.</p><dl><div><dt>Source Workspace</dt><dd>{{ executionWorkspace.sourceWorkspace }}</dd></div><div><dt>Execution Workspace</dt><dd>{{ executionWorkspace.executionWorkspace }}</dd></div><div><dt>Strategy</dt><dd>{{ executionWorkspace.strategy }}</dd></div><div><dt>Base Revision</dt><dd>{{ executionWorkspace.baseRevision }}</dd></div><div><dt>Status</dt><dd><StatusBadge :status="executionWorkspace.status" /></dd></div></dl></section>
      <section v-if="workspaceReview && ['COMPLETED','PROMOTING','PROMOTED','REJECTED','PROMOTION_FAILED'].includes(executionWorkspace?.status || '')" class="review-changes" aria-label="Review Changes">
        <div class="review-header"><div><p class="page-eyebrow">Review Changes</p><h2>{{ executionWorkspace?.status === 'PROMOTED' ? 'Changes promoted' : executionWorkspace?.status === 'REJECTED' ? 'Changes rejected' : 'Review required' }}</h2></div><StatusBadge :status="executionWorkspace?.status || 'UNKNOWN'" /></div>
        <p v-if="executionWorkspace?.status === 'COMPLETED'">Promote is an explicit action and will modify the source workspace.</p><p v-if="executionWorkspace?.status === 'REJECTED'">Source workspace remains unchanged. Execution workspace is retained.</p>
        <dl class="review-grid"><div><dt>Files Changed</dt><dd>{{ workspaceReview.changedFiles.length }}</dd></div><div><dt>Review Completeness</dt><dd>{{ reviewValidationStatus(workspaceReview) }}</dd></div><div><dt>Base Revision</dt><dd>{{ workspaceReview.baseRevision }}</dd></div><div><dt>Tests / Artifacts</dt><dd>{{ workspaceReview.artifacts.length ? workspaceReview.artifacts.join(', ') : 'UNKNOWN' }}</dd></div></dl>
        <p v-if="workspaceReview.completeness !== 'COMPLETE'" class="error">Review is incomplete: {{ workspaceReview.incompleteReasons.join(', ') || 'Unable to display all changes.' }} Promotion is disabled.</p>
        <ul class="changed-files"><li v-for="file in workspaceReview.changedFiles" :key="file">{{ file }}</li></ul>
        <div class="review-actions"><el-button @click="diffVisible = true">View Diff</el-button><el-button v-if="['COMPLETED','PROMOTION_FAILED'].includes(executionWorkspace?.status || '')" :loading="promotionBusy" @click="rejectWorkspace">Reject Changes</el-button></div>
        <details class="execution-details"><summary>Advanced Workspace Actions</summary><p style="margin:.5rem 0">Promote is an explicit action that will modify the source workspace. It is not part of the delivery main flow.</p><el-button v-if="['COMPLETED','PROMOTION_FAILED'].includes(executionWorkspace?.status || '')" :loading="promotionBusy" :disabled="workspaceReview.completeness !== 'COMPLETE'" @click="promoteWorkspace">{{ executionWorkspace?.status === 'PROMOTION_FAILED' ? 'Retry Promote to Source Workspace' : 'Promote to Source Workspace' }}</el-button></details>
        <p v-if="executionWorkspace?.promotionErrorCode" class="error">{{ executionWorkspace.promotionErrorCode }}: {{ executionWorkspace.promotionReason }}</p>
      </section>
      <section v-if="changes.length || commits.length || remotePushApprovals.length" class="delivery-flow" aria-label="Delivery Flow">
        <p class="page-eyebrow">Delivery</p><h2>Delivery Pipeline</h2>
        <ol class="delivery-timeline" aria-label="Delivery Timeline">
          <li v-for="stage in delivery.stages" :key="stage.key" :class="['delivery-stage', `is-${stage.status.toLowerCase()}`, { current: stage.key === delivery.current }]">
            <span class="stage-name">{{ stage.label }}</span>
            <span class="stage-status">{{ stage.status.replace('_', ' ') }}</span>
          </li>
        </ol>
        <div v-for="change in changes" :key="change.changeId" class="delivery-card">
          <div><strong>ChangeSet</strong> <TechnicalId :value="change.changeId" label="ChangeSet" /><StatusBadge :status="change.status" /></div>
          <p>Branch: <code>{{ change.branch }}</code> · Files Changed: {{ change.filesChanged }}</p>
        </div>
        <div v-for="commit in commits" :key="commit.commitId" class="delivery-card"><strong>Commit</strong> <TechnicalId :value="commit.commitId" label="Commit" /> <StatusBadge :status="commit.status" /><span> {{ commit.branch }} {{ commit.gitHash || '' }}</span></div>
      </section>
      <section v-else-if="executionWorkspace?.status === 'COMPLETED' && context.task.value.executionMode === 'READ_WRITE'" class="delivery-flow" aria-label="Delivery Flow">
        <p class="page-eyebrow">Delivery</p><h2>ChangeSet not generated</h2><p class="error">Execution succeeded, but the ChangeSet projection is not available.</p>
      </section>
      <details class="execution-details" aria-label="Execution diagnostics"><summary>Execution Details</summary><p v-if="modelLine" class="model-line">Model: <code>{{ modelLine }}</code></p><section class="flow-summary"><article><span>Current Task Status</span><strong>{{ context.task.value.status }}</strong></article><article><span>Current PlanRun Status</span><strong>{{ currentPlanRunStatus }}</strong></article><article><span>Current Job Status</span><strong>{{ latestJob?.status || 'Unknown' }}</strong></article><article><span>Current Approval Status</span><strong>{{ pendingApproval?.status || context.approval.value?.status || 'None' }}</strong></article><article><span>Latest Attempt</span><strong>{{ latestRecord?.status || 'Unknown' }}</strong></article><article><span>Resolved Executor</span><strong>{{ latestRecord?.executorName || 'Unknown' }}</strong></article><article><span>Last Flow Event</span><strong>{{ lastFlowEvent?.eventType || 'Unknown' }}</strong></article><article><span>Blocked Reason</span><strong>{{ latestRecord?.status === 'WAITING_APPROVAL' ? (latestRecord.message || 'Approval required') : 'None' }}</strong></article><article><span>Execution Type</span><strong>{{ executionTypeLabel }}</strong></article><article><span>Validation Profile</span><strong>{{ efficiency.profile }}</strong></article><article><span>AI Calls</span><strong>{{ efficiency.aiCalls }}</strong></article><article><span>Tool Calls</span><strong>{{ efficiency.toolCalls }}</strong></article><article><span>Attempts</span><strong>{{ executionState?.totalAttempts ?? 0 }}</strong></article><article><span>AI Attempts</span><strong>{{ executionState?.aiAttempts ?? 0 }}</strong></article><article><span>Tool Attempts</span><strong>{{ executionState?.toolAttempts ?? 0 }}</strong></article><article><span>Repair Attempts</span><strong>{{ executionState?.repairAttempts ?? 0 }}</strong></article><article><span>Current Failure</span><strong>{{ currentFailure }}</strong></article><article><span>Severity</span><strong>{{ currentSeverity }}</strong></article><article><span>Next Action</span><strong>{{ nextAction }}</strong></article><article><span>AI Time</span><strong>{{ formatMs(efficiency.aiMs) }}</strong></article><article><span>Tool Time</span><strong>{{ formatMs(efficiency.toolMs) }}</strong></article><article><span>Waiting Time</span><strong>{{ formatMs(efficiency.waitingMs) }}</strong></article></section></details>
      <details class="details-section"><summary>Execution Records &amp; Artifacts</summary><el-card v-for="(record, index) in executions.records.value" :key="record.id" shadow="never" :class="['record-card', { 'historical-attempt': record !== latestRecord }]">
        <template #header><div class="record-header"><div><p class="page-eyebrow">Attempt {{ index + 1 }} <span v-if="record !== latestRecord">· Historical Attempt</span><span v-else>· Latest Attempt</span></p><h2>{{ record.status }}</h2></div><StatusBadge :status="record.status" /></div></template>
        <dl class="record-grid"><div><dt>Agent</dt><dd>{{ record.agentName || 'Unknown' }}</dd></div><div><dt>Actual Executor</dt><dd>{{ record.executorName || 'Unknown' }}</dd></div><div v-if="record.operation"><dt>Operation</dt><dd>{{ record.operation }}</dd></div><div><dt>Workspace</dt><dd>{{ record.workspace || 'Unknown' }}</dd></div><div><dt>Exit Code</dt><dd>{{ record.exitCode ?? '—' }}</dd></div><div v-if="record.resolvedModelId"><dt>Model</dt><dd>{{ record.resolvedModelId }}</dd></div><div v-if="record.modelProvider"><dt>Provider</dt><dd>{{ record.modelProvider }}</dd></div><div v-if="record.modelExecutor"><dt>Model Executor</dt><dd>{{ record.modelExecutor }}</dd></div><div v-if="record.requestedModelId"><dt>Requested</dt><dd>{{ record.requestedModelId }}</dd></div></dl>
        <section class="result"><h3>Execution Result</h3><p :class="{ error: record.status === 'FAILED' }">{{ record.message || record.output || 'No result captured.' }}</p></section>
        <section v-if="record.status === 'FAILED' && (record.errorCode || record.errorMessage)" class="result error-detail">
          <h3>Error</h3>
          <dl class="record-grid">
            <div v-if="record.errorCode"><dt>Error Code</dt><dd><code>{{ record.errorCode }}</code></dd></div>
            <div><dt>Error</dt><dd>{{ record.errorMessage || record.message || 'No error detail captured.' }}</dd></div>
          </dl>
        </section>
        <section v-if="record.artifacts.length" class="artifacts"><h3>Artifacts</h3><div class="artifact-grid"><button v-for="artifact in record.artifacts" :key="`${record.id}-${artifact.name}-${artifact.uri}`" type="button" @click="openArtifact(artifact)"><strong>{{ artifact.name || 'Unnamed artifact' }}</strong><span>{{ artifact.mediaType || artifact.type || 'unknown' }}</span><p v-if="artifact.content && !isLong(artifact.content)">{{ artifact.content }}</p><em v-else-if="artifact.content">Open long content →</em></button></div></section>
        <details class="technical-details"><summary>Technical Details</summary><dl><div><dt>Job</dt><dd><TechnicalId :value="record.jobId" label="Job" /></dd></div><div><dt>PlanRun</dt><dd><TechnicalId :value="record.planRunId" label="PlanRun" /></dd></div><div><dt>StepRun</dt><dd><TechnicalId :value="record.stepRunId" label="StepRun" /></dd></div><div><dt>Attempt</dt><dd><TechnicalId :value="record.attemptId" label="Attempt" /></dd></div></dl></details>
      </el-card>
      <el-empty v-if="!executions.records.value.length" description="当前 Task 暂无 Execution Record" /></details>
      <div v-if="taskCancellable" style="margin-top:.75rem">
        <el-button type="danger" :loading="cancelBusy" @click="cancelCurrentTask">Cancel Task</el-button>
      </div>
    </details>
  </template>
  </AsyncState>
  <el-drawer v-model="artifactVisible" :title="selectedArtifact?.name || 'Artifact Result'" size="min(760px, 94vw)" append-to-body><dl class="artifact-meta"><div><dt>Type</dt><dd>{{ selectedArtifact?.type || '—' }}</dd></div><div><dt>Media Type</dt><dd>{{ selectedArtifact?.mediaType || '—' }}</dd></div><div><dt>URI</dt><dd><code>{{ selectedArtifact?.uri || '—' }}</code></dd></div></dl><pre class="artifact-content">{{ selectedArtifact?.content || 'No inline content.' }}</pre></el-drawer>
  <el-drawer v-model="diffVisible" title="Execution Workspace Diff" size="min(900px, 96vw)" append-to-body><pre class="artifact-content">{{ workspaceReview?.diff || (workspaceReview?.untrackedFiles?.length ? 'Unable to render untracked file diff.' : 'No changes.') }}</pre></el-drawer>
  <el-dialog v-model="diagnosisDetailsVisible" title="Failure Diagnosis Details" width="min(640px, 94vw)" append-to-body>
    <dl v-if="diagnosis" class="record-grid">
      <div><dt>Code</dt><dd><code>{{ diagnosis.code }}</code></dd></div>
      <div><dt>Error</dt><dd><code>{{ diagnosis.errorCode }}</code></dd></div>
      <div><dt>Source</dt><dd>{{ diagnosis.source }}</dd></div>
      <div><dt>Stage</dt><dd>{{ diagnosis.stage }}</dd></div>
      <div v-if="diagnosis.failedStepId"><dt>Failed Step</dt><dd>{{ diagnosis.failedStepId }}</dd></div>
      <div><dt>Category</dt><dd>{{ diagnosis.category }}</dd></div>
      <div><dt>Summary</dt><dd>{{ diagnosis.summary }}</dd></div>
      <div><dt>Recommended</dt><dd>{{ diagnosis.recommendedAction }}</dd></div>
      <div><dt>Retryable</dt><dd>{{ diagnosis.retryable ? 'yes' : 'no' }}</dd></div>
      <div><dt>Fingerprint</dt><dd><code>{{ diagnosis.fingerprint }}</code></dd></div>
      <div><dt>First Seen</dt><dd>{{ diagnosis.firstSeenAt?.replace('T', ' ').slice(0, 19) || '-' }}</dd></div>
      <div><dt>Last Seen</dt><dd>{{ diagnosis.lastSeenAt?.replace('T', ' ').slice(0, 19) || '-' }}</dd></div>
      <div><dt>Occurrences</dt><dd>{{ diagnosis.occurrenceCount }}</dd></div>
      <div><dt>Diagnosed At</dt><dd>{{ diagnosis.diagnosedAt?.replace('T', ' ').slice(0, 19) }}</dd></div>
    </dl>
  </el-dialog>
</section></template>

<style scoped>.back-link { display: inline-block; margin-bottom: 1rem; color: var(--color-primary-strong); text-decoration: none; }.state { text-align: center; color: var(--color-text-muted); }.error { color: var(--color-danger); }.approval-action{padding:1.2rem;border:2px solid var(--color-warning);border-radius:var(--radius-small);scroll-margin-top:1rem}.approval-action h2{margin:.2rem 0 .8rem}.approval-distinction,.approval-actions,.review-actions{display:flex;flex-wrap:wrap;align-items:center;gap:1rem}.approval-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(220px,1fr));gap:.75rem}.approval-grid div{padding:.7rem;border:1px solid var(--color-border);border-radius:var(--radius-small)}.execution-overview { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 1rem; }.execution-overview article, .record-grid div,.flow-summary article { display: grid; min-width: 0; gap: .4rem; padding: 1rem; border: 1px solid var(--color-border); border-radius: var(--radius-small); background: rgb(255 255 255 / 2%); }.execution-overview span, dt,.flow-summary span { color: var(--color-text-muted); font-size: .75rem; text-transform: uppercase; }.flow-summary{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:.75rem;margin:1rem 0}.flow-summary strong{overflow-wrap:anywhere}.record-header { display: flex; justify-content: space-between; align-items: center; gap: 1rem; }.record-header h2 { margin: 0; }.record-header .page-eyebrow span{color:var(--color-primary-strong)}.historical-attempt{opacity:.78;border-left:3px solid var(--color-warning)}.record-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: .75rem; margin: 0; }.record-grid dd,.approval-grid dd { margin: 0; overflow-wrap:anywhere; }.review-changes{padding:1.2rem;margin:1rem 0;border:2px solid var(--color-primary-strong);border-radius:var(--radius-small)}.review-header{display:flex;justify-content:space-between;align-items:center;gap:1rem}.review-header h2{margin:0}.review-grid{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:.75rem}.review-grid div{padding:.7rem;border:1px solid var(--color-border);border-radius:var(--radius-small)}.review-grid dd{margin:0;overflow-wrap:anywhere}.changed-files{max-height:10rem;overflow:auto;padding-left:1.2rem}.result { margin-top: 1rem; }.result p { white-space: pre-wrap; }.technical-details{margin-top:1rem}.technical-details dl{display:grid;gap:.6rem}.artifact-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(220px, 1fr)); gap: .75rem; }.artifact-grid button { padding: 1rem; border: 1px solid var(--color-border); border-radius: var(--radius-small); color: inherit; background: rgb(255 255 255 / 2%); cursor: pointer; text-align: left; }.artifact-grid button > * { display: block; margin: .3rem 0; }.artifact-grid span, .artifact-grid em { color: var(--color-text-muted); }.artifact-meta { display: grid; gap: .75rem; }.artifact-meta div { display: grid; grid-template-columns: 8rem 1fr; }.artifact-meta dd { margin: 0; overflow-wrap: anywhere; }.artifact-content { padding: 1rem; overflow: auto; border-radius:var(--radius-small);background:#080d19;white-space:pre-wrap; }@media(max-width:900px){.execution-overview,.record-grid,.flow-summary,.review-grid{grid-template-columns:repeat(2,minmax(0,1fr));}}@media(max-width:560px){.execution-overview,.record-grid,.flow-summary,.review-grid{grid-template-columns:1fr;}}.workflow-summary{padding:1.2rem;margin:1rem 0;border:2px solid var(--color-primary-strong);border-radius:var(--radius-small)}.workflow-summary-grid{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:.75rem}.workflow-summary article{display:grid;gap:.4rem;padding:1rem;border:1px solid var(--color-border);border-radius:var(--radius-small);background:rgb(255 255 255 / 2%)}.workflow-summary span{color:var(--color-text-muted);font-size:.75rem;text-transform:uppercase}.workflow-summary strong{overflow-wrap:anywhere}.failure-banner{margin-top:.75rem;padding:.9rem;border:1px solid var(--color-danger);border-radius:var(--radius-small);background:rgb(255 0 0 / 5%)}.failure-banner p{margin:.3rem 0 0}.failure-code{color:var(--color-danger)}.failure-diagnosis{padding:1.2rem;margin:1rem 0;border:2px solid var(--color-danger);border-radius:var(--radius-small);background:rgb(255 0 0 / 4%)}.diagnosis-root{margin:.5rem 0;white-space:pre-wrap}.known-failure-tag{padding:.2rem .5rem;border-radius:999px;background:rgb(255 165 0 / 15%);border:1px solid var(--color-warning);font-size:.75rem;color:var(--color-warning)}.new-failure-tag{padding:.2rem .5rem;border-radius:999px;background:rgb(255 255 255 / 6%);border:1px solid var(--color-border);font-size:.75rem;color:var(--color-text-muted)}.primary-action{margin-top:1rem}.delivery-timeline{display:flex;flex-wrap:wrap;gap:.5rem;list-style:none;margin:.75rem 0;padding:0}.delivery-stage{display:flex;flex-direction:column;gap:.2rem;min-width:7.5rem;padding:.6rem .8rem;border:1px solid var(--color-border);border-radius:var(--radius-small);background:rgb(255 255 255 / 2%)}.delivery-stage .stage-name{font-size:.75rem;text-transform:uppercase;color:var(--color-text-muted)}.delivery-stage .stage-status{font-size:.8rem}.delivery-stage.current{outline:2px solid var(--color-primary-strong)}.delivery-stage.is-waiting_approval{border-color:var(--color-warning)}.delivery-stage.is-failed{border-color:var(--color-danger)}.delivery-stage.is-success{border-color:var(--color-success)}.execution-details,.details-section,.advanced-details{margin:1rem 0}.execution-details summary,.details-section summary,.advanced-details summary{cursor:pointer;font-weight:600;margin-bottom:.5rem}.advanced-details{padding:.9rem;border:1px solid var(--color-border);border-radius:var(--radius-small)}.advanced-details > summary{font-size:1rem}.model-line{margin:.5rem 0;color:var(--color-text-muted)}.muted{color:var(--color-text-muted)}@media(max-width:900px){.execution-overview,.record-grid,.flow-summary,.review-grid,.workflow-summary-grid{grid-template-columns:repeat(2,minmax(0,1fr));}}@media(max-width:560px){.execution-overview,.record-grid,.flow-summary,.review-grid,.workflow-summary-grid{grid-template-columns:1fr;}}.failure-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(200px,1fr));gap:.75rem;margin:0}.failure-grid div{padding:.7rem;border:1px solid var(--color-border);border-radius:var(--radius-small)}.failure-grid dt{color:var(--color-text-muted);font-size:.75rem;text-transform:uppercase}.failure-grid dd{margin:.2rem 0 0;overflow-wrap:anywhere}.intervention-actions{display:flex;flex-wrap:wrap;gap:.75rem;margin-top:1rem}</style>
