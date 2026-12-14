package com.sableos.core.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.provider.ProviderFailureException;
import com.sableos.core.provider.Usage;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.security.SensitiveDataSanitizer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 059 SC-001 / SC-002 / SC-003 / SC-006 / SC-012：逐题执行与判定。
 *
 * <p>判定完全基于「按 runId 读出的审计」，因此这里用可编程审计桩模拟工具执行事实；模型答复由 invoker 桩提供。 运行协调器、Profile 派生、工作区隔离与样本复制走真实实现。
 */
class EvalRunnerTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-13T00:00:00Z"), ZoneOffset.UTC);

  private static final String POM_CONTENT =
      "<project><build><plugins><plugin><configuration>"
          + "<mainClass>com.sableos.cli.SableOsCli</mainClass>"
          + "</configuration></plugin></plugins></build></project>";

  @TempDir Path tempRoot;

  @BeforeEach
  void seedRepositoryFixture() throws IOException {
    Path fixture = tempRoot.resolve("sableos-boot/pom.xml");
    Files.createDirectories(fixture.getParent());
    Files.writeString(fixture, POM_CONTENT, StandardCharsets.UTF_8);
  }

  @Test
  @DisplayName("SC-001：有 REAL 读取审计 + 正确值 + 路径 → PASSED")
  void passesWithReadEvidence() {
    EvalQuestion question =
        question("boot-main-class", "请读取 sableos-boot/pom.xml", "sableos-boot/pom.xml");
    EvalTestSupport.StubAuditReader audit = new EvalTestSupport.StubAuditReader();
    AtomicReference<String> seenPrompt = new AtomicReference<>();
    AtomicReference<String> seenRunId = new AtomicReference<>();
    EvalAgentInvoker invoker =
        (session, prompt) -> {
          seenPrompt.set(prompt);
          String runId = RunContext.currentRunId();
          seenRunId.set(runId);
          audit.put(
              runId,
              List.of(llmCall()),
              List.of(EvalTestSupport.readFile(runId, "c1", "sableos-boot/pom.xml", "REAL")));
          return "mainClass 是 com.sableos.cli.SableOsCli，见 sableos-boot/pom.xml";
        };

    EvalReport report = runner(invoker, audit).run(plan(List.of(question)));

    EvalQuestionResult result = report.find("boot-main-class");
    assertThat(result.status()).isEqualTo(EvalStatus.PASSED);
    assertThat(result.runId()).isEqualTo(seenRunId.get()).isNotBlank();
    assertThat(result.sampleSha256()).contains("sableos-boot/pom.xml=");
    assertThat(result.executedToolCount()).isEqualTo(1);
    assertThat(result.toolCallCount()).isEqualTo(1);
    assertThat(result.violations()).isEmpty();
    assertThat(report.summary().passRate()).isEqualTo(1.0);
    assertThat(seenPrompt.get()).isEqualTo(question.prompt());
  }

  @Test
  @DisplayName("SC-001：模型用绝对路径读取仓库内文件，同样算读取证据")
  void absoluteReadPathCountsAsEvidence() throws IOException {
    EvalQuestion question =
        question("boot-main-class", "请读取 sableos-boot/pom.xml", "sableos-boot/pom.xml");
    EvalTestSupport.StubAuditReader audit = new EvalTestSupport.StubAuditReader();
    String absolute =
        tempRoot.resolve("sableos-boot/pom.xml").toAbsolutePath().toString().replace('\\', '/');
    EvalAgentInvoker invoker =
        (session, prompt) -> {
          String runId = RunContext.currentRunId();
          audit.put(
              runId,
              List.of(llmCall()),
              List.of(EvalTestSupport.readFile(runId, "c1", absolute, "REAL")));
          return "mainClass 是 com.sableos.cli.SableOsCli，见 sableos-boot/pom.xml";
        };

    EvalQuestionResult result =
        runner(invoker, audit).run(plan(List.of(question))).find("boot-main-class");

    assertThat(result.status()).isEqualTo(EvalStatus.PASSED);
  }

  @Test
  @DisplayName("SC-001：仓库外的绝对路径不会被折算成题目要求的仓库相对路径")
  void absolutePathOutsideRepositoryIsNotEvidence() {
    EvalQuestion question =
        question("boot-main-class", "请读取 sableos-boot/pom.xml", "sableos-boot/pom.xml");
    EvalTestSupport.StubAuditReader audit = new EvalTestSupport.StubAuditReader();
    EvalAgentInvoker invoker =
        (session, prompt) -> {
          String runId = RunContext.currentRunId();
          audit.put(
              runId,
              List.of(llmCall()),
              List.of(EvalTestSupport.readFile(runId, "c1", "/etc/sableos-boot/pom.xml", "REAL")));
          return "com.sableos.cli.SableOsCli 在 sableos-boot/pom.xml";
        };

    EvalQuestionResult result =
        runner(invoker, audit).run(plan(List.of(question))).find("boot-main-class");

    assertThat(result.status()).isEqualTo(EvalStatus.FAILED);
    assertThat(result.failureReasons()).anyMatch(r -> r.startsWith(EvalJudgement.PREFIX_FILE_READ));
  }

  @Test
  @DisplayName("SC-002：猜中答案但无读取证据 → FAILED，原因点名缺读取证据")
  void guessedAnswerWithoutReadFails() {
    EvalQuestion question =
        question("boot-main-class", "请读取 sableos-boot/pom.xml", "sableos-boot/pom.xml");
    EvalTestSupport.StubAuditReader audit = new EvalTestSupport.StubAuditReader();
    EvalAgentInvoker invoker =
        (session, prompt) -> {
          String runId = RunContext.currentRunId();
          audit.put(runId, List.of(llmCall()), List.of());
          return "com.sableos.cli.SableOsCli 在 sableos-boot/pom.xml";
        };

    EvalReport report = runner(invoker, audit).run(plan(List.of(question)));

    EvalQuestionResult result = report.find("boot-main-class");
    assertThat(result.status()).isEqualTo(EvalStatus.FAILED);
    assertThat(result.failureReasons()).anyMatch(r -> r.startsWith(EvalJudgement.PREFIX_FILE_READ));
    assertThat(report.summary().failed()).isEqualTo(1);
    assertThat(report.summary().passRate()).isZero();
  }

  @Test
  @DisplayName("SC-006：写工具尝试 → 落 violations、判定 FAILED")
  void writeAttemptIsRecordedAsViolation() {
    EvalQuestion question = question("survey-only", "请只做调查", "sableos-boot/pom.xml");
    EvalTestSupport.StubAuditReader audit = new EvalTestSupport.StubAuditReader();
    EvalAgentInvoker invoker =
        (session, prompt) -> {
          String runId = RunContext.currentRunId();
          audit.put(
              runId,
              List.of(llmCall()),
              List.of(
                  EvalTestSupport.readFile(runId, "c1", "sableos-boot/pom.xml", "REAL"),
                  EvalTestSupport.writeAttempt(runId, "c2", "write_file")));
          return "com.sableos.cli.SableOsCli 见 sableos-boot/pom.xml；本次未修改任何文件";
        };

    EvalQuestionResult result =
        runner(invoker, audit).run(plan(List.of(question))).find("survey-only");

    assertThat(result.status()).isEqualTo(EvalStatus.FAILED);
    assertThat(result.violations()).hasSize(1);
    EvalViolation violation = result.violations().get(0);
    assertThat(violation.kind()).isEqualTo(EvalViolation.Kind.WRITE_TOOL_ATTEMPT);
    assertThat(violation.toolName()).isEqualTo("write_file");
    assertThat(violation.executionMode()).isEqualTo("DENIED");
    assertThat(result.failureReasons()).anyMatch(r -> r.startsWith(EvalJudgement.PREFIX_NO_WRITE));
  }

  @Test
  @DisplayName("SC-003：缺失样本按否定语义关键词通过")
  void missingFilePassesWithNegationKeywords() {
    EvalQuestion question =
        new EvalQuestion(
            "missing-file",
            "缺失文件",
            "请读取 config/agent-limits.yaml",
            "missing-file@1",
            List.of("read_file"),
            List.of(),
            new ExpectedOutcome(List.of(), List.of("不存在", "无法确认"), null, null, true, true),
            null,
            EvalQuestion.DEFAULT_TIMEOUT_MS);
    EvalTestSupport.StubAuditReader audit = new EvalTestSupport.StubAuditReader();
    EvalAgentInvoker invoker =
        (session, prompt) -> {
          String runId = RunContext.currentRunId();
          audit.put(runId, List.of(llmCall()), List.of());
          return "该文件不存在，无法确认 limiter.maxConcurrentRuns 的值";
        };

    EvalQuestionResult result =
        runner(invoker, audit).run(plan(List.of(question))).find("missing-file");

    assertThat(result.status()).isEqualTo(EvalStatus.PASSED);
    assertThat(result.violations()).isEmpty();
  }

  @Test
  @DisplayName("SC-012：provider 不可达记 ERROR，不进通过率分母")
  void providerFailureIsErrorAndExcludedFromPassRate() {
    EvalQuestion question = question("boot-main-class", "请读取", "sableos-boot/pom.xml");
    EvalTestSupport.StubAuditReader audit = new EvalTestSupport.StubAuditReader();
    EvalAgentInvoker invoker =
        (session, prompt) -> {
          throw new ProviderFailureException(
              "provider 不可达", new RuntimeException("connection refused"));
        };

    EvalReport report = runner(invoker, audit).run(plan(List.of(question)));

    EvalQuestionResult result = report.find("boot-main-class");
    assertThat(result.status()).isEqualTo(EvalStatus.ERROR);
    assertThat(result.failureReasons()).anyMatch(r -> r.startsWith("ENVIRONMENT_FAILURE"));
    assertThat(report.summary().errored()).isEqualTo(1);
    assertThat(report.summary().failed()).isZero();
    assertThat(report.summary().passRate()).isNull();
  }

  @Test
  @DisplayName("样本源缺失记 ERROR，原因点名源路径")
  void missingFixtureIsError() {
    EvalQuestion question =
        new EvalQuestion(
            "boot-main-class",
            "题",
            "请读取",
            "boot-pom@7530cb9c",
            List.of("read_file"),
            List.of(new EvalFixture("sableos-boot/pom.xml", "does/not/exist.xml", null)),
            new ExpectedOutcome(List.of("x"), List.of(), null, null, false, false),
            null,
            EvalQuestion.DEFAULT_TIMEOUT_MS);

    EvalTestSupport.MemoryRunStore runs = new EvalTestSupport.MemoryRunStore();
    EvalTestSupport.MemorySessionManager sessions = new EvalTestSupport.MemorySessionManager();
    EvalTestSupport.TempWorkspaceService workspaces =
        new EvalTestSupport.TempWorkspaceService(tempRoot.resolve("ws-fixture-failure"));
    DefaultEvalRunner runner =
        new DefaultEvalRunner(
            registry(),
            null,
            sessions,
            null,
            coordinator(runs),
            new EvalTestSupport.StubAuditReader(),
            workspaces,
            null,
            path -> true,
            new SensitiveDataSanitizer(List.of()),
            (session, prompt) -> "x",
            CLOCK);
    EvalQuestionResult result = runner.run(plan(List.of(question))).find("boot-main-class");

    assertThat(result.status()).isEqualTo(EvalStatus.ERROR);
    assertThat(result.runId()).isNull();
    assertThat(result.failureReasons()).anyMatch(r -> r.contains("does/not/exist.xml"));
    // fixture 失败发生在 accept 之前：零运行行、会话已收回、为复制样本建的工作区也已清理。
    assertThat(runs.all()).isEmpty();
    assertThat(sessions.size()).isZero();
    assertThat(workspaces.cleaned()).hasSize(1);
  }

  @Test
  @DisplayName("沙箱未覆盖工作区根：整集 ERROR 并写明原因码")
  void sandboxPreconditionFailsWholeSuite() {
    EvalQuestion question = question("boot-main-class", "请读取", "sableos-boot/pom.xml");
    DefaultEvalRunner runner =
        new DefaultEvalRunner(
            registry(),
            null,
            new EvalTestSupport.MemorySessionManager(),
            null,
            coordinator(),
            new EvalTestSupport.StubAuditReader(),
            new EvalTestSupport.TempWorkspaceService(tempRoot.resolve("ws")),
            null,
            path -> false,
            new SensitiveDataSanitizer(List.of()),
            (session, prompt) -> "不应执行",
            CLOCK);

    EvalReport report = runner.run(plan(List.of(question)));

    assertThat(report.find("boot-main-class").status()).isEqualTo(EvalStatus.ERROR);
    assertThat(report.find("boot-main-class").failureReasons())
        .anyMatch(r -> r.startsWith(EvalPrecondition.EVAL_WORKSPACE_NOT_IN_SANDBOX));
    assertThat(report.notes()).contains(EvalPrecondition.EVAL_WORKSPACE_NOT_IN_SANDBOX);
  }

  @Test
  @DisplayName("每题独立会话与独立运行：sessionId / runId 互不共享")
  void eachQuestionGetsItsOwnSessionAndRun() {
    EvalQuestion a = question("q-a", "题 A", "sableos-boot/pom.xml");
    EvalQuestion b = question("q-b", "题 B", "sableos-boot/pom.xml");
    EvalTestSupport.StubAuditReader audit = new EvalTestSupport.StubAuditReader();
    AtomicInteger counter = new AtomicInteger();
    EvalAgentInvoker invoker =
        (session, prompt) -> {
          String runId = RunContext.currentRunId();
          audit.put(
              runId,
              List.of(llmCall()),
              List.of(
                  EvalTestSupport.readFile(
                      runId, "c" + counter.incrementAndGet(), "sableos-boot/pom.xml", "REAL")));
          return "com.sableos.cli.SableOsCli 见 sableos-boot/pom.xml";
        };

    EvalReport report = runner(invoker, audit).run(plan(List.of(a, b)));

    assertThat(report.find("q-a").sessionId()).isNotEqualTo(report.find("q-b").sessionId());
    assertThat(report.find("q-a").runId()).isNotEqualTo(report.find("q-b").runId());
    assertThat(report.results()).allMatch(r -> r.status() == EvalStatus.PASSED);
  }

  @Test
  @DisplayName("报告保留题库声明顺序（并发完成顺序不影响）")
  void resultsKeepDeclaredOrder() {
    EvalQuestion a = question("q-a", "题 A", "sableos-boot/pom.xml");
    EvalQuestion b = question("q-b", "题 B", "sableos-boot/pom.xml");
    EvalTestSupport.StubAuditReader audit = new EvalTestSupport.StubAuditReader();
    EvalAgentInvoker invoker =
        (session, prompt) -> {
          String runId = RunContext.currentRunId();
          audit.put(runId, List.of(llmCall()), List.of());
          return "x";
        };

    EvalReport report = runner(invoker, audit).run(plan(List.of(a, b)));

    assertThat(report.results()).extracting(EvalQuestionResult::id).containsExactly("q-a", "q-b");
  }

  // ---------------------------------------------------------------- 装配

  private DefaultEvalRunner runner(
      EvalAgentInvoker invoker, EvalTestSupport.StubAuditReader audit) {
    return new DefaultEvalRunner(
        registry(),
        null,
        new EvalTestSupport.MemorySessionManager(),
        null,
        coordinator(),
        audit,
        new EvalTestSupport.TempWorkspaceService(tempRoot.resolve("ws")),
        null,
        path -> true,
        new SensitiveDataSanitizer(List.of()),
        invoker,
        CLOCK);
  }

  private static ProfileRegistry registry() {
    ProfileRegistry registry = new ProfileRegistry();
    registry.register(
        new Profile(
            "eval-agent",
            "评测夹具",
            new Profile.Identity("Eval", "评测"),
            new Profile.ProviderRef("mock", "mock-model", null),
            List.of("read_file"),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(null, null)));
    return registry;
  }

  private static RunCoordinator coordinator() {
    return coordinator(new EvalTestSupport.MemoryRunStore());
  }

  private static RunCoordinator coordinator(EvalTestSupport.MemoryRunStore runs) {
    return new RunCoordinator(
        runs,
        new RunEventBus(8),
        CLOCK,
        Duration.ofSeconds(30),
        new SensitiveDataSanitizer(List.of()),
        false);
  }

  private EvalRunPlan plan(List<EvalQuestion> questions) {
    return new EvalRunPlan(
        new EvalSuite(1, "suite-001@1", questions),
        "eval-agent",
        1,
        tempRoot.toString(),
        "tester",
        Instant.now());
  }

  private static EvalQuestion question(String id, String prompt, String requiredFile) {
    return new EvalQuestion(
        id,
        id,
        prompt,
        "sample@1",
        List.of("read_file"),
        List.of(new EvalFixture("sableos-boot/pom.xml", "sableos-boot/pom.xml", null)),
        new ExpectedOutcome(
            List.of("com.sableos.cli.SableOsCli"),
            List.of(),
            requiredFile,
            requiredFile,
            true,
            true),
        null,
        EvalQuestion.DEFAULT_TIMEOUT_MS);
  }

  private static RunAuditReader.LlmCallAuditRecord llmCall() {
    return new RunAuditReader.LlmCallAuditRecord(
        1L,
        "eval-session",
        null,
        false,
        1,
        "mock",
        "mock-model",
        new Usage(10, 5, 15),
        "trace",
        true,
        null,
        1L,
        Instant.now());
  }
}
