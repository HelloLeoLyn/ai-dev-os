package com.aidevos.orchestrator.executor;

import com.aidevos.orchestrator.manager.AgentManager;
import com.aidevos.orchestrator.model.AgentDefinition;
import com.aidevos.orchestrator.execution.ExecutionContext;
import com.aidevos.orchestrator.execution.ExecutionResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ExecutorManagerTest {

	@Test
	void shouldReturnMockExecutorForRegisteredAgent() {
		AgentManager agentManager = new AgentManager();
		AgentDefinition agentDefinition = new AgentDefinition();
		agentDefinition.setName("planner");
		agentDefinition.setExecutor("mock");
		agentManager.register(agentDefinition);
		MockAgentExecutor mockAgentExecutor = new MockAgentExecutor();
		ExecutorManager executorManager = new ExecutorManager(agentManager,
			new ExecutorRegistry(List.of(mockAgentExecutor)));

		assertSame(mockAgentExecutor, executorManager.getExecutor("planner"));
	}

	@Test
	void shouldReturnNullWhenExecutorTypeIsUnknown() {
		AgentManager agentManager = new AgentManager();
		AgentDefinition agentDefinition = new AgentDefinition();
		agentDefinition.setName("planner");
		agentDefinition.setExecutor("unknown");
		agentManager.register(agentDefinition);
		ExecutorManager executorManager = new ExecutorManager(agentManager,
			new ExecutorRegistry(List.of(new MockAgentExecutor())));

		assertNull(executorManager.getExecutor("planner"));
	}

	@Test
	void shouldReturnNullWhenExecutorDoesNotExist() {
		ExecutorManager executorManager = new ExecutorManager(new AgentManager(),
			new ExecutorRegistry(List.of(new MockAgentExecutor())));

		assertNull(executorManager.getExecutor("unknown"));
	}

	// ==================== STRUCTURED-PROPOSAL-NO-TOOLS-EXECUTOR-V1：执行契约路由 ====================

	private static final class StubExecutor implements AgentExecutor {
		private final String type;

		StubExecutor(String type) {
			this.type = type;
		}

		@Override
		public String getType() {
			return type;
		}

		@Override
		public ExecutionResult execute(ExecutionContext context) {
			ExecutionResult result = new ExecutionResult();
			result.setSuccess(true);
			result.setMessage("stub");
			return result;
		}
	}

	private AgentManager agent(String name, String executorType) {
		AgentManager manager = new AgentManager();
		AgentDefinition definition = new AgentDefinition();
		definition.setName(name);
		definition.setExecutor(executorType);
		manager.register(definition);
		return manager;
	}

	@Test
	void proposalStepRoutesToStructuredGenerationExecutor() {
		StubExecutor codex = new StubExecutor("codex");
		StubExecutor structured = new StubExecutor("structured-generation");
		ExecutorManager executorManager = new ExecutorManager(agent("coder", "codex"),
			new ExecutorRegistry(List.of(codex, structured)));

		AgentExecutor routed = executorManager.getExecutorForStep("coder",
			Map.of("outputSchema", "code-change-proposal"));

		assertSame(structured, routed, "proposal AI_STEP 必须路由到无工具 StructuredGenerationExecutor");
	}

	@Test
	void nonProposalStepKeepsOriginalCodexExecutor() {
		StubExecutor codex = new StubExecutor("codex");
		StubExecutor structured = new StubExecutor("structured-generation");
		ExecutorManager executorManager = new ExecutorManager(agent("coder", "codex"),
			new ExecutorRegistry(List.of(codex, structured)));

		AgentExecutor routed = executorManager.getExecutorForStep("coder", Map.of());

		assertSame(codex, routed, "普通 Codex AI_STEP 必须保持原执行路径");
	}

	@Test
	void proposalStepWithoutStructuredExecutorFailsClosed() {
		StubExecutor codex = new StubExecutor("codex");
		ExecutorManager executorManager = new ExecutorManager(agent("coder", "codex"),
			new ExecutorRegistry(List.of(codex)));

		assertThrows(IllegalStateException.class,
			() -> executorManager.getExecutorForStep("coder",
				Map.of("outputSchema", "code-change-proposal")),
			"无工具执行器不可用必须明确失败，不得回退 Codex CLI");
	}
}
