package com.aidevos.orchestrator.executionroute;
public interface ExecutionRouteProbeResultRepository { ExecutionRouteProbeResult get(String routeId); void save(ExecutionRouteProbeResult result); void delete(String routeId); }
