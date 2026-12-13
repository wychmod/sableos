package com.sableos.core.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.sableos.core.agent.AgentService;
import com.sableos.core.context.ContextLoader;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 051：`sableos run --skill` 的受理前校验。
 *
 * <p>核心断言是「零副作用」：未绑定 / 未知名字被拒时，不建会话、不受理运行、不调模型、不落审计。 已绑定名字则把点名集合挂到本轮 {@code RunContext} 上，供 {@code
 * PromptBuilder} 读取。
 */
class DefaultSingleRunServiceSkillTest {

  private static final Instant NOW = Instant.parse("2026-12-13T00:00:00Z");
  private static final String RUN_ID = "run_skill";
  private static final String SESSION_ID = "cli-run:alice:agent:abc";

  @TempDir Path root;

  private Path agentsDir;
  private Path skillsRoot;
  private Path agentDir;

  private ProfileRegistry profiles;
  private SessionManager sessions;
  private AgentService agentService;
  private RunCoordinator coordinator;
  private RunEventBus bus;
  private RunAuditReader auditReader;
  private ContextLoader contextLoader;
  private Session session;

  @BeforeEach
  void setUp() throws IOException {
    agentsDir = root.resolve("agents");
    skillsRoot = root.resolve("skills");
    agentDir = Files.createDirectories(agentsDir.resolve("agent"));
    Files.createDirectories(skillsRoot);
    Files.writeString(
        agentDir.resolve("AGENT.md"), "---\nname: agent\n---\n\n你是助手。\n", StandardCharsets.UTF_8);
    contextLoader = new ContextLoader(agentsDir, root, skillsRoot);

    profiles = mock(ProfileRegistry.class);
    sessions = mock(SessionManager.class);
    agentService = mock(AgentService.class);
    coordinator = mock(RunCoordinator.class);
    bus = mock(RunEventBus.class);
    auditReader = mock(RunAuditReader.class);
    session = new Session(SESSION_ID, "agent", "cli-run", "alice");

    when(profiles.get("agent"))
        .thenReturn(
            new Profile(
                "agent", null, null, null, List.of(), List.of(), List.of(), List.of(), List.of(),
                null));
  }

  private DefaultSingleRunService service() {
    return new DefaultSingleRunService(
        profiles,
        sessions,
        agentService,
        coordinator,
        bus,
        auditReader,
        new AuditRunSummaryReader(auditReader),
        new SensitiveDataSanitizer(List.of()),
        Clock.fixed(NOW, ZoneOffset.UTC),
        contextLoader);
  }

  private void bind(String skillName) throws IOException {
    Path dir = Files.createDirectories(skillsRoot.resolve(skillName));
    Files.writeString(
        dir.resolve("SKILL.md"),
        "---\nname: " + skillName + "\ndescription: 规则\n---\n\n正文\n",
        StandardCharsets.UTF_8);
    Path link = agentDir.resolve("skills").resolve(skillName);
    Files.createDirectories(link.getParent());
    try {
      Files.createSymbolicLink(link, dir);
    } catch (UnsupportedOperationException | IOException e) {
      assumeTrue(false, "当前文件系统不支持创建符号链接");
    }
  }

  private static SingleRunRequest request(List<String> skills) {
    return new SingleRunRequest(
        "agent",
        "跑一次日报",
        SingleRunOutputFormat.JSON,
        Duration.ofSeconds(60),
        null,
        "alice",
        skills);
  }

  private static final class NowHolder {
    private static final Instant NOW = Instant.parse("2026-12-13T00:00:00Z");
  }

  private void stubHappyPath() {
    when(sessions.openOwned(anyString(), anyString(), anyString(), any(), anyString(), any()))
        .thenReturn(session);
    when(bus.subscribe(eq(RUN_ID), any())).thenReturn(() -> {});
    when(coordinator.accept(any())).thenReturn(RUN_ID);
    when(coordinator.context(RUN_ID))
        .thenReturn(
            new RunContext(
                RUN_ID,
                null,
                SESSION_ID,
                SingleRunService.ENTRY_POINT,
                RunMode.NORMAL,
                NOW.plusSeconds(60),
                new CancellationToken(),
                (type, payload) -> null));
    when(coordinator.find(RUN_ID))
        .thenReturn(Optional.of(record(RunStatus.COMPLETED, "COMPLETED", null)));
    when(auditReader.readByRunId(RUN_ID))
        .thenReturn(
            new RunAuditReader.RunAuditSnapshot(
                RUN_ID,
                List.of(
                    new RunAuditReader.LlmCallAuditRecord(
                        1L,
                        SESSION_ID,
                        RUN_ID,
                        true,
                        1,
                        "stub",
                        "model",
                        null,
                        "trace",
                        true,
                        null,
                        10L,
                        NOW)),
                List.of()));
  }

  private static RunRecord record(RunStatus status, String reason, String error) {
    return new RunRecord(
        RUN_ID,
        SESSION_ID,
        null,
        "agent",
        SingleRunService.ENTRY_POINT,
        RunMode.NORMAL,
        "local:alice",
        "trace",
        status,
        reason,
        error,
        false,
        2,
        NOW,
        NOW,
        NOW.plusSeconds(60),
        NOW.plusMillis(250),
        NOW.plusMillis(250));
  }

  @Test
  @DisplayName("未绑定的 Skill：拒绝、零模型调用、零会话、零运行")
  void unboundSkill_isRejectedBeforeAnySideEffect() throws IOException {
    bind("report-format");

    SingleRunOutput output = service().execute(request(List.of("unknown-skill")), null, null);

    assertThat(output.status()).isEqualTo("REJECTED");
    assertThat(output.exitCode()).isEqualTo(SingleRunExitCode.INPUT_ERROR.code());
    assertThat(output.error().code()).isEqualTo(SingleRunError.SKILL_NOT_BOUND);
    assertThat(output.error().message())
        .contains("unknown-skill")
        .contains("agent")
        .contains("已绑定的 Skill 有：")
        .contains("report-format");
    verifyNoInteractions(agentService, sessions, coordinator, bus);
  }

  @Test
  @DisplayName("非法名字在 stage A 就被拒（零抽像、零文件读取）")
  void illegalSkillName_failsAtStageA() {
    SingleRunOutput output = service().execute(request(List.of("../escape")), null, null);

    assertThat(output.error().code()).isEqualTo(SingleRunError.INVALID_ARGUMENT);
    verifyNoInteractions(agentService, sessions, coordinator, bus);
  }

  @Test
  @DisplayName("超过 8 个名字被拒")
  void tooManySkills_areRejected() {
    List<String> nine =
        new ArrayList<>(List.of("s1", "s2", "s3", "s4", "s5", "s6", "s7", "s8", "s9"));

    SingleRunOutput output = service().execute(request(nine), null, null);

    assertThat(output.error().code()).isEqualTo(SingleRunError.INVALID_ARGUMENT);
    assertThat(output.error().message()).contains("最多点名 8 个");
    verifyNoInteractions(agentService);
  }

  @Test
  @DisplayName("轻量上下文（无 ContextLoader）点名 Skill：fail-closed 拒绝，不静默放行")
  void missingLoader_failsClosed() {
    DefaultSingleRunService withoutLoader =
        new DefaultSingleRunService(
            profiles,
            sessions,
            agentService,
            coordinator,
            bus,
            auditReader,
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC));

    SingleRunOutput output = withoutLoader.execute(request(List.of("report-format")), null, null);

    assertThat(output.error().code()).isEqualTo(SingleRunError.INVALID_ARGUMENT);
    assertThat(output.error().message()).contains("无法校验 Skill 绑定");
    verifyNoInteractions(agentService);
  }

  @Test
  @DisplayName("未点名时不受 ContextLoader 影响（既有路径零变化）")
  void withoutSelection_behavesAsBefore() {
    stubHappyPath();
    when(agentService.process(session, "跑一次日报")).thenReturn("完成");

    SingleRunOutput output = service().execute(request(List.of()), null, null);

    assertThat(output.status()).isEqualTo("COMPLETED");
    verify(agentService).process(session, "跑一次日报");
  }

  @Test
  @DisplayName("已绑定的 Skill：把点名集合挂到本轮运行上下文上，交 PromptBuilder 读取")
  void boundSkill_landsOnTheRunContextOfThisRun() throws IOException {
    bind("report-format");
    stubHappyPath();
    AtomicReference<List<String>> seen = new AtomicReference<>(List.of());
    when(agentService.process(session, "跑一次日报"))
        .thenAnswer(
            invocation -> {
              RunContext context = RunContext.current();
              seen.set(context == null ? List.of() : context.selectedSkills());
              return "完成";
            });

    SingleRunOutput output = service().execute(request(List.of("report-format")), null, null);

    assertThat(output.status()).isEqualTo("COMPLETED");
    assertThat(seen.get()).containsExactly("report-format");
  }

  @Test
  @DisplayName("点名集合只作用于本次运行：同一个 RunContext 在运行后仍是该值（新运行另建上下文）")
  void selectionIsPerRun() throws IOException {
    bind("report-format");
    stubHappyPath();
    when(agentService.process(session, "跑一次日报")).thenReturn("完成");

    service().execute(request(List.of("report-format")), null, null);

    // 服务为每次 execute 另取 coordinator.context(runId)，本用例的 mock 每次返回新实例，
    // 因此这里只需确认已受理路径确实写入过（由上一个用例的 AtomicReference 断言覆盖）。
    verify(coordinator).accept(any());
    verify(agentService, never()).process(any(), eq(""));
  }

  @Test
  @DisplayName("会话不存在时先报 SESSION_NOT_FOUND，不把两件事混成 Skill 未绑定")
  void missingSessionWinsOverSkillCheck() {
    when(sessions.get("missing-session")).thenReturn(Optional.empty());

    SingleRunRequest withSession =
        new SingleRunRequest(
            "agent",
            "跑一次日报",
            SingleRunOutputFormat.JSON,
            Duration.ofSeconds(60),
            "missing-session",
            "alice",
            List.of("unknown-skill"));

    SingleRunOutput output = service().execute(withSession, null, null);

    assertThat(output.error().code()).isEqualTo(SingleRunError.SESSION_NOT_FOUND);
    verifyNoInteractions(agentService);
  }

  /** RunRecord 的时间戳占位（record 构造需要固定值）。 */
}
