package com.sableos.core.checkpoint.verify;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.checkpoint.CheckpointKind;
import com.sableos.core.checkpoint.CheckpointPayload;
import com.sableos.core.checkpoint.CheckpointPayloadCodec;
import com.sableos.core.checkpoint.CheckpointStatus;
import com.sableos.core.checkpoint.ConfigFingerprint;
import com.sableos.core.checkpoint.ResumeContext;
import com.sableos.core.checkpoint.ResumeState;
import com.sableos.core.checkpoint.RunCheckpoint;
import com.sableos.core.checkpoint.ToolActionOutcome;
import com.sableos.core.checkpoint.ToolActionSideEffect;
import com.sableos.core.checkpoint.ToolActionState;
import com.sableos.core.delegation.DelegationMode;
import com.sableos.core.delegation.WorkOrder;
import com.sableos.core.delegation.WorkOrderStatus;
import com.sableos.core.filechange.CommitProtectionLevel;
import com.sableos.core.filechange.FileChangeAttribution;
import com.sableos.core.filechange.FileChangeRecord;
import com.sableos.core.filechange.FileOperationType;
import com.sableos.core.filechange.FileVersion;
import com.sableos.core.filechange.ReadVersionProbe;
import com.sableos.core.filechange.RollbackStatus;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceStatus;
import com.sableos.core.filechange.TaskWorkspaceType;
import com.sableos.core.profile.Profile;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.Session;
import com.sableos.core.task.SessionTodoItem;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolGrant;
import com.sableos.core.tool.ToolResult;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * 058：恢复前现场核对的四类拦截、对照放行与 fail-closed。
 *
 * <p>全部用真实现 + 构造好的事实快照：每项检查只吃 {@link VerificationFacts}，所以这些用例不需要数据库、网络或密钥，也能逐条钉住「什么算拦下」。
 */
class ResumeVerificationTest {

  private static final String RUN_ID = "run_058";
  private static final String SESSION_ID = "cli:alice:default";
  private static final String AGENT = "default";
  private static final String PATH = "C:/ws/src/App.java";
  private static final String HASH_WRITTEN = "hash-after-write";
  private static final Instant NOW = Instant.parse("2026-12-13T10:00:00Z");

  // ------------------------------------------------------------------ 四类拦截

  @Nested
  @DisplayName("拦截：文件已写入但结果没保存")
  class FileWriteResultLost {

    @Test
    @DisplayName("变更记录与现盘一致时按已确认处理，不重放、也不补中断说明")
    void confirmedByDiskEvidence() {
      CheckpointPayload payload =
          payloadWithActions(
              List.of(unknown("call-w1", "write_file", ToolActionSideEffect.FILE_WRITE)));

      ResumeVerdict verdict =
          verifier(facts(payload, List.of(change("call-w1", "write_file", HASH_WRITTEN))))
              .verify(context(payload));

      assertThat(verdict).isInstanceOf(ResumeVerdict.Pass.class);
      ResumeVerdict.Pass pass = (ResumeVerdict.Pass) verdict;
      assertThat(pass.verifiedCalls())
          .extracting(ToolActionState::toolCallId)
          .containsExactly("call-w1");
      // 写入已被现场证据确认 → 恢复时既不重放，也不需要向模型补「结果未确认」。
      assertThat(pass.unconfirmedToolCallIds()).isEmpty();
      assertThat(pass.pendingVerificationCount()).isZero();
    }

    @Test
    @DisplayName("没有变更记录时无法证明写入已生效 → BLOCKED_AMBIGUOUS_WRITE")
    void noEvidenceBlocks() {
      CheckpointPayload payload =
          payloadWithActions(
              List.of(unknown("call-w1", "write_file", ToolActionSideEffect.FILE_WRITE)));

      ResumeVerdict.Blocked blocked =
          blocked(verifier(facts(payload, List.of())).verify(context(payload)));

      assertThat(blocked.reasonCode()).isEqualTo(ResumeReasonCodes.AMBIGUOUS_WRITE);
      assertThat(blocked.impactScope()).isNotBlank();
      assertThat(blocked.remediation()).isNotBlank();
    }
  }

  @Nested
  @DisplayName("拦截：通知已发出但回执丢失")
  class NotifyReceiptLost {

    @Test
    @DisplayName("一律拦下，绝不自动重发")
    void notifyIsNeverResent() {
      CheckpointPayload payload =
          payloadWithActions(List.of(unknown("call-n1", "notify", ToolActionSideEffect.NOTIFY)));

      ResumeVerdict.Blocked blocked =
          blocked(verifier(facts(payload, List.of())).verify(context(payload)));

      assertThat(blocked.reasonCode()).isEqualTo(ResumeReasonCodes.AMBIGUOUS_NOTIFY);
      assertThat(blocked.explanation()).contains("回执");
      assertThat(blocked.remediation()).contains("不会自动重发");
    }
  }

  @Nested
  @DisplayName("拦截：同一提交下手改过文件")
  class WorktreeChanged {

    @Test
    @DisplayName("已确认写入的现盘内容与快照记录不一致 → BLOCKED_WORKTREE_CHANGED")
    void confirmedWriteModifiedByHand() {
      CheckpointPayload payload =
          payloadWithActions(
              List.of(confirmed("call-w1", "write_file", ToolActionSideEffect.FILE_WRITE)));

      ResumeVerdict.Blocked blocked =
          blocked(
              verifier(facts(payload, List.of(change("call-w1", "write_file", "hash-hand-edited"))))
                  .verify(context(payload)));

      assertThat(blocked.reasonCode()).isEqualTo(ResumeReasonCodes.WORKTREE_CHANGED);
      assertThat(blocked.explanation()).contains("不一致");
    }

    @Test
    @DisplayName("结果未知的写入现盘对不上 → 同样拦下（不能假设写成功）")
    void unknownWriteMismatchIsBlocked() {
      CheckpointPayload payload =
          payloadWithActions(
              List.of(unknown("call-w1", "write_file", ToolActionSideEffect.FILE_WRITE)));

      ResumeVerdict.Blocked blocked =
          blocked(
              verifier(facts(payload, List.of(change("call-w1", "write_file", "hash-other"))))
                  .verify(context(payload)));

      assertThat(blocked.reasonCode()).isEqualTo(ResumeReasonCodes.WORKTREE_CHANGED);
    }
  }

  @Nested
  @DisplayName("拦截：权限被撤销")
  class PermissionRevoked {

    @Test
    @DisplayName("运行授权不再包含原任务要用的工具 → BLOCKED_PERMISSION_REVOKED 且指明工具名")
    void revokedToolBlocks() {
      CheckpointPayload payload =
          payloadWithActions(
              List.of(unknown("call-w1", "write_file", ToolActionSideEffect.FILE_WRITE)));
      // Profile 仍声明 write_file，但本次运行的直调授权已被撤销：这正是「撤权」的常见形态。
      ToolGrant revoked =
          new ToolGrant(Set.of("read_file"), Set.of(), Set.of(), Set.of("write_file"));

      ResumeVerdict.Blocked blocked =
          blocked(
              verifier(facts(payload, List.of(), profile(), revoked, null, session()))
                  .verify(context(payload)));

      assertThat(blocked.reasonCode()).isEqualTo(ResumeReasonCodes.PERMISSION_REVOKED);
      assertThat(blocked.explanation()).contains("write_file");
    }
  }

  // ------------------------------------------------------------------ 对照：放行

  @Nested
  @DisplayName("对照：纯只读中断且现场一致")
  class ReadOnlyInterruption {

    @Test
    @DisplayName("PASS，并把缺结果的只读调用交给恢复侧补中断说明（允许重新读取）")
    void readOnlyGetsNoticeAndMayReRead() {
      CheckpointPayload payload =
          payloadWithActions(List.of(unknown("call-r1", "read_file", ToolActionSideEffect.NONE)));

      ResumeVerdict verdict = verifier(facts(payload, List.of())).verify(context(payload));

      assertThat(verdict).isInstanceOf(ResumeVerdict.Pass.class);
      ResumeVerdict.Pass pass = (ResumeVerdict.Pass) verdict;
      assertThat(pass.unconfirmedToolCallIds()).containsExactly("call-r1");
      assertThat(pass.pendingVerificationCount()).isZero();
      assertThat(pass.checks())
          .filteredOn(check -> check.status() != VerifierCheck.Status.SKIPPED)
          .isNotEmpty();
    }

    @Test
    @DisplayName("无关的只读调用已确认时不重复补说明")
    void confirmedReadIsNotAnnotated() {
      CheckpointPayload payload =
          payloadWithActions(List.of(confirmed("call-r1", "read_file", ToolActionSideEffect.NONE)));

      ResumeVerdict.Pass pass =
          (ResumeVerdict.Pass) verifier(facts(payload, List.of())).verify(context(payload));

      assertThat(pass.unconfirmedToolCallIds()).isEmpty();
    }
  }

  // ------------------------------------------------------------------ 其余现场检查

  @Nested
  @DisplayName("快照与现场一致性")
  class SiteChecks {

    @Test
    @DisplayName("会话归属变了 → BLOCKED_SESSION_OWNERSHIP")
    void sessionOwnershipChanged() {
      Session session = new Session(SESSION_ID, AGENT, "cli", "alice");
      session.bindOwnership("principal-bob", SessionVisibility.PROTECTED);
      CheckpointPayload payload = emptyPayload();

      ResumeVerdict.Blocked blocked =
          blocked(
              verifier(facts(payload, List.of(), profile(), grant(), null, session))
                  .verify(context(payload)));

      assertThat(blocked.reasonCode()).isEqualTo(ResumeReasonCodes.SESSION_OWNERSHIP);
    }

    @Test
    @DisplayName("快照的会话与运行记录不一致 → BLOCKED_SNAPSHOT_INVALID")
    void snapshotSessionMismatch() {
      CheckpointPayload payload = emptyPayload();
      ResumeContext mismatched =
          new ResumeContext(
              RUN_ID,
              "cli:bob:default",
              AGENT,
              checkpoint(payload),
              ResumeState.UNKNOWN,
              payload,
              List.of());

      DefaultResumeVerifier verifier =
          new DefaultResumeVerifier(
              ctx -> factsWithContext(ctx),
              List.of(
                  new SnapshotIntegrityChecker(),
                  new PermissionChecker(authorizationService(), ResumeTargetGuard.ALLOW_ALL),
                  new ConfigFingerprintChecker(),
                  new WorkspaceChecker(),
                  new SubtaskChecker(),
                  new TodoStateChecker(),
                  new ToolActionChecker(probe())));

      ResumeVerdict.Blocked blocked = blocked(verifier.verify(mismatched));

      assertThat(blocked.reasonCode()).isEqualTo(ResumeReasonCodes.SNAPSHOT_INVALID);
    }

    @Test
    @DisplayName("Agent 定义或模型配置变了 → BLOCKED_CONFIG_CHANGED")
    void configFingerprintChanged() {
      CheckpointPayload recorded = payloadWithFingerprint(ConfigFingerprint.of(profile()));
      Profile changed =
          new Profile(
              AGENT,
              "默认 Agent",
              new Profile.Identity(AGENT, "换过的系统提示词"),
              new Profile.ProviderRef("mock", "small-window", null),
              List.of("read_file", "write_file"),
              List.of(),
              List.of(),
              List.of(),
              List.of(),
              new Profile.Settings(10, 20));

      ResumeVerdict.Blocked blocked =
          blocked(
              verifier(facts(recorded, List.of(), changed, grant(), null, session()))
                  .verify(context(recorded)));

      assertThat(blocked.reasonCode()).isEqualTo(ResumeReasonCodes.CONFIG_CHANGED);
    }

    @Test
    @DisplayName("快照没有配置指纹（057 之前的旧快照）时跳过而不是判为变化")
    void missingFingerprintIsSkipped() {
      CheckpointPayload legacy = emptyPayload();

      ResumeVerdict.Pass pass =
          (ResumeVerdict.Pass)
              verifier(facts(legacy, List.of(), profile(), grant(), null, session()))
                  .verify(context(legacy));

      assertThat(pass.checks())
          .filteredOn(check -> "Agent 与模型配置".equals(check.name()))
          .extracting(VerifierCheck::status)
          .containsExactly(VerifierCheck.Status.SKIPPED);
    }

    @Test
    @DisplayName("快照绑定的任务工作区已被清理 → BLOCKED_WORKSPACE_MISSING")
    void workspaceCleaned() {
      CheckpointPayload payload = payloadWithWorkspace("ws-1");
      TaskWorkspace cleaned =
          new TaskWorkspace(
              "ws-1",
              null,
              RUN_ID,
              SESSION_ID,
              "alice",
              TaskWorkspaceType.DIRECTORY,
              Path.of("C:/ws"),
              null,
              null,
              null,
              TaskWorkspaceStatus.CLEANED,
              "done",
              "alice",
              NOW,
              NOW,
              NOW);

      ResumeVerdict.Blocked blocked =
          blocked(
              verifier(facts(payload, List.of(), profile(), grant(), cleaned, session()))
                  .verify(context(payload)));

      assertThat(blocked.reasonCode()).isEqualTo(ResumeReasonCodes.WORKSPACE_MISSING);
    }

    @Test
    @DisplayName("子工单仍未终结 → BLOCKED_SUBTASK_UNFINISHED")
    void childOrderStillRunning() {
      CheckpointPayload payload = emptyPayload();

      ResumeVerdict.Blocked blocked =
          blocked(
              verifier(factsWithOrders(payload, List.of(order(WorkOrderStatus.RUNNING))))
                  .verify(context(payload)));

      assertThat(blocked.reasonCode()).isEqualTo(ResumeReasonCodes.SUBTASK_UNFINISHED);
    }

    @Test
    @DisplayName("快照里的未完成待办在现场已被清空 → BLOCKED_TODO_STATE_MISSING")
    void todosVanished() {
      CheckpointPayload payload =
          payloadWithTodos(
              List.of(new CheckpointPayload.TodoSnapshot("改文件", "in_progress", "正在改")));

      ResumeVerdict.Blocked blocked =
          blocked(verifier(factsWithTodos(payload, List.of())).verify(context(payload)));

      assertThat(blocked.reasonCode()).isEqualTo(ResumeReasonCodes.TODO_STATE_MISSING);
    }

    @Test
    @DisplayName("未完成待办仍在现场时通过（允许期间把某项标成完成）")
    void todosStillPresentPasses() {
      CheckpointPayload payload =
          payloadWithTodos(
              List.of(new CheckpointPayload.TodoSnapshot("改文件", "in_progress", "正在改")));

      ResumeVerdict verdict =
          verifier(factsWithTodos(payload, List.of(new SessionTodoItem("改文件", "completed", null))))
              .verify(context(payload));

      assertThat(verdict).isInstanceOf(ResumeVerdict.Pass.class);
    }
  }

  @Nested
  @DisplayName("其余结果不明的副作用")
  class OtherUnknownSideEffects {

    @Test
    @DisplayName("脚本类结果不明 → BLOCKED_AMBIGUOUS_COMMAND")
    void shellIsBlocked() {
      CheckpointPayload payload =
          payloadWithActions(List.of(unknown("call-s1", "shell", ToolActionSideEffect.SHELL)));

      assertThat(blocked(verifier(facts(payload, List.of())).verify(context(payload))).reasonCode())
          .isEqualTo(ResumeReasonCodes.AMBIGUOUS_COMMAND);
    }

    @Test
    @DisplayName("未声明副作用的结果不明 → BLOCKED_UNKNOWN_EFFECT")
    void unknownSideEffectIsBlocked() {
      CheckpointPayload payload =
          payloadWithActions(List.of(unknown("call-x1", "mcp_tool", ToolActionSideEffect.UNKNOWN)));

      assertThat(blocked(verifier(facts(payload, List.of())).verify(context(payload))).reasonCode())
          .isEqualTo(ResumeReasonCodes.UNKNOWN_EFFECT);
    }
  }

  @Nested
  @DisplayName("短路与 fail-closed")
  class ShortCircuit {

    @Test
    @DisplayName("命中第一个拦截后不再执行后续检查（避免连带失败掩盖真原因）")
    void stopsAtFirstBlockage() {
      int[] visits = {0};
      VerificationChecker blocking =
          new VerificationChecker() {
            @Override
            public String name() {
              return "第一项";
            }

            @Override
            public CheckOutcome check(VerificationFacts facts) {
              visits[0]++;
              return CheckOutcome.blocked("BLOCKED_TEST_FIRST", "第一项就拦下", "影响", "方法");
            }
          };
      VerificationChecker after =
          new VerificationChecker() {
            @Override
            public String name() {
              return "第二项";
            }

            @Override
            public CheckOutcome check(VerificationFacts facts) {
              visits[0]++;
              return CheckOutcome.ok();
            }
          };
      CheckpointPayload payload = emptyPayload();
      DefaultResumeVerifier verifier =
          new DefaultResumeVerifier(context -> facts(payload, List.of()), List.of(blocking, after));

      ResumeVerdict.Blocked blocked = blocked(verifier.verify(context(payload)));

      assertThat(visits[0]).isEqualTo(1);
      assertThat(blocked.reasonCode()).isEqualTo("BLOCKED_TEST_FIRST");
    }

    @Test
    @DisplayName("采集器抛异常时按 fail-closed 拦下，而不是放行")
    void collectorFailureBlocks() {
      CheckpointPayload payload = emptyPayload();
      DefaultResumeVerifier verifier =
          new DefaultResumeVerifier(
              context -> {
                throw new IllegalStateException("db down");
              },
              List.of());

      ResumeVerdict.Blocked blocked = blocked(verifier.verify(context(payload)));

      assertThat(blocked.reasonCode()).isEqualTo(ResumeReasonCodes.VERIFIER_ERROR);
      assertThat(blocked.explanation()).contains("fail-closed");
    }

    @Test
    @DisplayName("检查器抛异常时同样 fail-closed，并留下拦截项")
    void checkerFailureBlocks() {
      CheckpointPayload payload = emptyPayload();
      VerificationChecker broken =
          new VerificationChecker() {
            @Override
            public String name() {
              return "坏掉的检查";
            }

            @Override
            public CheckOutcome check(VerificationFacts facts) {
              throw new IllegalStateException("boom");
            }
          };
      DefaultResumeVerifier verifier =
          new DefaultResumeVerifier(context -> facts(payload, List.of()), List.of(broken));

      ResumeVerdict.Blocked blocked = blocked(verifier.verify(context(payload)));

      assertThat(blocked.reasonCode()).isEqualTo(ResumeReasonCodes.VERIFIER_ERROR);
      assertThat(blocked.checks())
          .anyMatch(
              check ->
                  "坏掉的检查".equals(check.name()) && check.status() == VerifierCheck.Status.BLOCKED);
    }
  }

  // ------------------------------------------------------------------ 夹具

  private DefaultResumeVerifier verifier(VerificationFacts facts) {
    return new DefaultResumeVerifier(
        context -> facts,
        List.of(
            new SnapshotIntegrityChecker(),
            new PermissionChecker(authorizationService(), ResumeTargetGuard.ALLOW_ALL),
            new ConfigFingerprintChecker(),
            new WorkspaceChecker(),
            new SubtaskChecker(),
            new TodoStateChecker(),
            new ToolActionChecker(probe())));
  }

  private static ToolAuthorizationService authorizationService() {
    ToolCatalog catalog =
        new ToolCatalog() {
          @Override
          public List<SableTool> toolsFor(Profile profile) {
            return List.of();
          }

          @Override
          public SableTool find(String name) {
            return tool(name);
          }
        };
    return new ToolAuthorizationService.ToolAuthorizationServiceImpl(catalog);
  }

  private static SableTool tool(String name) {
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
        return "{\"type\":\"object\"}";
      }

      @Override
      public ToolExecutionAttributes executionAttributes() {
        return ToolExecutionAttributes.WRITE_SERIAL;
      }

      @Override
      public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
        return ToolResult.success("ok");
      }
    };
  }

  /** 现盘版本恒为 {@link #HASH_WRITTEN} 的探针；核对只读，不落任何写。 */
  private static ReadVersionProbe probe() {
    return path -> Optional.of(new FileVersion(path, true, HASH_WRITTEN, 10L, NOW, "key"));
  }

  private static Profile profile() {
    return new Profile(
        AGENT,
        "默认 Agent",
        new Profile.Identity(AGENT, "你是助手。"),
        new Profile.ProviderRef("mock", "small-window", null),
        List.of("read_file", "write_file", "shell", "notify", "mcp_tool"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(10, 20));
  }

  private static ToolGrant grant() {
    return ToolGrant.fromProfile(profile());
  }

  private static Session session() {
    return new Session(SESSION_ID, AGENT, "cli", "alice");
  }

  private static WorkOrder order(WorkOrderStatus status) {
    return new WorkOrder(
        "wo-1",
        RUN_ID,
        SESSION_ID,
        null,
        null,
        "key-1",
        "fp-1",
        AGENT,
        "worker",
        DelegationMode.SYNC,
        1,
        "alice",
        "trace-1",
        "子任务",
        "{}",
        List.of(),
        null,
        60_000L,
        status,
        null,
        null,
        0L,
        null,
        null,
        null,
        NOW,
        NOW,
        null,
        NOW);
  }

  private static RunRecord record() {
    return new RunRecord(
        RUN_ID,
        SESSION_ID,
        null,
        AGENT,
        "cli_resume",
        RunMode.NORMAL,
        "alice",
        "trace-1",
        RunStatus.FAILED,
        "INTERRUPTED",
        "进程重启",
        false,
        0L,
        NOW,
        NOW,
        NOW.plusSeconds(60),
        NOW,
        NOW);
  }

  private static ToolActionState unknown(
      String toolCallId, String toolName, ToolActionSideEffect sideEffect) {
    return new ToolActionState(toolCallId, toolName, sideEffect, ToolActionOutcome.UNKNOWN);
  }

  private static ToolActionState confirmed(
      String toolCallId, String toolName, ToolActionSideEffect sideEffect) {
    return new ToolActionState(toolCallId, toolName, sideEffect, ToolActionOutcome.CONFIRMED);
  }

  /** 一次写后内容为 {@code postHash} 的受保护变更记录。 */
  private static FileChangeRecord change(String toolCallId, String toolName, String postHash) {
    return new FileChangeRecord(
        "chg-1",
        RUN_ID,
        SESSION_ID,
        "ws-1",
        toolCallId,
        toolName,
        FileOperationType.WRITE,
        FileChangeAttribution.CONFIRMED,
        1,
        PATH,
        PATH,
        new FileVersion(PATH, true, "hash-before", 5L, NOW, "key"),
        new FileVersion(PATH, true, postHash, 10L, NOW, "key"),
        "diff-sha",
        "--- a\n+++ b",
        null,
        null,
        null,
        CommitProtectionLevel.FULL_LOCAL_COOPERATIVE,
        RollbackStatus.ACTIVE,
        null,
        null,
        null,
        null,
        null,
        "trace-1",
        NOW,
        NOW);
  }

  private static CheckpointPayload emptyPayload() {
    return payloadWithActions(List.of());
  }

  private static CheckpointPayload payloadWithActions(List<ToolActionState> actions) {
    return new CheckpointPayload(
        CheckpointPayload.CURRENT_SCHEMA_VERSION,
        new CheckpointPayload.OriginalTask(10, "sha", "改文件"),
        2,
        1,
        "[]",
        false,
        List.of(),
        List.of(),
        List.of(),
        actions,
        30_000L,
        null,
        null,
        false,
        null);
  }

  private static CheckpointPayload payloadWithFingerprint(String fingerprint) {
    return new CheckpointPayload(
        CheckpointPayload.CURRENT_SCHEMA_VERSION,
        new CheckpointPayload.OriginalTask(10, "sha", "改文件"),
        2,
        1,
        "[]",
        false,
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        30_000L,
        null,
        null,
        false,
        fingerprint);
  }

  private static CheckpointPayload payloadWithWorkspace(String workspaceId) {
    return new CheckpointPayload(
        CheckpointPayload.CURRENT_SCHEMA_VERSION,
        null,
        1,
        0,
        "[]",
        false,
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        30_000L,
        workspaceId,
        null,
        false,
        null);
  }

  private static CheckpointPayload payloadWithTodos(List<CheckpointPayload.TodoSnapshot> todos) {
    return new CheckpointPayload(
        CheckpointPayload.CURRENT_SCHEMA_VERSION,
        null,
        1,
        0,
        "[]",
        false,
        todos,
        List.of(),
        List.of(),
        List.of(),
        0L,
        null,
        null,
        false,
        null);
  }

  private static RunCheckpoint checkpoint(CheckpointPayload payload) {
    return new RunCheckpoint(
        "ckp-1",
        RUN_ID,
        SESSION_ID,
        3L,
        CheckpointKind.PRE_TOOL,
        CheckpointStatus.RUNNING,
        null,
        CheckpointPayloadCodec.encode(payload),
        NOW);
  }

  private static ResumeContext context(CheckpointPayload payload) {
    return new ResumeContext(
        RUN_ID, SESSION_ID, AGENT, checkpoint(payload), ResumeState.UNKNOWN, payload, List.of());
  }

  /** 以给定恢复上下文构造事实（用于「上下文本身与快照对不上」的用例）。 */
  private static VerificationFacts factsWithContext(ResumeContext context) {
    return new VerificationFacts(
        context, record(), session(), profile(), null, grant(), List.of(), List.of(), List.of(),
        true, true, true, true, true);
  }

  private static VerificationFacts facts(
      CheckpointPayload payload, List<FileChangeRecord> changes) {
    return facts(payload, changes, profile(), grant(), null, session());
  }

  private static VerificationFacts facts(
      CheckpointPayload payload,
      List<FileChangeRecord> changes,
      Profile profile,
      ToolGrant grant,
      TaskWorkspace workspace,
      Session session) {
    return new VerificationFacts(
        context(payload),
        record(),
        session,
        profile,
        workspace,
        grant,
        changes,
        List.of(),
        List.of(),
        true,
        true,
        true,
        true,
        true);
  }

  private static VerificationFacts factsWithOrders(
      CheckpointPayload payload, List<WorkOrder> orders) {
    return new VerificationFacts(
        context(payload),
        record(),
        session(),
        profile(),
        null,
        grant(),
        List.of(),
        orders,
        List.of(),
        true,
        true,
        true,
        true,
        true);
  }

  private static VerificationFacts factsWithTodos(
      CheckpointPayload payload, List<SessionTodoItem> todos) {
    return new VerificationFacts(
        context(payload),
        record(),
        session(),
        profile(),
        null,
        grant(),
        List.of(),
        List.of(),
        todos,
        true,
        true,
        true,
        true,
        true);
  }

  private static ResumeVerdict.Blocked blocked(ResumeVerdict verdict) {
    assertThat(verdict).isInstanceOf(ResumeVerdict.Blocked.class);
    return (ResumeVerdict.Blocked) verdict;
  }
}
