package com.aidevos.orchestrator.workspace.git;

import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.aidevos.orchestrator.executor.command.CommandExecutor;
import com.aidevos.orchestrator.executor.command.CommandOptions;
import com.aidevos.orchestrator.executor.command.CommandResult;
import org.springframework.stereotype.Component;

/**
 * Process-based git executor backed by the shared CommandExecutor. Commands
 * that fail (for example a directory that is not a git repository) degrade to
 * an empty structured result instead of raising raw process errors.
 */
@Component
public class ProcessGitCommandExecutor implements GitCommandExecutor {

	private static final Pattern DIFF_STAT_SUMMARY = Pattern.compile(
		"(\\d+) files? changed(?:, (\\d+) insertions?\\(\\+\\))?(?:, (\\d+) deletions?\\(-\\))?");

	private static final Duration REMOTE_COMMAND_TIMEOUT = Duration.ofSeconds(60);

	private final CommandExecutor commandExecutor;

	public ProcessGitCommandExecutor(CommandExecutor commandExecutor) {
		this.commandExecutor = commandExecutor;
	}

	@Override
	public GitStatus status(String path) {
		String branch = branch(path);
		CommandResult porcelain = run(List.of("git", "status", "--porcelain"), path);
		int modified = 0;
		int added = 0;
		int deleted = 0;
		if (porcelain.isSuccess() && porcelain.getOutput() != null) {
			for (String line : porcelain.getOutput().split("\\R")) {
				if (line.isBlank()) {
					continue;
				}
				switch (line.charAt(0)) {
					case 'A', '?' -> added++;
					case 'D' -> deleted++;
					default -> modified++;
				}
			}
		}
		return new GitStatus(branch, modified, added, deleted);
	}

	@Override
	public GitDiff diff(String path) {
		CommandResult result = run(List.of("git", "diff", "--stat"), path);
		String stat = result.isSuccess() ? result.getOutput() : "";
		return new GitDiff(parseInt(stat, 1), parseInt(stat, 2), parseInt(stat, 3), stat);
	}

	@Override
	public String patch(String path) {
		CommandResult result = run(List.of("git", "diff", "--no-ext-diff"), path);
		return result.isSuccess() && result.getOutput() != null ? result.getOutput() : "";
	}

	@Override
	public String commit(String path, String message) {
		run(List.of("git", "add", "-A"), path);
		CommandResult commitResult = run(List.of("git", "commit", "-m", message), path);
		if (!commitResult.isSuccess()) {
			return "";
		}
		return currentCommitHash(path);
	}

	@Override
	public String currentCommitHash(String path) {
		CommandResult result = run(List.of("git", "rev-parse", "HEAD"), path);
		return result.isSuccess() && result.getOutput() != null ? result.getOutput().trim() : "";
	}

	@Override
	public String listRemotes(String path) {
		CommandResult result = run(List.of("git", "remote", "-v"), path);
		return result.isSuccess() && result.getOutput() != null ? result.getOutput() : "";
	}

	@Override
	public boolean push(String path, String remote, String branch) {
		CommandResult result = run(List.of("git", "push", remote, branch), path);
		if (!result.isSuccess()) {
			// PUSH-EVIDENCE-CLOSEOUT：失败必须把 CommandResult 的真实证据（stderr
			// 摘要 / exitCode / timeout）向上透传，不再只返回 false 丢弃 error。
			throw new GitPushException(result.getExitCode(), result.getError(),
				isTimeoutFailure(result.getError()) ? REMOTE_COMMAND_TIMEOUT : null);
		}
		return true;
	}

	private static boolean isTimeoutFailure(String error) {
		return error != null && (error.contains("timed out") || error.contains("timeout"));
	}

	private String branch(String path) {
		CommandResult result = run(List.of("git", "branch", "--show-current"), path);
		return result.isSuccess() && result.getOutput() != null
			? result.getOutput().trim() : "";
	}

	private int parseInt(String stat, int group) {
		Matcher matcher = DIFF_STAT_SUMMARY.matcher(stat == null ? "" : stat);
		if (!matcher.find() || matcher.group(group) == null) {
			return 0;
		}
		try {
			return Integer.parseInt(matcher.group(group));
		}
		catch (NumberFormatException exception) {
			return 0;
		}
	}

	private CommandResult run(List<String> command, String path) {
		CommandOptions options = new CommandOptions();
		options.setCommand(command);
		options.setWorkingDirectory(path);
		// SELF-HOSTING-GATE-BLOCKER-05：remote 命令必须有界（push 卡住 = Delivery 永久
		// PUSHING）；本地命令保持原语义。
		if (isRemoteCommand(command)) {
			options.setTimeout(REMOTE_COMMAND_TIMEOUT);
		}
		return commandExecutor.execute(options);
	}

	private static boolean isRemoteCommand(List<String> command) {
		if (command == null || command.size() < 2 || !"git".equals(command.get(0))) {
			return false;
		}
		return switch (command.get(1)) {
			case "push", "fetch", "ls-remote" -> true;
			default -> false;
		};
	}
}
