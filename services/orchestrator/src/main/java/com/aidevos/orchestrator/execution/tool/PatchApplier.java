package com.aidevos.orchestrator.execution.tool;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.aidevos.orchestrator.execution.CodeChangeProposal;
import com.aidevos.orchestrator.execution.CodeChangeProposalParser;

/**
 * STRUCTURED-CODE-CHANGE-EXECUTOR-V1：确定性应用 CodeChangeProposal。
 *
 * 安全边界（全部 fail-closed）：
 * <ul>
 *   <li>只允许 replace_text / create_file；禁止删除、重命名、二进制与 Shell；</li>
 *   <li>路径必须是 worktree 内相对路径：拒绝绝对路径、'..'、目标及其全部父目录 symlink 逃逸；</li>
 *   <li>目标必须是普通文本文件（非符号链接），严格 UTF-8 解码，超过大小上限拒绝；</li>
 *   <li>replace_text 的 oldText 必须存在且唯一；</li>
 *   <li>多文件 validate-all → apply-all：任一校验失败零写入；写入失败回滚本次已写文件
 *       （绝不使用 git reset / checkout）。</li>
 * </ul>
 */
public final class PatchApplier {

	/** 单文件读/写大小上限。 */
	public static final long MAX_FILE_BYTES = 512 * 1024;

	private PatchApplier() {
	}

	/** 应用结果：success=true 时已全部写入；否则 error 为具体原因且 worktree 未被本次修改。 */
	public record ApplyResult(boolean success, String error) {

		static ApplyResult ok() {
			return new ApplyResult(true, null);
		}

		static ApplyResult fail(String error) {
			return new ApplyResult(false, error);
		}
	}

	/** 校验通过的待写入项。content 为要写入的字节（replace 为新内容，create 为新文件内容）。 */
	private record PlannedWrite(Path target, byte[] content, boolean create) {
	}

	/** 回滚信息：original 为替换前的原始字节（create 时为 null）。 */
	private record WrittenFile(Path target, byte[] original, boolean create) {
	}

	public static ApplyResult apply(String workdir, String proposalJson) {
		if (workdir == null || workdir.isBlank()) {
			return ApplyResult.fail("patch apply requires a working directory");
		}
		Path root;
		try {
			root = Path.of(workdir).toAbsolutePath().normalize();
		}
		catch (RuntimeException exception) {
			return ApplyResult.fail("invalid working directory: " + exception.getMessage());
		}
		if (!Files.isDirectory(root)) {
			return ApplyResult.fail("working directory is not a directory: " + root);
		}
		CodeChangeProposalParser.ParseResult parsed = CodeChangeProposalParser.parse(proposalJson);
		if (!parsed.ok()) {
			return ApplyResult.fail(parsed.error());
		}
		CodeChangeProposal proposal = parsed.proposal();
		// 阶段 1：全量校验（不写入）。
		List<PlannedWrite> planned = new ArrayList<>();
		boolean realChange = false;
		for (CodeChangeProposal.Change change : proposal.changes()) {
			ValidateResult result = validate(change, root);
			if (!result.ok()) {
				return ApplyResult.fail(result.error());
			}
			planned.add(result.write());
			realChange = realChange || result.write().create()
				|| !java.util.Arrays.equals(result.write().content(),
					readOriginal(change, root));
		}
		if (!realChange) {
			return ApplyResult.fail("proposal produced no real change (newText identical to oldText)");
		}
		// 阶段 2：统一应用；任一写入失败回滚本次已写文件。
		List<WrittenFile> written = new ArrayList<>();
		try {
			for (PlannedWrite write : planned) {
				byte[] original = write.create() ? null : Files.readAllBytes(write.target());
				Files.write(write.target(), write.content());
				written.add(new WrittenFile(write.target(), original, write.create()));
			}
		}
		catch (IOException exception) {
			rollback(written);
			return ApplyResult.fail("patch write failed and was rolled back: "
				+ (exception.getMessage() == null ? exception.getClass().getSimpleName()
					: exception.getMessage()));
		}
		return ApplyResult.ok();
	}

	/** 单条修改校验结果。 */
	private record ValidateResult(boolean ok, PlannedWrite write, String error) {

		static ValidateResult success(PlannedWrite write) {
			return new ValidateResult(true, write, null);
		}

		static ValidateResult failure(String error) {
			return new ValidateResult(false, null, error);
		}
	}

	/** 校验单条修改；不通过返回带原因的失败结果。 */
	private static ValidateResult validate(CodeChangeProposal.Change change, Path root) {
		Path target = resolveTarget(root, change.path());
		if (target == null) {
			return ValidateResult.failure("change rejected, path escapes workspace "
				+ "(absolute, '..' or symlink): " + change.path());
		}
		try {
			if (CodeChangeProposal.OP_REPLACE_TEXT.equals(change.operation())) {
				if (!Files.isRegularFile(target) || Files.isSymbolicLink(target)) {
					return ValidateResult.failure("change rejected, target is not a regular "
						+ "text file (exists=" + Files.exists(target) + "): " + change.path());
				}
				if (Files.size(target) > MAX_FILE_BYTES) {
					return ValidateResult.failure("change rejected, target file exceeds size "
						+ "limit (" + Files.size(target) + " bytes > " + MAX_FILE_BYTES
						+ "): " + change.path());
				}
				byte[] bytes = Files.readAllBytes(target);
				String content = decodeUtf8(bytes);
				if (content == null) {
					return ValidateResult.failure("change rejected, target file is not valid "
						+ "UTF-8 text: " + change.path());
				}
				int occurrences = occurrences(content, change.oldText());
				if (occurrences == 0) {
					return ValidateResult.failure("change rejected, oldText not found in "
						+ change.path());
				}
				if (occurrences > 1) {
					return ValidateResult.failure("change rejected, oldText is not unique in "
						+ change.path() + " (" + occurrences + " occurrences)");
				}
				String newContent = content.replace(change.oldText(), change.newText());
				return ValidateResult.success(new PlannedWrite(target,
					newContent.getBytes(StandardCharsets.UTF_8), false));
			}
			if (CodeChangeProposal.OP_CREATE_FILE.equals(change.operation())) {
				if (Files.exists(target)) {
					return ValidateResult.failure("change rejected, create_file target already "
						+ "exists: " + change.path());
				}
				Path parent = target.getParent();
				if (parent == null || !Files.isDirectory(parent)) {
					return ValidateResult.failure("change rejected, create_file parent directory "
						+ "does not exist: " + change.path());
				}
				return ValidateResult.success(new PlannedWrite(target,
					change.newText().getBytes(StandardCharsets.UTF_8), true));
			}
			return ValidateResult.failure("change rejected, unsupported operation: "
				+ change.operation());
		}
		catch (IOException exception) {
			return ValidateResult.failure("change rejected, cannot read target: "
				+ (exception.getMessage() == null ? exception.getClass().getSimpleName()
					: exception.getMessage()));
		}
	}


	/**
	 * 解析 worktree 内相对路径。拒绝：绝对路径、'..' 段、归一化后越界、
	 * 以及任何路径组件（含目标本身与全部父目录）为 symlink 的情况。
	 */
	private static Path resolveTarget(Path root, String relative) {
		Path candidate;
		try {
			candidate = root.resolve(relative).normalize();
		}
		catch (RuntimeException exception) {
			return null;
		}
		if (!candidate.startsWith(root)) {
			return null;
		}
		try {
			Path cursor = root;
			for (Path part : root.relativize(candidate)) {
				cursor = cursor.resolve(part);
				if (Files.isSymbolicLink(cursor)) {
					return null;
				}
			}
			Path realRoot = root.toRealPath();
			if (Files.exists(candidate)) {
				if (!candidate.toRealPath().startsWith(realRoot)) {
					return null;
				}
			}
			else {
				Path parent = candidate.getParent();
				if (parent != null && Files.exists(parent)
						&& !parent.toRealPath().startsWith(realRoot)) {
					return null;
				}
			}
		}
		catch (IOException exception) {
			return null;
		}
		return candidate;
	}

	private static String decodeUtf8(byte[] bytes) {
		try {
			return StandardCharsets.UTF_8.newDecoder()
				.onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT)
				.decode(ByteBuffer.wrap(bytes))
				.toString();
		}
		catch (CharacterCodingException exception) {
			return null;
		}
	}

	private static int occurrences(String text, String needle) {
		int count = 0;
		int index = 0;
		while ((index = text.indexOf(needle, index)) >= 0) {
			count++;
			index += needle.length();
		}
		return count;
	}

	private static byte[] readOriginal(CodeChangeProposal.Change change, Path root) {
		if (CodeChangeProposal.OP_CREATE_FILE.equals(change.operation())) {
			return new byte[0];
		}
		Path target = root.resolve(change.path()).normalize();
		try {
			return Files.readAllBytes(target);
		}
		catch (IOException exception) {
			return new byte[0];
		}
	}

	/** 回滚本次已写文件：新建的删除，替换的还原原始字节。 */
	private static void rollback(List<WrittenFile> written) {
		for (int i = written.size() - 1; i >= 0; i--) {
			WrittenFile file = written.get(i);
			try {
				if (file.create()) {
					Files.deleteIfExists(file.target());
				}
				else if (file.original() != null) {
					Files.write(file.target(), file.original());
				}
			}
			catch (IOException ignored) {
				// 回滚失败保留现场，由上层错误信息暴露。
			}
		}
	}
}
