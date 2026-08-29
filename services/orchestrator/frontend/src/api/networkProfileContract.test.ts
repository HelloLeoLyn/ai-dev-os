import { describe, expect, it } from 'vitest'
import { toNetworkProfileRequest, type NetworkProfile } from './network'

describe('Network Profile request contract', () => {
  it('sends only Controller DTO field names', () => {
    const profile: NetworkProfile = {profileId:'direct-local',displayName:'Direct',mode:'DIRECT',hostStrategy:'MANUAL',protocol:'',host:'',port:null,httpProxy:'',httpsProxy:'',socks5Proxy:'',noProxy:'localhost,127.0.0.1,::1',connectTimeoutSeconds:10,requestTimeoutSeconds:60,enabled:true,version:1}
    const request = toNetworkProfileRequest(profile)
    expect(Object.keys(request).sort()).toEqual(['connectTimeoutSeconds','displayName','enabled','host','hostStrategy','httpProxy','httpsProxy','mode','noProxy','port','profileId','protocol','requestTimeoutSeconds','socks5Proxy','version'].sort())
    expect(request).not.toHaveProperty('id')
    expect(request).not.toHaveProperty('name')
    expect(request.httpProxy).toBeNull()
  })
})
