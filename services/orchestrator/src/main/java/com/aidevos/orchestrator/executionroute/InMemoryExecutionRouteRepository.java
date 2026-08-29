package com.aidevos.orchestrator.executionroute;
import java.util.*; import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty; import org.springframework.stereotype.Repository;
@Repository @ConditionalOnProperty(prefix="aidevos.persistence",name="type",havingValue="in-memory",matchIfMissing=true)
public class InMemoryExecutionRouteRepository implements ExecutionRouteRepository {
 private final Map<String,ExecutionRoute> values=new LinkedHashMap<>();
 public synchronized List<ExecutionRoute> getAll(){return values.values().stream().map(this::copy).toList();}
 public synchronized ExecutionRoute get(String id){return copy(values.get(id));}
 public synchronized void save(ExecutionRoute r){if(values.containsKey(r.getRouteId()))throw new IllegalStateException("EXECUTION_ROUTE_ALREADY_EXISTS");values.put(r.getRouteId(),copy(r));}
 public synchronized boolean updateIfVersionMatches(ExecutionRoute r,long expected){ExecutionRoute old=values.get(r.getRouteId());if(old==null||old.getVersion()!=expected||r.getVersion()!=expected+1)return false;values.put(r.getRouteId(),copy(r));return true;}
 public synchronized void delete(String id){values.remove(id);}
 private ExecutionRoute copy(ExecutionRoute s){if(s==null)return null;ExecutionRoute r=new ExecutionRoute();r.setRouteId(s.getRouteId());r.setDisplayName(s.getDisplayName());r.setAgentId(s.getAgentId());r.setModelId(s.getModelId());r.setNetworkProfileId(s.getNetworkProfileId());r.setCapabilities(s.getCapabilities());r.setOutputContract(s.getOutputContract());r.setSandbox(s.getSandbox());r.setEnabled(s.isEnabled());r.setPriority(s.getPriority());r.setVersion(s.getVersion());r.setCreatedAt(s.getCreatedAt());r.setUpdatedAt(s.getUpdatedAt());return r;}
}
