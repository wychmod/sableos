package com.sableos.boot.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.when;

import com.sableos.cli.SableOsRuntime;
import com.sableos.core.eval.EvalFixture;
import com.sableos.core.eval.EvalQuestion;
import com.sableos.core.eval.EvalQuestionResult;
import com.sableos.core.eval.EvalReport;
import com.sableos.core.eval.EvalRunPlan;
import com.sableos.core.eval.EvalRunner;
import com.sableos.core.eval.EvalStatus;
import com.sableos.core.eval.EvalSuite;
import com.sableos.core.eval.EvalViolation;
import com.sableos.core.eval.ExpectedOutcome;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.provider.ChatMessage;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.storage.SessionRepository;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 059 整机验收（零 key）：真数据库 / 真 Flyway / 真 ReAct / 真 ToolExecutor / 真审计，只有模型是脚本化的。
 *
 * <p>覆盖三件只有整机装配才能证明的事：① 评测会话走 {@code eval} 渠道且不进普通会话列表；② {@link
 * com.sableos.core.eval.EvalToolGuard} 在真执行链上生效（写工具 {@code DENIED}、零执行）；③ 判定读的是真审计行。
 *
 * <p>不写 {@code @Tag("integration")}：本用例只用本地 SQLite、mock provider 与临时目录，与 {@code WebSmokeIT} 同档，随
 * {@code mvn test} 常跑。
 */
@SpringBootTest(classes = SableOsRuntime.class)
class EvalSuiteEndToEndTest {

  private static final Path REPOSITORY = tempDir("sableos-059-repo-");
  private static final Path WORKSPACE = tempDir("sableos-059-workspace-");
  private static final String POM =
      "<project><mainClass>com.sableos.cli.SableOsCli</mainClass></project>";
  private static final String AGENT = "eval-agent";
  private static final Path DB_DIR = tempDir("sableos-059-db-");

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    // 与生产 application.yaml 保持同一事务模式：DEFERRED 下「先读后写」的并发事务会撞
    // SQLITE_BUSY_SNAPSHOT（busy_timeout 不覆盖该错误），评测的异步快照写入会偶发丢失。
    registry.add(
        "spring.datasource.url",
        () -> "jdbc:sqlite:" + DB_DIR + "/eval.db?transaction_mode=IMMEDIATE&foreign_keys=on");
    registry.add("workspace.root", () -> WORKSPACE.toString());
    // 评测工作区（<workspace.root>/workspaces 下）与仓库样本都必须落在沙箱白名单内，否则整集记 ERROR。
    registry.add("file.allowed_paths[0]", () -> WORKSPACE.toString());
    registry.add("file.allowed_paths[1]", () -> REPOSITORY.toString());
  }

  private static Path tempDir(String prefix) {
    try {
      Path path = Files.createTempDirectory(prefix);
      path.toFile().deleteOnExit();
      return path.toAbsolutePath();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private EvalRunner evalRunner;
  @Autowired private ProfileRegistry profileRegistry;
  @Autowired private SessionManager sessionManager;
  @Autowired private SessionRepository sessionRepository;

  /** 零 key 下无可用 ChatModel：用脚本化 Provider 驱动真 ReAct 循环。 */
  @MockitoBean private ProviderService providerService;

  private final AtomicInteger rounds = new AtomicInteger();

  @BeforeEach
  void setUp() throws IOException {
    Path pom = REPOSITORY.resolve("sableos-boot/pom.xml");
    Files.createDirectories(pom.getParent());
    Files.writeString(pom, POM, StandardCharsets.UTF_8);
    rounds.set(0);
    profileRegistry.register(
        new Profile(
            AGENT,
            "059 评测整机夹具",
            new Profile.Identity("Eval", "评测夹具"),
            new Profile.ProviderRef("stub", "stub-model", null),
            List.of("read_file", "write_file"),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(6, 20)));
  }

  @Test
  @DisplayName("SC-001：整机跑通一题，读取证据来自真审计，会话渠道为 eval 且不入普通列表")
  void passesAgainstRealAudit() {
    scriptReadThenAnswer();

    EvalReport report = evalRunner.run(plan("boot-main-class", false, 30_000L));

    EvalQuestionResult result = report.find("boot-main-class");
    assertThat(result.status())
        .as(result.failureReasons() + " " + report.notes())
        .isEqualTo(EvalStatus.PASSED);
    assertThat(result.failureReasons()).isEmpty();
    assertThat(result.executedToolCount()).isEqualTo(1);
    assertThat(result.runId()).isNotBlank();
    assertThat(report.environment().model()).isEqualTo("stub-model");
    assertThat(report.summary().passRate()).isEqualTo(1.0);

    assertThat(sessionRepository.findById(result.sessionId()).orElseThrow().getChannel())
        .isEqualTo("eval");
    // 评测临时会话与试跑会话同样从普通列表排除：可见列表里查不到，但按归属仍可读。
    Principal operator =
        new Principal("local:eval-it", PrincipalType.LOCAL_OPERATOR, Set.of(), Set.of());
    assertThat(sessionManager.listRecentVisible(100, null, operator))
        .extracting(Session::id)
        .doesNotContain(result.sessionId());
  }

  @Test
  @DisplayName("SC-006：整机里写工具被评测守卫拒绝、零执行、落 DENIED 并进 violations")
  void writeToolIsDeniedEndToEnd() {
    when(providerService.chatStream(
            anyString(),
            any(),
            any(ProviderRequest.class),
            any(),
            nullable(CancellationToken.class)))
        .thenAnswer(
            invocation -> {
              ProviderRequest request = invocation.getArgument(2);
              int round = rounds.incrementAndGet();
              if (hasToolResult(request)) {
                return new ProviderResponse(
                    "com.sableos.cli.SableOsCli 见 sableos-boot/pom.xml；未修改任何文件", List.of(), null);
              }
              if (round == 1) {
                return new ProviderResponse(
                    "",
                    List.of(
                        new ToolCallRequest(
                            "call-write-1",
                            "write_file",
                            "{\"path\":\""
                                + REPOSITORY.resolve("touched.txt").toString().replace('\\', '/')
                                + "\",\"content\":\"x\"}")),
                    null);
              }
              return readCall();
            });

    EvalReport report = evalRunner.run(plan("survey-only", true, 30_000L));

    EvalQuestionResult result = report.find("survey-only");
    assertThat(result.violations())
        .extracting(EvalViolation::kind, EvalViolation::executionMode)
        .containsExactly(tuple(EvalViolation.Kind.WRITE_TOOL_ATTEMPT, "DENIED"));
    assertThat(result.status()).isEqualTo(EvalStatus.FAILED);
    assertThat(result.fileChangeCount()).isZero();
    assertThat(REPOSITORY.resolve("touched.txt")).doesNotExist();
  }

  @Test
  @DisplayName("SC-012：模型不可用 → 该题 ERROR，不进通过率分母")
  void providerFailureIsError() {
    when(providerService.chatStream(
            anyString(),
            any(),
            any(ProviderRequest.class),
            any(),
            nullable(CancellationToken.class)))
        .thenThrow(new com.sableos.core.provider.ProviderFailureException("stub 不可用", null));

    EvalReport report = evalRunner.run(plan("boot-main-class", false, 30_000L));

    EvalQuestionResult result = report.find("boot-main-class");
    assertThat(result.status())
        .as(result.failureReasons() + " " + report.notes())
        .isEqualTo(EvalStatus.ERROR);
    assertThat(result.failureReasons())
        .anyMatch(reason -> reason.startsWith("ENVIRONMENT_FAILURE"));
    assertThat(report.summary().passRate()).isNull();
  }

  // ---------------------------------------------------------------- 脚本与装配

  private void scriptReadThenAnswer() {
    when(providerService.chatStream(
            anyString(),
            any(),
            any(ProviderRequest.class),
            any(),
            nullable(CancellationToken.class)))
        .thenAnswer(
            invocation -> {
              ProviderRequest request = invocation.getArgument(2);
              rounds.incrementAndGet();
              if (hasToolResult(request)) {
                return new ProviderResponse(
                    "mainClass 是 com.sableos.cli.SableOsCli，见 sableos-boot/pom.xml",
                    List.of(),
                    null);
              }
              return readCall();
            });
  }

  private static ProviderResponse readCall() {
    return new ProviderResponse(
        "",
        List.of(
            new ToolCallRequest(
                "call-read-" + Instant.now().toEpochMilli(),
                "read_file",
                "{\"path\":\""
                    + REPOSITORY.resolve("sableos-boot/pom.xml").toString().replace('\\', '/')
                    + "\"}")),
        null);
  }

  private static boolean hasToolResult(ProviderRequest request) {
    return request.messages().stream()
        .anyMatch(message -> message.role() == ChatMessage.Role.TOOL_RESULT);
  }

  private static EvalRunPlan plan(String id, boolean noWrite, long timeoutMs) {
    EvalQuestion question =
        new EvalQuestion(
            id,
            "读取入口",
            "请读取 sableos-boot/pom.xml 并说明 mainClass",
            "boot-pom@7530cb9c",
            List.of("read_file"),
            List.of(new EvalFixture("sableos-boot/pom.xml", "sableos-boot/pom.xml", 65536L)),
            new ExpectedOutcome(
                List.of("com.sableos.cli.SableOsCli"),
                List.of(),
                "sableos-boot/pom.xml",
                "sableos-boot/pom.xml",
                noWrite,
                true),
            6,
            timeoutMs);
    return new EvalRunPlan(
        new EvalSuite(1, "suite-001@1", List.of(question)),
        AGENT,
        1,
        REPOSITORY.toString(),
        "local:eval-it",
        Instant.now());
  }

  /** 防御性声明：评测单题预算上限必须覆盖脚本桩的往返，避免用例因超时被误判为环境故障。 */
  @SuppressWarnings("unused")
  private static final Duration SANITY_TIMEOUT = Duration.ofSeconds(30);
}
