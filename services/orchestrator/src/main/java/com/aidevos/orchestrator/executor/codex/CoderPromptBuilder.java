package com.aidevos.orchestrator.executor.codex;

import java.util.Map;

import com.aidevos.orchestrator.execution.ExecutionContext;
import org.springframework.stereotype.Component;

@Component
public class CoderPromptBuilder {

	public String build(ExecutionContext context) {
		return build(context, null);
	}

	public String build(ExecutionContext context, ApprovedExecutionHandoff handoff) {
		String testCommand = codingString(context, "testCommand");
		Object inputs = context.getParameters().get("inputs");
		if (projectAnalysis(context) && readOnly(context)) {
			return """
				Perform the requested READ_ONLY project analysis from the approved predecessor inputs.
				Deterministic search and file reads are already complete; the inputs contain all evidence required.
				Do not request or invoke tools, commands, searches, or additional file reads.
				Return exactly one Analysis JSON object matching the provided output schema.
				The JSON root MUST contain exactly these four keys and no others: schemaVersion, summary, findings, recommendations.
				Do NOT include a JSON Schema descriptor such as type, properties, required, or any envelope/wrapper object.
				Do not use Markdown code fences and do not add explanatory text before or after the JSON.
				Task: %s
				Explicit predecessor inputs: %s
				""".formatted(context.getDescription(), inputs == null ? "{}" : inputs);
		}
		String verification = testCommand == null
			? "Run the smallest relevant verification available for the change."
			: "Run this verification command if it is safe and applicable: " + testCommand;
		String proposalMode = proposalMode(context) ? """

			IMPORTANT: You are producing a code change proposal, not modifying files.
			Do NOT call any write tools (exec, apply_patch, edit, etc.) and do NOT modify the workspace.
			Analyze the explicit inputs and return ONLY a CodeChangeProposal JSON object matching the provided output schema:
			{"summary": "...", "changes": [{"operation": "replace_text", "path": "...", "oldText": "...", "newText": "..."}]}
			Rules:
			- operation is exactly "replace_text" or "create_file"; never include shell commands or other keys.
			- path is a workspace-relative path; never absolute, never '..'.
			- replace_text: oldText must match the current file content exactly and uniquely; copy it verbatim from the inputs.
			- create_file: oldText must be an empty string; the target file must not exist yet.
			- newText is the replacement text (UTF-8); an empty string is allowed only when intentionally creating an empty file.
			""" : "";
		String evidenceContract = projectAnalysis(context) ? """

			For project-analysis evidenceRefs, use only SOURCE_FILE or ARTIFACT.
			SOURCE_FILE ref must be a current-workspace relative path; never use an absolute path or '..'.
			ARTIFACT ref must be a real artifact name or URI from this execution. Stable names include:
			analysis-result.json, codex-events.jsonl, changes.patch,
			cached-changes.patch, git-diff-stat.txt, git-status-before.txt,
			git-status-after.txt, and untracked-files.txt.
			A command name such as 'git diff --check' is not an evidence ref. If command output is
			material evidence, reference codex-events.jsonl or another artifact that actually contains it.
			Do not invent evidence. At least one valid SOURCE_FILE or ARTIFACT evidenceRef is required;
			if the approved predecessor inputs do not contain source evidence, fail instead of claiming success.
			""" : "";
		String executionHandoff = handoff == null ? "" : """

			The AI Dev OS orchestrator has already obtained the required human approval for this exact execution phase.
			Approved authority: %s / %s
			Approved execution workspace: %s
			The plan has already been reviewed and approved by the orchestrator.
			This invocation is the approved execution phase.
			Execute the approved task now.
			Do not request another confirmation for this already-approved plan/workspace-write authority.
			This approval does NOT authorize unrelated operations, other workspaces, git push, deployment, or additional authorities.
			Continue to obey all other AGENTS.md rules and task constraints.
			""".formatted(handoff.authority(), handoff.operation(), handoff.executionWorkspace());
		return """
			Implement the coding task in the current workspace.
			Preserve all pre-existing user changes and do not modify unrelated files.
			Do not run git commit, git push, git reset, or destructive cleanup commands.
			%s
			Task: %s
			Explicit inputs from approved predecessor artifacts: %s
			Return a JSON object matching the provided output schema.%s%s%s
			""".formatted(verification, context.getDescription(),
				inputs == null ? "{}" : inputs, proposalMode, evidenceContract, executionHandoff);
	}

	/** STRUCTURED-CODE-CHANGE-EXECUTOR-V1：proposal 模式判定。 */
	private boolean proposalMode(ExecutionContext context) {
		Object value = context.getParameters().get("outputSchema");
		return value != null && "code-change-proposal".equals(String.valueOf(value));
	}

	private boolean projectAnalysis(ExecutionContext context) {
		Object value = context.getParameters().get("taskType");
		return value != null && "project-analysis".equals(String.valueOf(value));
	}
	private boolean readOnly(ExecutionContext context) {
		Object value = context.getParameters().get("executionMode");
		return value != null && "READ_ONLY".equalsIgnoreCase(String.valueOf(value));
	}

	private String codingString(ExecutionContext context, String key) {
		Object coding = context.getParameters().get("coding");
		if (coding instanceof Map<?, ?> values && values.get(key) instanceof String value
				&& !value.isBlank()) {
			return value;
		}
		return null;
	}
}
