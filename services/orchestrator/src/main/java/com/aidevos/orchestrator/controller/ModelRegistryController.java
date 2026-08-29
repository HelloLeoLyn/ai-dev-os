package com.aidevos.orchestrator.controller;

import java.util.List;

import com.aidevos.orchestrator.config.AgentConfigLoader;
import com.aidevos.orchestrator.model.AgentDefinition;
import com.aidevos.orchestrator.modelregistry.ModelDefinition;
import com.aidevos.orchestrator.modelregistry.ModelRegistryService;
import com.aidevos.orchestrator.modelregistry.ProviderDefinition;
import com.aidevos.orchestrator.executionroute.ExecutionRouteService;
import com.aidevos.orchestrator.network.NetworkProfileService;
import com.aidevos.orchestrator.probe.ProbeResult;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Runtime model/provider registry API. Create/update/enable/disable only; V1
 * has no physical delete. Responses never contain secret values: providers
 * only expose a credentialRef name that references a server-side environment
 * variable or secret.
 */
@RestController
@RequestMapping("/api/model-registry")
public class ModelRegistryController {

	private final ModelRegistryService registry;
	private final AgentConfigLoader agentConfigLoader;
	private final ExecutionRouteService routeService;
	private final NetworkProfileService networkProfiles;

	@org.springframework.beans.factory.annotation.Autowired
	public ModelRegistryController(ModelRegistryService registry,
			AgentConfigLoader agentConfigLoader, ExecutionRouteService routeService, NetworkProfileService networkProfiles) {
		this.registry = registry;
		this.agentConfigLoader = agentConfigLoader;
		this.routeService = routeService;
		this.networkProfiles = networkProfiles;
	}
	public ModelRegistryController(ModelRegistryService registry, AgentConfigLoader agentConfigLoader, ExecutionRouteService routeService) { this(registry,agentConfigLoader,routeService,null); }
	public ModelRegistryController(ModelRegistryService registry, AgentConfigLoader agentConfigLoader) { this(registry,agentConfigLoader,null,null); }

	@GetMapping("/default-model")
	public DefaultModelResponse defaultModel() {
		String modelId = null;
		for (AgentDefinition agent : agentConfigLoader.loadAgents()) {
			if ("coder".equals(agent.getName())) {
				Object model = agent.getExecutorConfig().get("model");
				if (model instanceof String text && !text.isBlank()) {
					modelId = text;
				}
				break;
			}
		}
		return new DefaultModelResponse(modelId);
	}

	@GetMapping("/providers/{id}/status")
	public ResponseEntity<ModelRegistryService.ProviderStatus> providerStatus(
			@PathVariable String id) {
		ModelRegistryService.ProviderStatus status = registry.providerStatus(id);
		return status == null ? ResponseEntity.notFound().build()
			: ResponseEntity.ok(status);
	}

	@GetMapping("/providers")
	public List<ProviderDefinition> listProviders() {
		return registry.listProviders();
	}

	@GetMapping("/providers/{id}")
	public ResponseEntity<ProviderDefinition> getProvider(@PathVariable String id) {
		ProviderDefinition provider = registry.getProvider(id);
		return provider == null ? ResponseEntity.notFound().build()
			: ResponseEntity.ok(provider);
	}

	@PostMapping("/providers")
	public ResponseEntity<?> createProvider(@RequestBody ProviderDefinition definition) {
		try {
			return ResponseEntity.status(HttpStatus.CREATED).body(registry.createProvider(definition));
		}
		catch (IllegalArgumentException exception) {
			return ResponseEntity.badRequest().body(exception.getMessage());
		}
		catch (IllegalStateException exception) {
			return ResponseEntity.status(HttpStatus.CONFLICT).body(exception.getMessage());
		}
	}

	@PutMapping("/providers/{id}")
	public ResponseEntity<?> updateProvider(@PathVariable String id,
			@RequestBody ProviderDefinition definition) {
		try {
			return ResponseEntity.ok(registry.updateProvider(id, definition));
		}
		catch (IllegalArgumentException exception) {
			return ResponseEntity.badRequest().body(exception.getMessage());
		}
	}

	@PostMapping("/providers/{id}/enabled")
	public ResponseEntity<?> setProviderEnabled(@PathVariable String id,
			@RequestBody EnableRequest request) {
		try {
			if(!request.enabled()&&routeService!=null&&registry.listModels().stream().filter(m->id.equals(m.getProviderId())).flatMap(m->routeService.enabledRouteIdsForModel(m.getModelId()).stream()).findAny().isPresent()) return ResponseEntity.status(HttpStatus.CONFLICT).body("Provider is referenced by an enabled Route");
			return ResponseEntity.ok(registry.setProviderEnabled(id, request.enabled()));
		}
		catch (IllegalArgumentException exception) {
			return ResponseEntity.badRequest().body(exception.getMessage());
		}
	}
	@PostMapping("/providers/{id}/probe")
	public ResponseEntity<?> probeProvider(@PathVariable String id, @RequestBody ProbeRequest request) {
		ProviderDefinition p=registry.getProvider(id); if(p==null)return ResponseEntity.notFound().build();
		if(request==null||request.networkProfileId()==null||networkProfiles==null||networkProfiles.get(request.networkProfileId())==null)return ResponseEntity.ok(new ProbeResult("UNSUPPORTED",java.time.Instant.now(),0,java.util.List.of(new ProbeResult.Layer("network-profile","UNSUPPORTED","Network Profile is required")),"NETWORK_PROFILE_REQUIRED","A Network Profile must be selected"));
		var status=registry.providerStatus(id); if(p.getBaseUrl()==null||p.getBaseUrl().isBlank())return ResponseEntity.ok(new ProbeResult("UNSUPPORTED",java.time.Instant.now(),0,java.util.List.of(new ProbeResult.Layer("provider","UNSUPPORTED","Provider has no safe probe endpoint")),"PROBE_UNSUPPORTED","Provider probe is unsupported"));
		return ResponseEntity.ok(ProbeResult.config(java.util.List.of(new ProbeResult.Layer("provider","CONFIG_VALID",status.credentialConfigured()?"Credential reference configured":"Credential reference missing"),new ProbeResult.Layer("network-profile","CONFIG_VALID",request.networkProfileId()))));
	}

	@GetMapping("/models")
	public List<ModelDefinition> listModels() {
		return registry.listModels();
	}

	@GetMapping("/models/{id}")
	public ResponseEntity<ModelDefinition> getModel(@PathVariable String id) {
		ModelDefinition model = registry.getModel(id);
		return model == null ? ResponseEntity.notFound().build()
			: ResponseEntity.ok(model);
	}

	@PostMapping("/models")
	public ResponseEntity<?> createModel(@RequestBody ModelDefinition definition) {
		try {
			return ResponseEntity.status(HttpStatus.CREATED).body(registry.createModel(definition));
		}
		catch (IllegalArgumentException exception) {
			return ResponseEntity.badRequest().body(exception.getMessage());
		}
		catch (IllegalStateException exception) {
			return ResponseEntity.status(HttpStatus.CONFLICT).body(exception.getMessage());
		}
	}

	@PutMapping("/models/{id}")
	public ResponseEntity<?> updateModel(@PathVariable String id,
			@RequestBody ModelDefinition definition) {
		try {
			return ResponseEntity.ok(registry.updateModel(id, definition));
		}
		catch (IllegalArgumentException exception) {
			return ResponseEntity.badRequest().body(exception.getMessage());
		}
	}

	@PostMapping("/models/{id}/enabled")
	public ResponseEntity<?> setModelEnabled(@PathVariable String id,
			@RequestBody EnableRequest request) {
		try {
			if(!request.enabled()&&routeService!=null&&!routeService.enabledRouteIdsForModel(id).isEmpty()) return ResponseEntity.status(HttpStatus.CONFLICT).body("Model is referenced by enabled Route: "+routeService.enabledRouteIdsForModel(id));
			return ResponseEntity.ok(registry.setModelEnabled(id, request.enabled()));
		}
		catch (IllegalArgumentException exception) {
			return ResponseEntity.badRequest().body(exception.getMessage());
		}
	}
	@PostMapping("/models/{id}/probe")
	public ResponseEntity<?> probeModel(@PathVariable String id, @RequestBody ProbeRequest request) {
		ModelDefinition m=registry.getModel(id); if(m==null)return ResponseEntity.notFound().build();
		ProviderDefinition p=registry.getProvider(m.getProviderId()); if(request==null||request.networkProfileId()==null||networkProfiles==null||networkProfiles.get(request.networkProfileId())==null)return ResponseEntity.ok(new ProbeResult("UNSUPPORTED",java.time.Instant.now(),0,java.util.List.of(new ProbeResult.Layer("network-profile","UNSUPPORTED","Network Profile is required")),"NETWORK_PROFILE_REQUIRED","A Network Profile must be selected")); return ResponseEntity.ok(ProbeResult.config(java.util.List.of(new ProbeResult.Layer("model","CONFIG_VALID",m.isEnabled()&&p!=null&&p.isEnabled()?"Model references are valid":"Model or Provider disabled"),new ProbeResult.Layer("network-profile","CONFIG_VALID",request.networkProfileId()))));
	}

	public record EnableRequest(boolean enabled) {
	}

	public record DefaultModelResponse(String modelId) {
	}
	public record ProbeRequest(String networkProfileId) {}
}
