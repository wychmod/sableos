package com.sableos.core.interaction;

import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.tool.ToolGrant;
import com.sableos.core.tool.ToolResult;
import java.util.List;
import java.util.Set;

/** 挂起时持久化的最小可恢复循环状态。 */
public record SuspendedRunState(
    int schemaVersion,
    int iterationIndex,
    int maxIterations,
    boolean pendingUserMessageAppended,
    List<ToolCallRequest> pendingToolCalls,
    int currentToolCallIndex,
    List<CompletedToolCallResult> completedToolResults,
    String waitingRequestId,
    long expectedSessionHistoryVersion,
    long activeBudgetMs,
    long activeElapsedMs,
    long suspendedAtEpochMs,
    ToolGrantSnapshot toolGrant) {

  public static final int CURRENT_SCHEMA_VERSION = 1;

  public SuspendedRunState {
    pendingToolCalls = (pendingToolCalls == null) ? List.of() : List.copyOf(pendingToolCalls);
    completedToolResults =
        (completedToolResults == null) ? List.of() : List.copyOf(completedToolResults);
  }

  public SuspendedRunState withWaitingRequestId(String requestId) {
    return new SuspendedRunState(
        schemaVersion,
        iterationIndex,
        maxIterations,
        pendingUserMessageAppended,
        pendingToolCalls,
        currentToolCallIndex,
        completedToolResults,
        requestId,
        expectedSessionHistoryVersion,
        activeBudgetMs,
        activeElapsedMs,
        suspendedAtEpochMs,
        toolGrant);
  }

  public SuspendedRunState withExpectedSessionHistoryVersion(long version) {
    return new SuspendedRunState(
        schemaVersion,
        iterationIndex,
        maxIterations,
        pendingUserMessageAppended,
        pendingToolCalls,
        currentToolCallIndex,
        completedToolResults,
        waitingRequestId,
        version,
        activeBudgetMs,
        activeElapsedMs,
        suspendedAtEpochMs,
        toolGrant);
  }

  /** 从运行上下文里的授权拍下快照；null 时返回空快照。 */
  public static ToolGrantSnapshot snapshot(ToolGrant grant) {
    if (grant == null) {
      return new ToolGrantSnapshot(Set.of(), Set.of(), Set.of(), Set.of());
    }
    return new ToolGrantSnapshot(
        grant.directTools(),
        grant.delegatableTools(),
        grant.discoverableCatalog(),
        grant.revokedTools());
  }

  public record CompletedToolCallResult(String toolCallId, String toolName, ToolResult result) {}

  public record ToolGrantSnapshot(
      Set<String> directTools,
      Set<String> delegatableTools,
      Set<String> discoverableCatalog,
      Set<String> revokedTools) {

    public ToolGrantSnapshot {
      directTools = (directTools == null) ? Set.of() : Set.copyOf(directTools);
      delegatableTools = (delegatableTools == null) ? Set.of() : Set.copyOf(delegatableTools);
      discoverableCatalog =
          (discoverableCatalog == null) ? Set.of() : Set.copyOf(discoverableCatalog);
      revokedTools = (revokedTools == null) ? Set.of() : Set.copyOf(revokedTools);
    }

    public ToolGrant toGrant() {
      return new ToolGrant(directTools, delegatableTools, discoverableCatalog, revokedTools);
    }
  }
}
