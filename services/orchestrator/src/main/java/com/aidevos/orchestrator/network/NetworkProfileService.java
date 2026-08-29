package com.aidevos.orchestrator.network;

import java.time.Instant;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

@Service
public class NetworkProfileService {
    private final NetworkProfileRepository repository;
    public NetworkProfileService(NetworkProfileRepository repository){this.repository=repository;}
    public List<NetworkProfile> list(){return repository.getAll().stream().peek(this::redactHistorical).toList();}
    public NetworkProfile get(String id){NetworkProfile p=repository.get(id); if(p!=null)redactHistorical(p); return p;}
    public synchronized NetworkProfile save(NetworkProfile input){
        if(input==null)throw new IllegalArgumentException("profile is required");
        if(blank(input.getProfileId()))throw new IllegalArgumentException("profileId is required");
        if(blank(input.getDisplayName()))throw new IllegalArgumentException("displayName is required");
        if(input.getMode()==null)throw new IllegalArgumentException("mode is required");
        if(input.getMode()==ProxyMode.CUSTOM&&input.getHostStrategy()==null)throw new IllegalArgumentException("hostStrategy is required for CUSTOM mode");
        if(input.getHostStrategy()==null)input.setHostStrategy(ProxyHostStrategy.MANUAL);
        if(input.getConnectTimeoutSeconds()<1)throw new IllegalArgumentException("connectTimeoutSeconds must be positive");
        if(input.getRequestTimeoutSeconds()<1)throw new IllegalArgumentException("requestTimeoutSeconds must be positive");
        validateProxy(input);
        NetworkProfile old=repository.get(input.getProfileId());
        input.setVersion(old==null?1:old.getVersion()+1); input.setCreatedAt(old==null?Instant.now():old.getCreatedAt()); input.setUpdatedAt(Instant.now());
        repository.save(input); return input;
    }
    public NetworkProfile setEnabled(String id, boolean enabled){NetworkProfile p=require(id);p.setEnabled(enabled);return save(p);}
    public void validateDraft(NetworkProfile profile){ if(profile==null||profile.getMode()==null) throw new IllegalArgumentException("mode is required"); validateProxy(profile); }
    public void delete(String id){if(repository.get(id)==null)throw new IllegalArgumentException("Network profile not found: "+id);repository.delete(id);}
    private NetworkProfile require(String id){NetworkProfile p=repository.get(id);if(p==null)throw new IllegalArgumentException("Network profile not found: "+id);return p;}
    private void validateProxy(NetworkProfile p){
        if(p.getMode()!=ProxyMode.CUSTOM)return;
        if(!p.isEnabled())return;
        boolean endpoint=false;
        if(!blank(p.getProtocol())||!blank(p.getHost())||p.getPort()!=null){
            if(blank(p.getProtocol())||blank(p.getHost())||p.getPort()==null||p.getPort()<1||p.getPort()>65535) throw new IllegalArgumentException("INVALID_PROXY_ENDPOINT");
            try { URI uri=new URI(p.getProtocol(),null,p.getHost(),p.getPort(),null,null,null); if(uri.getScheme()==null||uri.getHost()==null)throw new IllegalArgumentException("INVALID_PROXY_ENDPOINT"); }
            catch(java.net.URISyntaxException e){throw new IllegalArgumentException("INVALID_PROXY_ENDPOINT");}
            endpoint=true;
        }
        for(String raw:proxyEndpoints(p).toList()){
            URI uri;try{uri=URI.create(raw);}catch(Exception e){throw new IllegalArgumentException("INVALID_PROXY_URL");}
            if(uri.getUserInfo()!=null||uri.getHost()==null||uri.getPort()<1||uri.getPort()>65535||uri.getScheme()==null)throw new IllegalArgumentException("AUTHENTICATED_PROXY_UNSUPPORTED_OR_INVALID");
            endpoint=true;
        }
        if(!endpoint) throw new IllegalArgumentException("CUSTOM_PROXY_ENDPOINT_REQUIRED");
    }
    private boolean blank(String s){return s==null||s.isBlank();}
    private Stream<String> proxyEndpoints(NetworkProfile p){return Stream.of(p.getHttpProxy(),p.getHttpsProxy(),p.getSocks5Proxy()).filter(Objects::nonNull).filter(raw->!raw.isBlank());}
    private void redactHistorical(NetworkProfile p){boolean sensitive=proxyEndpoints(p).anyMatch(raw->raw.contains("@")); if(sensitive){p.setHttpProxy(strip(p.getHttpProxy()));p.setHttpsProxy(strip(p.getHttpsProxy()));p.setSocks5Proxy(strip(p.getSocks5Proxy()));p.setEnabled(false);p.setDisplayName((p.getDisplayName()==null?"Profile":p.getDisplayName())+" (reconfigure required)");}}
    private String strip(String raw){if(raw==null)return null;try{java.net.URI u=java.net.URI.create(raw);return new java.net.URI(u.getScheme(),null,u.getHost(),u.getPort(),u.getPath(),u.getQuery(),u.getFragment()).toString();}catch(Exception e){return null;}}
}
