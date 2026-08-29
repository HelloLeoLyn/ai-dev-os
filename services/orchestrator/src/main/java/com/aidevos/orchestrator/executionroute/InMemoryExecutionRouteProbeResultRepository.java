package com.aidevos.orchestrator.executionroute;
import java.util.*; import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty; import org.springframework.stereotype.Repository;
@Repository @ConditionalOnProperty(prefix="aidevos.persistence",name="type",havingValue="in-memory",matchIfMissing=true)
public class InMemoryExecutionRouteProbeResultRepository implements ExecutionRouteProbeResultRepository {private final Map<String,ExecutionRouteProbeResult> values=new LinkedHashMap<>();public synchronized ExecutionRouteProbeResult get(String id){return values.get(id);}public synchronized void save(ExecutionRouteProbeResult value){values.put(value.routeId(),value);}public synchronized void delete(String id){values.remove(id);}}
