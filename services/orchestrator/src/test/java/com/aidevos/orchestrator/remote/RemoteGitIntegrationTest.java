package com.aidevos.orchestrator.remote;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;

import com.aidevos.orchestrator.audit.EventQuery;
import com.aidevos.orchestrator.audit.EventRecord;
import com.aidevos.orchestrator.audit.EventType;
import com.aidevos.orchestrator.audit.InMemoryAuditRepository;
import com.aidevos.orchestrator.change.ChangeService;
import com.aidevos.orchestrator.change.ChangeSet;
import com.aidevos.orchestrator.change.InMemoryChangeRepository;
import com.aidevos.orchestrator.commit.CommitRecord;
import com.aidevos.orchestrator.commit.CommitService;
import com.aidevos.orchestrator.commit.CommitStatus;
import com.aidevos.orchestrator.commit.InMemoryCommitRepository;
import com.aidevos.orchestrator.execution.ArtifactContentLimiter;
import com.aidevos.orchestrator.execution.workspace.CodingWorkspaceProperties;
import com.aidevos.orchestrator.executor.codex.CodexApprovalPolicy;
import com.aidevos.orchestrator.executor.codex.CodexCommandBuilder;
import com.aidevos.orchestrator.executor.codex.CodexExecutor;
import com.aidevos.orchestrator.executor.codex.CodexOutputSchemaProvider;
import com.aidevos.orchestrator.executor.codex.CodexProperties;
import com.aidevos.orchestrator.executor.codex.CodexResultMapper;
import com.aidevos.orchestrator.executor.codex.CoderPromptBuilder;
import com.aidevos.orchestrator.executor.command.CommandExecutor;
import com.aidevos.orchestrator.executor.git.GitExecutor;
import com.aidevos.orchestrator.executor.git.GitInspector;
import com.aidevos.orchestrator.executor.git.UntrackedArtifactCollector;
import com.aidevos.orchestrator.approval.CodingApprovalService;
import com.aidevos.orchestrator.modelregistry.ModelTestSupport;
import com.aidevos.orchestrator.taskcenter.CreateTaskRequest;
import com.aidevos.orchestrator.taskcenter.TaskCenterService;
import com.aidevos.orchestrator.taskcenter.TaskRecord;
import com.aidevos.orchestrator.taskcenter.TaskStatus;
import com.aidevos.orchestrator.testagent.TestCommandResult;
import com.aidevos.orchestrator.testagent.TestCommandRunner;
import com.aidevos.orchestrator.testagent.browser.BrowserTestExecutor;
import com.aidevos.orchestrator.testagent.browser.BrowserTestResult;
import com.aidevos.orchestrator.testfixture.CanonicalPipelineFixture;
import com.aidevos.orchestrator.testfixture.ExecutionAwareWorkspaceRepository;
import com.aidevos.orchestrator.timeline.TimelineEventDTO;
import com.aidevos.orchestrator.timeline.TimelineService;
import com.aidevos.orchestrator.timeline.UnifiedTimeline;
import com.aidevos.orchestrator.validationplan.AiProviderClient;
import com.aidevos.orchestrator.workspace.InMemoryWorkspaceRepository;
import com.aidevos.orchestrator.workspace.Workspace;
import com.aidevos.orchestrator.workspace.WorkspaceStatus;
import com.aidevos.orchestrator.workspace.WorkspaceService;
import com.aidevos.orchestrator.workspace.git.ProcessGitCommandExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * End-to-end remote git integration (PHASE-1A：canonical pipeline driver):
 * a closed-loop commit (Task → PlanRun → ExecutionEngine → structured
 * generation → patch.apply → ChangeSet handoff) is pushed to a temporary bare
 * repository. Asserts the remote branch exists with the same git hash, the
 * RemoteBranchRecord is SUCCESS and REMOTE_PUSH_* events show in the timeline.
 * No merge, rebase or pull request is created.
 */
class RemoteGitIntegrationTest {

	@TempDir
	Path tempDir;

	private Path repo;
	private Path bare;
	private ExecutionAwareWorkspaceRepository worktreeRepo;
	private CanonicalPipelineFixture fixture;
	private TaskCenterService taskCenterService;
	private ChangeService changeService;
	private CommitService commitService;
	private RemoteGitService remoteGitService;
	private InMemoryAuditRepository auditRepository;
	private String workspaceId;

	@BeforeEach
	void setUp() throws Exception {
		repo = tempDir.resolve("repo");
		Files.createDirectories(repo);
		bare = tempDir.resolve("bare.git");
		git(tempDir, "init", "--bare", bare.getFileName().toString());
		git(repo, "init", "-b", "main");
		git(repo, "config", "user.email", "test@example.com");
		git(repo, "config", "user.name", "Test");
		git(repo, "remote", "add", "origin", bare.toString());
		write(repo.resolve("a.txt"), "one\n");
		git(repo, "add", "a.txt");
		git(repo, "commit", "-m", "init");

		CommandExecutor commandExecutor = new CommandExecutor();
		worktreeRepo = new ExecutionAwareWorkspaceRepository(tempDir.resolve("execution-workspaces"));
		WorkspaceService workspaceService = new WorkspaceService(worktreeRepo,
			new ProcessGitCommandExecutor(commandExecutor));
		InMemoryWorkspaceRepository sourceWorkspaceRepo = new InMemoryWorkspaceRepository();
		WorkspaceService sourceWorkspaceService = new WorkspaceService(sourceWorkspaceRepo,
			new ProcessGitCommandExecutor(commandExecutor));
				workspaceId = workspaceService.createWorkspace("project-x", repo.toString()).getWorkspaceId();
		Workspace registeredSource = workspaceService.getWorkspace(workspaceId).orElseThrow();
		sourceWorkspaceRepo.save(new Workspace(workspaceId, registeredSource.getProjectId(),
			registeredSource.getPath(), registeredSource.getBranch(), WorkspaceStatus.READY,
			registeredSource.getCreatedAt(), registeredSource.getUpdatedAt()));


		CodexProperties codexProperties = new CodexProperties();
		codexProperties.setExecutable(executable("codex",
			"#!/usr/bin/env bash\nprintf 'change\\n' >> a.txt\necho 'codex executed'\nexit 0\n").toString());
		codexProperties.setApprovalPolicy(CodexApprovalPolicy.NEVER);
		codexProperties.setTimeout(Duration.ofMinutes(1));
		CodingWorkspaceProperties workspaceProperties = new CodingWorkspaceProperties();
		workspaceProperties.setAllowedRoots(List.of(tempDir.toString()));
		CodexOutputSchemaProvider schemaProvider = mock(CodexOutputSchemaProvider.class);
		when(schemaProvider.path()).thenReturn(tempDir.resolve("schema.json").toString());
		ArtifactContentLimiter limiter = new ArtifactContentLimiter(100_000);
		CodexExecutor codexExecutor = new CodexExecutor(commandExecutor,
			com.aidevos.orchestrator.execution.workspace.TestWorkspaceResolvers.create(workspaceProperties, new GitExecutor(commandExecutor)),
			new GitInspector(new GitExecutor(commandExecutor)),
			new CodexResultMapper(new ObjectMapper()), mock(CodingApprovalService.class), limiter,
			codexProperties, new CodexCommandBuilder(codexProperties, new CoderPromptBuilder(),
				schemaProvider), new UntrackedArtifactCollector(limiter, 100_000),
			null, ModelTestSupport.defaultResolver());

		fixture = new CanonicalPipelineFixture(tempDir, sourceWorkspaceService, workspaceService, codexExecutor,
			fakeProvider(), new FakeRunner(), new FakeBrowserExecutor(), "gpt-4o");
		taskCenterService = fixture.tasks;
		auditRepository = fixture.auditRepository;
		changeService = fixture.changes;
		commitService = new CommitService(new InMemoryCommitRepository(), changeService,
			workspaceService, new ProcessGitCommandExecutor(commandExecutor), fixture.audit);
		remoteGitService = new RemoteGitService(new InMemoryRemoteRepository(), commitService,
			workspaceService, new ProcessGitCommandExecutor(commandExecutor), fixture.audit);
	}

	@AfterEach
	void tearDown() {
		if (fixture != null) {
			fixture.close();
		}
	}

	@Test
	void shouldPushCommittedChangeToRemoteBranch() throws Exception {
		TaskRecord task = createApprovedTask();
		fixture.awaitChangeSet(task.getTaskId());
		String executionWorkspaceId = fixture.registerExecutionWorkspace(worktreeRepo, task.getTaskId());

		ChangeSet change = changeService.getChangesByTask(task.getTaskId()).get(0);
		changeService.startReview(change.getChangeId());
		changeService.approve(change.getChangeId(), "user-1");
		CommitRecord commit = commitService.commit(change.getChangeId());
		assertEquals(CommitStatus.SUCCESS, commit.getStatus());

		RemoteBranchRecord push = remoteGitService.push(commit.getCommitId(), null);

		// Push succeeded to origin; the remote branch carries the same hash.
		assertEquals(RemoteStatus.SUCCESS, push.getStatus());
		assertEquals("origin", push.getRemote());
		String remoteRef = gitOut(tempDir, "ls-remote", bare.toString(), "refs/heads/ai-dev-os/task/" + task.getTaskId());
		assertTrue(remoteRef.contains(commit.getGitHash()),
			"remote branch missing hash: " + remoteRef);
		assertEquals(commit.getGitHash(), gitOut(tempDir, "ls-remote", bare.toString(),
			"refs/heads/ai-dev-os/task/" + task.getTaskId()).split("\\s+")[0]);

		// Record queryable by task and by id; remote still configured.
		assertEquals(1, remoteGitService.getByTask(task.getTaskId()).size());
		assertEquals(push, remoteGitService.get(push.getRemoteId()).orElseThrow());
		assertTrue(gitOut(repo, "remote").contains("origin"));

		// Audit + Timeline: commit then push events on the task.
		assertTrue(events().stream().anyMatch(event -> event.type() == EventType.REMOTE_PUSH_STARTED
			&& task.getTaskId().equals(event.taskId())
			&& push.getRemoteId().equals(event.aggregateId())));
		assertTrue(events().stream().anyMatch(event -> event.type() == EventType.REMOTE_PUSH_SUCCESS
			&& task.getTaskId().equals(event.taskId())));

		TimelineService timelineService = new TimelineService(auditRepository,
			fixture.runRepository, new com.aidevos.orchestrator.job.JobStore(),
			new com.aidevos.orchestrator.execution.InMemoryExecutionRecordRepository(),
			new com.aidevos.orchestrator.task.TaskManager(), taskCenterService);
		UnifiedTimeline timeline = timelineService.timeline(task.getTaskId());
		assertEquals("TASK", timeline.scopeType());
		List<String> eventTypes = timeline.events().stream()
			.map(TimelineEventDTO::eventType).toList();
		assertTrue(eventTypes.contains("COMMIT_SUCCESS"), "missing commit: " + eventTypes);
		assertTrue(eventTypes.contains("REMOTE_PUSH_STARTED"), "missing push: " + eventTypes);
		assertTrue(eventTypes.contains("REMOTE_PUSH_SUCCESS"), "missing push success: " + eventTypes);
	}

	/** PHASE-1A：fake AiProviderClient 返回修改 a.txt 的合法 CodeChangeProposal。 */
	private AiProviderClient fakeProvider() {
		return (baseUrl, apiKey, model, systemPrompt, userPrompt) ->
			"{\"summary\":\"fixture change\",\"changes\":[{\"operation\":\"replace_text\","
				+ "\"path\":\"a.txt\",\"oldText\":\"one\\n\",\"newText\":\"one\\nchange\\n\"}]}";
	}

	private TaskRecord createApprovedTask() {
		TaskRecord task = taskCenterService.createTask(new CreateTaskRequest(
			"Implement login", "Append a line to a.txt", "Append a line to a.txt", "hermes",
			"project-x", workspaceId));
		taskCenterService.approve(task.getTaskId(), "reviewer");
		TaskRecord approved = taskCenterService.getTask(task.getTaskId()).orElseThrow();
		assertTrue(approved.getStatus() == TaskStatus.RUNNING,
			"taskError=" + approved.getErrorMessage());
		return approved;
	}

	private List<EventRecord> events() {
		return auditRepository.query(EventQuery.all());
	}

	private Path executable(String name, String script) throws Exception {
		Path file = tempDir.resolve(name);
		Files.writeString(file, script, StandardCharsets.UTF_8);
		Files.setPosixFilePermissions(file, EnumSet.of(PosixFilePermission.OWNER_READ,
			PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));
		return file;
	}

	private void write(Path file, String content) throws Exception {
		Files.writeString(file, content, StandardCharsets.UTF_8);
	}

	private void git(Path directory, String... args) throws Exception {
		gitOut(directory, args);
	}

	private String gitOut(Path directory, String... args) throws Exception {
		String[] command = new String[args.length + 1];
		command[0] = "git";
		System.arraycopy(args, 0, command, 1, args.length);
		Process process = new ProcessBuilder(command)
			.directory(directory.toFile())
			.redirectErrorStream(true)
			.start();
		String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		int exitCode = process.waitFor();
		assertEquals(0, exitCode, "git " + String.join(" ", args) + " failed: " + output);
		return output.trim();
	}

	private static final class FakeRunner implements TestCommandRunner {

		@Override
		public TestCommandResult run(String command, String workdir) {
			return new TestCommandResult(0, "BUILD SUCCESS", "");
		}
	}

	private static final class FakeBrowserExecutor implements BrowserTestExecutor {

		@Override
		public BrowserTestResult execute(String testId, String command) {
			return BrowserTestResult.success("ok", null);
		}
	}
}
