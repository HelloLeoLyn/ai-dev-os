import { describe, expect, it } from 'vitest'
import { readFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const directory=dirname(fileURLToPath(import.meta.url))
const source=(name:string)=>readFileSync(resolve(directory,name),'utf8')
const agents=source('AgentsView.vue'),models=source('ModelsView.vue'),network=source('NetworkSettingsView.vue'),routes=source('ExecutionRoutesView.vue')

describe('four configuration pages dialog UX',()=>{
  it('exposes explicit create actions and dialogs',()=>{
    expect(agents).toContain('新增 Agent');expect(models).toContain('新增 Provider');expect(models).toContain('新增 Model');expect(network).toContain('新增 Profile');expect(routes).toContain('新增 Route')
    for(const page of [agents,network,routes])expect(page).toContain('<el-dialog')
  })
  it('closes, resets and reloads after successful saves',()=>{
    for(const page of [agents,network,routes]){expect(page).toMatch(/dialogOpen\.value=false;resetDraft\(\);await load\(\)/);expect(page).toContain('formError.value=')}
  })
  it('uses probe drawers and supported delete confirms',()=>{
    for(const page of [agents,network,routes])expect(page).toContain('<el-drawer')
    expect(network).toContain('ElMessageBox.confirm');expect(routes).toContain('ElMessageBox.confirm')
  })
  it('constrains route capabilities and keeps recovery disabled',()=>{
    expect(routes).toContain('capabilityOptions');expect(routes).toContain('v-model="form.capabilities" multiple');expect(routes).not.toContain("split(',')");expect(routes).toContain('<el-button disabled>Route Recovery</el-button>')
  })
  it('shows custom-only proxy controls in the dialog',()=>{
    expect(network).toContain("form.mode==='CUSTOM'");expect(network).toContain('Host Strategy');expect(network).toContain('HTTP Proxy URI')
  })
})
