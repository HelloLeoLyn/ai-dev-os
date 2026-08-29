import { apiClient } from './client'

export type ProxyMode = 'DIRECT' | 'SYSTEM' | 'CUSTOM'
export type ProxyHostStrategy = 'MANUAL' | 'AUTO_WINDOWS_HOST'
export interface ProxySettings {
  mode: ProxyMode
  hostStrategy: ProxyHostStrategy
  httpProxy?: string
  httpsProxy?: string
  socks5Proxy?: string
  noProxy?: string
  version?: number
  updatedAt?: string
  resolvedWindowsHost?: string
  errorCode?: string
}
export interface NetworkProbe {
  target: string
  url: string
  route: 'DIRECT' | 'SYSTEM' | 'PROXY' | 'FAILED'
  success: boolean
  durationMs: number
  errorCode?: string
}
export const networkApi = {
  get: () => apiClient.get<ProxySettings>('/api/settings/network'),
  save: (settings: ProxySettings) => apiClient.put<ProxySettings>('/api/settings/network', settings),
  probe: () => apiClient.post<NetworkProbe[]>('/api/settings/network/probes'),
}
export const networkProfilesApi = {
  list: () => apiClient.get<NetworkProfile[]>('/api/network-profiles'),
  create: (v: NetworkProfile) => apiClient.post<NetworkProfile>('/api/network-profiles', toNetworkProfileRequest(v)),
  update: (id: string, v: NetworkProfile) => apiClient.put<NetworkProfile>(`/api/network-profiles/${encodeURIComponent(id)}`, toNetworkProfileRequest(v)),
  remove: (id: string) => apiClient.delete<void>(`/api/network-profiles/${encodeURIComponent(id)}`),
  enabled: (id: string, enabled: boolean) => apiClient.post<NetworkProfile>(`/api/network-profiles/${encodeURIComponent(id)}/enabled`, { enabled }),
  probe: (v: NetworkProfile) => apiClient.post<import('../types/executionRoute').RouteProbe>('/api/network-profiles/probe', toNetworkProfileRequest(v)),
}
export interface NetworkProfile { profileId:string; displayName:string; mode:ProxyMode; hostStrategy:ProxyHostStrategy; protocol?:string|null; host?:string|null; port?:number|null; httpProxy?:string|null; httpsProxy?:string|null; socks5Proxy?:string|null; noProxy?:string|null; connectTimeoutSeconds:number; requestTimeoutSeconds:number; enabled:boolean; version:number }
export type NetworkProfileRequest = Pick<NetworkProfile,'profileId'|'displayName'|'mode'|'hostStrategy'|'protocol'|'host'|'port'|'httpProxy'|'httpsProxy'|'socks5Proxy'|'noProxy'|'connectTimeoutSeconds'|'requestTimeoutSeconds'|'enabled'|'version'>
const nullable=(value:string|null|undefined)=>value?.trim()||null
export function toNetworkProfileRequest(v:NetworkProfile):NetworkProfileRequest{return {profileId:v.profileId.trim(),displayName:v.displayName.trim(),mode:v.mode,hostStrategy:v.hostStrategy,protocol:nullable(v.protocol),host:nullable(v.host),port:v.port??null,httpProxy:nullable(v.httpProxy),httpsProxy:nullable(v.httpsProxy),socks5Proxy:nullable(v.socks5Proxy),noProxy:nullable(v.noProxy),connectTimeoutSeconds:v.connectTimeoutSeconds,requestTimeoutSeconds:v.requestTimeoutSeconds,enabled:v.enabled,version:v.version}}
