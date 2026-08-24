package com.aidevos.orchestrator.executor.codex;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CODEX-ANALYSIS-SCHEMA-COMPAT-FIX-V1：analysis schema 由 $defs/$ref 内联展开为
 * 显式 type 结构（DeepSeek JSON schema validator 拒绝裸 $ref）。本测试验证：
 * 无 $ref/$defs、每个 object/array 节点显式 type、required 与字段语义保持、
 * 结构化输出能通过校验且 fail-closed 保持、coder/result schema 不回归。
 */
class CodexOutputSchemaProviderTest {

	private final ObjectMapper objectMapper = new ObjectMapper();

	private JsonNode analysisSchema() throws IOException {
		CodexOutputSchemaProvider provider = new CodexOutputSchemaProvider();
		provider.initialize();
		try {
			return objectMapper.readTree(Files.readString(Path.of(provider.path(true))));
		} finally {
			provider.cleanup();
		}
	}

	private JsonNode resultSchema() throws IOException {
		CodexOutputSchemaProvider provider = new CodexOutputSchemaProvider();
		provider.initialize();
		try {
			return objectMapper.readTree(Files.readString(Path.of(provider.path(false))));
		} finally {
			provider.cleanup();
		}
	}

	private JsonNode proposalSchema() throws IOException {
		CodexOutputSchemaProvider provider = new CodexOutputSchemaProvider();
		provider.initialize();
		try {
			return objectMapper.readTree(Files.readString(Path.of(provider.proposalPath())));
		} finally {
			provider.cleanup();
		}
	}

	// ==================== STRUCTURED-CODE-CHANGE-EXECUTOR-V1：proposal schema DeepSeek 兼容 ====================

	@Test
	void proposalSchemaHasNoRefsOrDefs() throws IOException {
		JsonNode schema = proposalSchema();
		assertNoRefOrDefs(schema, "$");
	}

	@Test
	void proposalSchemaEnumNodesHaveExplicitType() throws IOException {
		JsonNode schema = proposalSchema();
		assertEnumHasExplicitType(schema, "$");
	}

	@Test
	void proposalSchemaDeclaresStrictStructure() throws IOException {
		JsonNode schema = proposalSchema();
		assertEquals(Set.of("summary", "changes"), requiredNames(schema));
		JsonNode change = schema.path("properties").path("changes").path("items");
		assertEquals(Set.of("operation", "path", "oldText", "newText"),
			requiredNames(change));
		assertEquals(Set.of("replace_text", "create_file"),
			enumValues(change.path("properties").path("operation").path("enum")));
	}

	private static Set<String> enumValues(JsonNode enumNode) {
		java.util.LinkedHashSet<String> values = new java.util.LinkedHashSet<>();
		enumNode.forEach(value -> values.add(value.asText()));
		return values;
	}

	// ==================== 1-4：无 $ref/$defs + 显式 type ====================

	@Test
	void analysisSchemaHasNoRefsOrDefs() throws IOException {
		JsonNode schema = analysisSchema();
		assertNoRefOrDefs(schema, "$");
	}

	@Test
	void resultSchemaHasNoRefsOrDefs() throws IOException {
		JsonNode schema = resultSchema();
		assertNoRefOrDefs(schema, "$");
	}

	private void assertNoRefOrDefs(JsonNode node, String path) {
		if (node.isObject()) {
			assertFalse(node.has("$ref"), path + " must not contain $ref");
			assertFalse(node.has("$defs"), path + " must not contain $defs");
			node.propertyNames().forEach(name -> assertNoRefOrDefs(node.get(name), path + "." + name));
		} else if (node.isArray()) {
			for (int i = 0; i < node.size(); i++) {
				assertNoRefOrDefs(node.get(i), path + "[" + i + "]");
			}
		}
	}

	@Test
	void everyObjectNodeHasExplicitTypeObject() throws IOException {
		JsonNode schema = analysisSchema();
		assertExplicitObjectType(schema, "$");
	}

	private void assertExplicitObjectType(JsonNode node, String path) {
		if (node.isObject()) {
			if (node.has("properties")) {
				assertTrue(typeNames(node).contains("object"),
					path + " object schema must declare explicit type=object");
			}
			node.propertyNames().forEach(name -> assertExplicitObjectType(node.get(name), path + "." + name));
		} else if (node.isArray()) {
			for (int i = 0; i < node.size(); i++) {
				assertExplicitObjectType(node.get(i), path + "[" + i + "]");
			}
		}
	}

	@Test
	void everyArrayItemsHasExplicitType() throws IOException {
		JsonNode schema = analysisSchema();
		assertExplicitArrayItemsType(schema, "$");
	}

	@Test
	void everyEnumNodeHasExplicitType() throws IOException {
		// CODEX-ANALYSIS-SCHEMA-COMPAT-FIX-V1（第 2 根因）：DeepSeek validator 要求每个
		// schema 节点 type/anyOf/$ref 三选一；enum-only 节点（无 type）也会被拒。
		JsonNode schema = analysisSchema();
		assertEnumHasExplicitType(schema, "$");
	}

	private void assertEnumHasExplicitType(JsonNode node, String path) {
		if (node.isObject()) {
			if (node.has("enum")) {
				assertTrue(typeNames(node).contains("string"),
					path + " enum node must declare explicit type=string");
			}
			node.propertyNames().forEach(name ->
				assertEnumHasExplicitType(node.get(name), path + "." + name));
		} else if (node.isArray()) {
			for (int i = 0; i < node.size(); i++) {
				assertEnumHasExplicitType(node.get(i), path + "[" + i + "]");
			}
		}
	}

	private void assertExplicitArrayItemsType(JsonNode node, String path) {
		if (node.isObject()) {
			if (node.has("items")) {
				assertTrue(typeNames(node).contains("array"),
					path + " array schema must declare explicit type=array");
				JsonNode items = node.get("items");
				assertNotNull(items, path + ".items must exist");
				assertFalse(typeNames(items).isEmpty(), path + ".items must declare explicit type");
			}
			node.propertyNames().forEach(name -> assertExplicitArrayItemsType(node.get(name), path + "." + name));
		} else if (node.isArray()) {
			for (int i = 0; i < node.size(); i++) {
				assertExplicitArrayItemsType(node.get(i), path + "[" + i + "]");
			}
		}
	}

	// ==================== 5：required 保持 ====================

	@Test
	void analysisSchemaPreservesTopLevelRequired() throws IOException {
		JsonNode schema = analysisSchema();
		assertEquals(Set.of("schemaVersion", "summary", "findings", "recommendations"),
			requiredNames(schema));
	}

	@Test
	void analysisSchemaPreservesNestedRequired() throws IOException {
		JsonNode schema = analysisSchema();
		JsonNode finding = schema.path("properties").path("findings").path("items");
		assertEquals(Set.of("findingId", "title", "summary", "category", "severity",
			"confidence", "scope", "evidenceRefs"), requiredNames(finding));
		JsonNode recommendation = schema.path("properties").path("recommendations").path("items");
		assertEquals(Set.of("localRecommendationId", "findingIds", "title", "rationale",
			"priority", "risk", "benefit", "scope", "dependencies", "suggestedExecutionMode",
			"approvalRequired", "evidenceRefs", "confidence", "recommendedNextAction"),
			requiredNames(recommendation));
	}

	// ==================== 6：字段语义保持（内联 evidence/action） ====================

	@Test
	void analysisSchemaPreservesEvidenceSemanticsInline() throws IOException {
		JsonNode schema = analysisSchema();
		// evidence 已内联到 findings.items.evidenceRefs.items（不再有 $defs）
		JsonNode evidence = schema.path("properties").path("findings").path("items")
			.path("properties").path("evidenceRefs").path("items");
		assertEquals(Set.of("type", "ref", "label", "artifactType", "uri", "line", "contentHash"),
			requiredNames(evidence));
		for (String name : Set.of("label", "artifactType", "uri", "line", "contentHash")) {
			assertTrue(typeNames(evidence.path("properties").path(name)).contains("null"),
				name + " must remain nullable");
		}
		Set<String> allowed = new HashSet<>();
		evidence.path("properties").path("type").path("enum")
			.forEach(value -> allowed.add(value.asText()));
		assertEquals(Set.of("SOURCE_FILE", "ARTIFACT"), allowed);
		assertTrue(evidence.path("properties").path("ref").path("description").asText()
			.contains("workspace-relative"));
	}

	@Test
	void analysisSchemaPreservesActionSemanticsInline() throws IOException {
		JsonNode schema = analysisSchema();
		JsonNode action = schema.path("properties").path("recommendations").path("items")
			.path("properties").path("recommendedNextAction");
		assertEquals(Set.of("actionId", "title", "description", "goal", "acceptanceCriteria",
			"scope", "dependencies", "suggestedExecutionMode", "approvalRequired",
			"estimatedComplexity"), requiredNames(action));
	}

	@Test
	void analysisSchemaRequiresEveryPropertyAtEveryObjectNode() throws IOException {
		JsonNode schema = analysisSchema();
		assertStrictObjectSchemas(schema, "$");
	}

	@Test
	void analysisSchemaRequiresLocalRecommendationIdentityOnly() throws IOException {
		JsonNode recommendation = analysisSchema()
			.path("properties").path("recommendations").path("items");
		assertTrue(recommendation.path("properties").has("localRecommendationId"));
		assertFalse(recommendation.path("properties").has("recommendationId"));
	}

	// ==================== 7-9：结构化输出校验（fail-closed 保持） ====================

	@Test
	void validAnalysisStructuredOutputPassesValidation() throws IOException {
		JsonNode schema = analysisSchema();
		validate(schema, validAnalysisOutput(), "$");
	}

	@Test
	void missingRequiredFieldFailsValidation() throws IOException {
		JsonNode schema = analysisSchema();
		JsonNode output = validAnalysisOutput();
		((tools.jackson.databind.node.ObjectNode) output).remove("summary");
		assertThrows(AssertionError.class, () -> validate(schema, output, "$"));
	}

	@Test
	void wrongTypeFailsValidation() throws IOException {
		JsonNode schema = analysisSchema();
		JsonNode output = validAnalysisOutput();
		((tools.jackson.databind.node.ObjectNode) output.path("findings").get(0))
			.put("confidence", "high");
		assertThrows(AssertionError.class, () -> validate(schema, output, "$"));
	}

	@Test
	void invalidEnumFailsValidation() throws IOException {
		JsonNode schema = analysisSchema();
		JsonNode output = validAnalysisOutput();
		((tools.jackson.databind.node.ObjectNode) output.path("findings").get(0))
			.put("severity", "EXTREME");
		assertThrows(AssertionError.class, () -> validate(schema, output, "$"));
	}

	private JsonNode validAnalysisOutput() {
		java.util.Map<String, Object> evidence = new java.util.LinkedHashMap<>();
		evidence.put("type", "SOURCE_FILE");
		evidence.put("ref",
			"services/orchestrator/src/main/java/com/aidevos/orchestrator/execution/tool/ToolExecutionService.java");
		evidence.put("label", null);
		evidence.put("artifactType", null);
		evidence.put("uri", null);
		evidence.put("line", null);
		evidence.put("contentHash", null);

		java.util.Map<String, Object> finding = new java.util.LinkedHashMap<>();
		finding.put("findingId", "F-001");
		finding.put("title", "error message design");
		finding.put("summary", "ToolExecutionService surfaces structured errors");
		finding.put("category", "design");
		finding.put("severity", "MEDIUM");
		finding.put("confidence", 0.9);
		finding.put("scope", java.util.List.of("services/orchestrator"));
		finding.put("evidenceRefs", java.util.List.of(evidence));

		java.util.Map<String, Object> action = new java.util.LinkedHashMap<>();
		action.put("actionId", "A-001");
		action.put("title", "no change");
		action.put("description", "no change required");
		action.put("goal", "keep current design");
		action.put("acceptanceCriteria", java.util.List.of());
		action.put("scope", java.util.List.of());
		action.put("dependencies", java.util.List.of());
		action.put("suggestedExecutionMode", "READ_ONLY");
		action.put("approvalRequired", false);
		action.put("estimatedComplexity", "SMALL");

		java.util.Map<String, Object> recommendation = new java.util.LinkedHashMap<>();
		recommendation.put("localRecommendationId", "R-001");
		recommendation.put("findingIds", java.util.List.of("F-001"));
		recommendation.put("title", "keep structured errors");
		recommendation.put("rationale", "already consistent");
		recommendation.put("priority", "LOW");
		recommendation.put("risk", "LOW");
		recommendation.put("benefit", "MEDIUM");
		recommendation.put("scope", java.util.List.of("services/orchestrator"));
		recommendation.put("dependencies", java.util.List.of());
		recommendation.put("suggestedExecutionMode", "READ_ONLY");
		recommendation.put("approvalRequired", false);
		recommendation.put("evidenceRefs", java.util.List.of());
		recommendation.put("confidence", 0.8);
		recommendation.put("recommendedNextAction", action);

		java.util.Map<String, Object> root = new java.util.LinkedHashMap<>();
		root.put("schemaVersion", "1.0");
		root.put("summary", "analysis complete");
		root.put("findings", java.util.List.of(finding));
		root.put("recommendations", java.util.List.of(recommendation));
		return objectMapper.valueToTree(root);
	}

	/**
	 * 轻量 JSON Schema 校验器（仅覆盖本项目 schema 用到的子集：type/enum/required/
	 * properties/items/additionalProperties=false）。fail-closed：任何不符抛 AssertionError。
	 */
	private void validate(JsonNode schema, JsonNode instance, String path) {
		Set<String> types = typeNames(schema);
		boolean nullable = types.contains("null");
		if (instance == null || instance.isNull()) {
			assertTrue(nullable, path + " does not allow null");
			return;
		}
		if (!types.isEmpty() && !types.contains("any")) {
			if (types.contains("object")) {
				assertTrue(instance.isObject(), path + " must be an object");
			} else if (types.contains("array")) {
				assertTrue(instance.isArray(), path + " must be an array");
			} else if (types.contains("string")) {
				assertTrue(instance.isTextual(), path + " must be a string");
			} else if (types.contains("boolean")) {
				assertTrue(instance.isBoolean(), path + " must be a boolean");
			} else if (types.contains("integer")) {
				assertTrue(instance.isIntegralNumber(), path + " must be an integer");
			} else if (types.contains("number")) {
				assertTrue(instance.isNumber(), path + " must be a number");
			}
		}
		if (schema.has("enum")) {
			boolean matched = false;
			for (JsonNode allowed : schema.get("enum")) {
				if (allowed.equals(instance)) {
					matched = true;
					break;
				}
			}
			assertTrue(matched, path + " value not in enum");
		}
		if (instance.isObject() && schema.has("properties")) {
			JsonNode required = schema.path("required");
			if (required.isArray()) {
				for (JsonNode name : required) {
					assertTrue(instance.has(name.asText()),
						path + " missing required field " + name.asText());
				}
			}
			schema.get("properties").propertyNames().forEach(name -> {
				if (instance.has(name)) {
					validate(schema.get("properties").get(name), instance.get(name), path + "." + name);
				}
			});
			if (schema.path("additionalProperties").asBoolean(false) == false) {
				instance.propertyNames().forEach(name ->
					assertTrue(schema.get("properties").has(name),
						path + " has unexpected property " + name));
			}
		}
		if (instance.isArray() && schema.has("items")) {
			for (int i = 0; i < instance.size(); i++) {
				validate(schema.get("items"), instance.get(i), path + "[" + i + "]");
			}
		}
	}

	// ==================== 11：analyst 仍使用 analysis schema ====================

	@Test
	void analystProjectAnalysisUsesAnalysisSchemaPath() throws IOException {
		CodexOutputSchemaProvider provider = new CodexOutputSchemaProvider();
		provider.initialize();
		try {
			assertFalse(provider.path().equals(provider.path(true)),
				"analysis schema path must differ from result schema path");
			assertTrue(provider.path(true).contains("analysis"),
				"project-analysis must use the analysis schema file");
			assertTrue(provider.proposalPath().contains("code-change-proposal"),
				"proposal schema path must be distinct");
			assertFalse(provider.path().equals(provider.proposalPath()),
				"proposal schema must differ from result schema");
			assertFalse(provider.path(true).equals(provider.proposalPath()),
				"proposal schema must differ from analysis schema");
		} finally {
			provider.cleanup();
		}
	}

	// ==================== 辅助 ====================

	private void assertStrictObjectSchemas(JsonNode node, String path) {
		if (isObjectSchema(node)) {
			JsonNode properties = node.get("properties");
			JsonNode required = node.get("required");
			assertNotNull(properties, path + " must define properties");
			assertTrue(properties.isObject(), path + ".properties must be an object");
			assertNotNull(required, path + " must define required");
			assertTrue(required.isArray(), path + ".required must be an array");
			assertEquals(new HashSet<>(properties.propertyNames()), requiredNames(node),
				path + " required keys must equal properties keys");
		}

		if (node.isObject()) {
			node.propertyNames().forEach(name ->
				assertStrictObjectSchemas(node.get(name), path + "." + name));
		} else if (node.isArray()) {
			for (int index = 0; index < node.size(); index++) {
				assertStrictObjectSchemas(node.get(index), path + "[" + index + "]");
			}
		}
	}

	private boolean isObjectSchema(JsonNode node) {
		return node.isObject() && typeNames(node).contains("object");
	}

	private Set<String> requiredNames(JsonNode objectSchema) {
		Set<String> names = new HashSet<>();
		JsonNode required = objectSchema.path("required");
		if (required.isArray()) {
			required.forEach(value -> names.add(value.asText()));
		}
		return names;
	}

	private Set<String> typeNames(JsonNode schema) {
		Set<String> names = new HashSet<>();
		JsonNode type = schema.path("type");
		if (type.isTextual()) {
			names.add(type.asText());
		} else if (type.isArray()) {
			type.forEach(value -> names.add(value.asText()));
		}
		return names;
	}
}
