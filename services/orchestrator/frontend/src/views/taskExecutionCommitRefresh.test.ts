import { describe, expect, it } from 'vitest'
import { readFileSync } from 'node:fs'

const source = readFileSync(new URL('./TaskExecutionView.vue', import.meta.url), 'utf8')

/**
 * 动作后刷新（UI-V1 更新版）：
 * 主流程动作统一走 Dispatcher 并直接用 after projection 更新页面；
 * 后台再刷新 execution state + timeline（不阻塞 UI，不依赖整页 reload）。
 */
describe('action refresh UX (UI-V1)', () => {
  it('A: Dispatcher 动作后直接用 after projection 更新 Control Center', () => {
    expect(source).toContain('projection.value = result.after')
    expect(source).toContain('await executeRecoveryAction(taskId, action)')
  })

  it('B: LAST FLOW EVENT still derives from the last timeline event', () => {
    expect(source).toContain('lastFlowEvent = computed(() => taskTimeline.timeline.value?.events.at(-1) ?? null)')
  })

  it('C: remote push approval 列表仍加载（Advanced Details 展示）', () => {
    expect(source).toContain("pendingRemotePush = computed(() => remotePushApprovals.value.find(item => item.status === 'PENDING') ?? null)")
    expect(source).toContain('remotePushApprovals.value = await getRemotePushApprovals(taskId).catch(() => [])')
  })

  it('D: 动作后后台刷新 execution state + timeline（legacy decideRemotePush 保留但非主入口）', () => {
    expect(source).toContain('loadExecutionState().catch(() => undefined)')
    expect(source).toContain('taskTimeline.load(taskId).catch(() => undefined)')
    expect(source).toContain('decideRemotePush')
    // 主入口是 Dispatcher；legacy pushRemote 只存在于 Legacy Actions 路径
    const runRecovery = source.slice(source.indexOf('async function runRecoveryAction'),
      source.indexOf('onMounted', source.indexOf('async function runRecoveryAction')))
    expect(runRecovery).not.toContain('pushRemote')
  })
})
