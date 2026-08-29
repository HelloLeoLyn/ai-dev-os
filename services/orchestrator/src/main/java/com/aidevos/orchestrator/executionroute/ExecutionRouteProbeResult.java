package com.aidevos.orchestrator.executionroute;
import com.aidevos.orchestrator.probe.ProbeResult; import java.time.Instant; import java.util.List;
public record ExecutionRouteProbeResult(String routeId,long routeVersion,String status,Instant checkedAt,long durationMs,List<ProbeResult.Layer> layers,String errorCode,String sanitizedMessage){
 public ExecutionRouteProbeResult { layers=layers==null?List.of():layers.stream().filter(java.util.Objects::nonNull).toList(); }
 public ProbeResult asProbe(long currentVersion){return new ProbeResult(status,checkedAt,durationMs,layers,errorCode,sanitizedMessage,routeVersion,routeVersion!=currentVersion);}
 public static ExecutionRouteProbeResult from(String routeId,long routeVersion,ProbeResult value){return new ExecutionRouteProbeResult(routeId,routeVersion,value.status(),value.checkedAt(),value.durationMs(),value.layers(),value.errorCode(),value.sanitizedMessage());}
}
