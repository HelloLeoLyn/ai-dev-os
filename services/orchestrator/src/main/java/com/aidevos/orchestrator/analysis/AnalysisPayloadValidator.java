package com.aidevos.orchestrator.analysis;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import com.aidevos.orchestrator.execution.ExecutionArtifact;
import com.aidevos.orchestrator.model.ExecutionRecord;
import com.aidevos.orchestrator.taskcenter.ExecutionMode;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class AnalysisPayloadValidator {
	private static final String SCHEMA_VERSION = "1.0";
	private static final Set<String> ROOT_FIELDS = Set.of(
		"schemaVersion", "summary", "findings", "recommendations");
	private static final Set<String> FINDING_FIELDS = Set.of(
		"findingId", "title", "summary", "category", "severity", "confidence", "scope", "evidenceRefs");
	private static final Set<String> RECOMMENDATION_FIELDS = Set.of(
		"localRecommendationId", "findingIds", "title", "rationale", "priority", "risk", "benefit",
		"scope", "dependencies", "suggestedExecutionMode", "approvalRequired", "evidenceRefs",
		"confidence", "recommendedNextAction");
	private static final Set<String> EVIDENCE_FIELDS = Set.of(
		"type", "ref", "label", "artifactType", "uri", "line", "contentHash");
	private static final Set<String> ACTION_FIELDS = Set.of(
		"actionId", "title", "description", "goal", "acceptanceCriteria", "scope", "dependencies",
		"suggestedExecutionMode", "approvalRequired", "estimatedComplexity");
	private final ObjectMapper mapper;

	public AnalysisPayloadValidator() { this(new ObjectMapper()); }
	public AnalysisPayloadValidator(ObjectMapper mapper) { this.mapper = mapper; }

	public record ValidatedAnalysis(String summary, String canonicalJson) { }

	/** Single authoritative parser for the project-analysis final-answer contract. */
	public ValidatedAnalysis parseFinalAnswer(String content) {
		try {
			if (content == null || content.isBlank()) fail("analysis final answer is empty");
			JsonNode root = mapper.readTree(content);
			exactObject(root, ROOT_FIELDS, "analysis");
			String schemaVersion = requiredText(root, "schemaVersion", "analysis");
			if (!SCHEMA_VERSION.equals(schemaVersion)) fail("unsupported schemaVersion");
			String summary = requiredText(root, "summary", "analysis");
			JsonNode findingNodes = requiredArray(root, "findings", "analysis");
			JsonNode recommendationNodes = requiredArray(root, "recommendations", "analysis");
			findingNodes.forEach(node -> validateFindingShape(node));
			recommendationNodes.forEach(node -> validateRecommendationShape(node));
			List<Finding> findings = mapper.convertValue(findingNodes,
				mapper.getTypeFactory().constructCollectionType(List.class, Finding.class));
			List<Recommendation> recommendations = mapper.convertValue(recommendationNodes,
				mapper.getTypeFactory().constructCollectionType(List.class, Recommendation.class));
			validate(findings, recommendations, null);
			String lowerSummary = summary.toLowerCase(java.util.Locale.ROOT);
			if (List.of("无法分析", "没有证据", "缺少源码", "建议重新读取", "unable to analyze",
					"no evidence", "missing source", "read the source again").stream()
					.anyMatch(lowerSummary::contains)) fail("analysis final answer is an unsupported no-evidence response");
			return new ValidatedAnalysis(summary, mapper.writeValueAsString(root));
		}
		catch (IllegalArgumentException exception) { throw exception; }
		catch (Exception exception) { throw new IllegalArgumentException("invalid Analysis JSON", exception); }
	}
	public void validate(List<Finding> findings, List<Recommendation> recommendations,
			ExecutionRecord source) {
		if (findings == null || recommendations == null) fail("findings and recommendations are required");
		Set<String> findingIds = new HashSet<>();
		for (Finding finding : findings) {
			required(finding.findingId(), "findingId"); required(finding.title(), "finding.title");
			required(finding.summary(), "finding.summary"); required(finding.category(), "finding.category");
			if (finding.severity() == null) fail("finding.severity is required");
			confidence(finding.confidence()); evidence(finding.evidenceRefs(), source);
			if (!findingIds.add(finding.findingId())) fail("duplicate findingId");
		}
		for (Recommendation recommendation : recommendations) {
			required(recommendation.localRecommendationId(), "localRecommendationId");
			if (source != null) required(recommendation.recommendationId(), "recommendationId");
			required(recommendation.title(), "recommendation.title");
			required(recommendation.rationale(), "recommendation.rationale");
			if (recommendation.priority() == null || recommendation.risk() == null
					|| recommendation.benefit() == null) fail("recommendation levels are required");
			if (recommendation.suggestedExecutionMode() == null) fail("execution mode is required");
			confidence(recommendation.confidence()); evidence(recommendation.evidenceRefs(), source);
			if (!findingIds.containsAll(recommendation.findingIds())) fail("recommendation references unknown finding");
			RecommendedNextAction action = recommendation.recommendedNextAction();
			if (action == null) fail("recommendedNextAction is required");
			required(action.actionId(), "actionId"); required(action.title(), "action.title");
			required(action.description(), "action.description"); required(action.goal(), "action.goal");
			if (action.acceptanceCriteria().isEmpty()) fail("action acceptanceCriteria is required");
			if (action.suggestedExecutionMode() == null || action.estimatedComplexity() == null)
				fail("action execution mode and complexity are required");
			if (recommendation.suggestedExecutionMode() == ExecutionMode.READ_WRITE
					&& !recommendation.approvalRequired()) fail("READ_WRITE must require approval");
		}
		boolean hasEvidence = java.util.stream.Stream.concat(findings.stream()
			.flatMap(finding -> finding.evidenceRefs().stream()), recommendations.stream()
			.flatMap(recommendation -> recommendation.evidenceRefs().stream()))
			.anyMatch(ref -> ref != null && (ref.type() == AnalysisEnums.EvidenceType.SOURCE_FILE
				|| ref.type() == AnalysisEnums.EvidenceType.ARTIFACT));
		if (!hasEvidence) fail("project-analysis requires at least one SOURCE_FILE or ARTIFACT evidenceRef");
	}
	private void evidence(List<EvidenceRef> refs, ExecutionRecord source) {
		for (EvidenceRef ref : refs) {
			if (ref == null || ref.type() == null) fail("evidence type is required");
			required(ref.ref(), "evidence.ref");
			switch (ref.type()) {
				case EXECUTION_RECORD -> fail("unsupported evidence authority in V1 Analysis Schema");
				case ARTIFACT -> {
					boolean found = source == null || source.getArtifacts().stream().anyMatch(a -> artifactMatches(a, ref));
					if (!found) fail("artifact evidence ref is not available from source execution");
				}
				case SOURCE_FILE -> {
					Path path = Path.of(ref.ref()).normalize();
					if (path.isAbsolute() || path.startsWith(".."))
						fail("source file evidence escapes workspace boundary");
				}
				case TIMELINE_EVENT, MEMORY, URL -> fail("unsupported evidence authority in V0.1");
			}
		}
	}
	private void validateFindingShape(JsonNode node) {
		exactObject(node, FINDING_FIELDS, "finding");
		requiredArray(node, "scope", "finding");
		validateEvidence(requiredArray(node, "evidenceRefs", "finding"));
	}
	private void validateRecommendationShape(JsonNode node) {
		exactObject(node, RECOMMENDATION_FIELDS, "recommendation");
		requiredArray(node, "findingIds", "recommendation");
		requiredArray(node, "scope", "recommendation");
		requiredArray(node, "dependencies", "recommendation");
		validateEvidence(requiredArray(node, "evidenceRefs", "recommendation"));
		JsonNode action = node.get("recommendedNextAction");
		exactObject(action, ACTION_FIELDS, "recommendedNextAction");
		requiredArray(action, "acceptanceCriteria", "recommendedNextAction");
		requiredArray(action, "scope", "recommendedNextAction");
		requiredArray(action, "dependencies", "recommendedNextAction");
	}
	private void validateEvidence(JsonNode nodes) { nodes.forEach(node -> exactObject(node, EVIDENCE_FIELDS, "evidenceRef")); }
	private void exactObject(JsonNode node, Set<String> fields, String label) {
		if (node == null || !node.isObject() || !Set.copyOf(node.propertyNames()).equals(fields))
			fail(label + " fields do not match Analysis Schema");
	}
	private JsonNode requiredArray(JsonNode node, String field, String label) {
		JsonNode value = node.get(field);
		if (value == null || !value.isArray()) fail(label + "." + field + " must be an array");
		return value;
	}
	private String requiredText(JsonNode node, String field, String label) {
		JsonNode value = node.get(field);
		if (value == null || !value.isTextual() || value.asText().isBlank()) fail(label + "." + field + " is required");
		return value.asText();
	}
	private boolean artifactMatches(ExecutionArtifact artifact, EvidenceRef ref) {
		return ref.ref().equals(artifact.getName()) || ref.ref().equals(artifact.getUri());
	}
	private void confidence(double value) { if (value < 0 || value > 1) fail("confidence must be between 0 and 1"); }
	private void required(String value, String field) { if (value == null || value.isBlank()) fail(field + " is required"); }
	private void fail(String message) { throw new IllegalArgumentException(message); }
}
