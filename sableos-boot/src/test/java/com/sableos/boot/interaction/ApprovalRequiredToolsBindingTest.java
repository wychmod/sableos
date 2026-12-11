package com.sableos.boot.interaction;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.interaction.ApprovalResolution;
import com.sableos.core.interaction.InteractionPolicy;
import com.sableos.core.interaction.InteractionType;
import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.interaction.RunSuspendException;
import com.sableos.core.interaction.TargetVersionResolver;
import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolInvocationAuditor;
import com.sableos.core.tool.ToolResult;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * 042 / 阶段一待办 §6.3「验证审批清单的配置覆盖」：{@code sableos.interaction.approval-required-tools} 决定**完整的**生效清单。
 *
 * <p>此前只有 {@code RunCoordinatorWaitingTest} 断言过一次「清单里含 notify」，既没证明「配置替换默认值而不是叠加」，
 * 也没证明换掉之后别的工具真的不再需要审批。本类补两件事：
 *
 * <ol>
 *   <li><b>绑定层</b>：用 {@link ApplicationContextRunner} 只绑属性，断言绑定结果恰为配置值——空清单也是合法的「零审批」。
 *   <li><b>行为层</b>：把派生出的策略原样交给真实 {@link ToolExecutor}，证明 {@code edit_file} 挂起、{@code write_file}
 *       直接执行。两个工具都设为已授权、目标合法，唯一变量就是配置。
 * </ol>
 *
 * <p><b>为什么不拉起整个运行时</b>：审批清单是纯配置语义，起 {@code SableOsRuntime} 会带上 JPA、Flyway、Provider
 * 与安全上下文，跑一轮几十秒且失败信息淹没在启动日志里。绑定与转换各是独立一步之后，这里能直接钉住配置本身。
 */
class ApprovalRequiredToolsBindingTest {

  private static final String EDIT_FILE = "edit_file";
  private static final String WRITE_FILE = "write_file";
  private static final String SESSION = "s-042";
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-11T00:00:00Z"), ZoneOffset.UTC);

  /** 默认清单全部 7 项——用来证明「替换」而不是「叠加」。 */
  private static final List<String> DEFAULT_TOOLS =
      List.of("notify", "shell", "shell_exec", WRITE_FILE, EDIT_FILE, "multi_edit", "http_post");

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(PropertiesOnlyConfig.class);

  @Test
  @DisplayName("只配 edit_file：绑定清单恰为 {edit_file}，默认 7 项一个都不在")
  void bindingReplacesDefaultListInsteadOfMerging() {
    runner
        .withPropertyValues("sableos.interaction.approval-required-tools=edit_file")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              InteractionProperties properties = context.getBean(InteractionProperties.class);

              assertThat(properties.getApprovalRequiredTools()).containsExactly(EDIT_FILE);
              InteractionPolicy policy = properties.toPolicy();
              assertThat(policy.approvalRequiredTools()).containsExactly(EDIT_FILE);
              assertThat(policy.requiresApproval(EDIT_FILE)).isTrue();
              assertThat(policy.requiresApproval(WRITE_FILE)).isFalse();
            });
  }

  @Test
  @DisplayName("清单配成空：没有任何工具需要审批（证明是覆盖，不是叠加默认值）")
  void emptyListMeansNoToolRequiresApproval() {
    runner
        .withPropertyValues("sableos.interaction.approval-required-tools=")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              InteractionProperties properties = context.getBean(InteractionProperties.class);

              assertThat(properties.getApprovalRequiredTools()).isEmpty();
              InteractionPolicy policy = properties.toPolicy();
              assertThat(policy.approvalRequiredTools()).isEmpty();
              for (String tool : DEFAULT_TOOLS) {
                assertThat(policy.requiresApproval(tool)).as("工具 %s", tool).isFalse();
              }
            });
  }

  @Test
  @DisplayName("未配置时保持默认 7 项（默认值单点仍在 InteractionProperties）")
  void defaultsRemainWhenUnconfigured() {
    runner.run(
        context -> {
          assertThat(context).hasNotFailed();
          InteractionPolicy policy = context.getBean(InteractionProperties.class).toPolicy();
          assertThat(policy.approvalRequiredTools())
              .containsExactlyInAnyOrderElementsOf(DEFAULT_TOOLS);
        });
  }

  @Test
  @DisplayName("仅配 edit_file 时：edit_file 挂起，write_file 新建文件直接执行")
  void onlyConfiguredToolSuspendsWhileOthersExecute() {
    runner
        .withPropertyValues("sableos.interaction.approval-required-tools=edit_file")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              InteractionPolicy policy = context.getBean(InteractionProperties.class).toPolicy();
              RecordingToolCatalog catalog = new RecordingToolCatalog();
              ToolExecutor executor = executor(catalog, policy);

              try (RunContext.Scope ignored = RunContext.open(interactive(policy))) {
                RunSuspendException signal =
                    suspend(() -> executor.executeInteractive(SESSION, editCall()));
                assertThat(signal.toolCall().name()).isEqualTo(EDIT_FILE);
                assertThat(signal.interactionType()).isEqualTo(InteractionType.APPROVAL);
                assertThat(signal.resolvedTarget()).isNotNull();

                ToolResult created = executor.executeInteractive(SESSION, writeCall());
                assertThat(created.success()).isTrue();
                assertThat(created.content()).isEqualTo("ok");
              }

              // edit_file 从未真正执行；write_file 执行了一次。
              assertThat(catalog.calls(EDIT_FILE)).isZero();
              assertThat(catalog.calls(WRITE_FILE)).isEqualTo(1);
            });
  }

  // ---------------------------------------------------------------- 夹具

  private static RunSuspendException suspend(Runnable action) {
    try {
      action.run();
    } catch (RunSuspendException signal) {
      return signal;
    }
    throw new AssertionError("预期挂起等待审批，但调用正常返回");
  }

  private static ToolExecutor executor(ToolCatalog catalog, InteractionPolicy policy) {
    return new ToolExecutor(
        catalog, NOOP_AUDITOR, null, null, policy, okResolver(), null, null, CLOCK);
  }

  /** 审计写入在本类不参与断言（US2 只关心「谁挂了」与「谁执行了」），故取空实现。 */
  private static final ToolInvocationAuditor NOOP_AUDITOR =
      new ToolInvocationAuditor() {
        @Override
        public void record(
            String sessionId,
            String toolName,
            String inputJson,
            String resultJson,
            boolean success,
            String errorMessage,
            long durationMs) {}
      };

  private static RunContext interactive(InteractionPolicy policy) {
    RunContext context =
        new RunContext(
            "run-042",
            null,
            SESSION,
            "web_stream",
            RunMode.NORMAL,
            Instant.parse("2026-12-11T00:05:00Z"),
            new CancellationToken(),
            null);
    context.interactiveEnabled(true);
    context.interactionPolicy(policy);
    return context;
  }

  private static ToolCallRequest editCall() {
    return new ToolCallRequest(
        "call-edit", EDIT_FILE, "{\"path\":\"notes.txt\",\"oldString\":\"a\",\"newString\":\"b\"}");
  }

  private static ToolCallRequest writeCall() {
    return new ToolCallRequest(
        "call-write", WRITE_FILE, "{\"path\":\"new.txt\",\"content\":\"hello\"}");
  }

  /** 目标解析对两个工具都返回合法目标——这样挂起与否只由审批清单决定。 */
  private static TargetVersionResolver okResolver() {
    return new TargetVersionResolver() {
      @Override
      public boolean supports(String toolName) {
        return true;
      }

      @Override
      public Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson) {
        return resolveForApproval(toolName, rawArgumentsJson).map(ApprovalResolution::target);
      }

      @Override
      public Optional<ApprovalResolution> resolveForApproval(
          String toolName, String rawArgumentsJson) {
        return Optional.of(
            new ApprovalResolution(
                new ResolvedTarget(
                    toolName, toolName, "/ws/" + toolName, "v1", "hash", "写入", false),
                null));
      }
    };
  }

  /** 只做属性绑定的最小配置：不引入任何交互运行时协作者。 */
  @Configuration
  @EnableConfigurationProperties(InteractionProperties.class)
  static class PropertiesOnlyConfig {}

  /** 记录每个工具被真正 {@code execute()} 了几次的目录。 */
  private static final class RecordingToolCatalog implements ToolCatalog {

    private final Map<String, Integer> counts = new LinkedHashMap<>();

    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.of();
    }

    @Override
    public SableTool find(String name) {
      return name == null ? null : countingTool(name);
    }

    int calls(String toolName) {
      return counts.getOrDefault(toolName, 0);
    }

    private SableTool countingTool(String name) {
      return new SableTool() {
        @Override
        public String getName() {
          return name;
        }

        @Override
        public String getDescription() {
          return name;
        }

        @Override
        public String getInputSchema() {
          return "{}";
        }

        @Override
        public ToolExecutionAttributes executionAttributes() {
          // 写类工具（串行、不参与并行批次），与真实 write_file / edit_file 一致。
          return ToolExecutionAttributes.WRITE_SERIAL;
        }

        @Override
        public ToolResult execute(JsonNode input) {
          counts.merge(name, 1, Integer::sum);
          return ToolResult.success("ok");
        }
      };
    }
  }
}
