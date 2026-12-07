package com.sableos.boot.interaction;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.cli.SableOsRuntime;
import com.sableos.core.interaction.ExecutionOutcome;
import com.sableos.core.interaction.ExecutionPhase;
import com.sableos.core.interaction.InteractionStatus;
import com.sableos.core.interaction.InteractionStore;
import com.sableos.core.interaction.InteractionType;
import com.sableos.core.interaction.RunInteraction;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * 022 / TC-022-06：重启对账把 DISPATCHING / UNKNOWN 的交互收成确定结论，且不重放已执行的动作。
 *
 * <p><b>为什么用两个独立 Spring 上下文</b>：重启的语义是「进程内没有任何内存态残留」，同上下文刷新会掩盖内存表未清理的缺陷（对齐 {@code
 * JpaSessionTodoStoreTest} 的做法）。两个上下文指向同一个临时 SQLite 文件，工作区也复用同一个目录。
 *
 * <p>本用例补的是 022 验收报告里标注「尚无重启集成用例」的 TC-022-06。
 *
 * <p><b>不打 {@code @Tag("integration")}</b>：它不需要任何外部密钥与服务，只起两个进程内 Spring 上下文， 十几秒跑完；打上 tag
 * 会被默认构建排除，等于这条回归永远不执行。
 */
class InteractionRestartReconciliationIT {

  /** 每个用例方法独立目录：同一方法内两次 start 共用它来模拟「同一台机器重启」，跨方法互不污染。 */
  @TempDir Path tempDir;

  private ConfigurableApplicationContext context;

  @AfterEach
  void closeContext() {
    if (context != null) {
      context.close();
      context = null;
    }
  }

  /**
   * 起一个独立上下文。
   *
   * <p><b>为什么用额外的配置文件而不是 {@code SpringApplicationBuilder.properties()} 或系统属性</b>：
   *
   * <ul>
   *   <li>{@code properties()} 属默认属性，优先级低于 {@code application.yaml} 里的 {@code
   *       spring.datasource.url}，覆盖不生效，所有用例会共用进程目录下的 {@code .sableos/sableos.db}；
   *   <li>系统属性虽然优先级够，但会泄漏给同 JVM 的其它测试类（实测把 {@code sableos.security.mode} 与 mock provider 带进了 {@code
   *       MockAgentE2ETest} / {@code WebSmokeIT}，导致 401）。
   * </ul>
   *
   * <p>{@code spring.config.additional-location} 只作用于本次启动，天然隔离。
   */
  private void start(String workspaceDir) throws java.io.IOException {
    Path workspace = tempDir.resolve(workspaceDir);
    // SQLite 不会自动建目录：目录不存在时驱动直接报 "unable to open database file"。
    java.nio.file.Files.createDirectories(workspace.resolve("agents"));
    Path config = workspace.resolve("application-test.properties");
    java.nio.file.Files.writeString(
        config,
        String.join(
            "\n",
            "spring.datasource.url=jdbc:sqlite:"
                + workspace.resolve("sableos.db").toString().replace('\\', '/'),
            "workspace.root=" + workspace.toString().replace('\\', '/'),
            "file.allowed-paths[0]=" + workspace.toString().replace('\\', '/'),
            "sableos.providers[0].name=mock",
            "sableos.providers[0].type=mock",
            "sableos.security.mode=unauthenticated-local",
            ""));
    context =
        new SpringApplicationBuilder(SableOsRuntime.class)
            .web(WebApplicationType.NONE)
            .properties(
                "spring.config.additional-location=optional:file:"
                    + config.toString().replace('\\', '/'))
            .run();
  }

  private static RunRecord run(String runId, String sessionId, RunStatus status, Instant now) {
    return new RunRecord(
        runId,
        sessionId,
        null,
        "demo",
        "web",
        RunMode.NORMAL,
        null,
        "trace-" + runId,
        status,
        null,
        null,
        false,
        1L,
        now,
        now,
        now.plusSeconds(60),
        null,
        now);
  }

  private static RunInteraction interaction(
      String requestId,
      String runId,
      String sessionId,
      InteractionType type,
      InteractionStatus status,
      ExecutionPhase phase,
      ExecutionOutcome outcome,
      Instant now) {
    return new RunInteraction(
        requestId,
        runId,
        sessionId,
        "trace-" + runId,
        type,
        status,
        "operator",
        Set.of("operator"),
        Set.of("ADMIN"),
        "call-" + requestId,
        "http_post",
        "hook",
        "https://hooks.example/a",
        "v1",
        "hash",
        "url",
        "{}",
        null,
        null,
        null,
        null,
        phase,
        outcome,
        null,
        null,
        1L,
        now.plusSeconds(900),
        now,
        now);
  }

  @Test
  @DisplayName("重启后 DISPATCHING/UNKNOWN 的交互被收口，运行不再停在 RUNNING")
  void restartReconcilesDispatchingInteraction() throws java.io.IOException {
    Instant now = Instant.now();

    start("restart-ws");
    context
        .getBean(RunStore.class)
        .insert(run("run-restart", "sess-restart", RunStatus.RUNNING, now));
    context
        .getBean(InteractionStore.class)
        .insert(
            interaction(
                "req-restart",
                "run-restart",
                "sess-restart",
                InteractionType.APPROVAL,
                InteractionStatus.APPROVED,
                ExecutionPhase.DISPATCHING,
                ExecutionOutcome.UNKNOWN,
                now));
    closeContext();

    start("restart-ws");
    RunInteraction reconciled =
        context.getBean(InteractionStore.class).findById("req-restart").orElseThrow();

    assertThat(reconciled.executionPhase())
        .as("DISPATCHING 必须被对账收口，不能停在执行中")
        .isIn(ExecutionPhase.RECONCILED, ExecutionPhase.RECONCILED_UNKNOWN);
    // 无探针证据时必须保持 UNKNOWN：不重放已可能外发的动作是 022 的有意设计，
    // 因此这里断言的是「已收口且结论确定」，而不是「结论必须变成 CONFIRMED」。
    assertThat(reconciled.executionOutcome())
        .as("收口后的结论只能是 CONFIRMED 或 UNKNOWN，且 phase 已离开 DISPATCHING")
        .isIn(ExecutionOutcome.CONFIRMED, ExecutionOutcome.UNKNOWN);
    assertThat(reconciled.invalidationReason()).as("无证据收口必须留下可读原因，供审计追溯").isNotNull();

    RunRecord updated = context.getBean(RunStore.class).findById("run-restart").orElseThrow();
    assertThat(updated.status())
        .as("对账不得把运行留在 RUNNING")
        .isIn(RunStatus.FAILED, RunStatus.COMPLETED, RunStatus.CANCELLED, RunStatus.TIMED_OUT);
  }

  @Test
  @DisplayName("重启对账不误伤仍未决定的 PENDING 交互")
  void restartLeavesPendingUntouched() throws java.io.IOException {
    Instant now = Instant.now();

    start("restart-ws-2");
    context
        .getBean(RunStore.class)
        .insert(run("run-pending", "sess-pending", RunStatus.WAITING_INPUT, now));
    context
        .getBean(InteractionStore.class)
        .insert(
            interaction(
                "req-pending",
                "run-pending",
                "sess-pending",
                InteractionType.QUESTION,
                InteractionStatus.PENDING,
                ExecutionPhase.NONE,
                ExecutionOutcome.NONE,
                now));
    closeContext();

    start("restart-ws-2");
    // 直接读存储而非 listByRunId：后者要求已认证主体，与「对账是否改写 PENDING」无关。
    RunInteraction afterRestart =
        context.getBean(InteractionStore.class).findById("req-pending").orElseThrow();

    assertThat(afterRestart.status()).as("尚未决定的提问不该被重启对账改写").isEqualTo(InteractionStatus.PENDING);
    assertThat(afterRestart.executionPhase()).isEqualTo(ExecutionPhase.NONE);
  }
}
