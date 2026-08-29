package com.aidevos.orchestrator.controller;

import com.aidevos.orchestrator.network.NetworkProfile;
import com.aidevos.orchestrator.network.NetworkProfileService;
import com.aidevos.orchestrator.network.ProxyHostStrategy;
import com.aidevos.orchestrator.network.ProxyMode;
import com.aidevos.orchestrator.executionroute.ExecutionRouteService;
import com.aidevos.orchestrator.probe.ProbeResult;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/network-profiles")
public class NetworkProfileController {
    private final NetworkProfileService service;
    private final ExecutionRouteService routes;
    @org.springframework.beans.factory.annotation.Autowired
    public NetworkProfileController(NetworkProfileService service, ExecutionRouteService routes){this.service=service;this.routes=routes;}
    public NetworkProfileController(NetworkProfileService service){this(service,null);}
    @GetMapping public List<NetworkProfile> list(){return service.list();}
    @GetMapping("/{id}") public ResponseEntity<NetworkProfile> get(@PathVariable String id){NetworkProfile p=service.get(id);return p==null?ResponseEntity.notFound().build():ResponseEntity.ok(p);}
    @PostMapping public ResponseEntity<NetworkProfile> create(@RequestBody NetworkProfileRequest request){return ResponseEntity.status(HttpStatus.CREATED).body(service.save(request.toDomain(null)));}
    @PutMapping("/{id}") public NetworkProfile update(@PathVariable String id,@RequestBody NetworkProfileRequest request){return service.save(request.toDomain(id));}
    @PostMapping("/{id}/enabled") public NetworkProfile enabled(@PathVariable String id,@RequestBody EnableRequest r){if(!r.enabled()&&routes!=null&&!routes.enabledRouteIdsForProfile(id).isEmpty())throw new org.springframework.web.server.ResponseStatusException(HttpStatus.CONFLICT,"Profile is referenced by enabled Route: "+routes.enabledRouteIdsForProfile(id)); return service.setEnabled(id,r.enabled());}
    @PostMapping("/probe") public ProbeResult probe(@RequestBody NetworkProfileRequest request){NetworkProfile p=request.toDomain(null);long started=System.nanoTime();try{service.validateDraft(p);java.util.List<ProbeResult.Layer> layers=new java.util.ArrayList<>();layers.add(new ProbeResult.Layer("profile-config","CONFIG_VALID","Profile fields are valid"));if(p.getMode()==com.aidevos.orchestrator.network.ProxyMode.CUSTOM){try{java.net.InetAddress.getByName(p.getHost());layers.add(new ProbeResult.Layer("dns","REACHABLE","Host resolved"));try(java.net.Socket socket=new java.net.Socket()){socket.connect(new java.net.InetSocketAddress(p.getHost(),p.getPort()),Math.max(1,p.getConnectTimeoutSeconds())*1000);layers.add(new ProbeResult.Layer("proxy-endpoint","REACHABLE","Proxy endpoint is reachable"));return new ProbeResult("REACHABLE",java.time.Instant.now(),(System.nanoTime()-started)/1_000_000,layers,null,"Proxy endpoint is reachable");}}catch(Exception e){layers.add(new ProbeResult.Layer("proxy-endpoint","UNREACHABLE","Proxy endpoint is not reachable"));return new ProbeResult("UNREACHABLE",java.time.Instant.now(),(System.nanoTime()-started)/1_000_000,layers,"PROXY_ENDPOINT_UNREACHABLE","Proxy endpoint is not reachable");}}return new ProbeResult("CONFIG_VALID",java.time.Instant.now(),(System.nanoTime()-started)/1_000_000,layers,null,"配置有效，未验证连通性");}catch(IllegalArgumentException e){return new ProbeResult("UNSUPPORTED",java.time.Instant.now(),(System.nanoTime()-started)/1_000_000,java.util.List.of(new ProbeResult.Layer("profile-config","UNSUPPORTED",e.getMessage())),"PROFILE_INVALID",e.getMessage());}}
    @DeleteMapping("/{id}") public ResponseEntity<Void> delete(@PathVariable String id){if(routes!=null&&!routes.enabledRouteIdsForProfile(id).isEmpty())throw new ResponseStatusException(HttpStatus.CONFLICT,"Profile is referenced by enabled Route: "+routes.enabledRouteIdsForProfile(id));service.delete(id);return ResponseEntity.noContent().build();}
    public record EnableRequest(boolean enabled){}
    public record NetworkProfileRequest(String profileId,String displayName,ProxyMode mode,
            ProxyHostStrategy hostStrategy,String protocol,String host,Integer port,
            String httpProxy,String httpsProxy,String socks5Proxy,String noProxy,
            Integer connectTimeoutSeconds,Integer requestTimeoutSeconds,Boolean enabled,Long version){
        NetworkProfile toDomain(String pathId){NetworkProfile p=new NetworkProfile();p.setProfileId(pathId==null?profileId:pathId);p.setDisplayName(displayName);p.setMode(mode);p.setHostStrategy(hostStrategy);p.setProtocol(protocol);p.setHost(host);p.setPort(port);p.setHttpProxy(httpProxy);p.setHttpsProxy(httpsProxy);p.setSocks5Proxy(socks5Proxy);p.setNoProxy(noProxy);p.setConnectTimeoutSeconds(connectTimeoutSeconds==null?10:connectTimeoutSeconds);p.setRequestTimeoutSeconds(requestTimeoutSeconds==null?60:requestTimeoutSeconds);p.setEnabled(enabled==null||enabled);p.setVersion(version==null?1:version);return p;}
    }
}
