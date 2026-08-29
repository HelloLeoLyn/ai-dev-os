package com.aidevos.orchestrator.executor.codex;

import java.util.Map;

import com.aidevos.orchestrator.execution.ExecutionContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class CoderPromptBuilderTest {

	@Test
	void shouldIncludeOnlyStructuredInputsProvidedByScheduler() {
		ExecutionContext context = new ExecutionContext();
		context.setDescription("Fix login validation");
		context.setParameters(Map.of("inputs", Map.of("sourceContext",
			Map.of("type", "mcp-text", "content", "validation rule"))));

		String prompt = new CoderPromptBuilder().build(context);

		assertTrue(prompt.contains("sourceContext"));
		assertTrue(prompt.contains("validation rule"));
	}

	@Test
	void rendersOnlyTheScopedApprovedExecutionHandoff() {
		ExecutionContext context = new ExecutionContext();
		context.setDescription("Create the smoke test");
		ApprovedExecutionHandoff handoff = new ApprovedExecutionHandoff(
			"task-1", "plan-1", 1, "job-1", "/runtime/task-1", "approval-1",
			"CODING", "WORKSPACE_WRITE");

		String prompt = new CoderPromptBuilder().build(context, handoff);

		assertTrue(prompt.contains("This invocation is the approved execution phase."));
		assertTrue(prompt.contains("CODING / WORKSPACE_WRITE"));
		assertTrue(prompt.contains("/runtime/task-1"));
		assertTrue(prompt.contains("Continue to obey all other AGENTS.md rules"));
		assertTrue(prompt.contains("does NOT authorize unrelated operations"));
	}

	@Test
	void readOnlyProjectAnalysisRequiresFinalJsonAndForbidsMoreTools() {
		ExecutionContext context = new ExecutionContext();
		context.setDescription("Summarize the controller");
		context.setParameters(Map.of("executionMode", "READ_ONLY", "taskType", "project-analysis",
			"inputs", Map.of("source", Map.of("content", "class HelloController {}"))));

		String prompt = new CoderPromptBuilder().build(context);

		assertTrue(prompt.contains("search and file reads are already complete"));
		assertTrue(prompt.contains("Do not request or invoke tools"));
		assertTrue(prompt.contains("exactly one Analysis JSON object"));
		assertTrue(prompt.contains("exactly these four keys and no others"));
		assertTrue(prompt.contains("Do NOT include a JSON Schema descriptor such as type"));
		assertTrue(prompt.contains("Do not use Markdown code fences"));
		assertTrue(prompt.contains("class HelloController {}"));
		assertFalse(prompt.contains("Implement the coding task"));
	}
}
