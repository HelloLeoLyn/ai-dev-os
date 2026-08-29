package com.aidevos.orchestrator.probe;
import java.time.Instant;
import java.util.List;
public record ProbeResult(String status, Instant checkedAt, long durationMs, List<Layer> layers, String errorCode, String sanitizedMessage, long routeVersion, boolean stale) {
 public ProbeResult(String status, Instant checkedAt, long durationMs, List<Layer> layers, String errorCode, String sanitizedMessage){this(status,checkedAt,durationMs,layers,errorCode,sanitizedMessage,0,false);}
 public ProbeResult(String status, Instant checkedAt, long durationMs, List<Layer> layers, String errorCode, String sanitizedMessage,long routeVersion){this(status,checkedAt,durationMs,layers,errorCode,sanitizedMessage,routeVersion,false);}
 public ProbeResult withStale(boolean value){return new ProbeResult(status,checkedAt,durationMs,layers,errorCode,sanitizedMessage,routeVersion,value);}
 public record Layer(String name,String status,String message) {}
 public static ProbeResult config(List<Layer> layers){return new ProbeResult("CONFIG_VALID",Instant.now(),0,List.copyOf(layers),null,"配置有效，未验证连通性");}
 public static ProbeResult failure(String code,String message,List<Layer> layers,long duration){return new ProbeResult("UNREACHABLE",Instant.now(),duration,List.copyOf(layers),code,message);}
}
