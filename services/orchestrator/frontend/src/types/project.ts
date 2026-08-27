export type ProjectStatus = 'ACTIVE' | 'DISABLED' | 'ARCHIVED'
export type DeliveryMode = 'LOCAL_ONLY' | 'REMOTE_REQUIRED'

export interface Project {
  projectId: string
  name: string
  path: string
  description: string | null
  repositoryUrl: string | null
  defaultBranch: string | null
  deliveryMode: DeliveryMode
  status: ProjectStatus
  createdAt: string
  updatedAt: string
}

export interface CreateProjectRequest {
  name: string
  path: string
  description?: string
  repositoryUrl?: string
  defaultBranch?: string
  deliveryMode?: DeliveryMode
}

export interface UpdateProjectRequest {
  deliveryMode: DeliveryMode
}
