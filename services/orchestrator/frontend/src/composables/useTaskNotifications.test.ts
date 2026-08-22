import { describe, expect, it, vi, beforeEach } from 'vitest'

// useTaskNotifications 顶层 import router；测试环境 mock 掉真实 router（createWebHashHistory 需要浏览器全局）。
vi.mock('../router', () => ({ default: { push: vi.fn() } }))

import { executionSummary } from './useTaskNotifications'
import type { TaskRecord } from '../types/task'

vi.mock('../api/executions', () => ({
  getExecutionRecords: vi.fn(),
  getExecutionRecord: vi.fn(),
}))

import { getExecutionRecord, getExecutionRecords } from '../api/executions'
import type { ExecutionRecordDetail } from '../types/execution'

const mockedGetExecutionRecords = vi.mocked(getExecutionRecords)
const mockedGetExecutionRecord = vi.mocked(getExecutionRecord)

function record(id: string, status: string, message: string): ExecutionRecordDetail {
  return {
    id,
    taskId: 'task-1',
    status,
    message,
    output: null,
    artifacts: [],
    startedAt: '2026-08-22T09:06:01Z',
    completedAt: '2026-08-22T09:11:59Z',
  } as unknown as ExecutionRecordDetail
}

function failedTask(errorMessage: string | null): TaskRecord {
  return {
    taskId: 'task-1',
    status: 'FAILED',
    errorMessage,
    updatedAt: '2026-08-22T09:11:59Z',
  } as TaskRecord
}

beforeEach(() => {
  vi.resetAllMocks()
})

describe('executionSummary authority (TASK-WORKFLOW-STATE-CONSISTENCY-FIX)', () => {
  it('FAILED task 优先 task.errorMessage，禁止携带 SUCCESS execution message', async () => {
    // task-ed2e1243 真实场景：任务 FAILED，但 latest execution record 是 SUCCESS
    mockedGetExecutionRecords.mockResolvedValue([{ id: 'rec-2' } as never])
    mockedGetExecutionRecord.mockResolvedValue(record('rec-2', 'SUCCESS', 'Task executed successfully'))

    const summary = await executionSummary(failedTask('EXPECTED_WORKSPACE_CHANGE_NOT_FOUND: required workspace change was not produced'))

    expect(summary.message).toBe('EXPECTED_WORKSPACE_CHANGE_NOT_FOUND: required workspace change was not produced')
    expect(summary.message).not.toContain('Task executed successfully')
  })

  it('FAILED task 无 errorMessage 时回退到 FAILED record 的消息，仍不用 SUCCESS message', async () => {
    mockedGetExecutionRecords.mockResolvedValue([{ id: 'rec-1' } as never, { id: 'rec-2' } as never])
    mockedGetExecutionRecord.mockImplementation(async (id: string) =>
      id === 'rec-2' ? record('rec-2', 'SUCCESS', 'Task executed successfully') : record('rec-1', 'FAILED', 'Tool step failed'),
    )

    const summary = await executionSummary(failedTask(null))

    expect(summary.message).toBe('Tool step failed')
    expect(summary.message).not.toContain('Task executed successfully')
  })

  it('SUCCESS task 保持现状：使用 latest execution message', async () => {
    mockedGetExecutionRecords.mockResolvedValue([{ id: 'rec-2' } as never])
    mockedGetExecutionRecord.mockResolvedValue(record('rec-2', 'SUCCESS', 'Task executed successfully'))

    const summary = await executionSummary({ taskId: 'task-1', status: 'SUCCESS', errorMessage: null, updatedAt: '2026-08-22T09:11:59Z' } as TaskRecord)

    expect(summary.message).toBe('Task executed successfully')
  })
})
