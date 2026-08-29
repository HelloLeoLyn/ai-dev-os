package com.aidevos.orchestrator.executionroute;

import java.util.ArrayList;
import java.util.List;

public class ExecutionRouteMigrationDiagnostic {
    public static final String STATUS = "ROUTE_CONFIGURATION_REQUIRED";
    public static final String MESSAGE = "请在 Execution Routes 页面明确选择 Agent、Model 和 Network Profile";
    private String agentId;
    private String status = STATUS;
    private List<String> candidateModelIds = new ArrayList<>();
    private String sanitizedMessage = MESSAGE;
    public ExecutionRouteMigrationDiagnostic() {}
    public ExecutionRouteMigrationDiagnostic(String agentId, List<String> candidateModelIds) { this.agentId=agentId; setCandidateModelIds(candidateModelIds); }
    public String getAgentId(){return agentId;} public void setAgentId(String v){agentId=v;}
    public String getStatus(){return status;} public void setStatus(String v){status=v;}
    public List<String> getCandidateModelIds(){return candidateModelIds;} public void setCandidateModelIds(List<String> v){candidateModelIds=v==null?new ArrayList<>():new ArrayList<>(v.stream().filter(java.util.Objects::nonNull).toList());}
    public String getSanitizedMessage(){return sanitizedMessage;} public void setSanitizedMessage(String v){sanitizedMessage=v;}
}
