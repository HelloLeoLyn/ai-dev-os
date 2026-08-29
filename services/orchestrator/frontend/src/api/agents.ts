import { apiClient } from './client'
import type {
  AgentDefinition,
  AgentDetailDTO,
  AgentHistoryDTO,
  AgentStatusDTO,
} from '../types/agent'

export function getAgents(): Promise<AgentDefinition[]> {
  return apiClient.get<AgentDefinition[]>('/api/agents')
}
export const agentsApi = {
  list: getAgents,
  create: (v: AgentDefinition) => apiClient.post<AgentDefinition>('/api/agents', v),
  update: (id: string, v: AgentDefinition) => apiClient.put<AgentDefinition>(`/api/agents/${encodeURIComponent(id)}`, v),
  enabled: (id: string, enabled: boolean) => apiClient.post<AgentDefinition>(`/api/agents/${encodeURIComponent(id)}/enabled`, { enabled }),
  probe: (id: string) => apiClient.post<import('../types/executionRoute').RouteProbe>(`/api/agents/${encodeURIComponent(id)}/probe`),
}

export function getAgentRegistry(): Promise<AgentStatusDTO[]> {
  return apiClient.get<AgentStatusDTO[]>('/api/dashboard/agents')
}

export function getAgentDetail(agentId: string): Promise<AgentDetailDTO> {
  return apiClient.get<AgentDetailDTO>(`/api/agents/${encodeURIComponent(agentId)}`)
}

export function getAgentHistory(agentId: string): Promise<AgentHistoryDTO> {
  return apiClient.get<AgentHistoryDTO>(
    `/api/agents/${encodeURIComponent(agentId)}/history`,
  )
}
