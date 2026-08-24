package com.aidevos.orchestrator.execution;

import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * STRUCTURED-CODE-CHANGE-EXECUTOR-V1：CodeChangeProposal 的解析与结构校验。
 *
 * 职责边界：本解析器只做 JSON 语法与 Proposal 结构规则校验（模型输出侧）；
 * 文件系统级校验（路径包含、symlink 逃逸、oldText 唯一性、编码）由
 * PatchApplier 在 apply 时执行。解析失败返回具体原因，绝不静默降级。
 */
public final class CodeChangeProposalParser {

	/** 单次 Proposal 最大修改条数。 */
	public static final int MAX_CHANGES = 32;

	/** 单次 Proposal 全部字段的总字符上限（防大 Patch 滥用）。
	 * 与 ArtifactContentLimiter 默认上限（256KB）保持余量，避免 proposal
	 * artifact 被截断导致 patch 步骤解析失败。 */
	public static final long MAX_PROPOSAL_CHARS = 200 * 1024;

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private CodeChangeProposalParser() {
	}

	/** 解析结果：ok=true 时 proposal 与 canonicalJson 非空；否则 error 为具体原因。 */
	public record ParseResult(boolean ok, CodeChangeProposal proposal, String canonicalJson,
			String error) {

		static ParseResult success(CodeChangeProposal proposal, String canonicalJson) {
			return new ParseResult(true, proposal, canonicalJson, null);
		}

		static ParseResult failure(String error) {
			return new ParseResult(false, null, null, error);
		}
	}

	/**
	 * 解析并校验模型输出的 Proposal JSON。输入可能带 ```json 代码围栏
	 * 或前后空白；解析失败返回带原因的失败结果。
	 */
	public static ParseResult parse(String json) {
		if (json == null || json.isBlank()) {
			return ParseResult.failure("proposal output is empty");
		}
		JsonNode root;
		try {
			root = MAPPER.readTree(stripFences(json));
		}
		catch (Exception exception) {
			return ParseResult.failure("proposal is not valid JSON: " + rootMessage(exception));
		}
		if (root == null || !root.isObject()) {
			return ParseResult.failure("proposal must be a JSON object");
		}
		String summary = text(root, "summary");
		if (summary == null || summary.isBlank()) {
			return ParseResult.failure("proposal summary must not be empty");
		}
		JsonNode changesNode = root.get("changes");
		if (changesNode == null || !changesNode.isArray() || changesNode.isEmpty()) {
			return ParseResult.failure("proposal must contain a non-empty changes array");
		}
		if (changesNode.size() > MAX_CHANGES) {
			return ParseResult.failure("proposal exceeds max changes (" + changesNode.size()
				+ " > " + MAX_CHANGES + ")");
		}
		long totalChars = summary.length();
		List<CodeChangeProposal.Change> changes = new ArrayList<>(changesNode.size());
		for (JsonNode node : changesNode) {
			ChangeResult changeResult = parseChange(node);
			if (!changeResult.ok()) {
				return ParseResult.failure(changeResult.error());
			}
			changes.add(changeResult.change());
			totalChars += changeResult.change().path().length()
				+ changeResult.change().oldText().length()
				+ changeResult.change().newText().length()
				+ changeResult.change().operation().length();
		}
		if (totalChars > MAX_PROPOSAL_CHARS) {
			return ParseResult.failure("proposal exceeds max total size (" + totalChars
				+ " chars > " + MAX_PROPOSAL_CHARS + ")");
		}
		CodeChangeProposal proposal = new CodeChangeProposal(summary, changes);
		String canonical;
		try {
			canonical = MAPPER.writeValueAsString(toJson(proposal));
		}
		catch (Exception exception) {
			return ParseResult.failure("proposal could not be serialized: "
				+ rootMessage(exception));
		}
		return ParseResult.success(proposal, canonical);
	}

	private record ChangeResult(boolean ok, CodeChangeProposal.Change change, String error) {

		static ChangeResult success(CodeChangeProposal.Change change) {
			return new ChangeResult(true, change, null);
		}

		static ChangeResult failure(String error) {
			return new ChangeResult(false, null, error);
		}
	}

	private static ChangeResult parseChange(JsonNode node) {
		if (node == null || !node.isObject()) {
			return ChangeResult.failure("each change must be a JSON object");
		}
		String operation = text(node, "operation");
		if (operation == null || operation.isBlank()) {
			return ChangeResult.failure("change operation must not be empty");
		}
		if (!CodeChangeProposal.OP_REPLACE_TEXT.equals(operation)
				&& !CodeChangeProposal.OP_CREATE_FILE.equals(operation)) {
			return ChangeResult.failure("unsupported change operation: " + operation
				+ " (only replace_text and create_file are allowed)");
		}
		String path = text(node, "path");
		if (path == null || path.isBlank()) {
			return ChangeResult.failure("change path must not be empty");
		}
		if (path.indexOf('\u0000') >= 0) {
			return ChangeResult.failure("change path contains a null byte");
		}
		java.nio.file.Path candidate = java.nio.file.Path.of(path);
		if (candidate.isAbsolute() || path.startsWith("/")
				|| (path.length() >= 2 && path.charAt(1) == ':')) {
			return ChangeResult.failure("change path must be workspace-relative: " + path);
		}
		if (path.contains("..")) {
			return ChangeResult.failure("change path must not contain '..': " + path);
		}
		String oldText = text(node, "oldText");
		String newText = text(node, "newText");
		if (CodeChangeProposal.OP_REPLACE_TEXT.equals(operation)) {
			if (oldText == null || oldText.isEmpty()) {
				return ChangeResult.failure("replace_text requires a non-empty oldText");
			}
		}
		else {
			if (oldText != null && !oldText.isEmpty()) {
				return ChangeResult.failure("create_file requires oldText to be an empty string");
			}
			oldText = "";
		}
		if (newText == null) {
			return ChangeResult.failure("change newText must be present (empty string is allowed)");
		}
		return ChangeResult.success(
			new CodeChangeProposal.Change(operation, path, oldText, newText));
	}

	private static JsonNode toJson(CodeChangeProposal proposal) {
		tools.jackson.databind.node.ObjectNode root = MAPPER.createObjectNode();
		root.put("summary", proposal.summary());
		tools.jackson.databind.node.ArrayNode changes = root.putArray("changes");
		for (CodeChangeProposal.Change change : proposal.changes()) {
			tools.jackson.databind.node.ObjectNode node = changes.addObject();
			node.put("operation", change.operation());
			node.put("path", change.path());
			node.put("oldText", change.oldText());
			node.put("newText", change.newText());
		}
		return root;
	}

	/** 剥离首尾 ```json / ``` 代码围栏（模型常见输出形式）。 */
	private static String stripFences(String json) {
		String trimmed = json.trim();
		if (trimmed.startsWith("```")) {
			int firstNewline = trimmed.indexOf('\n');
			if (firstNewline > 0) {
				trimmed = trimmed.substring(firstNewline + 1);
			}
			if (trimmed.endsWith("```")) {
				trimmed = trimmed.substring(0, trimmed.length() - 3);
			}
			return trimmed.trim();
		}
		return trimmed;
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node.get(field);
		return value == null || !value.isTextual() ? null : value.asText();
	}

	private static String rootMessage(Exception exception) {
		String message = exception.getMessage();
		return message == null || message.isBlank()
			? exception.getClass().getSimpleName() : message;
	}
}
