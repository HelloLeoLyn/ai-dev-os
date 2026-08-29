package com.aidevos.orchestrator.executionroute;
import java.util.List;
public interface ExecutionRouteMigrationDiagnosticRepository { List<ExecutionRouteMigrationDiagnostic> getAll(); ExecutionRouteMigrationDiagnostic get(String agentId); void save(ExecutionRouteMigrationDiagnostic diagnostic); void delete(String agentId); }
