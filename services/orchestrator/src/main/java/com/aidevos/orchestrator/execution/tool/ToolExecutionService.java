package com.aidevos.orchestrator.execution.tool;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.aidevos.orchestrator.execution.FailureClass;
import com.aidevos.orchestrator.execution.FailureClassifier;
import com.aidevos.orchestrator.executor.command.CommandExecutor;
import com.aidevos.orchestrator.executor.command.CommandOptions;
import com.aidevos.orchestrator.executor.command.CommandResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Deterministic tool execution: git / maven / npm / shell / http health /
 * workspace status / validation run directly through the command executor or
 * an HTTP client. No LLM is involved and no tool provider is required.
 */
@Service
public class ToolExecutionService {

	private static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(2);
	private static final Duration HEALTH_TIMEOUT = Duration.ofSeconds(10);

	private final CommandExecutor commandExecutor;
	private final FailureClassifier classifier;
	private final HttpClient httpClient;

	@Autowired
	public ToolExecutionService(CommandExecutor commandExecutor, FailureClassifier classifier) {
		this(commandExecutor, classifier, HttpClient.newBuilder()
			.connectTimeout(DEFAULT_TIMEOUT).build());
	}

	public ToolExecutionService(CommandExecutor commandExecutor, FailureClassifier classifier,
			HttpClient httpClient) {
		this.commandExecutor = commandExecutor;
		this.classifier = classifier;
		this.httpClient = httpClient;
	}

	public ToolExecutionResult execute(ToolExecutionRequest request) {
		Instant started = Instant.now();
		try {
			if (request.tool() == DeterministicTool.HTTP_HEALTH) {
				return executeHealth(request, started);
			}
			if (request.tool() == DeterministicTool.FS) {
				return executeFs(request, started);
			}
			if (request.tool() == DeterministicTool.SEARCH) {
				return executeSearch(request, started);
			}
			if (request.tool() == DeterministicTool.PATCH) {
				return executePatch(request, started);
			}
			CommandOptions options = new CommandOptions();
			options.setCommand(command(request));
			options.setWorkingDirectory(request.workdir());
			options.setTimeout(request.timeout() == null ? DEFAULT_TIMEOUT : request.timeout());
			options.setEnvironment(request.environment());
			CommandResult result = commandExecutor.execute(options);
			return new ToolExecutionResult(request.tool(), result.isSuccess(),
				result.getExitCode(), result.getOutput(), result.getError(),
				Duration.between(started, Instant.now()).toMillis(),
				classifier.classify(request.tool(), result));
		}
		catch (RuntimeException exception) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				exception.getMessage(), Duration.between(started, Instant.now()).toMillis(),
				classifier.classify(request.tool(), exception));
		}
	}

	private ToolExecutionResult executeExists(ToolExecutionRequest request, Instant started,
			String relative) {
		if (relative == null || relative.isBlank()) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"FS exists requires a path argument", 0, FailureClass.UNKNOWN);
		}
		Path target = resolveWorkspacePath(request, relative);
		if (target == null) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"FS exists path escapes workspace", 0, FailureClass.PERMISSION_DENIED);
		}
		boolean exists = Files.exists(target);
		return new ToolExecutionResult(request.tool(), exists, exists ? 0 : 1,
			Boolean.toString(exists), null, Duration.between(started, Instant.now()).toMillis(),
			exists ? null : FailureClass.UNKNOWN);
	}

	// ==================== TOOL-FIRST-CODE-NAVIGATION-V1：代码导航确定性工具 ====================

	/** fs list/read/exists 分发（全部 Java NIO，无 shell）。 */
	private ToolExecutionResult executeFs(ToolExecutionRequest request, Instant started) {
		List<String> args = request.arguments();
		if (args.isEmpty()) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"FS requires a subcommand: exists|list|read", 0, FailureClass.UNKNOWN);
		}
		// 兼容旧格式：单参数视为 exists path（TOOL-FIRST-ROUTING-V1 的 fs.exists）。
		if (args.size() == 1) {
			return executeExists(request, started, args.get(0));
		}
		String subcommand = args.get(0).toLowerCase(Locale.ROOT);
		return switch (subcommand) {
			case "exists" -> executeExists(request, started, args.get(1));
			case "list" -> executeList(request, started, args.get(1));
			case "read" -> executeRead(request, started, args.get(1));
			default -> new ToolExecutionResult(request.tool(), false, -1, null,
				"Unsupported FS subcommand: " + subcommand, 0, FailureClass.UNKNOWN);
		};
	}

	private ToolExecutionResult executeList(ToolExecutionRequest request, Instant started,
			String relative) {
		Path target = resolveWorkspacePath(request, relative);
		if (target == null) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"FS list path escapes workspace", 0, FailureClass.PERMISSION_DENIED);
		}
		if (!Files.isDirectory(target)) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"FS list target is not a directory: " + relative, 0, FailureClass.UNKNOWN);
		}
		try (Stream<Path> entries = Files.list(target)) {
			List<String> lines = entries
				.map(entry -> Files.isDirectory(entry) ? entry.getFileName() + "/"
					: entry.getFileName().toString())
				.sorted()
				.limit(MAX_LIST_ENTRIES)
				.toList();
			String output = lines.isEmpty() ? "(empty directory)" : String.join("\n", lines);
			return new ToolExecutionResult(request.tool(), true, 0, output, null,
				Duration.between(started, Instant.now()).toMillis(), null);
		}
		catch (Exception exception) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				exception.getMessage(), Duration.between(started, Instant.now()).toMillis(),
				FailureClass.UNKNOWN);
		}
	}

	private ToolExecutionResult executeRead(ToolExecutionRequest request, Instant started,
			String relative) {
		Path target = resolveWorkspacePath(request, relative);
		if (target == null) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"FS read path escapes workspace", 0, FailureClass.PERMISSION_DENIED);
		}
		if (isSensitivePath(target)) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"FS read denied: sensitive file (secrets/credentials/keys)", 0,
				FailureClass.PERMISSION_DENIED);
		}
		if (!Files.isRegularFile(target)) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"FS read target is not a regular file: " + relative, 0, FailureClass.UNKNOWN);
		}
		try {
			long size = Files.size(target);
			if (size > MAX_READ_BYTES) {
				return new ToolExecutionResult(request.tool(), false, -1, null,
					"FS read denied: file too large (" + size + " bytes > " + MAX_READ_BYTES
						+ ") — fail-closed, no truncation", 0, FailureClass.USAGE_LIMIT);
			}
			String content = Files.readString(target, StandardCharsets.UTF_8);
			return new ToolExecutionResult(request.tool(), true, 0, content, null,
				Duration.between(started, Instant.now()).toMillis(), null);
		}
		catch (Exception exception) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				exception.getMessage(), Duration.between(started, Instant.now()).toMillis(),
				FailureClass.UNKNOWN);
		}
	}

	/** search/find 分发（Java NIO walk，参数化，禁止任意 shell）。 */
	private ToolExecutionResult executeSearch(ToolExecutionRequest request, Instant started) {
		List<String> args = request.arguments();
		if (args.isEmpty()) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"SEARCH requires a subcommand: search|find", 0, FailureClass.UNKNOWN);
		}
		String subcommand = args.get(0).toLowerCase(Locale.ROOT);
		if (args.size() < 2) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"SEARCH " + subcommand + " requires a pattern argument", 0, FailureClass.UNKNOWN);
		}
		return switch (subcommand) {
			case "search" -> executeGrep(request, started, args.get(1));
			case "find" -> executeFind(request, started, args.get(1));
			default -> new ToolExecutionResult(request.tool(), false, -1, null,
				"Unsupported SEARCH subcommand: " + subcommand, 0, FailureClass.UNKNOWN);
		};
	}

	private ToolExecutionResult executeGrep(ToolExecutionRequest request, Instant started,
			String needle) {
		Path root = workspaceRoot(request);
		if (root == null) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"SEARCH requires a working directory", 0, FailureClass.UNKNOWN);
		}
		List<String> results = new ArrayList<>();
		try (Stream<Path> walk = Files.walk(root)) {
			walk.filter(Files::isRegularFile)
				.filter(path -> !isSkippedDir(root, path))
				.filter(path -> !isSensitivePath(path))
				.limit(MAX_WALK_FILES)
				.forEach(path -> {
					if (results.size() >= MAX_SEARCH_RESULTS) {
						return;
					}
					try {
						if (Files.size(path) > MAX_READ_BYTES) {
							return;
						}
						List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
						for (int i = 0; i < lines.size() && results.size() < MAX_SEARCH_RESULTS; i++) {
							String line = lines.get(i);
							if (line.contains(needle)) {
								String rel = root.relativize(path).toString();
								String snippet = line.length() > MAX_LINE_CHARS
									? line.substring(0, MAX_LINE_CHARS) + "…" : line;
								results.add(rel + ":" + (i + 1) + ":" + snippet);
							}
						}
					}
					catch (Exception ignored) {
						// 跳过不可读/二进制文件
					}
				});
		}
		catch (Exception exception) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				exception.getMessage(), Duration.between(started, Instant.now()).toMillis(),
				FailureClass.UNKNOWN);
		}
		String output = results.isEmpty() ? "(no matches)" : String.join("\n", results);
		return new ToolExecutionResult(request.tool(), true, 0, output, null,
			Duration.between(started, Instant.now()).toMillis(), null);
	}

	private ToolExecutionResult executeFind(ToolExecutionRequest request, Instant started,
			String filenamePattern) {
		Path root = workspaceRoot(request);
		if (root == null) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"SEARCH requires a working directory", 0, FailureClass.UNKNOWN);
		}
		// 仅允许安全的文件名 pattern：字母数字 _ - . * ? 与路径分隔符，禁止 shell 表达式。
		if (!filenamePattern.matches("[\\w.\\-*/?]+")) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"SEARCH find pattern rejected: unsafe pattern", 0, FailureClass.PERMISSION_DENIED);
		}
		Pattern regex = globToRegex(filenamePattern);
		List<String> results = new ArrayList<>();
		try (Stream<Path> walk = Files.walk(root)) {
			walk.filter(Files::isRegularFile)
				.filter(path -> !isSkippedDir(root, path))
				.filter(path -> regex.matcher(path.getFileName().toString()).matches())
				.limit(MAX_SEARCH_RESULTS)
				.map(path -> root.relativize(path).toString())
				.forEach(results::add);
		}
		catch (Exception exception) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				exception.getMessage(), Duration.between(started, Instant.now()).toMillis(),
				FailureClass.UNKNOWN);
		}
		String output = results.isEmpty() ? "(no files found)" : String.join("\n", results);
		return new ToolExecutionResult(request.tool(), true, 0, output, null,
			Duration.between(started, Instant.now()).toMillis(), null);
	}

	// ==================== STRUCTURED-CODE-CHANGE-EXECUTOR-V1：确定性 patch.apply ====================

	/**
	 * patch apply：读取 code-change-proposal input artifact，在 workdir（必须是
	 * 当前 READY ExecutionWorkspace）内确定性应用；产生真实 git diff 作为输出；
	 * 无真实变更则失败。所有安全校验在 PatchApplier 内 fail-closed。
	 */
	private ToolExecutionResult executePatch(ToolExecutionRequest request, Instant started) {
		if (request.arguments().isEmpty() || !"apply".equals(request.arguments().get(0))) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"PATCH requires subcommand: apply", 0, FailureClass.USAGE_LIMIT);
		}
		String proposal = request.inputs().get("proposal");
		if (proposal == null || proposal.isBlank()) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"PATCH apply requires the 'proposal' input artifact from the AI step", 0,
				FailureClass.PATCH_APPLY_FAILED);
		}
		if (request.workdir() == null || request.workdir().isBlank()) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"PATCH apply requires a working directory", 0, FailureClass.PATCH_APPLY_FAILED);
		}
		PatchApplier.ApplyResult applied = PatchApplier.apply(request.workdir(), proposal);
		if (!applied.success()) {
			return new ToolExecutionResult(request.tool(), false, -1, null, applied.error(),
				Duration.between(started, Instant.now()).toMillis(),
				FailureClass.PATCH_APPLY_FAILED);
		}
		CommandOptions options = new CommandOptions();
		options.setCommand(List.of("git", "diff"));
		options.setWorkingDirectory(request.workdir());
		options.setTimeout(DEFAULT_TIMEOUT);
		CommandResult diff = commandExecutor.execute(options);
		String output = diff.isSuccess() ? diff.getOutput()
			: "Patch applied but git diff unavailable: "
				+ (diff.getError() == null ? "" : diff.getError());
		return new ToolExecutionResult(request.tool(), true, 0, output, null,
			Duration.between(started, Instant.now()).toMillis(), null);
	}

	// ==================== 安全辅助 ====================

	private static final int MAX_LIST_ENTRIES = 200;
	private static final long MAX_READ_BYTES = 256 * 1024;
	private static final int MAX_SEARCH_RESULTS = 50;
	private static final int MAX_WALK_FILES = 5000;
	private static final int MAX_LINE_CHARS = 200;

	private Path workspaceRoot(ToolExecutionRequest request) {
		if (request.workdir() == null || request.workdir().isBlank()) {
			return null;
		}
		return Path.of(request.workdir()).toAbsolutePath().normalize();
	}

	/** 解析 workspace 内相对路径；越界/绝对路径返回 null（fail-closed）。 */
	private Path resolveWorkspacePath(ToolExecutionRequest request, String relative) {
		if (relative == null || relative.isBlank()) {
			return null;
		}
		Path root = workspaceRoot(request);
		if (root == null) {
			return null;
		}
		Path candidate = Path.of(relative);
		if (candidate.isAbsolute()) {
			return null;
		}
		Path target = root.resolve(relative).normalize();
		return target.startsWith(root) ? target : null;
	}

	private boolean isSkippedDir(Path root, Path path) {
		Path relative = root.relativize(path);
		for (Path part : relative) {
			String name = part.toString();
			if (".git".equals(name) || "target".equals(name) || "node_modules".equals(name)
					|| ".idea".equals(name) || ".mvn".equals(name)) {
				return true;
			}
		}
		return false;
	}

	private boolean isSensitivePath(Path path) {
		String name = path.getFileName() == null ? "" : path.getFileName().toString().toLowerCase(Locale.ROOT);
		if (name.contains(".env") || name.contains("secret") || name.contains("credential")
				|| name.contains("private_key") || name.contains("id_rsa")
				|| name.contains("id_ed25519") || name.endsWith(".pem")
				|| name.endsWith(".key") || name.contains("secrets")) {
			return true;
		}
		Path parent = path.getParent();
		while (parent != null) {
			String dir = parent.getFileName() == null ? "" : parent.getFileName().toString();
			if (".ssh".equals(dir) || "secrets".equals(dir)) {
				return true;
			}
			parent = parent.getParent();
		}
		return false;
	}

	/** 将安全的文件通配 pattern（* ?）转为正则；其他字符按字面匹配。 */
	private Pattern globToRegex(String pattern) {
		StringBuilder regex = new StringBuilder();
		for (char ch : pattern.toCharArray()) {
			switch (ch) {
				case '*' -> regex.append(".*");
				case '?' -> regex.append(".");
				default -> regex.append(Pattern.quote(String.valueOf(ch)));
			}
		}
		return Pattern.compile(regex.toString());
	}

	private ToolExecutionResult executeHealth(ToolExecutionRequest request, Instant started) {
		String url = request.arguments().isEmpty() ? null : request.arguments().get(0);
		if (url == null || url.isBlank()) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				"HTTP_HEALTH requires a URL argument", 0, FailureClass.HEALTH_CHECK_FAILED);
		}
		try {
			HttpRequest httpRequest = HttpRequest.newBuilder(URI.create(url))
				.GET().timeout(HEALTH_TIMEOUT).build();
			HttpResponse<String> response = httpClient.send(httpRequest,
				HttpResponse.BodyHandlers.ofString());
			boolean success = response.statusCode() >= 200 && response.statusCode() < 300;
			return new ToolExecutionResult(request.tool(), success, response.statusCode(),
				response.body(), null, Duration.between(started, Instant.now()).toMillis(),
				success ? null : FailureClass.HEALTH_CHECK_FAILED);
		}
		catch (Exception exception) {
			return new ToolExecutionResult(request.tool(), false, -1, null,
				exception.getMessage(), Duration.between(started, Instant.now()).toMillis(),
				FailureClass.HEALTH_CHECK_FAILED);
		}
	}

	private List<String> command(ToolExecutionRequest request) {
		List<String> args = request.arguments();
		return switch (request.tool()) {
			case GIT -> {
				// TOOL-FIRST-ROUTING-V1：rev-parse 无参数时固定补 HEAD（git rev-parse 必须有参数）。
				if (args.size() == 1 && "rev-parse".equals(args.get(0))) {
					yield List.of("git", "rev-parse", "HEAD");
				}
				yield prepend("git", args.isEmpty() ? List.of("status") : args);
			}
			case MAVEN -> prepend("mvn", args);
			case NPM -> prepend("npm", args);
			case SHELL -> List.of("sh", "-c", String.join(" ", args));
			case WORKSPACE -> List.of("git", "status", "--porcelain");
			case VALIDATION -> List.of("git", "diff", "--check");
			case HTTP_HEALTH -> throw new IllegalStateException("HTTP_HEALTH is executed directly");
			case FS -> throw new IllegalStateException("FS is executed directly");
			case SEARCH -> throw new IllegalStateException("SEARCH is executed directly");
			case PATCH -> throw new IllegalStateException("PATCH is executed directly");
		};
	}

	private static List<String> prepend(String first, List<String> rest) {
		List<String> result = new ArrayList<>(rest.size() + 1);
		result.add(first);
		result.addAll(rest);
		return result;
	}
}
