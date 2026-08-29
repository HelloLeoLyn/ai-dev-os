<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { agentsApi } from '../api/agents'
import type { AgentDefinition } from '../types/agent'
import type { RouteProbe } from '../types/executionRoute'

const agents=ref<AgentDefinition[]>([]),loading=ref(true),error=ref(''),formError=ref(''),saving=ref(false),dialogOpen=ref(false),editingId=ref<string|null>(null),drawerOpen=ref(false),selectedAgent=ref<AgentDefinition|null>(null),selectedProbe=ref<RouteProbe|null>(null)
const blank=():AgentDefinition=>({name:'',executor:'',capabilities:[],skillIds:[],type:'',description:'',permissionLevel:'',enabled:true,version:'',requiresExecutionRoute:false,executorConfig:{adapter:'',command:'',sandbox:'read-only',timeout:60,maxConcurrency:1}})
const form=reactive<AgentDefinition>(blank())
async function load(){loading.value=true;error.value='';try{agents.value=await agentsApi.list()}catch(e){error.value=e instanceof Error?e.message:String(e)}finally{loading.value=false}}
function resetDraft(){Object.assign(form,blank());editingId.value=null;formError.value=''}
function openEditor(a?:AgentDefinition){resetDraft();if(a){editingId.value=a.name;Object.assign(form,{...a,capabilities:[...(a.capabilities||[])],skillIds:[...(a.skillIds||[])],executorConfig:{...(a.executorConfig||{})}})}dialogOpen.value=true}
const cfg=(key:string,fallback='')=>String(form.executorConfig?.[key]??fallback)
function setCfg(key:string,v:unknown){form.executorConfig={...(form.executorConfig||{}),[key]:v}}
async function save(){if(!form.name?.trim()){formError.value='Agent Name 为必填项';return}if(!form.executor?.trim()){formError.value='Adapter 为必填项';return}saving.value=true;formError.value='';try{editingId.value?await agentsApi.update(editingId.value,form):await agentsApi.create(form);dialogOpen.value=false;resetDraft();await load();ElMessage.success('Agent 已保存')}catch(e){formError.value=e instanceof Error?e.message:String(e)}finally{saving.value=false}}
async function toggle(a:AgentDefinition){try{await agentsApi.enabled(a.name||'',!a.enabled);await load()}catch(e){error.value=e instanceof Error?e.message:String(e)}}
async function probe(a:AgentDefinition){selectedAgent.value=a;selectedProbe.value=null;drawerOpen.value=true;try{selectedProbe.value=await agentsApi.probe(a.name||'')}catch(e){error.value=e instanceof Error?e.message:String(e)}}
onMounted(load)
</script>

<template><section class="page-stack">
  <header class="page-header"><div><p class="page-eyebrow">Agent Control</p><h1>Agents</h1><p class="page-description">管理 Adapter、Command、能力与并发策略；检测不会创建任务或调用 LLM。</p></div><el-button type="primary" @click="openEditor()">新增 Agent</el-button></header>
  <el-alert v-if="error" :title="error" type="error" show-icon/>
  <el-card shadow="never"><el-table :data="agents" v-loading="loading" empty-text="暂无 Agent"><el-table-column prop="name" label="Agent"/><el-table-column prop="executor" label="Adapter"/><el-table-column prop="version" label="Version"/><el-table-column label="Enabled"><template #default="{row}"><el-switch :model-value="row.enabled" @change="toggle(row)"/></template></el-table-column><el-table-column label="操作" width="180"><template #default="{row}"><el-button link @click="openEditor(row)">编辑</el-button><el-button link @click="probe(row)">检测</el-button></template></el-table-column></el-table></el-card>
  <el-dialog v-model="dialogOpen" :title="editingId?'编辑 Agent':'新增 Agent'" width="min(620px,94vw)" destroy-on-close @closed="formError=''">
    <el-form label-position="top"><el-form-item label="Name" required><el-input v-model="form.name" :disabled="editingId!==null"/></el-form-item><el-form-item label="Adapter" required><el-input v-model="form.executor"/></el-form-item><el-form-item label="Version"><el-input v-model="form.version"/></el-form-item><el-form-item label="Capabilities"><el-select v-model="form.capabilities" multiple allow-create filterable style="width:100%"/></el-form-item><el-form-item label="Command"><el-input :model-value="cfg('command')" @update:model-value="setCfg('command',$event)"/></el-form-item><el-form-item label="Sandbox"><el-input :model-value="cfg('sandbox','read-only')" @update:model-value="setCfg('sandbox',$event)"/></el-form-item><el-form-item label="Timeout (s)"><el-input-number :model-value="Number(cfg('timeout','60'))" @update:model-value="setCfg('timeout',$event)"/></el-form-item><el-form-item label="Max concurrency"><el-input-number :model-value="Number(cfg('maxConcurrency','1'))" @update:model-value="setCfg('maxConcurrency',$event)"/></el-form-item><el-form-item label="Requires Execution Route"><el-switch v-model="form.requiresExecutionRoute"/></el-form-item><p v-if="formError" class="form-error">{{formError}}</p></el-form>
    <template #footer><el-button @click="dialogOpen=false">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存</el-button></template>
  </el-dialog>
  <el-drawer v-model="drawerOpen" :title="`${selectedAgent?.name||'Agent'} Probe`" size="min(620px,94vw)"><template v-if="selectedProbe"><el-alert :title="`${selectedProbe.status}: ${selectedProbe.sanitizedMessage}`" :type="selectedProbe.status==='REACHABLE'?'success':'info'" show-icon/><dl class="probe-meta"><dt>status</dt><dd>{{selectedProbe.status}}</dd><dt>checkedAt</dt><dd>{{selectedProbe.checkedAt}}</dd><dt>durationMs</dt><dd>{{selectedProbe.durationMs}}</dd><dt>errorCode</dt><dd>{{selectedProbe.errorCode||'—'}}</dd><dt>stale</dt><dd>{{selectedProbe.stale}}</dd></dl><el-table :data="selectedProbe.layers||[]" size="small"><el-table-column prop="name" label="Layer"/><el-table-column prop="status" label="Status"/><el-table-column prop="message" label="Message"/></el-table></template><el-skeleton v-else :rows="4" animated/></el-drawer>
</section></template>
<style scoped>.form-error{color:var(--color-danger)}.probe-meta{display:grid;grid-template-columns:120px 1fr;gap:8px}.probe-meta dd{margin:0;word-break:break-word}</style>
