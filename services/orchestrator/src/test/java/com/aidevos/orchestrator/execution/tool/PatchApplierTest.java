package com.aidevos.orchestrator.execution.tool;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * STRUCTURED-CODE-CHANGE-EXECUTOR-V1：PatchApplier 安全核心测试。
 * 覆盖：replace_text / create_file 正常路径、路径逃逸（绝对/../）、symlink 逃逸、
 * oldText 不存在/不唯一、非 UTF-8、多文件原子性（任一失败零写入）、无真实变更失败。
 */
class PatchApplierTest {

	@TempDir
	Path workdir;

	private void write(String relative, String content) throws Exception {
		Path target = workdir.resolve(relative);
		Files.createDirectories(target.getParent());
		Files.writeString(target, content, StandardCharsets.UTF_8);
	}

	private static String proposal(String... changeJson) {
		StringBuilder builder = new StringBuilder("{\"summary\":\"test\",\"changes\":[");
		for (int i = 0; i < changeJson.length; i++) {
			if (i > 0) {
				builder.append(',');
			}
			builder.append(changeJson[i]);
		}
		return builder.append("]}").toString();
	}

	private static String replace(String path, String oldText, String newText) {
		return "{\"operation\":\"replace_text\",\"path\":\"" + path + "\",\"oldText\":\""
			+ oldText + "\",\"newText\":\"" + newText + "\"}";
	}

	private static String create(String path, String newText) {
		return "{\"operation\":\"create_file\",\"path\":\"" + path
			+ "\",\"oldText\":\"\",\"newText\":\"" + newText + "\"}";
	}

	@Test
	void replacesUniqueTextInSingleFile() throws Exception {
		write("src/main/java/Hello.java", "public class Hello { String msg = \"Helo\"; }");

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal(replace("src/main/java/Hello.java", "Helo", "Hello")));

		assertTrue(result.success(), result.error());
		assertEquals("public class Hello { String msg = \"Hello\"; }",
			Files.readString(workdir.resolve("src/main/java/Hello.java")));
	}

	@Test
	void createsNewFile() throws Exception {
		write("src/main/java/Hello.java", "package x;");
		java.nio.file.Files.createDirectories(workdir.resolve("src/test/java"));

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal(create("src/test/java/HelloTest.java", "class HelloTest {}")));

		assertTrue(result.success(), result.error());
		assertEquals("class HelloTest {}",
			java.nio.file.Files.readString(workdir.resolve("src/test/java/HelloTest.java")));
	}

	@Test
	void createsEmptyFileWhenNewTextEmpty() throws Exception {
		write("pom.xml", "<project/>");

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal(create("EMPTY.txt", "")));

		assertTrue(result.success(), result.error());
		assertEquals("", Files.readString(workdir.resolve("EMPTY.txt")));
	}

	@Test
	void rejectsAbsolutePath() throws Exception {
		write("safe.txt", "content");

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal(replace("/etc/passwd", "root", "x")));

		assertFalse(result.success());
		assertTrue(result.error().contains("workspace-relative"), result.error());
	}

	@Test
	void rejectsParentTraversal() throws Exception {
		write("safe.txt", "content");

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal(replace("../outside.txt", "a", "b")));

		assertFalse(result.success());
		assertTrue(result.error().contains("'..'"), result.error());
	}

	@Test
	void rejectsSymlinkEscapeInParentDirectory() throws Exception {
		Path outside = Files.createTempDirectory("outside");
		Files.writeString(outside.resolve("victim.txt"), "Helo");
		Files.createDirectories(workdir.resolve("sub"));
		Files.createSymbolicLink(workdir.resolve("sub/link"), outside);

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal(replace("sub/link/victim.txt", "Helo", "Hello")));

		assertFalse(result.success());
		assertTrue(result.error().contains("path escapes workspace"), result.error());
		assertEquals("Helo", Files.readString(outside.resolve("victim.txt")),
			"symlink 目标文件必须未被修改");
	}

	@Test
	void rejectsSymlinkTargetItself() throws Exception {
		Path outside = Files.createTempDirectory("outside");
		Files.writeString(outside.resolve("victim.txt"), "Helo");
		Files.createSymbolicLink(workdir.resolve("victim.txt"), outside.resolve("victim.txt"));

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal(replace("victim.txt", "Helo", "Hello")));

		assertFalse(result.success());
		assertEquals("Helo", Files.readString(outside.resolve("victim.txt")));
	}

	@Test
	void rejectsOldTextNotFound() throws Exception {
		write("a.txt", "hello world");

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal(replace("a.txt", "goodbye", "hi")));

		assertFalse(result.success());
		assertTrue(result.error().contains("oldText not found"), result.error());
	}

	@Test
	void rejectsOldTextNotUnique() throws Exception {
		write("a.txt", "dup dup dup");

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal(replace("a.txt", "dup", "x")));

		assertFalse(result.success());
		assertTrue(result.error().contains("not unique"), result.error());
	}

	@Test
	void rejectsNonUtf8File() throws Exception {
		Files.write(workdir.resolve("binary.bin"), new byte[] {(byte) 0xff, (byte) 0xfe, 0x00, 0x01});

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal(replace("binary.bin", "a", "b")));

		assertFalse(result.success());
		assertTrue(result.error().contains("not valid UTF-8"), result.error());
	}

	@Test
	void rejectsCreateFileWhenTargetExists() throws Exception {
		write("exists.txt", "already");

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal(create("exists.txt", "new")));

		assertFalse(result.success());
		assertTrue(result.error().contains("already exists"), result.error());
	}

	@Test
	void rejectsCreateFileWithNonEmptyOldText() throws Exception {
		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal("{\"operation\":\"create_file\",\"path\":\"new.txt\",\"oldText\":\"x\","
				+ "\"newText\":\"y\"}"));

		assertFalse(result.success());
		assertTrue(result.error().contains("oldText"), result.error());
	}

	@Test
	void rejectsUnsupportedOperation() throws Exception {
		write("a.txt", "x");

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal("{\"operation\":\"delete_file\",\"path\":\"a.txt\",\"oldText\":\"x\","
				+ "\"newText\":\"\"}"));

		assertFalse(result.success());
		assertTrue(result.error().contains("unsupported change operation"), result.error());
	}

	@Test
	void multiFileAtomicWhenOneChangeInvalid() throws Exception {
		write("a.txt", "alpha");
		write("b.txt", "beta");

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal(replace("a.txt", "alpha", "ALPHA"), replace("b.txt", "missing", "X")));

		assertFalse(result.success());
		assertEquals("alpha", Files.readString(workdir.resolve("a.txt")),
			"校验失败时任何文件都不得被写入（validate-all → apply-all）");
		assertEquals("beta", Files.readString(workdir.resolve("b.txt")));
	}

	@Test
	void multiFileAllAppliedOnSuccess() throws Exception {
		write("a.txt", "alpha");
		write("b.txt", "beta");

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal(replace("a.txt", "alpha", "ALPHA"),
				replace("b.txt", "beta", "BETA"),
				create("c.txt", "gamma")));

		assertTrue(result.success(), result.error());
		assertEquals("ALPHA", Files.readString(workdir.resolve("a.txt")));
		assertEquals("BETA", Files.readString(workdir.resolve("b.txt")));
		assertEquals("gamma", Files.readString(workdir.resolve("c.txt")));
	}

	@Test
	void failsWhenNoRealChange() throws Exception {
		write("a.txt", "same");

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			proposal(replace("a.txt", "same", "same")));

		assertFalse(result.success());
		assertTrue(result.error().contains("no real change"), result.error());
	}

	@Test
	void failsOnInvalidJson() throws Exception {
		write("a.txt", "x");

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(), "not json");

		assertFalse(result.success());
		assertTrue(result.error().contains("not valid JSON"), result.error());
	}

	@Test
	void failsOnEmptySummary() throws Exception {
		write("a.txt", "x");

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			"{\"summary\":\"\",\"changes\":[" + replace("a.txt", "x", "y") + "]}");

		assertFalse(result.success());
		assertTrue(result.error().contains("summary"), result.error());
	}

	@Test
	void worksWhenProposalWrappedInMarkdownFences() throws Exception {
		write("a.txt", "Helo");

		PatchApplier.ApplyResult result = PatchApplier.apply(workdir.toString(),
			"```json\n" + proposal(replace("a.txt", "Helo", "Hello")) + "\n```");

		assertTrue(result.success(), result.error());
		assertEquals("Hello", Files.readString(workdir.resolve("a.txt")));
	}
}
