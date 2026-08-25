<script setup lang="ts">
import type { Project } from '../types/project'

defineProps<{
  projects: Project[]
  statuses: string[]
}>()

// 过滤条件（可扩展）：Task ID / Status / Project / Mode
const taskId = defineModel<string>('taskId', { default: '' })
const status = defineModel<string>('status', { default: '' })
const projectId = defineModel<string>('projectId', { default: '' })
const mode = defineModel<string>('mode', { default: '' })
</script>

<template>
  <el-card shadow="never" class="task-filter-bar">
    <el-form inline @submit.prevent>
      <el-form-item label="Task ID">
        <el-input v-model="taskId" clearable placeholder="Task ID" />
      </el-form-item>
      <el-form-item label="Status">
        <el-select v-model="status" clearable placeholder="Status">
          <el-option v-for="s in statuses" :key="s" :label="s" :value="s" />
        </el-select>
      </el-form-item>
      <el-form-item label="Project">
        <el-select v-model="projectId" clearable placeholder="Project">
          <el-option v-for="p in projects" :key="p.projectId" :label="p.name" :value="p.projectId" />
        </el-select>
      </el-form-item>
      <el-form-item label="Mode">
        <el-select v-model="mode" clearable placeholder="Execution Mode">
          <el-option label="READ_ONLY" value="READ_ONLY" />
          <el-option label="READ_WRITE" value="READ_WRITE" />
        </el-select>
      </el-form-item>
    </el-form>
  </el-card>
</template>

<style scoped>
.task-filter-bar :deep(.el-form-item) {
  margin-bottom: 0;
  margin-right: 16px;
}
</style>
