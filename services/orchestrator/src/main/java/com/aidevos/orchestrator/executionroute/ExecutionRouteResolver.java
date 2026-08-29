package com.aidevos.orchestrator.executionroute;

import com.aidevos.orchestrator.manager.AgentManager;
import com.aidevos.orchestrator.model.AgentDefinition;
import com.aidevos.orchestrator.model.TaskDefinition;
import com.aidevos.orchestrator.modelregistry.ModelDefinition;
import com.aidevos.orchestrator.modelregistry.ModelRegistryService;
import com.aidevos.orchestrator.modelregistry.ProviderDefinition;
import com.aidevos.orchestrator.network.NetworkProfile;
import com.aidevos.orchestrator.network.NetworkProfileService;
import com.aidevos.orchestrator.network.ProxyMode;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Collections;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;

/** Resolves exactly one route and freezes all execution inputs at attempt start. */
@Component
public class ExecutionRouteResolver {
    private final ExecutionRouteService routes;
    private final NetworkProfileService profiles;
    private final AgentManager agents;
    private final ModelRegistryService models;
    public ExecutionRouteResolver(ExecutionRouteService r, NetworkProfileService p) { this(r,p,null,null); }
    @Autowired public ExecutionRouteResolver(ExecutionRouteService r, NetworkProfileService p, AgentManager a, ModelRegistryService m) { routes=r; profiles=p; agents=a; models=m; }
    public Map<String,Object> resolve(TaskDefinition task) {
        Object explicit=task.getParameters()==null?null:task.getParameters().get("executionRouteId");
        ExecutionRoute selected=explicit==null?null:routes.get(String.valueOf(explicit));
        if(explicit!=null && (selected==null||!selected.isEnabled())) throw new IllegalStateException("EXECUTION_ROUTE_NOT_FOUND_OR_DISABLED");
        AgentDefinition requested=agents==null?null:agents.getAgent(selected==null?task.getAgentName():selected.getAgentId());
        if(requested!=null&&!requested.isRequiresExecutionRoute())throw new IllegalStateException("EXECUTION_ROUTE_NOT_APPLICABLE");
        if(selected==null&&task.getAgentName()!=null){List<ExecutionRoute> matches=routes.list().stream().filter(r->r.isEnabled()&&task.getAgentName().equals(r.getAgentId())).toList();if(matches.size()!=1)throw new IllegalStateException("ROUTE_CONFIGURATION_REQUIRED");selected=matches.get(0);}
        if(selected==null)throw new IllegalStateException("ROUTE_CONFIGURATION_REQUIRED");
        com.aidevos.orchestrator.probe.ProbeResult check=routes.probe(selected.getRouteId()); if(!"CONFIG_VALID".equals(check.status()))throw new IllegalStateException(check.errorCode()==null?"EXECUTION_ROUTE_COMPONENT_INVALID":check.errorCode());
        NetworkProfile p=profiles.get(selected.getNetworkProfileId()); if(p==null)throw new IllegalStateException("NETWORK_PROFILE_NOT_FOUND");
        Map<String,Object> s=new LinkedHashMap<>(); put(s,"routeId",selected.getRouteId());put(s,"routeVersion",selected.getVersion());put(s,"agentId",selected.getAgentId());put(s,"modelId",selected.getModelId());put(s,"capabilities",selected.getCapabilities());put(s,"outputContract",selected.getOutputContract());
        if(agents!=null){AgentDefinition a=agents.getAgent(selected.getAgentId());if(a==null)throw new IllegalStateException("AGENT_NOT_FOUND");if(!a.isRequiresExecutionRoute())throw new IllegalStateException("EXECUTION_ROUTE_NOT_APPLICABLE");put(s,"agentVersion",a.getVersion());put(s,"adapter",a.getExecutor());put(s,"agentCapabilities",a.getCapabilities());put(s,"agentConfig",a.getExecutorConfig());}
        if(models!=null){ModelDefinition m=models.getModel(selected.getModelId());if(m==null)throw new IllegalStateException("MODEL_NOT_FOUND");ProviderDefinition provider=models.getProvider(m.getProviderId());put(s,"providerId",m.getProviderId());put(s,"providerVersion",provider==null?null:provider.getVersion());put(s,"modelVersion",m.getVersion());put(s,"baseUrl",provider==null?null:provider.getBaseUrl());put(s,"credentialRef",provider==null?null:provider.getCredentialRef());put(s,"temperature",m.getTemperature());put(s,"maxTokens",m.getMaxTokens());put(s,"modelTimeout",m.getRequestTimeoutSeconds());put(s,"maxRetries",m.getMaxRetries());put(s,"executorType",m.getExecutorType());}
        put(s,"networkProfileId",p.getProfileId());put(s,"networkProfileVersion",p.getVersion());put(s,"networkMode",p.getMode().name());put(s,"protocol",p.getProtocol()==null?defaultProtocol(p):p.getProtocol());put(s,"host",p.getHost()==null?defaultHost(p):p.getHost());put(s,"port",p.getPort()==null?defaultPort(p):p.getPort());put(s,"httpProxy",p.getHttpProxy());put(s,"httpsProxy",p.getHttpsProxy());put(s,"socks5Proxy",p.getSocks5Proxy());put(s,"noProxy",p.getNoProxy()==null?"localhost,127.0.0.1,::1":p.getNoProxy());put(s,"connectTimeout",p.getConnectTimeoutSeconds());put(s,"requestTimeout",p.getRequestTimeoutSeconds());return Collections.unmodifiableMap(new LinkedHashMap<>(s));
    }
    private void put(Map<String,Object> target,String key,Object value){if(value!=null)target.put(key,value);}
    private String defaultProtocol(NetworkProfile p){if(p.getMode()!=ProxyMode.CUSTOM)return p.getMode().name().toLowerCase();String raw=first(p);try{return raw==null?null:URI.create(raw).getScheme();}catch(Exception e){return null;}}
    private String defaultHost(NetworkProfile p){if(p.getMode()!=ProxyMode.CUSTOM)return "";String raw=first(p);try{return raw==null?null:URI.create(raw).getHost();}catch(Exception e){return null;}}
    private int defaultPort(NetworkProfile p){if(p.getMode()!=ProxyMode.CUSTOM)return 0;String raw=first(p);try{return raw==null?0:URI.create(raw).getPort();}catch(Exception e){return 0;}}
    private String first(NetworkProfile p){return p.getHttpProxy()!=null?p.getHttpProxy():p.getHttpsProxy()!=null?p.getHttpsProxy():p.getSocks5Proxy();}
}
