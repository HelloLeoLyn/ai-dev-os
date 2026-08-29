package com.aidevos.orchestrator.bootstrap;

import com.aidevos.orchestrator.executionroute.ExecutionRoute;
import com.aidevos.orchestrator.executionroute.ExecutionRouteMigrationDiagnostic;
import com.aidevos.orchestrator.executionroute.ExecutionRouteMigrationDiagnosticRepository;
import com.aidevos.orchestrator.executionroute.ExecutionRouteService;
import com.aidevos.orchestrator.manager.AgentManager;
import com.aidevos.orchestrator.model.AgentDefinition;
import com.aidevos.orchestrator.modelregistry.ModelDefinition;
import com.aidevos.orchestrator.modelregistry.ModelRegistryService;
import com.aidevos.orchestrator.network.NetworkProfileService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Insert-only compatibility routes for the existing agent/model registry. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 40)
public class ExecutionRouteInitializer implements ApplicationRunner {
    private final AgentManager agents;
    private final ModelRegistryService models;
    private final NetworkProfileService profiles;
    private final ExecutionRouteService routes;
    private final ExecutionRouteMigrationDiagnosticRepository diagnostics;

    public ExecutionRouteInitializer(AgentManager agents, ModelRegistryService models,
            NetworkProfileService profiles, ExecutionRouteService routes,
            ExecutionRouteMigrationDiagnosticRepository diagnostics) {
        this.agents=agents; this.models=models; this.profiles=profiles; this.routes=routes; this.diagnostics=diagnostics;
    }

    @Override public void run(ApplicationArguments args) {
        java.util.List<String> candidates=models.listModels().stream().filter(ModelDefinition::isEnabled).map(ModelDefinition::getModelId).toList();
        for (AgentDefinition agent : agents.getAllAgents()) {
            if (agent == null || !agent.isEnabled() || agent.getName() == null) continue;
            if (!agent.isRequiresExecutionRoute()) { diagnostics.delete(agent.getName()); continue; }
            boolean configured=routes.list().stream().anyMatch(r -> r.isEnabled() && agent.getName().equals(r.getAgentId()) && !looksLikeOldSeed(r));
            if(configured)diagnostics.delete(agent.getName()); else diagnostics.save(new ExecutionRouteMigrationDiagnostic(agent.getName(),candidates));
        }
    }
    private boolean looksLikeOldSeed(ExecutionRoute route){return route!=null&&route.getAgentId()!=null&&route.getModelId()!=null&&(("compat-"+stable(route.getAgentId())+"-"+stable(route.getModelId())+"-default").equals(route.getRouteId())||("Compatibility / "+route.getAgentId()+" / "+route.getModelId()).equals(route.getDisplayName()));}
    private String stable(String value) { return value.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9_.-]+", "-"); }
}
