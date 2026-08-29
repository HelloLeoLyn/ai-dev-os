package com.aidevos.orchestrator.bootstrap;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import com.aidevos.orchestrator.execution.*;
import com.aidevos.orchestrator.executionroute.*;
import com.aidevos.orchestrator.manager.AgentManager;
import com.aidevos.orchestrator.model.AgentDefinition;
import com.aidevos.orchestrator.model.TaskDefinition;
import com.aidevos.orchestrator.modelregistry.*;
import com.aidevos.orchestrator.network.*;
import tools.jackson.databind.ObjectMapper;

class ExecutionRouteInitializerTest {
    private AgentManager agents;
    private ModelRegistryService models;
    private NetworkProfileService profiles;
    private InMemoryExecutionRouteRepository routeRepository;
    private InMemoryExecutionRouteMigrationDiagnosticRepository diagnostics;
    private InMemoryExecutionRouteProbeResultRepository probes;
    private ExecutionRouteService routes;
    private ExecutionRouteInitializer initializer;

    @BeforeEach void setUp(){
        agents=new AgentManager(); models=new ModelRegistryService(new InMemoryProviderDefinitionRepository(),new InMemoryModelDefinitionRepository());
        profiles=new NetworkProfileService(new InMemoryNetworkProfileRepository()); routeRepository=new InMemoryExecutionRouteRepository(); diagnostics=new InMemoryExecutionRouteMigrationDiagnosticRepository();probes=new InMemoryExecutionRouteProbeResultRepository();routes=new ExecutionRouteService(routeRepository,agents,models,profiles,diagnostics,probes);initializer=new ExecutionRouteInitializer(agents,models,profiles,routes,diagnostics);
        NetworkProfile profile=new NetworkProfile(); profile.setProfileId("default");profile.setDisplayName("Default");profile.setMode(ProxyMode.DIRECT);profile.setHostStrategy(ProxyHostStrategy.MANUAL);profile.setHttpProxy("");profile.setHttpsProxy("");profile.setSocks5Proxy("");profile.setEnabled(true);profiles.save(profile);
    }

    @Test void noExplicitRouteCreatesOneIdempotentDiagnosticWithoutSelectingModel(){
        agent("agent-a"); model("model-b",true); model("model-a",true);
        run(); run();
        assertTrue(routes.list().isEmpty()); assertEquals(1,diagnostics.getAll().size());
        assertEquals(List.of("model-b","model-a"),diagnostics.get("agent-a").getCandidateModelIds());
        assertEquals(ExecutionRouteMigrationDiagnostic.STATUS,diagnostics.get("agent-a").getStatus());
    }

    @Test void noEnabledModelStillCreatesConfigurationDiagnostic(){agent("agent-a");model("model-a",false);run();assertEquals(List.of(),diagnostics.get("agent-a").getCandidateModelIds());}

    @Test void nonApplicableMockAndToolAgentsNeedNoDiagnosticOrRoute(){nonRouteAgent("mock-agent","mock");nonRouteAgent("tool-agent","tool");model("model-a",true);run();assertTrue(diagnostics.getAll().isEmpty());for(String id:List.of("mock-agent","tool-agent"))assertEquals("EXECUTION_ROUTE_NOT_APPLICABLE",assertThrows(IllegalArgumentException.class,()->routes.save(route("route-"+id,id,"model-a"))).getMessage());}

    @Test void routeApplicableCodexAndOpenClawAgentsFailClosedWithoutRoute(){agent("codex-agent","codex");agent("openclaw-agent","openclaw");model("model-a",true);run();assertEquals(2,diagnostics.getAll().size());for(String id:List.of("codex-agent","openclaw-agent")){TaskDefinition task=new TaskDefinition();task.setAgentName(id);assertEquals("ROUTE_CONFIGURATION_REQUIRED",assertThrows(IllegalStateException.class,()->new ExecutionRouteResolver(routes,profiles,agents,models).resolve(task)).getMessage());}}

    @Test void explicitEnabledRouteIsPreservedAndClearsDiagnostic(){agent("agent-a");model("model-a",true);run();ExecutionRoute route=route("user-route","agent-a","model-a");routes.save(route);run();assertEquals("user-route",routeRepository.get("user-route").getRouteId());assertNull(diagnostics.get("agent-a"));}

    @Test void unprovenancedOldSeedIsNeverDeletedOrDisabled(){agent("agent-a");model("model-a",true);ExecutionRoute old=oldSeed();routeRepository.save(old);run();assertNotNull(routeRepository.get(old.getRouteId()));assertTrue(routeRepository.get(old.getRouteId()).isEnabled());assertNotNull(diagnostics.get("agent-a"));}

    @Test void missingOrAmbiguousRouteFailsClosed(){agent("agent-a");model("model-a",true);TaskDefinition task=new TaskDefinition();task.setAgentName("agent-a");ExecutionRouteResolver resolver=new ExecutionRouteResolver(routes,profiles,agents,models);assertEquals("ROUTE_CONFIGURATION_REQUIRED",assertThrows(IllegalStateException.class,()->resolver.resolve(task)).getMessage());routeRepository.save(route("one","agent-a","model-a"));routeRepository.save(route("two","agent-a","model-a"));assertEquals("ROUTE_CONFIGURATION_REQUIRED",assertThrows(IllegalStateException.class,()->resolver.resolve(task)).getMessage());}

    @Test void nullableDirectSnapshotIsImmutableAndJsonRoundTrips() throws Exception {agent("agent-a");model("model-a",true);routes.save(route("route-a","agent-a","model-a"));TaskDefinition task=new TaskDefinition();task.setAgentName("agent-a");Map<String,Object> snapshot=new ExecutionRouteResolver(routes,profiles,agents,models).resolve(task);assertFalse(snapshot.containsKey("outputContract"));assertFalse(snapshot.containsKey("temperature"));assertFalse(snapshot.containsKey("credentialRef"));assertThrows(UnsupportedOperationException.class,()->snapshot.put("x","y"));String json=new ObjectMapper().writeValueAsString(snapshot);Map<?,?> restored=new ObjectMapper().readValue(json,Map.class);assertEquals("DIRECT",restored.get("networkMode"));}

    @Test void casAllowsOnlyOneUpdateAndProbeCannotOverwriteConfiguration(){agent("agent-a");model("model-a",true);ExecutionRoute original=route("route-a","agent-a","model-a");routes.save(original);ExecutionRoute first=routeRepository.get("route-a"),second=routeRepository.get("route-a");first.setDisplayName("first");first.setVersion(2);second.setDisplayName("second");second.setVersion(2);assertTrue(routeRepository.updateIfVersionMatches(first,1));assertFalse(routeRepository.updateIfVersionMatches(second,1));routes.probe("route-a");ExecutionRoute edit=routes.get("route-a");edit.setDisplayName("after-probe");routes.save(edit);ExecutionRoute refreshed=routes.get("route-a");assertEquals(3,refreshed.getVersion());assertEquals("after-probe",refreshed.getDisplayName());assertTrue(refreshed.getLastProbe().stale());}

    private void run(){initializer.run(new DefaultApplicationArguments(new String[0]));}
    private void agent(String id){agent(id,"codex");}
    private void agent(String id,String executor){AgentDefinition a=new AgentDefinition();a.setName(id);a.setExecutor(executor);a.setCapabilities(List.of("coding"));a.setEnabled(true);a.setRequiresExecutionRoute(true);agents.register(a);}
    private void nonRouteAgent(String id,String executor){AgentDefinition a=new AgentDefinition();a.setName(id);a.setExecutor(executor);a.setCapabilities(List.of("tool"));a.setEnabled(true);agents.register(a);}
    private void model(String id,boolean enabled){ModelDefinition m=new ModelDefinition();m.setModelId(id);m.setDisplayName(id);m.setProviderId("provider");m.setExecutorType("codex");m.setEnabled(enabled);try{models.createModel(m);}catch(IllegalArgumentException e){ProviderDefinition p=new ProviderDefinition();p.setProviderId("provider");p.setDisplayName("Provider");p.setBaseUrl("https://example.invalid");p.setEnabled(true);models.createProvider(p);models.createModel(m);}}
    private ExecutionRoute route(String id,String agent,String model){ExecutionRoute r=new ExecutionRoute();r.setRouteId(id);r.setDisplayName(id);r.setAgentId(agent);r.setModelId(model);r.setNetworkProfileId("default");r.setEnabled(true);return r;}
    private ExecutionRoute oldSeed(){ExecutionRoute r=route("compat-agent-a-model-a-default","agent-a","model-a");r.setDisplayName("Compatibility / agent-a / model-a");return r;}
}
