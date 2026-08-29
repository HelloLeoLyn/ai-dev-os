package com.aidevos.orchestrator.planner;

import java.util.LinkedHashMap;
import java.util.Optional;
import java.util.List;
import java.util.Map;

import com.aidevos.orchestrator.plan.AgentAssignment;
import com.aidevos.orchestrator.plan.ArtifactReference;
import com.aidevos.orchestrator.plan.Dependency;
import com.aidevos.orchestrator.plan.ExpectedArtifact;
import com.aidevos.orchestrator.plan.FailurePolicy;
import com.aidevos.orchestrator.plan.PlanSnapshot;
import com.aidevos.orchestrator.plan.PlanStep;
import com.aidevos.orchestrator.plan.RetryPolicy;
import com.aidevos.orchestrator.plan.StepExecutionType;
import com.aidevos.orchestrator.plan.StepStatus;
import com.aidevos.orchestrator.planner.replan.ReplanRequest;
import org.springframework.stereotype.Component;

@Component
public class HermesPlanner implements Planner {

	public static final String NAME = "hermes";
	private static final ExpectedArtifact CODER_RESULT = new ExpectedArtifact("git-diff",
		"changes.patch", "text/plain", true, 1);

	@Override
	public String name() {
		return NAME;
	}

	@Override
	public PlanDraft plan(PlanningRequest request) {
		// PROJECT-ANALYSIS-TOOL-ROUTING-FIX-V1：显式 deterministic TOOL intent 优先于
		// project-analysis 短路。READ_ONLY + workspace 的 goal 若包含现有 classifier
		// 可识别的 TOOL intent，必须走正常 classify/naturalPlan（task-5af7e2bd 证据），
		// 而不是被吞成单 analyze-project AI_STEP。复用 NaturalGoalClassifier，不维护第二套词表。
		List<NaturalGoalClassifier.StepIntent> intents = NaturalGoalClassifier.classify(
			request.goal());
		boolean hasToolIntent = intents.stream()
			.anyMatch(intent -> intent.kind() == NaturalGoalClassifier.Kind.TOOL);
		if (!hasToolIntent && "project-analysis".equals(request.structuredInput().get("taskType"))) {
			return projectAnalysisPlan(request);
		}
		if (Boolean.TRUE.equals(request.structuredInput().get("toolPlan"))) {
			return toolchainPlan(request);
		}
		if (Boolean.TRUE.equals(request.structuredInput().get("multiAgent"))) {
			return multiStepPlan(request);
		}
		if (!intents.isEmpty()) {
			PlanDraft draft = naturalPlan(request, intents);
			// PLANNER-PIPELINE-CONSOLIDATION-V1：Tool→AI artifact contract 对 READ_ONLY/READ_WRITE
			// 统一 enforce（README_ONLY mixed plan 的 AI_STEP 同样必须消费全部 PRE_AI artifacts）。
			enforceToolAiArtifactContract(draft.steps());
			enforceReadWriteModificationStep(request, draft);
			return draft;
		}
		boolean readWrite = "READ_WRITE".equals(request.metadata().get("executionMode"));
		PlanSnapshot.AgentSnapshot agent = request.snapshot() == null ? null
			: request.snapshot().agents().stream()
				.filter(PlanSnapshot.AgentSnapshot::enabled)
				.filter(candidate -> !readWrite
					|| (candidate.capabilities().containsAll(List.of("coding", "git"))
						&& !"mock".equals(candidate.executor())))
				.findFirst().orElse(null);
		AgentAssignment assignment = agent == null
			? new AgentAssignment(null, readWrite ? List.of("coding", "git") : List.of(), List.of())
			: new AgentAssignment(agent.name(), readWrite ? List.of("coding", "git")
				: agent.capabilities(), List.of());
		if (readWrite) {
			// STRUCTURED-CODE-CHANGE-EXECUTOR-V1：README_WRITE 单步 fallback 同样走
			// proposal 模式——AI_STEP 只产 CodeChangeProposal，patch.apply 确定性写入。
			PlanStep proposalStep = new PlanStep("step-1", "Handle request", request.goal(),
				StepStatus.PLANNED, assignment,
				Map.of("sandbox", "read-only", "outputSchema", "code-change-proposal"),
				List.of(), null, null, Map.of(),
				List.of(new ExpectedArtifact("code-change-proposal",
					"code-change-proposal.json", "application/json", true, 1)),
				RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
				StepExecutionType.AI_STEP);
			PlanStep patchStep = new PlanStep("step-2", "Apply code change proposal",
				"Deterministically apply the CodeChangeProposal produced by the AI step",
				StepStatus.PLANNED, assignment, Map.of(),
				List.of(new ArtifactReference("step-1", "code-change-proposal",
					"code-change-proposal.json", "proposal", true)),
				"deterministic", "patch", Map.of("command", "apply"),
				coderExpectedArtifacts(), RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN,
				false, null, true, StepExecutionType.TOOL_STEP);
			PlanStep[] steps = {proposalStep, patchStep};
			return new PlanDraft("plan-" + request.requestId(), 1, request.goal(),
				List.of(steps),
				List.of(new Dependency("step-1", "step-2", true)),
				request.snapshot(), name(), request.model(), request.promptVersion(),
				request.metadata());
		}
		PlanStep step = new PlanStep("step-1", "Handle request", request.goal(),
			StepStatus.PLANNED, assignment, null, null, Map.of(),
			List.of(new ExpectedArtifact("result", "result", "application/json", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, false);
		return new PlanDraft("plan-" + request.requestId(), 1, request.goal(), List.of(step),
			List.of(), request.snapshot(), name(), request.model(), request.promptVersion(),
			request.metadata());
	}

	/**
	 * CODE-CHANGE-INTENT-COVERAGE-FIX-V1：Plan 完整性 fail-closed。
	 * READ_WRITE + goal 明确表达 code-change 意图时，最终 Plan 必须至少包含
	 * 一个 AI_STEP 或 requiresWorkspaceChange 的正式 step；否则拒绝生成
	 * “什么都没改但计划还能执行完成”的纯工具 Plan（PLAN_MISSING_AI_STEP）。
	 */
	private void enforceReadWriteModificationStep(PlanningRequest request, PlanDraft draft) {
		boolean readWrite = "READ_WRITE".equals(request.metadata().get("executionMode"));
		if (!readWrite) {
			return;
		}
		boolean codeChangeIntent = NaturalGoalClassifier.inferExecutionMode(request.goal())
				== com.aidevos.orchestrator.taskcenter.ExecutionMode.READ_WRITE
			|| NaturalGoalClassifier.classify(request.goal()).stream()
				.anyMatch(intent -> intent.kind() == NaturalGoalClassifier.Kind.AI);
		if (!codeChangeIntent) {
			return;
		}
		boolean hasModificationStep = draft.steps().stream().anyMatch(step ->
			step.executionType() == StepExecutionType.AI_STEP || step.requiresWorkspaceChange());
		if (!hasModificationStep) {
			throw new IllegalStateException(
				"READ_WRITE code-change plan requires at least one AI_STEP / workspace-change "
					+ "step; refusing to generate a pure-tool plan");
		}
		// PLANNER-PIPELINE-CONSOLIDATION-V1：Tool→AI artifact contract 已由 plan() 统一 enforce
		// （README_ONLY/README_WRITE 均适用），此处不再重复调用。
	}

	/**
	 * PLANNER-PIPELINE-CONSOLIDATION-V1：fail-closed —— 只要 plan 中存在 AI_STEP 且存在
	 * PRE_AI_TOOL（声明了 expectedArtifacts），AI_STEP 必须通过 inputArtifacts 消费其全部
	 * artifact；否则拒绝生成“表面顺序正确、实际 artifact 未传递”的 Plan。
	 * READ_ONLY 与 READ_WRITE 统一生效（不再依赖 readWrite 分支）。
	 * 纯 TOOL plan（无 AI_STEP）无消费要求，直接通过。
	 */
	static void enforceToolAiArtifactContract(List<PlanStep> steps) {
		boolean hasAiStep = steps.stream()
			.anyMatch(step -> step.executionType() == StepExecutionType.AI_STEP);
		if (!hasAiStep) {
			return;
		}
		// STRUCTURED-CODE-CHANGE-EXECUTOR-V1：只统计第一个 AI_STEP 之前的 TOOL_STEP
		// （PRE_AI producer）。AI 之后的 POST_AI 工具（如 patch.apply，自带
		// expectedArtifacts=git-diff）不是 PRE_AI producer，不得计入消费要求。
		List<String> preAiIds = new java.util.ArrayList<>();
		boolean seenAi = false;
		for (PlanStep step : steps) {
			if (step.executionType() == StepExecutionType.AI_STEP) {
				seenAi = true;
				continue;
			}
			if (!seenAi && step.executionType() == StepExecutionType.TOOL_STEP
					&& !step.expectedArtifacts().isEmpty()) {
				preAiIds.add(step.id());
			}
		}
		if (preAiIds.isEmpty()) {
			return;
		}
		java.util.Set<String> consumed = new java.util.HashSet<>();
		steps.stream()
			.filter(step -> step.executionType() == StepExecutionType.AI_STEP)
			.flatMap(step -> step.inputArtifacts().stream())
			.map(ArtifactReference::fromStepId)
			.forEach(consumed::add);
		if (!consumed.containsAll(preAiIds)) {
			throw new IllegalStateException(
				"mixed plan has PRE_AI tools whose artifacts are not consumed "
					+ "by AI_STEP; refusing to generate a broken handoff plan");
		}
	}

	/**
	 * PLANNER-PIPELINE-CONSOLIDATION-V1：mixed plan（AI+TOOL 并存）统一按执行阶段重排，
	 * 不区分 READ_ONLY/READ_WRITE。阶段顺序：PRE_AI_TOOL → AI_CHANGE → POST_AI_TOOL
	 * → 其他（HUMAN_GATE 等原序）。同一阶段内保持 classifier 原有顺序。
	 * 纯 TOOL / 纯 AI plan 不重排（回归安全）。
	 */
	private List<NaturalGoalClassifier.StepIntent> orderByExecutionPhase(
			PlanningRequest request, List<NaturalGoalClassifier.StepIntent> intents) {
		boolean hasAi = intents.stream().anyMatch(intent -> intent.kind()
			== NaturalGoalClassifier.Kind.AI);
		boolean hasTool = intents.stream().anyMatch(intent -> intent.kind()
			== NaturalGoalClassifier.Kind.TOOL);
		// 纯 AI / 纯 TOOL plan 不重排；只有 AI+TOOL 并存（mixed）才按阶段排序（READ_ONLY 同样适用）。
		if (!hasAi || !hasTool) {
			return intents;
		}
		List<NaturalGoalClassifier.StepIntent> preAi = new java.util.ArrayList<>();
		List<NaturalGoalClassifier.StepIntent> ai = new java.util.ArrayList<>();
		List<NaturalGoalClassifier.StepIntent> postAi = new java.util.ArrayList<>();
		List<NaturalGoalClassifier.StepIntent> other = new java.util.ArrayList<>();
		for (NaturalGoalClassifier.StepIntent intent : intents) {
			if (intent.kind() == NaturalGoalClassifier.Kind.AI) {
				ai.add(intent);
			}
			else if (isPreAiTool(intent)) {
				preAi.add(intent);
			}
			else if (isPostAiTool(intent)) {
				postAi.add(intent);
			}
			else {
				other.add(intent);
			}
		}
		List<NaturalGoalClassifier.StepIntent> ordered = new java.util.ArrayList<>();
		ordered.addAll(preAi);
		ordered.addAll(ai);
		ordered.addAll(postAi);
		ordered.addAll(other);
		return ordered;
	}

	/** PRE_AI_TOOL：代码导航/上下文准备类工具（search/find/fs.read/fs.list/fs.exists）。 */
	private static boolean isPreAiTool(NaturalGoalClassifier.StepIntent intent) {
		if (intent.kind() != NaturalGoalClassifier.Kind.TOOL) {
			return false;
		}
		if ("search".equals(intent.toolName())) {
			return "search".equals(intent.command()) || "find".equals(intent.command());
		}
		if ("fs".equals(intent.toolName())) {
			return "read".equals(intent.command()) || "list".equals(intent.command())
				|| "exists".equals(intent.command());
		}
		return false;
	}

	/** POST_AI_TOOL：修改后验证类工具（compile/test/build/diff_check 等明确验证动作）。 */
	private static boolean isPostAiTool(NaturalGoalClassifier.StepIntent intent) {
		if (intent.kind() != NaturalGoalClassifier.Kind.TOOL) {
			return false;
		}
		if ("maven".equals(intent.toolName()) || "npm".equals(intent.toolName())
				|| "pnpm".equals(intent.toolName())) {
			return "compile".equals(intent.command()) || "test".equals(intent.command())
				|| "build".equals(intent.command());
		}
		if ("validation".equals(intent.toolName())) {
			return "diff_check".equals(intent.command());
		}
		return false;
	}

	/**
	 * TOOL-AI-ARTIFACT-HANDOFF-FIX-V1：PRE_AI_TOOL 的 producer artifact 声明。
	 * 名称遵循最小约定：search→search-results、fs.read→source-context，其余按 tool.command。
	 */
	private static ExpectedArtifact preAiExpectedArtifact(NaturalGoalClassifier.StepIntent intent) {
		if ("search".equals(intent.toolName()) && "search".equals(intent.command())) {
			return new ExpectedArtifact("search-results", "search.results", "text/plain", true, 1);
		}
		if ("fs".equals(intent.toolName()) && "read".equals(intent.command())) {
			return new ExpectedArtifact("source-context", "source.context", "text/plain", true, 1);
		}
		return new ExpectedArtifact(intent.toolName() + "-" + intent.command(),
			intent.toolName() + "." + intent.command(), "text/plain", true, 1);
	}

	/**
	 * Builds a classified plan from the natural language step intents: an AI
	 * code step (when the goal implies code changes), deterministic tool steps
	 * and human gates in occurrence order. Tool steps never submit an AI job.
	 * TOOL-AI-ARTIFACT-HANDOFF-FIX-V1：READ_WRITE mixed plans are re-ordered by
	 * execution phase (PRE_AI_TOOL → AI_CHANGE → POST_AI_TOOL → SYSTEM) instead
	 * of goal keyword order, and PRE_AI tools declare expected artifacts that
	 * the AI change step consumes via inputArtifacts (producer/consumer contract).
	 */
	private PlanDraft naturalPlan(PlanningRequest request,
			List<NaturalGoalClassifier.StepIntent> intents) {
		Map<String, Object> input = request.structuredInput();
		String workspace = text(input, "workspace", null);
		// READ-ONLY-TASK-ROUTING-FIX：naturalPlan 必须感知 executionMode。
		// READ_ONLY 目标的 AI step 不要求 workspace change、不产出 code artifacts，
		// 结果以 Analysis/Artifact/Report 完成（与单步只读分支同语义）。
		boolean readWrite = "READ_WRITE".equals(request.metadata().get("executionMode"));
		AgentAssignment coder = new AgentAssignment("coder", List.of("coding", "git"), List.of());
		Map<String, Object> toolParameters = new LinkedHashMap<>();
		if (workspace != null && !workspace.isBlank()) {
			toolParameters.put("workingDirectory", workspace);
		}
		toolParameters.put("timeoutSeconds", 300);

		List<PlanStep> steps = new java.util.ArrayList<>();
		List<Dependency> dependencies = new java.util.ArrayList<>();
		String previousId = null;
		int index = 1;
		// PLANNER-PIPELINE-CONSOLIDATION-V1：mixed plan（AI+TOOL 并存）统一按执行阶段重排，
		// 不区分 READ_ONLY/READ_WRITE。
		List<NaturalGoalClassifier.StepIntent> orderedIntents = orderByExecutionPhase(
			request, intents);
		// PRE_AI 步骤已声明的 artifact（producer 侧），AI_CHANGE 通过 inputArtifacts 消费。
		List<ArtifactReference> preAiArtifacts = new java.util.ArrayList<>();
		List<String> preAiStepIds = new java.util.ArrayList<>();
		for (NaturalGoalClassifier.StepIntent intent : orderedIntents) {
			String id = "step-" + index;
			// SELF-HOSTING-GATE-BLOCKER-02-FIX：Execution/Validation 职责分离——
			// 普通 coding goal 提到测试但无显式测试类时，不生成必然被 Scheduler
			// fail-closed 拒绝的 targeted maven test step（测试范围交给 Validation Center）；
			// 显式测试类（如 "运行 V1FinalGateSmokeTest.java"）仍生成 targeted step。
			if (intent.kind() == NaturalGoalClassifier.Kind.TOOL
					&& "maven".equals(intent.toolName()) && "test".equals(intent.command())
					&& NaturalGoalClassifier.extractTestTarget(request.goal()).isEmpty()) {
				continue;
			}
			PlanStep step = switch (intent.kind()) {
				case AI -> {
					// READ-ONLY-ANALYST-AGENT-V1：README_ONLY AI_STEP（analysis/synthesis）
					// 统一分配 analyst（与 project-analysis 短路路径同一 selection 逻辑，
					// 消除两套 agent 分配）；README_WRITE AI_CHANGE 仍用 coder。
					AgentAssignment aiAssignment = readWrite
						? coder
						: selectReadOnlyAnalyst(request.snapshot());
					// STRUCTURED-CODE-CHANGE-EXECUTOR-V1：README_WRITE 代码生成 AI_STEP 只
					// 输出 CodeChangeProposal（只读 sandbox，不修改文件、不调用写工具）；
					// requiresWorkspaceChange 移到 AI 之后的 patch.apply TOOL_STEP。
					Map<String, Object> aiParameters = readWrite
						? Map.of("sandbox", "read-only", "outputSchema", "code-change-proposal")
						: Map.of("sandbox", "read-only");
					// READ-ONLY project-analysis 只接受严格 Analysis JSON 最终产物。
					// EXPECTED_ARTIFACT_UNSUPPORTED_BY_EXECUTOR。
					List<ExpectedArtifact> aiArtifacts = readWrite
						? List.of(new ExpectedArtifact("code-change-proposal",
							"code-change-proposal.json", "application/json", true, 1))
						: List.of(new ExpectedArtifact("analysis-result", "analysis-result.json",
							"application/json", true, 1));
					// PLANNER-PIPELINE-CONSOLIDATION-V1：AI_STEP 统一消费前序 PRE_AI 工具产物
					// （producer/consumer contract），README_ONLY 与 READ_WRITE 一致；
					// 纯 AI plan（preAiArtifacts 为空）保持 inputArtifacts 为空。
					List<ArtifactReference> aiInputs = List.copyOf(preAiArtifacts);
					yield new PlanStep(id, "Modify code", request.goal(),
						StepStatus.PLANNED, aiAssignment, aiParameters,
						aiInputs, null, null, Map.of(), aiArtifacts,
						RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
						StepExecutionType.AI_STEP);
				}
				case TOOL -> {
					Map<String, Object> toolArgs = new LinkedHashMap<>();
					toolArgs.put("command", intent.command());
					// V1 Final Gate: MAVEN test step 必须带显式测试类目标（targeted test），
					// 无法可靠提取时由执行层 fail closed，绝不默认全量 mvn test
					if ("maven".equals(intent.toolName()) && "test".equals(intent.command())) {
						NaturalGoalClassifier.extractTestTarget(request.goal())
							.ifPresent(target -> toolArgs.put("testClass", target));
					}
					// TOOL-FIRST-ROUTING-V1：fs.exists 需要显式路径，提取不到时 fail closed。
					if ("fs".equals(intent.toolName()) && "exists".equals(intent.command())) {
						String path = NaturalGoalClassifier.extractPath(request.goal())
							.orElseThrow(() -> new IllegalArgumentException(
								"fs.exists requires an explicit path target in the goal"));
						toolArgs.put("args", List.of(path));
					}
					// TOOL-FIRST-CODE-NAVIGATION-V1：fs.list 需要显式目录，fs.read 需要显式文件。
					if ("fs".equals(intent.toolName()) && "list".equals(intent.command())) {
						String path = NaturalGoalClassifier.extractListPath(request.goal())
							.orElseThrow(() -> new IllegalArgumentException(
								"fs.list requires an explicit directory target in the goal"));
						toolArgs.put("args", List.of("list", path));
					}
					if ("fs".equals(intent.toolName()) && "read".equals(intent.command())) {
						String path = NaturalGoalClassifier.extractReadPath(request.goal())
							.orElseThrow(() -> new IllegalArgumentException(
								"fs.read requires an explicit file target in the goal"));
						toolArgs.put("args", List.of("read", path));
					}
					// TOOL-FIRST-CODE-NAVIGATION-V1：search 需要关键词，find 需要文件名 pattern。
					if ("search".equals(intent.toolName()) && "search".equals(intent.command())) {
						String term = NaturalGoalClassifier.extractSearchTerm(request.goal())
							.orElseThrow(() -> new IllegalArgumentException(
								"search requires an explicit term in the goal"));
						toolArgs.put("args", List.of("search", term));
					}
					if ("search".equals(intent.toolName()) && "find".equals(intent.command())) {
						String pattern = NaturalGoalClassifier.extractFindPattern(request.goal())
							.orElseThrow(() -> new IllegalArgumentException(
								"find requires an explicit filename pattern in the goal"));
						toolArgs.put("args", List.of("find", pattern));
					}
					// TOOL-AI-ARTIFACT-HANDOFF-FIX-V1：HTTP_HEALTH 需要显式 URL，提取不到时 fail closed。
					if ("http".equals(intent.toolName()) && "health".equals(intent.command())) {
						String url = NaturalGoalClassifier.extractUrl(request.goal())
							.orElseThrow(() -> new IllegalArgumentException(
								"http health requires an explicit URL in the goal"));
						toolArgs.put("url", url);
					}
					// TOOL-AI-ARTIFACT-HANDOFF-FIX-V1：PRE_AI_TOOL 声明 producer artifact，
					// 供 AI_CHANGE 通过 inputArtifacts 消费（search.results / source.context）。
					boolean preAi = isPreAiTool(intent);
					List<ExpectedArtifact> toolArtifacts = preAi
						? List.of(preAiExpectedArtifact(intent)) : List.of();
					if (preAi) {
						preAiArtifacts.add(new ArtifactReference(id,
							toolArtifacts.get(0).type(), toolArtifacts.get(0).name(),
							toolArtifacts.get(0).name(), true));
						preAiStepIds.add(id);
					}
					yield new PlanStep(id, stepTitle(intent), stepTitle(intent),
						StepStatus.PLANNED, coder, Map.copyOf(toolParameters), List.of(),
						"deterministic", intent.toolName(), toolArgs, toolArtifacts,
						RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
						StepExecutionType.TOOL_STEP);
				}
				case HUMAN_GATE -> new PlanStep(id, "Human approval",
					"Waiting for human approval", StepStatus.PLANNED, coder, Map.of(),
					List.of(), null, null, Map.of(), List.of(), RetryPolicy.noRetry(),
					FailurePolicy.STOP_PLAN, false, null, false,
					StepExecutionType.HUMAN_GATE);
			};
			// TOOL-AI-ARTIFACT-HANDOFF-FIX-V1：AI_CHANGE 必须显式依赖所有 PRE_AI_TOOL
			// （PlanValidator 要求 inputArtifacts 引用对应的 dependency 边，且 AI 需要
			// 在 PRE_AI 成功后才能消费其 artifact）。保持链式依赖不变。
			// PLAN-DEPENDENCY-DEDUP-FIX-V1：统一走 addDependency 合并，杜绝同一 from/to
			// 重复添加（AI 紧邻最后一个 PRE_AI 时 previousId 与 preAiStepIds 重叠 →
			// DEPENDENCY_DUPLICATE:step-2->step-3，task-6957a70b 实证）。
			if (step.executionType() == StepExecutionType.AI_STEP && !preAiStepIds.isEmpty()) {
				for (String preAiStepId : preAiStepIds) {
					addDependency(dependencies, preAiStepId, id, true);
				}
			}
			if (previousId != null) {
				addDependency(dependencies, previousId, id, false);
			}
			previousId = id;
			steps.add(step);
			index++;
			// STRUCTURED-CODE-CHANGE-EXECUTOR-V1：README_WRITE 的 AI_STEP 之后插入确定性
			// patch.apply TOOL_STEP——消费 AI 的 code-change-proposal artifact（required），
			// requiresWorkspaceChange=true（写入只由确定性工具完成，模型不再碰写通道）。
			if (readWrite && step.executionType() == StepExecutionType.AI_STEP) {
				String patchId = "step-" + index + "-patch";
				PlanStep patchStep = new PlanStep(patchId, "Apply code change proposal",
					"Deterministically apply the CodeChangeProposal produced by the AI step",
					StepStatus.PLANNED, coder, Map.copyOf(toolParameters),
					List.of(new ArtifactReference(id, "code-change-proposal",
						"code-change-proposal.json", "proposal", true)),
					"deterministic", "patch", Map.of("command", "apply"),
					coderExpectedArtifacts(), RetryPolicy.noRetry(),
					FailurePolicy.STOP_PLAN, false, null, true, StepExecutionType.TOOL_STEP);
				addDependency(dependencies, id, patchId, true);
				steps.add(patchStep);
				previousId = patchId;
				index++;
			}
		}
		// Real system bookkeeping: every natural plan ends with a SYSTEM_STEP
		// that records the run deterministically (never an AI job).
		String bookkeepingId = "step-bookkeeping";
		PlanStep bookkeeping = new PlanStep(bookkeepingId, "Record run bookkeeping",
			"Persist a deterministic bookkeeping record for this run",
			StepStatus.PLANNED, coder, Map.of("action", "run-bookkeeping"), List.of(),
			null, null, Map.of(), List.of(), RetryPolicy.noRetry(),
			FailurePolicy.STOP_PLAN, false, null, false, StepExecutionType.SYSTEM_STEP);
		if (previousId != null) {
			addDependency(dependencies, previousId, bookkeepingId, false);
		}
		steps.add(bookkeeping);
		Map<String, Object> metadata = new LinkedHashMap<>(request.metadata());
		metadata.put("validationProfile",
			StepClassifier.validationProfile(request.goal(), input).name());
		if (workspace != null && !workspace.isBlank()) {
			metadata.put("workspacePath", workspace);
		}
		PlanSnapshot snapshot = request.snapshot() == null ? null
			: new PlanSnapshot(request.snapshot().agents(), request.snapshot().capabilities(),
				request.snapshot().tools(), request.snapshot().executors(),
				request.snapshot().policyVersion(), Map.copyOf(metadata));
		return new PlanDraft("plan-" + request.requestId(), 1, request.goal(), steps,
			dependencies, snapshot, name(), request.model(), request.promptVersion(),
			Map.copyOf(metadata));
	}

	private String stepTitle(NaturalGoalClassifier.StepIntent intent) {
		if ("maven".equals(intent.toolName())) {
			return "compile".equals(intent.command()) ? "Compile" : "Run targeted tests";
		}
		if ("npm".equals(intent.toolName())) {
			return "build".equals(intent.command()) ? "Frontend build" : "Frontend tests";
		}
		if ("git".equals(intent.toolName())) {
			return "git " + intent.command();
		}
		if ("validation".equals(intent.toolName())) {
			return "git diff --check";
		}
		if ("fs".equals(intent.toolName())) {
			if ("list".equals(intent.command())) {
				return "List directory";
			}
			if ("read".equals(intent.command())) {
				return "Read file";
			}
			return "Check file existence";
		}
		if ("search".equals(intent.toolName())) {
			return "find".equals(intent.command()) ? "Find file" : "Search";
		}
		return "Health check";
	}

	/**
	 * A code-change toolchain plan: one AI step to change the code, then
	 * deterministic compile and targeted-test steps. The tool steps carry
	 * structured metadata the deterministic executor consumes directly and
	 * never submit an AI job.
	 */
	private PlanDraft toolchainPlan(PlanningRequest request) {
		Map<String, Object> input = request.structuredInput();
		String workspace = text(input, "workspace", null);
		AgentAssignment coder = new AgentAssignment("coder", List.of("coding", "git"), List.of());

		Map<String, Object> compileParameters = new LinkedHashMap<>();
		Map<String, Object> testParameters = new LinkedHashMap<>();
		if (workspace != null && !workspace.isBlank()) {
			compileParameters.put("workingDirectory", workspace);
			testParameters.put("workingDirectory", workspace);
		}
		compileParameters.put("timeoutSeconds", 300);
		testParameters.put("timeoutSeconds", 300);

		// STRUCTURED-CODE-CHANGE-EXECUTOR-V1：fix-code 改为 proposal 模式（只读、产
		// CodeChangeProposal），随后由确定性 apply-patch TOOL_STEP 写入 worktree。
		PlanStep fixCode = new PlanStep("fix-code", "Modify code", request.goal(),
			StepStatus.PLANNED, coder,
			Map.of("sandbox", "read-only", "outputSchema", "code-change-proposal"),
			List.of(), null, null, Map.of(),
			List.of(new ExpectedArtifact("code-change-proposal",
				"code-change-proposal.json", "application/json", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.AI_STEP);
		PlanStep applyPatch = new PlanStep("apply-patch", "Apply code change proposal",
			"Deterministically apply the CodeChangeProposal produced by the AI step",
			StepStatus.PLANNED, coder, Map.copyOf(compileParameters),
			List.of(new ArtifactReference("fix-code", "code-change-proposal",
				"code-change-proposal.json", "proposal", true)),
			"deterministic", "patch", Map.of("command", "apply"),
			coderExpectedArtifacts(), RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN,
			false, null, true, StepExecutionType.TOOL_STEP);
		PlanStep compile = new PlanStep("compile", "Compile", "Compile the modified code",
			StepStatus.PLANNED, coder, Map.copyOf(compileParameters), List.of(),
			"deterministic", "maven", Map.of("command", "compile"), List.of(),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.TOOL_STEP);
		Map<String, Object> testArgs = new LinkedHashMap<>();
		testArgs.put("command", "test");
		testArgs.put("profile", "FAST");
		// SELF-HOSTING-GATE-BLOCKER-02-FIX：toolchain plan 只在有显式测试类时生成
		// targeted maven test step；无显式测试类的普通 coding 任务不生成无效 step，
		// 测试范围交给 Validation Center（Execution/Validation 职责分离）。
		Optional<String> testTarget = NaturalGoalClassifier.extractTestTarget(request.goal());
		testTarget.ifPresent(target -> testArgs.put("testClass", target));
		PlanStep test = new PlanStep("test", "Run targeted tests",
			"Run the targeted tests for the change", StepStatus.PLANNED, coder,
			Map.copyOf(testParameters), List.of(), "deterministic", "maven",
			testArgs, List.of(), RetryPolicy.noRetry(),
			FailurePolicy.STOP_PLAN, false, null, false, StepExecutionType.TOOL_STEP);

		List<PlanStep> steps = new java.util.ArrayList<>(List.of(fixCode, applyPatch, compile));
		List<Dependency> dependencies = new java.util.ArrayList<>(
			List.of(new Dependency("fix-code", "apply-patch", true),
				new Dependency("apply-patch", "compile", false)));
		if (testTarget.isPresent()) {
			steps.add(test);
			dependencies.add(new Dependency("compile", "test", false));
		}
		Map<String, Object> metadata = new LinkedHashMap<>(request.metadata());
		metadata.put("validationProfile", StepClassifier.validationProfile(input).name());
		if (workspace != null && !workspace.isBlank()) {
			metadata.put("workspacePath", workspace);
		}
		PlanSnapshot snapshot = request.snapshot() == null ? null
			: new PlanSnapshot(request.snapshot().agents(), request.snapshot().capabilities(),
				request.snapshot().tools(), request.snapshot().executors(),
				request.snapshot().policyVersion(), Map.copyOf(metadata));
		return new PlanDraft("plan-" + request.requestId(), 1, request.goal(),
			List.copyOf(steps), List.copyOf(dependencies), snapshot, name(),
			request.model(), request.promptVersion(), Map.copyOf(metadata));
	}

	private PlanDraft projectAnalysisPlan(PlanningRequest request) {
		// READ-ONLY-ANALYST-AGENT-V1：project-analysis 与自然语言 READ_ONLY AI_STEP
		// 共用同一 analyst selection（单一分配逻辑，不保留两套）。
		AgentAssignment assignment = selectReadOnlyAnalyst(request.snapshot());
		String filename = sourceFilename(request.goal());
		PlanStep search = new PlanStep("search-source", "Find relevant source", request.goal(),
			StepStatus.PLANNED, assignment, Map.of(), List.of(), "deterministic", "search",
			Map.of("command", "find", "args", List.of("find", filename)),
			List.of(new ExpectedArtifact("search-results", "search.results", "text/plain", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.TOOL_STEP);
		PlanStep read = new PlanStep("read-source", "Read relevant source", request.goal(),
			StepStatus.PLANNED, assignment, Map.of(),
			List.of(new ArtifactReference("search-source", "search-results", "search.results",
				"sourcePath", true)), "deterministic", "fs",
			Map.of("command", "read", "pathFromInput", "sourcePath"),
			List.of(new ExpectedArtifact("source-context", "source.context", "text/plain", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false, null, false,
			StepExecutionType.TOOL_STEP);
		PlanStep step = new PlanStep("analyze-project", "Analyze project", request.goal(),
			StepStatus.PLANNED, assignment,
			Map.of("sandbox", "read-only"), List.of(
				new ArtifactReference("search-source", "search-results", "search.results", "searchResults", true),
				new ArtifactReference("read-source", "source-context", "source.context", "sourceContext", true)), null, null, Map.of(),
			List.of(new ExpectedArtifact("analysis-result", "analysis-result.json", "application/json",
				true, 1)), RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false);
		return new PlanDraft("plan-" + request.requestId(), 1, request.goal(), List.of(search, read, step),
			List.of(new Dependency("search-source", "read-source", true),
				new Dependency("search-source", "analyze-project", true),
				new Dependency("read-source", "analyze-project", true)), request.snapshot(), name(), request.model(), request.promptVersion(),
			request.metadata());
	}

	private String sourceFilename(String goal) {
		java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(
			"([A-Za-z_$][\\w$]*\\.(?:java|kt|ts|tsx|js|jsx|vue|py|go|rs))").matcher(goal == null ? "" : goal);
		return matcher.find() ? matcher.group(1) : "*.java";
	}

	/**
	 * READ-ONLY-ANALYST-AGENT-V1：统一 READ_ONLY analysis agent selection。
	 * 从 snapshot 中选择 analysis capability + read-only permission + 非 mock executor
	 * 的启用 agent（analyst profile，见 agents.yaml）；找不到时 fail-closed
	 * （assignment 无 agentName，由 PlanValidator/ExecutablePlanGuard 拒绝）。
	 */
	private static AgentAssignment selectReadOnlyAnalyst(PlanSnapshot snapshot) {
		PlanSnapshot.AgentSnapshot analyst = snapshot == null ? null
			: snapshot.agents().stream()
				.filter(PlanSnapshot.AgentSnapshot::enabled)
				.filter(agent -> agent.capabilities().contains("analysis"))
				.filter(agent -> !"mock".equals(agent.executor()))
				.filter(agent -> "read-only".equals(agent.permissionLevel()))
				.findFirst().orElse(null);
		return analyst == null
			? new AgentAssignment(null, List.of("analysis", "read-only"), List.of())
			: new AgentAssignment(analyst.name(), List.of("analysis", "read-only"), List.of());
	}

	private PlanDraft multiStepPlan(PlanningRequest request) {
		Map<String, Object> input = request.structuredInput();
		String browserUrl = text(input, "browserUrl", "https://example.com");
		String sourcePath = text(input, "sourcePath", "README.md");
		String toolProvider = text(input, "toolProvider", "filesystem");
		String toolName = text(input, "toolName", "read_text_file");
		Map<String, Object> toolArguments = objectMap(input.get("toolArguments"));
		if (toolArguments.isEmpty()) toolArguments = Map.of("path", sourcePath);

		PlanStep browser = new PlanStep("browser-inspect", "Inspect login page",
			"Open the target page and capture its observable state.", StepStatus.PLANNED,
			new AgentAssignment("browser-agent", List.of("browser"), List.of()),
			Map.of("browser", Map.of("action", "navigate", "url", browserUrl,
				"screenshot", true)), List.of(), null, null, Map.of(),
			List.of(new ExpectedArtifact("screenshot", null, "image/png", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false);

		PlanStep inspectSource = new PlanStep("mcp-read", "Read relevant source",
			"Read only the explicitly selected project file through MCP.", StepStatus.PLANNED,
			new AgentAssignment("mcp-reader", List.of("tool", "read-only"), List.of()),
			Map.of(), List.of(new ArtifactReference("browser-inspect", "screenshot", null,
				"browserEvidence", true)), toolProvider, toolName, toolArguments,
			List.of(new ExpectedArtifact("mcp-text", null, "text/plain", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.STOP_PLAN, false);

		Map<String, Object> coding = new LinkedHashMap<>();
		coding.put("sandbox", "workspace-write");
		Object workspace = input.get("workspace");
		if (workspace instanceof String path && !path.isBlank()) {
			coding.put("workspace", path);
		}
		Object testCommand = input.get("testCommand");
		if (testCommand instanceof String command && !command.isBlank()) {
			coding.put("testCommand", command);
		}
		PlanStep coder = new PlanStep("code-fix", "Implement the fix", request.goal(),
			StepStatus.PLANNED,
			new AgentAssignment("coder", List.of("coding", "git"), List.of()),
			Map.of("coding", coding),
			List.of(
				new ArtifactReference("browser-inspect", "screenshot", null,
					"browserEvidence", true),
				new ArtifactReference("mcp-read", "mcp-text", null,
					"sourceContext", true)),
			null, null, Map.of(),
			coderExpectedArtifacts(),
			RetryPolicy.noRetry(), FailurePolicy.REQUEST_REPLAN, false, true);

		PlanStep tester = new PlanStep("browser-verify", "Verify the fix",
			"Run browser regression verification against the target page.", StepStatus.PLANNED,
			new AgentAssignment("tester", List.of("testing", "browser"), List.of()),
			Map.of("browser", Map.of("action", "navigate", "url", browserUrl,
				"screenshot", true)),
			List.of(new ArtifactReference("code-fix", "git-diff", "changes.patch",
				"codeChanges", true)), null, null, Map.of(),
			List.of(new ExpectedArtifact("screenshot", null, "image/png", true, 1)),
			RetryPolicy.noRetry(), FailurePolicy.REQUEST_REPLAN, false);

		List<Dependency> dependencies = List.of(
			new Dependency("browser-inspect", "mcp-read", true),
			new Dependency("browser-inspect", "code-fix", true),
			new Dependency("mcp-read", "code-fix", true),
			new Dependency("code-fix", "browser-verify", true));
		return new PlanDraft("plan-" + request.requestId(), 1, request.goal(),
			List.of(browser, inspectSource, coder, tester), dependencies, request.snapshot(),
			name(), request.model(), request.promptVersion(), request.metadata());
	}

	private List<ExpectedArtifact> coderExpectedArtifacts() {
		return List.of(CODER_RESULT);
	}

	/**
	 * PLAN-DEPENDENCY-DEDUP-FIX-V1：依赖合并规则。
	 * 同一 fromStepId -> toStepId 最多一条 Dependency；required=true 胜出：
	 * - 不存在 → 添加
	 * - 已存在 required=false，新请求 required=true → 升级为 required=true
	 * - 已存在 required=true → 保持（不降级）
	 * 修复 AI_STEP 紧邻最后一个 PRE_AI 时 previousId 与 preAiStepIds 重叠导致
	 * DEPENDENCY_DUPLICATE:step-2->step-3（task-6957a70b 实证）。
	 */
	static void addDependency(List<Dependency> dependencies, String from, String to,
			boolean required) {
		for (int i = 0; i < dependencies.size(); i++) {
			Dependency existing = dependencies.get(i);
			if (existing.fromStepId().equals(from) && existing.toStepId().equals(to)) {
				if (required && !existing.required()) {
					dependencies.set(i, new Dependency(from, to, true));
				}
				return;
			}
		}
		dependencies.add(new Dependency(from, to, required));
	}

	private String text(Map<String, Object> input, String key, String fallback) {
		Object value = input.get(key);
		return value instanceof String text && !text.isBlank() ? text : fallback;
	}

	private Map<String, Object> objectMap(Object value) {
		if (!(value instanceof Map<?, ?> source)) return Map.of();
		Map<String, Object> copy = new LinkedHashMap<>();
		for (Map.Entry<?, ?> entry : source.entrySet()) {
			if (entry.getKey() instanceof String key) copy.put(key, entry.getValue());
		}
		return Map.copyOf(copy);
	}

	@Override
	public PlanDraft replan(ReplanRequest request) {
		Map<String, Object> metadata = new java.util.LinkedHashMap<>(
			request.originalPlan().snapshot().plannerMetadata());
		metadata.put("replanRequestId", request.id());
		metadata.put("failureClassification", request.failureClassification().name());
		return new PlanDraft(request.originalPlanId(), request.originalPlanVersion() + 1,
			request.originalPlan().goal(), request.originalPlan().steps(),
			request.originalPlan().dependencies(), request.originalPlan().snapshot(), name(),
			metadataValue(metadata, "model"), metadataValue(metadata, "promptVersion"), metadata);
	}

	private String metadataValue(Map<String, Object> metadata, String key) {
		Object value = metadata.get(key);
		return value instanceof String text ? text : null;
	}
}
