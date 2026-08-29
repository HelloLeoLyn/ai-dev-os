package com.aidevos.orchestrator.controller;

import com.aidevos.orchestrator.agentcapability.AgentCapability;
import com.aidevos.orchestrator.agentcapability.AgentCapabilityResolver;
import com.aidevos.orchestrator.dashboard.AgentDetailDTO;
import com.aidevos.orchestrator.dashboard.AgentHistoryDTO;
import com.aidevos.orchestrator.dashboard.AgentRegistryService;
import com.aidevos.orchestrator.dashboard.AgentStatusDTO;
import com.aidevos.orchestrator.manager.AgentManager;
import com.aidevos.orchestrator.model.AgentDefinition;
import com.aidevos.orchestrator.common.exception.ResourceNotFoundException;
import com.aidevos.orchestrator.executionroute.ExecutionRouteService;
import com.aidevos.orchestrator.probe.ProbeResult;
import com.aidevos.orchestrator.openclaw.config.OpenClawProperties;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;

@RestController
public class AgentController {

	private final AgentManager agentManager;
	private final AgentRegistryService agentRegistryService;
	private final AgentCapabilityResolver capabilityResolver;
	private final ExecutionRouteService routeService;
	private final OpenClawProperties openClawProperties;

	@org.springframework.beans.factory.annotation.Autowired
	public AgentController(AgentManager agentManager, AgentRegistryService agentRegistryService,
			AgentCapabilityResolver capabilityResolver, ExecutionRouteService routeService, OpenClawProperties openClawProperties) {
		this.agentManager = agentManager;
		this.agentRegistryService = agentRegistryService;
		this.capabilityResolver = capabilityResolver;
		this.routeService = routeService;
		this.openClawProperties = openClawProperties;
	}
	public AgentController(AgentManager agentManager, AgentRegistryService agentRegistryService, AgentCapabilityResolver capabilityResolver, ExecutionRouteService routeService) { this(agentManager,agentRegistryService,capabilityResolver,routeService,null); }
	public AgentController(AgentManager agentManager, AgentRegistryService agentRegistryService, AgentCapabilityResolver capabilityResolver) { this(agentManager,agentRegistryService,capabilityResolver,null,null); }

	@GetMapping("/api/agents")
	public List<AgentDefinition> getAllAgents() {
		return agentManager.getAllAgents();
	}

	@PostMapping("/api/agents")
	public ResponseEntity<AgentDefinition> create(@RequestBody AgentDefinition agent) {
		if (agent == null || agent.getName() == null || agent.getName().isBlank()) return ResponseEntity.badRequest().build();
		if (agentManager.getAgent(agent.getName()) != null) return ResponseEntity.status(409).build();
		agentManager.register(agent); return ResponseEntity.status(201).body(agent);
	}
	@PutMapping("/api/agents/{id}")
	public ResponseEntity<AgentDefinition> update(@PathVariable String id, @RequestBody AgentDefinition agent) {
		if (agent == null || !id.equals(agent.getName())) return ResponseEntity.badRequest().build();
		if (agentManager.getAgent(id) == null) return ResponseEntity.notFound().build();
		agentManager.register(agent); return ResponseEntity.ok(agent);
	}
	@PostMapping("/api/agents/{id}/enabled")
	public ResponseEntity<AgentDefinition> enabled(@PathVariable String id, @RequestBody EnableRequest request) {
		AgentDefinition agent=agentManager.getAgent(id); if(agent==null)return ResponseEntity.notFound().build(); if(!request.enabled()&&routeService!=null&&!routeService.enabledRouteIdsForAgent(id).isEmpty()) return ResponseEntity.status(409).build(); agent.setEnabled(request.enabled()); agentManager.register(agent); return ResponseEntity.ok(agent);
	}
	@PostMapping("/api/agents/{id}/probe")
	public ResponseEntity<ProbeResult> probe(@PathVariable String id) {
		AgentDefinition agent=agentManager.getAgent(id); if(agent==null)return ResponseEntity.notFound().build();
		long started=System.nanoTime();
		var cfg=agent.getExecutorConfig()==null?java.util.Map.<String,Object>of():agent.getExecutorConfig();
		String adapter=string(cfg,"adapter",agent.getExecutor()); String command=string(cfg,"command",agent.getExecutor());
		boolean adapterPresent=adapter!=null&&!adapter.isBlank(), commandPresent=command!=null&&!command.isBlank();
		boolean commandReachable=commandPresent && (command.contains("/") ? new java.io.File(command).canExecute() : commandExists(command));
		if("openclaw".equalsIgnoreCase(agent.getExecutor()) && openClawProperties!=null){try{java.net.URI u=java.net.URI.create(openClawProperties.getGatewayUrl());try(java.net.Socket socket=new java.net.Socket()){socket.connect(new java.net.InetSocketAddress(u.getHost(),u.getPort()),2000);return ResponseEntity.ok(new ProbeResult("REACHABLE",java.time.Instant.now(),elapsed(started),java.util.List.of(new ProbeResult.Layer("gateway","REACHABLE",u.getHost()+":"+u.getPort())),null,"Gateway is reachable"));}}catch(Exception e){return ResponseEntity.ok(ProbeResult.failure("GATEWAY_UNREACHABLE","Gateway 不可达",java.util.List.of(new ProbeResult.Layer("gateway","UNREACHABLE","Gateway is not reachable")),elapsed(started)));}}
		if(!adapterPresent||!commandPresent)return ResponseEntity.ok(new ProbeResult("UNSUPPORTED",java.time.Instant.now(),elapsed(started),java.util.List.of(new ProbeResult.Layer("agent-config","UNSUPPORTED","Adapter/command 未声明")),"AGENT_CONFIG_UNSUPPORTED","Adapter/command is required for a safe probe"));
		if(!commandReachable)return ResponseEntity.ok(ProbeResult.failure("COMMAND_UNREACHABLE","命令不可达",java.util.List.of(new ProbeResult.Layer("command","UNREACHABLE","command not found")),elapsed(started)));
		try{Process process=new ProcessBuilder(command,"--version").redirectErrorStream(true).start();if(!process.waitFor(2,java.util.concurrent.TimeUnit.SECONDS)){process.destroyForcibly();return ResponseEntity.ok(ProbeResult.failure("VERSION_TIMEOUT","版本命令超时",java.util.List.of(new ProbeResult.Layer("version","UNREACHABLE","version command timed out")),elapsed(started)));}String version= new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).replaceAll("[\\r\\n]+"," ").trim();if(process.exitValue()!=0||version.isBlank())return ResponseEntity.ok(ProbeResult.failure("VERSION_UNREADABLE","无法读取版本",java.util.List.of(new ProbeResult.Layer("version","UNREACHABLE","version unavailable")),elapsed(started)));return ResponseEntity.ok(new ProbeResult("REACHABLE",java.time.Instant.now(),elapsed(started),java.util.List.of(new ProbeResult.Layer("command","REACHABLE",command),new ProbeResult.Layer("version","REACHABLE",version)),null,"Agent command is reachable"));}catch(Exception e){return ResponseEntity.ok(ProbeResult.failure("VERSION_UNREADABLE","无法读取版本",java.util.List.of(new ProbeResult.Layer("version","UNREACHABLE","version unavailable")),elapsed(started)));}
	}
	private long elapsed(long started){return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started);}
	private boolean commandExists(String command){String path=System.getenv("PATH"); if(path==null)return false; for(String dir:path.split(java.io.File.pathSeparator)){if(new java.io.File(dir,command).isFile()&&new java.io.File(dir,command).canExecute())return true;} return false;}
	private String string(java.util.Map<String,Object> m,String k,String fallback){Object v=m.get(k);return v==null?fallback:String.valueOf(v);}
	public record EnableRequest(boolean enabled) {}
	public record AgentProbe(String agentId,boolean adapterPresent,boolean commandPresent,boolean versionReadable,boolean commandReachable,String status) {}

	@GetMapping("/api/agents/capabilities")
	public List<AgentCapability> listCapabilities() {
		return capabilityResolver.listCapabilities();
	}

	@GetMapping("/api/agents/capabilities/{capability}")
	public List<AgentDefinition> getAgentsByCapability(@PathVariable String capability) {
		return capabilityResolver.resolveByCapability(capability);
	}

	@GetMapping("/api/dashboard/agents")
	public List<AgentStatusDTO> getAgentRegistry() {
		return agentRegistryService.listAgents();
	}

	@GetMapping("/api/agents/{id}")
	public ResponseEntity<AgentDetailDTO> getAgentDetail(@PathVariable String id) {
		return ResponseEntity.ok(agentRegistryService.getAgentDetail(id)
			.orElseThrow(() -> new ResourceNotFoundException("Agent", id)));
	}

	@GetMapping("/api/agents/{id}/history")
	public ResponseEntity<AgentHistoryDTO> getAgentHistory(@PathVariable String id) {
		return ResponseEntity.ok(agentRegistryService.getAgentHistory(id)
			.orElseThrow(() -> new ResourceNotFoundException("Agent", id)));
	}
}
