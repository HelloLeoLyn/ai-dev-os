package com.aidevos.orchestrator.executionroute;
import java.util.List;
public interface ExecutionRouteRepository { List<ExecutionRoute> getAll(); ExecutionRoute get(String id); void save(ExecutionRoute route); boolean updateIfVersionMatches(ExecutionRoute route,long expectedVersion); void delete(String id); }
