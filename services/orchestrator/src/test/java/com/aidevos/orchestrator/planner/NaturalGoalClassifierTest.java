package com.aidevos.orchestrator.planner;

import com.aidevos.orchestrator.taskcenter.ExecutionMode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SELF-HOSTING-GATE-BLOCKER-01-FIX：
 * targeted test 提取必须 fail-closed——只有明确测试类才生成 testClass。
 */
class NaturalGoalClassifierTest {

	/** 1. 显式测试文件 → 提取正确测试类（保持既有行为） */
	@Test
	void explicitTestFileProducesTarget() {
		assertEquals("V1FinalGateSmokeTest",
			NaturalGoalClassifier.extractTestTarget(
				"新增 V1FinalGateSmokeTest.java 冒烟测试文件并运行对应测试").orElseThrow());
		assertEquals("FooServiceTest",
			NaturalGoalClassifier.extractTestTarget("运行 FooServiceTest").orElseThrow());
		assertEquals("PricingIT",
			NaturalGoalClassifier.extractTestTarget("执行 PricingIT.java").orElseThrow());
	}

	/** 2. 普通 coding goal → 无 testClass（不出现 WRIT/API 等伪目标） */
	@Test
	void ordinaryReadOnlyApiGoalProducesNoTestTarget() {
		String goal = "在 services/orchestrator 中增加一个只读 API：\n\nGET /api/system/version\n\n"
			+ "返回：\n{\n  \"name\": \"AI Dev OS\",\n  \"version\": \"v1\"\n}\n\n"
			+ "要求：\n- 不修改现有核心调度逻辑\n- 增加最小测试\n- 使用 READ_WRITE\n"
			+ "- FAST validation\n- 不自动 merge";
		assertTrue(NaturalGoalClassifier.extractTestTarget(goal).isEmpty(),
			"普通 coding goal 绝不产出伪 testClass");
		// 防回归：WRITE/EXIT/COMMIT 等普通英文词不得因 IT 后缀被误提取
		assertTrue(NaturalGoalClassifier.extractTestTarget("请 READ_WRITE 模式下修改").isEmpty());
		assertTrue(NaturalGoalClassifier.extractTestTarget("完成后退出 EXIT 状态").isEmpty());
		assertTrue(NaturalGoalClassifier.extractTestTarget("请提交 COMMIT 修改").isEmpty());
		assertTrue(NaturalGoalClassifier.extractTestTarget("增加一个 API 接口").isEmpty());
		assertTrue(NaturalGoalClassifier.extractTestTarget("在 services/orchestrator 中").isEmpty());
	}

	// ==================== READ-ONLY-TASK-ROUTING-FIX：goal→mode 推断 ====================

	/** 1. 明确只读目标（audit/盘点/禁止修改）→ READ_ONLY，即使文本含“修改”字样 */
	@Test
	void explicitReadOnlyGoalInfersReadOnlyMode() {
		assertEquals(ExecutionMode.READ_ONLY,
			NaturalGoalClassifier.inferExecutionMode(
				"RUNTIME-BLOCKING-POINT-AUDIT：只读盘点阻塞点，禁止修改任何代码"));
		assertEquals(ExecutionMode.READ_ONLY,
			NaturalGoalClassifier.inferExecutionMode(
				"Read-only audit of all long-blocking points; do not modify any code"));
		assertEquals(ExecutionMode.READ_ONLY,
			NaturalGoalClassifier.inferExecutionMode("诊断 CI polling 可靠性，不得修改代码"));
	}

	/** 2. code change 目标 → READ_WRITE（行为不变） */
	@Test
	void codeChangeGoalInfersReadWriteMode() {
		assertEquals(ExecutionMode.READ_WRITE,
			NaturalGoalClassifier.inferExecutionMode("修复 UserService 中的 bug 并编译"));
		assertEquals(ExecutionMode.READ_WRITE,
			NaturalGoalClassifier.inferExecutionMode("implement the migration"));
	}

	/** 3. 中性目标 → null（调用方按默认策略决策） */
	@Test
	void neutralGoalInfersNullMode() {
		assertEquals(null, NaturalGoalClassifier.inferExecutionMode("了解系统架构"));
		assertEquals(null, NaturalGoalClassifier.inferExecutionMode(null));
	}

	/** 4. 只读目标仍产出 AI 执行 intent（分析/盘点需要执行），但不因“修改”字样被当 code change */
	@Test
	void readOnlyGoalKeepsAiIntentButNeverCodeChangeSemantics() {
		var intents = NaturalGoalClassifier.classify(
			"只读盘点所有阻塞点，禁止修改任何代码");
		assertTrue(intents.stream()
			.anyMatch(i -> i.kind() == NaturalGoalClassifier.Kind.AI),
			"只读目标需要 AI 分析步骤");
	}

	/** 5. READ_ONLY/READ_WRITE 领域词不得单独决定 mode（MODE-ROUTING-PRIORITY-FIX） */
	@Test
	void readOnlyMentionIsDomainDescriptionNotModeDecision() {
		assertEquals(ExecutionMode.READ_WRITE,
			NaturalGoalClassifier.inferExecutionMode("修复 READ_ONLY routing 的优先级 bug"),
			"修复类 goal 中的 READ_ONLY 是领域描述，不得推断为 READ_ONLY");
		assertEquals(null,
			NaturalGoalClassifier.inferExecutionMode("检查 READ_ONLY routing 的任务"),
			"无强只读信号也无 code 信号 → 不推断（交给显式/默认决策）");
		assertEquals(null,
			NaturalGoalClassifier.inferExecutionMode("READ_ONLY task 的完成语义是什么"),
			"裸 READ_ONLY 字样不决定 mode");
	}
}
