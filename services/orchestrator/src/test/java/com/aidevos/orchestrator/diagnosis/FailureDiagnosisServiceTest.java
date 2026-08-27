package com.aidevos.orchestrator.diagnosis;

import java.time.Instant;
import java.util.List;

import com.aidevos.orchestrator.delivery.DeliveryFailureClass;
import com.aidevos.orchestrator.delivery.DeliveryPipeline;
import com.aidevos.orchestrator.delivery.DeliveryStage;
import com.aidevos.orchestrator.delivery.DeliveryStatus;
import com.aidevos.orchestrator.execution.ExecutionReport;
import com.aidevos.orchestrator.execution.query.ExecutionRecordDetail;
import com.aidevos.orchestrator.taskcenter.TaskRecord;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * V1 Failure Diagnosis 确定性规则测试（不调用 LLM / collector）。
 */
class FailureDiagnosisServiceTest {

	private static final Instant NOW = Instant.parse("2026-08-01T00:00:00Z");

	private final FailureDiagnosisService service = new FailureDiagnosisService(null);

	private ExecutionRecordDetail execution(String errorCode, String message, String output,
			Integer exitCode) {
		return new ExecutionRecordDetail("exec-1", "task-x", "coder", "codex", "FAILED",
			message, output, null, List.of(), "execution-1", "job-1", "run-1", "step-1",
			"attempt-1", "/home/user/repo", "sandbox", null, "ai-dev-os/task/task-x",
			"before", "after", exitCode, "thread-1", null, null, null, null, errorCode,
			message, "AI_STEP", "STANDARD", NOW, NOW);
	}

	private TaskRecord failedTask(String taskId, String error) {
		TaskRecord task = new TaskRecord(taskId, "T", "D");
		task.markFailed(error);
		return task;
	}

	private TaskFailureEvidence evidence(TaskRecord task, ExecutionRecordDetail execution,
			DeliveryPipeline pipeline) {
		return new TaskFailureEvidence(task, execution, pipeline, null, List.of());
	}

	@Test
	void invalidAnalysisFinalAnswerRequiresManualRecovery() {
		FailureDiagnosis diagnosis = service.diagnose(evidence(
			failedTask("task-analysis", "AI final answer required"),
			execution("AI_FINAL_ANSWER_REQUIRED",
				"AI final answer required: model output did not satisfy the Analysis Schema", null, 0), null));

		assertNotNull(diagnosis);
		assertEquals("AI_FINAL_ANSWER_REQUIRED", diagnosis.code());
		assertEquals(FailureCategory.MODEL, diagnosis.category());
		assertEquals(RecommendedAction.HUMAN_INTERVENTION, diagnosis.recommendedAction());
		assertFalse(diagnosis.retryable());
	}

	/** 3. 正常 Maven banner（from pom.xml）+ surefire 无匹配 → 不误判 WRONG_WORKING_DIRECTORY */
	@Test
	void normalPomBannerDoesNotDiagnoseWrongWorkingDirectory() {
		String output = "[INFO] Scanning for projects...\n"
			+ "[INFO] Building orchestrator 1.2.2\n"
			+ "[INFO]   from pom.xml\n"
			+ "[INFO] --- surefire:3.5.6:test (default-test) @ orchestrator ---\n"
			+ "[ERROR] BUILD FAILURE\n"
			+ "[ERROR] No tests matching pattern \"WRIT\" were executed!";
		TaskFailureEvidence evidence = evidence(failedTask("task-1", "BUILD FAILURE"),
			execution("BUILD_FAILED", "Maven build failed", output, 1), null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertNotNull(diagnosis);
		assertTrue(!"WRONG_WORKING_DIRECTORY".equals(diagnosis.code()),
			"普通 pom banner + BUILD FAILURE 不得误判 WRONG_WORKING_DIRECTORY，实际="
				+ diagnosis.code());
	}

	/** 4. 真实 Maven no-project 错误 → 仍判 WRONG_WORKING_DIRECTORY */
	@Test
	void realMissingPomStillDiagnosesWrongWorkingDirectory() {
		TaskFailureEvidence evidence = evidence(failedTask("task-1", "BUILD FAILURE"),
			execution("BUILD_FAILED", "Maven build failed",
				"[ERROR] The goal you specified requires a project to execute but there is no POM in this directory (/tmp/worktree). Please verify you invoked Maven from the correct directory.",
				1), null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertNotNull(diagnosis);
		assertEquals("WRONG_WORKING_DIRECTORY", diagnosis.code());
	}

	/** 1. Maven wrong working directory → BUILD_FAILED + WRONG_WORKING_DIRECTORY */
	@Test
	void mavenNoPomDiagnosesWrongWorkingDirectory() {
		TaskFailureEvidence evidence = evidence(failedTask("task-1", "BUILD FAILURE"),
			execution("BUILD_FAILED", "Maven build failed", "No POM in this directory. Please verify you invoked Maven from the correct directory.", 1),
			null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertNotNull(diagnosis);
		assertEquals("WRONG_WORKING_DIRECTORY", diagnosis.code());
		assertEquals("BUILD_FAILED", diagnosis.errorCode());
		assertEquals(FailureCategory.CONFIGURATION, diagnosis.category());
		assertEquals("Execution/Maven", diagnosis.stage());
		assertTrue(diagnosis.evidence().stream().anyMatch(item -> item.startsWith("workingDirectory=")));
		assertTrue(diagnosis.evidence().stream().anyMatch(item -> item.startsWith("exitCode=1")));
		assertEquals(RecommendedAction.RETRY, diagnosis.recommendedAction());
		assertTrue(diagnosis.retryable());
	}

	/** 2. analyst/default model missing → AGENT_DEFAULT_MODEL_MISSING */
	@Test
	void missingAgentDefaultModelDiagnosesAgentDefaultModelMissing() {
		TaskFailureEvidence evidence = evidence(failedTask("task-2", "Model resolution failed"),
			execution("MODEL_NOT_FOUND",
				"Model resolution failed: No model requested and the agent has no default model",
				null, null), null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertNotNull(diagnosis);
		assertEquals("AGENT_DEFAULT_MODEL_MISSING", diagnosis.code());
		assertEquals(FailureCategory.MODEL, diagnosis.category());
		assertEquals(RecommendedAction.FIX_CONFIGURATION, diagnosis.recommendedAction());
	}

	/** 3. MODE_CONFLICT → TASK_MODE_CONFLICT */
	@Test
	void modeConflictDiagnosesTaskModeConflict() {
		TaskFailureEvidence evidence = evidence(failedTask("task-3", "MODE_CONFLICT"),
			execution(null,
				"MODE_CONFLICT: READ_ONLY task cannot run CODE_GENERATION (write required).",
				null, null), null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertNotNull(diagnosis);
		assertEquals("TASK_MODE_CONFLICT", diagnosis.code());
		assertEquals(FailureCategory.CONFIGURATION, diagnosis.category());
		assertEquals(RecommendedAction.FIX_CONFIGURATION, diagnosis.recommendedAction());
	}

	/** 4. Delivery CI / PR reference failure → stage=CI + PERSISTED_REFERENCE_NOT_RESOLVABLE */
	@Test
	void ciPullRequestReferenceFailureDiagnosesPersistedReferenceNotResolvable() {
		DeliveryPipeline pipeline = new DeliveryPipeline("task-4", NOW);
		pipeline.bindCiRun("ci-1");
		pipeline.advanceTo(DeliveryStage.CI_CHECKING);
		pipeline.markFailed(DeliveryFailureClass.RECOVERABLE,
			"CI check failed: PullRequest not found: pr-abc-123");
		TaskFailureEvidence evidence = evidence(failedTask("task-4", "Delivery failed"),
			null, pipeline);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertNotNull(diagnosis);
		assertEquals("PERSISTED_REFERENCE_NOT_RESOLVABLE", diagnosis.code());
		assertEquals("CI", diagnosis.stage());
		assertEquals(FailureCategory.DELIVERY, diagnosis.category());
		assertTrue(diagnosis.evidence().stream().anyMatch(item -> item.contains("PullRequest not found")));
		assertEquals(RecommendedAction.RETRY, diagnosis.recommendedAction());
	}

	/** 5. WAITING_APPROVAL → no failure diagnosis */
	@Test
	void waitingApprovalIsNotAFailure() {
		DeliveryPipeline pipeline = new DeliveryPipeline("task-5", NOW);
		pipeline.bindQualityGate("gate-1");
		pipeline.advanceTo(DeliveryStage.QUALITY_GATE);
		pipeline.markWaitingApproval();
		TaskFailureEvidence evidence = evidence(failedTask("task-5", "waiting"), null, pipeline);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertNull(diagnosis, "正常人工 Gate 不得显示为失败");
	}

	/** 6. fingerprint：两个不同 taskId 的同类 Maven 错误 → fingerprint 相同 */
	@Test
	void fingerprintIsStableAcrossTasksForSameError() {
		TaskFailureEvidence first = evidence(failedTask("task-a", "BUILD FAILURE"),
			execution("BUILD_FAILED", "Maven build failed", "No POM in this directory.", 1), null);
		TaskFailureEvidence second = evidence(failedTask("task-b", "BUILD FAILURE"),
			execution("BUILD_FAILED", "Maven build failed", "No POM in this directory.", 1), null);

		FailureDiagnosis d1 = service.diagnose(first);
		FailureDiagnosis d2 = service.diagnose(second);

		assertNotNull(d1);
		assertNotNull(d2);
		assertEquals(d1.fingerprint(), d2.fingerprint(),
			"同类错误在不同 task 必须产生相同 fingerprint");
		assertEquals(16, d1.fingerprint().length());
	}

	/** A. EXECUTOR_FAILED + 401 Unauthorized + Authentication Fails → PROVIDER_AUTHENTICATION_FAILED */
	@Test
	void providerAuthenticationFailureDiagnosesGenericRule() {
		TaskFailureEvidence evidence = evidence(failedTask("task-auth", "Provider error"),
			execution("EXECUTOR_FAILED", "unexpected status 401 Unauthorized",
				"Authentication Fails. Check provider/model endpoint credentials.", 1), null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertNotNull(diagnosis);
		assertEquals("PROVIDER_AUTHENTICATION_FAILED", diagnosis.code());
		assertEquals(FailureCategory.CONFIGURATION, diagnosis.category());
		assertEquals(RecommendedAction.FIX_CONFIGURATION, diagnosis.recommendedAction());
		// STRUCTURED-GENERATION-CREDENTIAL-CLOSED-LOOP-V1：凭据修正后可重试
		assertEquals(true, diagnosis.retryable());
		// evidence 提炼：HTTP status / 认证消息 / endpoint / exitCode
		assertTrue(diagnosis.evidence().stream().anyMatch(item -> item.contains("401")));
		assertTrue(diagnosis.evidence().stream().anyMatch(item ->
			item.contains("Unauthorized") || item.contains("Authentication")));
		assertTrue(diagnosis.evidence().stream().anyMatch(item -> item.startsWith("exitCode=1")));
	}

	/** STRUCTURED-GENERATION-CREDENTIAL-CLOSED-LOOP-V1：STRUCTURED_GENERATION_FAILED + 401 →
	 * 主诊断 PROVIDER_AUTHENTICATION_FAILED，stage=Code Generation，rootCause 不含密钥/URL 参数。 */
	@Test
	void structuredGeneration401DiagnosesProviderAuthenticationAtCodeGenerationStage() {
		TaskFailureEvidence evidence = evidence(failedTask("task-sg-auth", "TASK_FAILED"),
			execution("STRUCTURED_GENERATION_FAILED",
				"Structured generation failed: AI provider call failed: "
					+ "WWW-Authenticate header missing for response code 401",
				null, 0), null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertNotNull(diagnosis);
		assertEquals("PROVIDER_AUTHENTICATION_FAILED", diagnosis.code(),
			"401 时主诊断必须是具体认证错误");
		assertEquals("STRUCTURED_GENERATION_FAILED", diagnosis.errorCode(),
			"外层错误码保留 STRUCTURED_GENERATION_FAILED");
		assertEquals("Code Generation", diagnosis.stage(),
			"结构化生成认证失败阶段必须标注 Code Generation");
		assertEquals(FailureCategory.CONFIGURATION, diagnosis.category());
		assertEquals("AI provider authentication failed", diagnosis.summary());
		assertTrue(diagnosis.retryable(), "凭据修正后可重试");
		// rootCause 脱敏：不含密钥、Authorization header、URL 参数
		String rootCause = diagnosis.rootCause();
		assertFalse(rootCause.contains("sk-"), "rootCause 不得含密钥");
		assertFalse(rootCause.contains("Authorization"), "rootCause 不得含 Authorization header");
		assertFalse(rootCause.contains("api.deepseek.com"), "rootCause 不得含连接串");
		assertTrue(rootCause.contains("401"), "rootCause 说明 Provider 返回 401/403");
	}

	@Test
	void structuredProviderAccessDeniedUsesPermissionAndHumanIntervention() {
		FailureDiagnosis diagnosis = service.diagnose(evidence(
			failedTask("task-access", "Provider access denied"),
			execution("PROVIDER_ACCESS_DENIED",
				"Structured generation failed: AI provider returned HTTP 403", null, null), null));

		assertEquals("PROVIDER_ACCESS_DENIED", diagnosis.code());
		assertEquals(FailureCategory.PERMISSION, diagnosis.category());
		assertEquals(RecommendedAction.HUMAN_INTERVENTION, diagnosis.recommendedAction());
		assertFalse(diagnosis.retryable());
	}

	@Test
	void historicalUnknown403FailsClosedAsAccessDenied() {
		FailureDiagnosis diagnosis = service.diagnose(evidence(
			failedTask("task-old-403", "Provider forbidden"),
			execution("STRUCTURED_GENERATION_FAILED",
				"Structured generation failed: AI provider returned HTTP 403 Forbidden",
				null, null), null));

		assertEquals("PROVIDER_ACCESS_DENIED", diagnosis.code());
		assertEquals(FailureCategory.PERMISSION, diagnosis.category());
	}

	@Test
	void structuredProxyAuthenticationFailureIsNotProviderAuthentication() {
		FailureDiagnosis diagnosis = service.diagnose(evidence(
			failedTask("task-proxy", "Proxy authentication failed"),
			execution("PROXY_AUTHENTICATION_FAILED",
				"Structured generation failed: HTTP 407", null, null), null));

		assertEquals("PROXY_AUTHENTICATION_FAILED", diagnosis.code());
		assertEquals(FailureCategory.CONFIGURATION, diagnosis.category());
		assertEquals(RecommendedAction.HUMAN_INTERVENTION, diagnosis.recommendedAction());
		assertFalse(diagnosis.retryable());
	}

	@Test
	void structuredRateLimitAndTemporaryProviderFailureKeepRetrySemantics() {
		FailureDiagnosis rateLimit = service.diagnose(evidence(
			failedTask("task-429", "rate limited"),
			execution("RATE_LIMITED", "HTTP 429", null, null), null));
		FailureDiagnosis temporary = service.diagnose(evidence(
			failedTask("task-503", "provider unavailable"),
			execution("TEMPORARY_PROVIDER_FAILURE", "HTTP 503", null, null), null));

		assertEquals(RecommendedAction.RETRY, rateLimit.recommendedAction());
		assertTrue(rateLimit.retryable());
		assertEquals(RecommendedAction.RETRY, temporary.recommendedAction());
		assertTrue(temporary.retryable());
	}

	/** B. taskError/errorMessage/message 重复 → evidence 去重，不出现三份相同长文本 */
	@Test
	void unknownEvidenceDeduplicatesRepeatedRawError() {
		String repeated = "Mystery error: widget exploded while applying flux capacitor";
		TaskFailureEvidence evidence = evidence(failedTask("task-dup", repeated),
			execution(null, repeated, repeated, 7), null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertNotNull(diagnosis);
		assertEquals("UNKNOWN", diagnosis.code());
		long occurrences = diagnosis.evidence().stream()
			.filter(item -> item.contains("Mystery error"))
			.count();
		assertEquals(1, occurrences, "同一原始错误不得重复展示三遍");
	}

	/** C2. 非 timeout 的 git push 失败不得误判 PUSH_TIMEOUT（ssh 认证失败 → 规则 8 DELIVERY_STAGE_FAILED） */
	@Test
	void nonTimeoutPushFailureIsNotPushTimeout() {
		DeliveryPipeline pipeline = new DeliveryPipeline("task-push-auth", NOW);
		pipeline.advanceTo(DeliveryStage.PUSHING);
		pipeline.markFailed(DeliveryFailureClass.RECOVERABLE,
			"Remote push failed: git push failed (exitCode=128): "
				+ "git@github.com: Permission denied (publickey)");
		TaskFailureEvidence evidence = evidence(failedTask("task-push-auth", "Delivery failed"),
			null, pipeline);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertNotNull(diagnosis);
		assertEquals("DELIVERY_STAGE_FAILED", diagnosis.code(),
			"非 timeout push 失败不得误判 PUSH_TIMEOUT");
		assertEquals("FAILED", diagnosis.stage());
		assertEquals(FailureCategory.DELIVERY, diagnosis.category());
	}

	/** C. PUSH-EVIDENCE-CLOSEOUT：push 超时 → PUSH_TIMEOUT（transient → RETRY_DELIVERY） */
	@Test
	void pushTimeoutDiagnosesPushTimeout() {
		DeliveryPipeline pipeline = new DeliveryPipeline("task-push", NOW);
		pipeline.advanceTo(DeliveryStage.PUSHING);
		pipeline.markFailed(DeliveryFailureClass.TRANSIENT,
			"Remote push failed: git push failed (exitCode=-1): Command timed out after PT60S");
		TaskFailureEvidence evidence = evidence(failedTask("task-push", "Delivery failed"),
			null, pipeline);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertNotNull(diagnosis);
		assertEquals("PUSH_TIMEOUT", diagnosis.code());
		assertEquals("Push", diagnosis.stage());
		assertEquals(FailureCategory.DELIVERY, diagnosis.category());
		assertEquals(RecommendedAction.RETRY_DELIVERY, diagnosis.recommendedAction());
		assertTrue(diagnosis.retryable(), "timeout 属瞬时，必须 retryable");
		assertTrue(diagnosis.evidence().stream()
			.anyMatch(item -> item.contains("Command timed out after PT60S")),
			"timeout evidence 必须进入 diagnosis evidence");
	}

	// ==================== KNOWN-FAILURE-AND-DIAGNOSIS-HISTORY-V1 ====================

	private FailureDiagnosisService knownService(com.aidevos.orchestrator.audit.AuditService audit) {
		com.aidevos.orchestrator.diagnosis.InMemoryKnownFailureRepository repository =
			new com.aidevos.orchestrator.diagnosis.InMemoryKnownFailureRepository();
		KnownFailureService knownFailureService = new KnownFailureService(repository);
		knownFailureService.setAuditService(audit);
		FailureDiagnosisService diagnosed = new FailureDiagnosisService(null);
		diagnosed.setKnownFailureService(knownFailureService);
		return diagnosed;
	}

	private TaskFailureEvidence mavenEvidence(String taskId) {
		return evidence(failedTask(taskId, "BUILD FAILURE"),
			execution("BUILD_FAILED", "Maven build failed", "No POM in this directory.", 1), null);
	}

	/** 1. 第一次 diagnosis → 创建 KnownFailure → occurrenceCount=1 → knownFailure=false */
	@Test
	void firstDiagnosisCreatesKnownFailureWithCountOne() {
		FailureDiagnosisService diagnosed = knownService(com.aidevos.orchestrator.audit.AuditService.noop());

		FailureDiagnosis diagnosis = diagnosed.diagnose(mavenEvidence("task-1"));

		assertNotNull(diagnosis);
		assertEquals(false, diagnosis.knownFailure());
		assertEquals(1, diagnosis.occurrenceCount());
		assertNotNull(diagnosis.firstSeenAt());
		assertNotNull(diagnosis.lastSeenAt());
	}

	/** 2. 不同 taskId 同 fingerprint → 复用同一 KnownFailure → occurrenceCount=2 → knownFailure=true */
	@Test
	void secondTaskWithSameFingerprintReusesKnownFailure() {
		FailureDiagnosisService diagnosed = knownService(com.aidevos.orchestrator.audit.AuditService.noop());
		diagnosed.diagnose(mavenEvidence("task-1"));

		FailureDiagnosis second = diagnosed.diagnose(mavenEvidence("task-2"));

		assertNotNull(second);
		assertEquals(true, second.knownFailure());
		assertEquals(2, second.occurrenceCount());
	}

	/** 3. 同一个 task 重复 GET diagnosis → occurrenceCount 不增加 */
	@Test
	void repeatedDiagnosisForSameTaskDoesNotIncreaseCount() {
		FailureDiagnosisService diagnosed = knownService(com.aidevos.orchestrator.audit.AuditService.noop());
		diagnosed.diagnose(mavenEvidence("task-1"));
		diagnosed.diagnose(mavenEvidence("task-2")); // count=2

		for (int i = 0; i < 10; i++) {
			FailureDiagnosis again = diagnosed.diagnose(mavenEvidence("task-1"));
			assertEquals(2, again.occurrenceCount(), "同 task 重复诊断（如 UI 刷新）不得增加计数");
		}
	}

	/** 4. 同类错误含不同 UUID/path/timestamp → fingerprint 相同 */
	@Test
	void fingerprintIgnoresUuidPathAndTimestamp() {
		TaskFailureEvidence first = evidence(failedTask("task-a", "BUILD FAILURE"),
			execution("BUILD_FAILED", "Maven failed",
				"No POM in /tmp/task-11111111-2222-3333-4444-555555555555/repo at 2026-08-01T00:00:00Z", 1),
			null);
		TaskFailureEvidence second = evidence(failedTask("task-b", "BUILD FAILURE"),
			execution("BUILD_FAILED", "Maven failed",
				"No POM in /home/other-user/workspace/proj at 2026-08-02T12:00:00Z", 1),
			null);

		FailureDiagnosis d1 = service.diagnose(first);
		FailureDiagnosis d2 = service.diagnose(second);

		assertNotNull(d1);
		assertNotNull(d2);
		assertEquals(d1.fingerprint(), d2.fingerprint(),
			"不同 UUID/路径/时间戳的同类错误 fingerprint 必须一致");
	}

	/** 5. Timeline 有 STEP_FAILED/EXECUTION_FAILED → evidence 包含关键 timeline 事件，不含整份 */
	@Test
	void timelineEvidenceIncludesOnlyKeyFailureEvents() {
		com.aidevos.orchestrator.timeline.TimelineService timeline =
			mock(com.aidevos.orchestrator.timeline.TimelineService.class);
		com.aidevos.orchestrator.taskcenter.TaskCenterService tasks =
			mock(com.aidevos.orchestrator.taskcenter.TaskCenterService.class);
		com.aidevos.orchestrator.execution.query.ExecutionRecordQueryService executions =
			mock(com.aidevos.orchestrator.execution.query.ExecutionRecordQueryService.class);
		com.aidevos.orchestrator.delivery.DeliveryPipelineService delivery =
			mock(com.aidevos.orchestrator.delivery.DeliveryPipelineService.class);
		com.aidevos.orchestrator.plan.run.PlanRunRepository planRuns =
			mock(com.aidevos.orchestrator.plan.run.PlanRunRepository.class);
		when(tasks.getTask("task-t")).thenReturn(java.util.Optional.of(failedTask("task-t", "x")));
		when(executions.getAll(any(), any())).thenReturn(List.of());
		when(timeline.timeline("task-t")).thenReturn(new com.aidevos.orchestrator.timeline.UnifiedTimeline(
			"TASK", "task-t", List.of(
				new com.aidevos.orchestrator.timeline.TimelineEventDTO("e1", "STEP_SUCCEEDED",
					"STEP", "s1", "SUCCESS", "ok", NOW),
				new com.aidevos.orchestrator.timeline.TimelineEventDTO("e2", "STEP_FAILED",
					"STEP", "s1", "FAILED", "Maven build failed", NOW),
				new com.aidevos.orchestrator.timeline.TimelineEventDTO("e3", "EXECUTION_FAILED",
					"EXECUTION", "e1", "FAILED", "executor failed", NOW),
				new com.aidevos.orchestrator.timeline.TimelineEventDTO("e4", "STEP_FAILED",
					"STEP", "s2", "FAILED", "Maven build failed", NOW))));
		FailureEvidenceCollector collector = new FailureEvidenceCollector(tasks, executions,
			delivery, planRuns, timeline);

		TaskFailureEvidence evidence = collector.collect("task-t");

		// STEP_FAILED 去重后 1 条 + EXECUTION_FAILED 1 条 = 2 条；成功事件不进入
		assertEquals(2, evidence.timelineEvidence().size());
		assertTrue(evidence.timelineEvidence().stream().anyMatch(item -> item.startsWith("STEP_FAILED")));
		assertTrue(evidence.timelineEvidence().stream().anyMatch(item -> item.startsWith("EXECUTION_FAILED")));
		assertTrue(evidence.timelineEvidence().stream().noneMatch(item -> item.contains("STEP_SUCCEEDED")));

		// diagnosis evidence 合并关键 timeline 事件
		FailureDiagnosis diagnosis = service.diagnose(evidence);
		assertNotNull(diagnosis);
		assertTrue(diagnosis.evidence().stream().anyMatch(item -> item.startsWith("STEP_FAILED")));
	}

	/** 6. 同一 task/fingerprint 重复 diagnosis → FAILURE_DIAGNOSED timeline event 只产生一次 */
	@Test
	void diagnosedEventEmittedOnlyOncePerTaskFingerprint() {
		com.aidevos.orchestrator.audit.InMemoryAuditRepository auditRepository =
			new com.aidevos.orchestrator.audit.InMemoryAuditRepository();
		com.aidevos.orchestrator.audit.AuditService audit =
			new com.aidevos.orchestrator.audit.AuditService(auditRepository);
		FailureDiagnosisService diagnosed = knownService(audit);

		diagnosed.diagnose(mavenEvidence("task-1"));
		diagnosed.diagnose(mavenEvidence("task-1"));
		diagnosed.diagnose(mavenEvidence("task-1"));

		long events = auditRepository.query(com.aidevos.orchestrator.audit.EventQuery.all()).stream()
			.filter(event -> event.type() == com.aidevos.orchestrator.audit.EventType.FAILURE_DIAGNOSED
				&& "task-1".equals(event.taskId()))
			.count();
		assertEquals(1, events, "同一 task/fingerprint 的 FAILURE_DIAGNOSED 事件只能产生一次");

		diagnosed.diagnose(mavenEvidence("task-2"));
		long total = auditRepository.query(com.aidevos.orchestrator.audit.EventQuery.all()).stream()
			.filter(event -> event.type() == com.aidevos.orchestrator.audit.EventType.FAILURE_DIAGNOSED)
			.count();
		assertEquals(2, total, "新 task 计入时再产生一次事件");
	}

	// ==================== FAILURE-DIAGNOSTICS-V1：错误详情透传 / 新规则 / 脱敏 ====================

	@Test
	void unknownDiagnosisPassesThroughRealErrorCodeAndMessageAsRootCause() {
		TaskFailureEvidence evidence = evidence(failedTask("task-1", "TASK_FAILED"),
			execution("SOME_NEW_ERROR_CODE", "something failed badly: detail xyz",
				null, 1), null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertEquals("UNKNOWN", diagnosis.code());
		assertEquals("SOME_NEW_ERROR_CODE", diagnosis.errorCode());
		assertTrue(diagnosis.rootCause().contains("SOME_NEW_ERROR_CODE"),
			"rootCause 必须含真实错误码: " + diagnosis.rootCause());
		assertTrue(diagnosis.rootCause().contains("something failed badly: detail xyz"),
			"rootCause 必须透传真实错误信息: " + diagnosis.rootCause());
	}

	@Test
	void invalidCodeChangeProposalRuleHitsWithRootCause() {
		TaskFailureEvidence evidence = evidence(failedTask("task-2", "TASK_FAILED"),
			execution("INVALID_CODE_CHANGE_PROPOSAL",
				"proposal is not valid JSON: Unexpected character ('<')", null, 0), null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertEquals("INVALID_CODE_CHANGE_PROPOSAL", diagnosis.code());
		assertTrue(diagnosis.rootCause().contains("Unexpected character ('<'"),
			"rootCause 必须含解析错误详情: " + diagnosis.rootCause());
		assertEquals(RecommendedAction.RETRY, diagnosis.recommendedAction());
	}

	@Test
	void patchApplyFailedRuleHits() {
		TaskFailureEvidence evidence = evidence(failedTask("task-3", "TASK_FAILED"),
			execution("PATCH_APPLY_FAILED",
				"change rejected, oldText not found in src/main/java/Hello.java", null, -1), null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertEquals("PATCH_APPLY_FAILED", diagnosis.code());
		assertTrue(diagnosis.rootCause().contains("oldText not found"),
			"rootCause 必须含具体文件/匹配信息: " + diagnosis.rootCause());
	}

	// STRUCTURED-GENERATION-HTTP-PROXY-V1：connect timeout → NETWORK + 检查模型网络/代理后重试。
	@Test
	void structuredGenerationNetworkTimeoutDiagnosesNetworkCategory() {
		TaskFailureEvidence evidence = evidence(failedTask("task-sg-net", "TASK_FAILED"),
			execution("STRUCTURED_GENERATION_FAILED",
				"Structured generation failed: AI provider call failed: HTTP connect timed out",
				null, 0), null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertEquals("STRUCTURED_GENERATION_FAILED", diagnosis.code());
		assertEquals(FailureCategory.NETWORK, diagnosis.category(),
			"connect timeout 必须归类 NETWORK");
		assertEquals("Code Generation", diagnosis.stage(),
			"结构化生成失败阶段必须标注 Code Generation");
		assertEquals(RecommendedAction.CHECK_NETWORK_RETRY, diagnosis.recommendedAction(),
			"网络失败建议动作必须为检查模型网络/代理后重试");
		assertTrue(diagnosis.retryable());
		assertTrue(diagnosis.rootCause().contains("HTTP connect timed out"),
			"rootCause 必须透传真实超时信息: " + diagnosis.rootCause());
	}

	// STRUCTURED-GENERATION-HTTP-PROXY-V1：Provider 4xx/5xx（非网络）→ MODEL + RETRY。
	@Test
	void structuredGenerationProviderErrorDiagnosesModelCategory() {
		TaskFailureEvidence evidence = evidence(failedTask("task-sg-http", "TASK_FAILED"),
			execution("STRUCTURED_GENERATION_FAILED",
				"Structured generation failed: AI provider returned HTTP 503",
				null, 0), null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertEquals("STRUCTURED_GENERATION_FAILED", diagnosis.code());
		assertEquals(FailureCategory.MODEL, diagnosis.category(),
			"非网络类 Provider 失败归类 MODEL");
		assertEquals("Code Generation", diagnosis.stage());
		assertEquals(RecommendedAction.RETRY, diagnosis.recommendedAction());
	}

	@Test
	void workspacePreparationFailureRuleHits() {
		TaskFailureEvidence evidence = evidence(failedTask("task-4", "TASK_FAILED"),
			execution(null, "git worktree add failed: cannot create worktree", null, 1), null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertEquals("WORKSPACE_PREPARATION_FAILED", diagnosis.code());
		assertTrue(diagnosis.rootCause().contains("git worktree add failed"),
			"rootCause 必须含 Git 原始错误: " + diagnosis.rootCause());
	}

	@Test
	void exceptionTypeIsAttachedFromExecutionReport() {
		ExecutionReport report = new ExecutionReport();
		report.setExceptionType("java.lang.IllegalStateException");
		TaskFailureEvidence evidence = evidence(failedTask("task-5", "TASK_FAILED"),
			executionWithReport("SOME_NEW_ERROR_CODE", "boom", report), null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertEquals("java.lang.IllegalStateException", diagnosis.exceptionType(),
			"诊断必须携带原始异常类型");
	}

	@Test
	void sensitiveSecretsAreRedactedInDiagnosisOutput() {
		TaskFailureEvidence evidence = evidence(failedTask("task-6", "TASK_FAILED"),
			execution("SOME_NEW_ERROR_CODE",
				"connection failed: postgres://admin:secret123@host/db api_key=sk-abcdef123",
				null, 1), null);

		FailureDiagnosis diagnosis = service.diagnose(evidence);

		assertTrue(!diagnosis.rootCause().contains("secret123"),
			"连接串密码必须脱敏: " + diagnosis.rootCause());
		assertTrue(!diagnosis.rootCause().contains("sk-abcdef123"),
			"API key 必须脱敏: " + diagnosis.rootCause());
	}

	private ExecutionRecordDetail executionWithReport(String errorCode, String message,
			ExecutionReport report) {
		return new ExecutionRecordDetail("exec-1", "task-x", "coder", "codex", "FAILED",
			message, null, report, List.of(), "execution-1", "job-1", "run-1", "step-1",
			"attempt-1", "/home/user/repo", "sandbox", null, "ai-dev-os/task/task-x",
			"before", "after", 1, "thread-1", null, null, null, null, errorCode,
			message, "AI_STEP", "STANDARD", NOW, NOW);
	}
}
