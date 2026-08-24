package com.aidevos.orchestrator.execution.tool;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * A deterministic tool invocation: which tool, its arguments, the working
 * directory, an optional timeout, environment overrides and resolved input
 * artifacts (inputKey → content, e.g. a CodeChangeProposal JSON consumed by
 * the PATCH tool). Never routed through an LLM.
 */
public record ToolExecutionRequest(DeterministicTool tool, List<String> arguments,
		String workdir, Duration timeout, Map<String, String> environment,
		Map<String, String> inputs) {

	public ToolExecutionRequest {
		arguments = arguments == null ? List.of() : List.copyOf(arguments);
		environment = environment == null ? Map.of() : Map.copyOf(environment);
		inputs = inputs == null ? Map.of() : Map.copyOf(inputs);
	}

	public static ToolExecutionRequest of(DeterministicTool tool, List<String> arguments,
			String workdir) {
		return new ToolExecutionRequest(tool, arguments, workdir, null, Map.of(), Map.of());
	}

	public static ToolExecutionRequest of(DeterministicTool tool, List<String> arguments,
			String workdir, Duration timeout) {
		return new ToolExecutionRequest(tool, arguments, workdir, timeout, Map.of(), Map.of());
	}

	public static ToolExecutionRequest of(DeterministicTool tool, List<String> arguments,
			String workdir, Duration timeout, Map<String, String> environment,
			Map<String, String> inputs) {
		return new ToolExecutionRequest(tool, arguments, workdir, timeout, environment, inputs);
	}
}
