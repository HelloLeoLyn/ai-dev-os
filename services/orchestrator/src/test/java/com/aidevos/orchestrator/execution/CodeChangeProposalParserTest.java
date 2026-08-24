package com.aidevos.orchestrator.execution;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * STRUCTURED-CODE-CHANGE-EXECUTOR-V1：CodeChangeProposalParser 结构校验测试。
 * 模型输出侧规则：summary 非空、changes 非空且受限、operation 枚举、
 * path 相对且无 '..'、oldText 按 operation 约束、newText 允许空串。
 */
class CodeChangeProposalParserTest {

	private static final String VALID = """
		{"summary":"修复欢迎语","changes":[
		  {"operation":"replace_text","path":"src/main/java/Hello.java",
		   "oldText":"Helo","newText":"Hello"},
		  {"operation":"create_file","path":"src/test/java/HelloTest.java",
		   "oldText":"","newText":"class HelloTest {}"}
		]}
		""";

	@Test
	void parsesValidProposal() {
		CodeChangeProposalParser.ParseResult result = CodeChangeProposalParser.parse(VALID);

		assertTrue(result.ok(), result.error());
		assertEquals("修复欢迎语", result.proposal().summary());
		assertEquals(2, result.proposal().changes().size());
		assertEquals(CodeChangeProposal.OP_REPLACE_TEXT, result.proposal().changes().get(0).operation());
		assertEquals(CodeChangeProposal.OP_CREATE_FILE, result.proposal().changes().get(1).operation());
		assertNotNull(result.canonicalJson());
	}

	@Test
	void acceptsMarkdownFencedJson() {
		CodeChangeProposalParser.ParseResult result =
			CodeChangeProposalParser.parse("```json\n" + VALID + "\n```");
		assertTrue(result.ok(), result.error());
	}

	@Test
	void rejectsEmptyOutput() {
		assertFalse(CodeChangeProposalParser.parse(null).ok());
		assertFalse(CodeChangeProposalParser.parse("   ").ok());
	}

	@Test
	void rejectsNonJson() {
		assertFalse(CodeChangeProposalParser.parse("I will modify the file").ok());
	}

	@Test
	void rejectsMissingSummary() {
		assertFalse(CodeChangeProposalParser.parse(
			"{\"changes\":[{\"operation\":\"replace_text\",\"path\":\"a.txt\","
				+ "\"oldText\":\"x\",\"newText\":\"y\"}]}").ok());
	}

	@Test
	void rejectsEmptyChanges() {
		assertFalse(CodeChangeProposalParser.parse(
			"{\"summary\":\"s\",\"changes\":[]}").ok());
	}

	@Test
	void rejectsUnsupportedOperation() {
		CodeChangeProposalParser.ParseResult result = CodeChangeProposalParser.parse(
			"{\"summary\":\"s\",\"changes\":[{\"operation\":\"run_shell\",\"path\":\"a.txt\","
				+ "\"oldText\":\"x\",\"newText\":\"y\"}]}");
		assertFalse(result.ok());
		assertTrue(result.error().contains("unsupported change operation"), result.error());
	}

	@Test
	void rejectsAbsolutePath() {
		CodeChangeProposalParser.ParseResult result = CodeChangeProposalParser.parse(
			"{\"summary\":\"s\",\"changes\":[{\"operation\":\"replace_text\","
				+ "\"path\":\"/etc/passwd\",\"oldText\":\"x\",\"newText\":\"y\"}]}");
		assertFalse(result.ok());
		assertTrue(result.error().contains("workspace-relative"), result.error());
	}

	@Test
	void rejectsParentTraversalPath() {
		CodeChangeProposalParser.ParseResult result = CodeChangeProposalParser.parse(
			"{\"summary\":\"s\",\"changes\":[{\"operation\":\"replace_text\","
				+ "\"path\":\"../secret.txt\",\"oldText\":\"x\",\"newText\":\"y\"}]}");
		assertFalse(result.ok());
		assertTrue(result.error().contains("'..'"), result.error());
	}

	@Test
	void rejectsReplaceTextWithEmptyOldText() {
		CodeChangeProposalParser.ParseResult result = CodeChangeProposalParser.parse(
			"{\"summary\":\"s\",\"changes\":[{\"operation\":\"replace_text\","
				+ "\"path\":\"a.txt\",\"oldText\":\"\",\"newText\":\"y\"}]}");
		assertFalse(result.ok());
		assertTrue(result.error().contains("non-empty oldText"), result.error());
	}

	@Test
	void rejectsCreateFileWithNonEmptyOldText() {
		CodeChangeProposalParser.ParseResult result = CodeChangeProposalParser.parse(
			"{\"summary\":\"s\",\"changes\":[{\"operation\":\"create_file\","
				+ "\"path\":\"a.txt\",\"oldText\":\"x\",\"newText\":\"y\"}]}");
		assertFalse(result.ok());
		assertTrue(result.error().contains("oldText"), result.error());
	}

	@Test
	void acceptsEmptyNewTextForCreateFile() {
		CodeChangeProposalParser.ParseResult result = CodeChangeProposalParser.parse(
			"{\"summary\":\"s\",\"changes\":[{\"operation\":\"create_file\","
				+ "\"path\":\"a.txt\",\"oldText\":\"\",\"newText\":\"\"}]}");
		assertTrue(result.ok(), result.error());
	}

	@Test
	void rejectsMissingNewText() {
		CodeChangeProposalParser.ParseResult result = CodeChangeProposalParser.parse(
			"{\"summary\":\"s\",\"changes\":[{\"operation\":\"replace_text\","
				+ "\"path\":\"a.txt\",\"oldText\":\"x\"}]}");
		assertFalse(result.ok());
		assertTrue(result.error().contains("newText"), result.error());
	}

	@Test
	void rejectsTooManyChanges() {
		StringBuilder builder = new StringBuilder("{\"summary\":\"s\",\"changes\":[");
		for (int i = 0; i <= CodeChangeProposalParser.MAX_CHANGES; i++) {
			if (i > 0) {
				builder.append(',');
			}
			builder.append("{\"operation\":\"replace_text\",\"path\":\"a")
				.append(i).append(".txt\",\"oldText\":\"x\",\"newText\":\"y\"}");
		}
		builder.append("]}");
		CodeChangeProposalParser.ParseResult result = CodeChangeProposalParser.parse(builder.toString());
		assertFalse(result.ok());
		assertTrue(result.error().contains("max changes"), result.error());
	}

	@Test
	void canonicalJsonRoundTrips() {
		CodeChangeProposalParser.ParseResult result = CodeChangeProposalParser.parse(VALID);
		assertTrue(result.ok());
		CodeChangeProposalParser.ParseResult again = CodeChangeProposalParser.parse(result.canonicalJson());
		assertTrue(again.ok());
		assertEquals(result.proposal().changes().size(), again.proposal().changes().size());
	}

	@Test
	void changesListIsImmutableCopy() {
		CodeChangeProposalParser.ParseResult result = CodeChangeProposalParser.parse(VALID);
		assertTrue(result.ok());
		List<CodeChangeProposal.Change> changes = result.proposal().changes();
		CodeChangeProposal proposal = new CodeChangeProposal("s", changes);
		assertEquals(2, proposal.changes().size());
	}
}
