package com.aidevos.orchestrator.executor;

import com.aidevos.orchestrator.manager.AgentManager;
import com.aidevos.orchestrator.model.AgentDefinition;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class ExecutorManager {

	private final AgentManager agentManager;
	private final ExecutorRegistry executorRegistry;

	public ExecutorManager(AgentManager agentManager, ExecutorRegistry executorRegistry) {
		this.agentManager = agentManager;
		this.executorRegistry = executorRegistry;
	}

	public AgentExecutor getExecutor(String agentName) {
		AgentDefinition agentDefinition = agentManager.getAgent(agentName);
		if (agentDefinition == null) {
			return null;
		}
		return executorRegistry.get(agentDefinition.getExecutor());
	}

	/**
	 * STRUCTURED-PROPOSAL-NO-TOOLS-EXECUTOR-V1：按执行契约路由 AI_STEP。
	 * outputSchema=code-change-proposal 的步骤路由到无工具 StructuredGenerationExecutor
	 * （不经过 Codex CLI / 工具语境）；其余步骤保持原 executor（Codex）。
	 * 路由依据是明确的执行契约（outputSchema 参数），不依赖 prompt 文本关键词。
	 * 无工具执行器不可用时直接明确失败，绝不回退 Codex CLI。
	 */
	public AgentExecutor getExecutorForStep(String agentName, Map<String, Object> parameters) {
		AgentExecutor executor = getExecutor(agentName);
		if (executor == null) {
			return null;
		}
		if (parameters != null
				&& "code-change-proposal".equals(String.valueOf(parameters.get("outputSchema")))) {
			AgentExecutor structured = executorRegistry.get("structured-generation");
			if (structured == null) {
				throw new IllegalStateException(
					"Structured generation executor is not registered; "
						+ "code-change-proposal AI_STEP must fail closed instead of "
						+ "falling back to Codex CLI");
			}
			return structured;
		}
		return executor;
	}
}
