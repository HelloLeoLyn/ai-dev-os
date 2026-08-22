import { describe, expect, it } from 'vitest'
import { readFileSync } from 'node:fs'

const source = readFileSync(new URL('./TaskExecutionView.vue', import.meta.url), 'utf8')
const recoveryView = readFileSync(
  new URL('../services/recoveryView.ts', import.meta.url), 'utf8',
)

/**
 * Commit 恢复 UX（UI-V1 更新版）：
 * RETRY_COMMIT 后端无安全 authority（implemented=false）→ UI 不再提供直接 commit 恢复入口；
 * 恢复动作统一由 Workflow Control Center 按 projection 提供（Dispatcher 路由）。
 */
describe('commit state recovery UX (UI-V1)', () => {
  it('A: commit 展示为只读，不再提供 Recover Commit State 直接入口', () => {
    expect(source).not.toContain('Recover Commit State')
    expect(source).not.toContain('recoverCommitState(commit)')
    expect(source).not.toContain('recoverCommit(taskId, commit.commitId)')
  })

  it('B: 恢复动作只经 Dispatcher（executeRecoveryAction），不直接调 commit API', () => {
    expect(source).toContain('executeRecoveryAction')
    expect(source).toContain('recovery-actions')
  })

  it('C: 无自动恢复——onMounted 只加载状态 + 启动 projection poll', () => {
    const lifecycleSection = source.slice(source.indexOf('onMounted(async'),
      source.indexOf('</script>'))
    expect(lifecycleSection).not.toContain('recoverCommit')
    expect(lifecycleSection).not.toContain('commitChange')
    expect(lifecycleSection).toContain('loadProjection(true)')
  })
})
