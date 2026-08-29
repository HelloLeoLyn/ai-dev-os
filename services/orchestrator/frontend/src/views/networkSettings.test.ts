import { describe, expect, it } from 'vitest'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, resolve } from 'node:path'
const source=readFileSync(resolve(dirname(fileURLToPath(import.meta.url)),'NetworkSettingsView.vue'),'utf8')
describe('Network / Proxy settings',()=>{
  it('uses the Network Profile API contract and exposes custom host strategy',()=>{
    expect(source).toContain("DIRECT")
    expect(source).toContain("SYSTEM")
    expect(source).toContain("CUSTOM")
    expect(source).toContain("AUTO_WINDOWS_HOST")
    expect(source).toContain("profileId:''")
    expect(source).toContain('displayName:\'\'')
    expect(source).toContain('editingId.value')
    expect(source).toContain('Host Strategy')
    expect(source).toContain("form.mode==='CUSTOM'")
    expect(source).not.toContain("profileId:'stable-id'")
  })
})
