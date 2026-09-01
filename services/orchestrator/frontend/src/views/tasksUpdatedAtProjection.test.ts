import { describe, expect, it } from 'vitest'
import { readFileSync } from 'node:fs'

const tableSource = readFileSync(
  new URL('../components/TaskTable.vue', import.meta.url),
  'utf8',
)
const viewSource = readFileSync(new URL('./TasksView.vue', import.meta.url), 'utf8')

describe('Tasks Updated timestamp authority', () => {
  it('renders only the persisted TaskRecord.updatedAt value', () => {
    expect(tableSource).toContain('{{ formatDate(row.updatedAt) }}')
    expect(tableSource).not.toContain('generatedAt')
  })

  it('keeps RecoveryProjection separate and never overlays Task records', () => {
    expect(viewSource).toContain('tasks.value = await getTasks()')
    expect(viewSource).toContain('projectionsByTask.value = Object.fromEntries')
    expect(viewSource).not.toContain('generatedAt')
    const taskAssignments = viewSource.match(/^\s*tasks\.value\s*=.*$/gm) ?? []
    expect(taskAssignments).toEqual(['    tasks.value = await getTasks()'])
    expect(viewSource).not.toMatch(/Object\.assign\(tasks\.value|\.\.\.projectionsByTask/)
  })
})
