package com.sableos.core.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sableos.core.interaction.ExecutionPhase;
import com.sableos.core.interaction.InteractionPolicy;
import com.sableos.core.interaction.InteractionStatus;
import com.sableos.core.interaction.InteractionStore;
import com.sableos.core.interaction.InteractionType;
import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.interaction.RunInteraction;
import com.sableos.core.interaction.TargetVersionResolver;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** 022：需审批工具在目标解析失败时不得执行；批准后的审计主键要回写。 */
@ExtendWith(MockitoExtension.class)
class ToolExecutorApprovalTest {

  @Mock ToolCatalog catalog;
  @Mock ToolInvocationAuditor auditor;
  @Mock SableTool tool;

  @Test
  @DisplayName("审批目标解析为空时拒绝执行，不调用工具")
  void unresolvedApprovalTargetIsDenied() {
    TargetVersionResolver resolver =
        new TargetVersionResolver() {
          @Override
          public boolean supports(String toolName) {
            return true;
          }

          @Override
          public Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson) {
            return Optional.empty();
          }
        };
    ToolExecutor executor =
        new ToolExecutor(
            catalog,
            auditor,
            null,
            null,
            new InteractionPolicy(Set.of("http_post"), Set.of("ADMIN"), true),
            resolver,
            null,
            null,
            Clock.systemUTC());
    RunContext context = context();
    context.interactiveEnabled(true);
    context.interactionPolicy(new InteractionPolicy(Set.of("http_post"), Set.of("ADMIN"), true));

    ToolResult result;
    try (RunContext.Scope ignored = RunContext.open(context)) {
      result = executor.executeInteractive("s-1", new ToolCallRequest("call-1", "http_post", "{}"));
    }

    assertThat(result.success()).isFalse();
    assertThat(result.errorMessage()).contains("审批目标无法解析");
    verify(tool, never()).execute(org.mockito.ArgumentMatchers.any());
  }

  @Test
  @DisplayName("批准执行成功后把 tool_invocations.id 交给交互存储")
  void approvedExecutionPersistsInvocationId() {
    ResolvedTarget target =
        new ResolvedTarget(
            "http_post", "hook", "https://hooks.example/a", "v1", "hash", "url", false);
    when(catalog.find("http_post")).thenReturn(tool);
    when(tool.execute(org.mockito.ArgumentMatchers.any())).thenReturn(ToolResult.success("sent"));
    AtomicLong seen = new AtomicLong(-1L);
    InteractionStore store =
        new InteractionStore() {
          @Override
          public void insert(RunInteraction interaction) {}

          @Override
          public Optional<RunInteraction> findById(String requestId) {
            return Optional.empty();
          }

          @Override
          public java.util.List<RunInteraction> findByRunIdOrderByCreatedAtAsc(String runId) {
            return java.util.List.of();
          }

          @Override
          public Optional<RunInteraction> findPendingByRunId(String runId) {
            return Optional.empty();
          }

          @Override
          public java.util.List<RunInteraction> findExpiredPending(Instant now, int limit) {
            return java.util.List.of();
          }

          @Override
          public java.util.List<RunInteraction> findDispatchingUnknown() {
            return java.util.List.of();
          }

          @Override
          public boolean casTransitionFromPending(
              String requestId,
              long expectedVersion,
              InteractionStatus targetStatus,
              String decidedByPrincipalId,
              String decisionPayloadJson,
              String decisionNote,
              ExecutionPhase initialExecutionPhase,
              String invalidationReason,
              Instant now) {
            return false;
          }

          @Override
          public boolean casMarkDispatching(String requestId, long expectedVersion, Instant now) {
            return true;
          }

          @Override
          public boolean markExecutionConfirmed(
              String requestId, Long toolInvocationId, ExecutionPhase finalPhase, Instant now) {
            seen.set(toolInvocationId == null ? -1L : toolInvocationId);
            return true;
          }

          @Override
          public boolean markExecutionClosed(
              String requestId,
              ExecutionPhase finalPhase,
              com.sableos.core.interaction.ExecutionOutcome finalOutcome,
              String invalidationReason,
              Instant now) {
            return true;
          }
        };
    ToolExecutor executor =
        new ToolExecutor(
            catalog,
            auditor,
            null,
            null,
            InteractionPolicy.defaults(),
            new TargetVersionResolver() {
              @Override
              public boolean supports(String toolName) {
                return true;
              }

              @Override
              public Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson) {
                return Optional.of(target);
              }
            },
            null,
            store,
            Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC),
            (runId, toolCallId) -> 42L);
    RunInteraction interaction =
        new RunInteraction(
            "req-1",
            "run-1",
            "s-1",
            "trace",
            InteractionType.APPROVAL,
            InteractionStatus.APPROVED,
            "u",
            Set.of(),
            Set.of("ADMIN"),
            "call-1",
            "http_post",
            "hook",
            "https://hooks.example/a",
            "v1",
            "hash",
            "url",
            "{}",
            "approver",
            null,
            null,
            Instant.parse("2026-01-01T00:00:00Z"),
            ExecutionPhase.DISPATCHING,
            com.sableos.core.interaction.ExecutionOutcome.UNKNOWN,
            null,
            null,
            1L,
            Instant.parse("2026-01-01T00:15:00Z"),
            Instant.parse("2026-01-01T00:00:00Z"),
            Instant.parse("2026-01-01T00:00:00Z"));
    AtomicReference<ToolResult> result = new AtomicReference<>();
    try (RunContext.Scope ignored = RunContext.open(context())) {
      result.set(
          executor.applyInteraction(
              "s-1", new ToolCallRequest("call-1", "http_post", "{}"), interaction));
    }

    assertThat(result.get().success()).isTrue();
    assertThat(seen.get()).isEqualTo(42L);
  }

  private static RunContext context() {
    return new RunContext(
        "run-1",
        null,
        "s-1",
        "web_stream",
        RunMode.NORMAL,
        Instant.parse("2026-01-01T00:01:00Z"),
        new CancellationToken(),
        null);
  }
}
