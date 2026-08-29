package com.aidevos.orchestrator.executionroute;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public class ExecutionRoute {
    private String routeId; private String displayName; private String agentId; private String modelId; private String networkProfileId;
    private List<String> capabilities=new ArrayList<>(); private String outputContract; private String sandbox; private boolean enabled=true; private int priority; private long version=1; private Instant createdAt=Instant.now(); private Instant updatedAt=Instant.now(); private com.aidevos.orchestrator.probe.ProbeResult lastProbe;
    public String getRouteId(){return routeId;} public void setRouteId(String v){routeId=v;} public String getDisplayName(){return displayName;} public void setDisplayName(String v){displayName=v;}
    public String getAgentId(){return agentId;} public void setAgentId(String v){agentId=v;} public String getModelId(){return modelId;} public void setModelId(String v){modelId=v;} public String getNetworkProfileId(){return networkProfileId;} public void setNetworkProfileId(String v){networkProfileId=v;}
    public List<String> getCapabilities(){return capabilities;} public void setCapabilities(List<String> v){capabilities=v==null?new ArrayList<>():new ArrayList<>(v);} public String getOutputContract(){return outputContract;} public void setOutputContract(String v){outputContract=v;} public String getSandbox(){return sandbox;} public void setSandbox(String v){sandbox=v;}
    public boolean isEnabled(){return enabled;} public void setEnabled(boolean v){enabled=v;} public int getPriority(){return priority;} public void setPriority(int v){priority=v;} public long getVersion(){return version;} public void setVersion(long v){version=v;} public Instant getCreatedAt(){return createdAt;} public void setCreatedAt(Instant v){createdAt=v;} public Instant getUpdatedAt(){return updatedAt;} public void setUpdatedAt(Instant v){updatedAt=v;}
    public com.aidevos.orchestrator.probe.ProbeResult getLastProbe(){return lastProbe;} public void setLastProbe(com.aidevos.orchestrator.probe.ProbeResult v){lastProbe=v;}
}
