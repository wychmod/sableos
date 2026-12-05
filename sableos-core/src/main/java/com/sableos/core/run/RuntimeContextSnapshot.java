package com.sableos.core.run;

import com.sableos.core.agent.ToolExecutionContext;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceContext;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.trace.TraceContext;
import com.sableos.core.trace.TraceSnapshot;
import java.util.concurrent.Callable;

/**
 * 跨线程传播的六份上下文。提交时捕获，运行时安装，结束时恢复目标线程原来的值。
 *
 * <p>禁止依赖 {@code InheritableThreadLocal}。链路快照按既有规则在运行时递进 span。
 *
 * <p>025 起新增第 6 份 {@link TaskWorkspace}：任务隔离工作区边界必须在并行工具派发（021）与子运行（023）里显式传播， 否则子线程会退回
 * 「无活动任务目录」，把文件写到任务边界之外。
 */
public record RuntimeContextSnapshot(
    TraceSnapshot trace,
    Profile profile,
    String toolAgentName,
    Principal principal,
    RunContext runContext,
    TaskWorkspace taskWorkspace) {

  /** 018 既有五份上下文的兼容构造（无活动任务工作区）。 */
  public RuntimeContextSnapshot(
      TraceSnapshot trace,
      Profile profile,
      String toolAgentName,
      Principal principal,
      RunContext runContext) {
    this(trace, profile, toolAgentName, principal, runContext, null);
  }

  /** 在提交线程抓取当前六份 ThreadLocal。 */
  public static RuntimeContextSnapshot capture() {
    return new RuntimeContextSnapshot(
        TraceContext.snapshot(),
        ProfileContext.current(),
        ToolExecutionContext.agentName(),
        PrincipalContext.currentOrNull(),
        RunContext.current(),
        TaskWorkspaceContext.current());
  }

  /** 安装到当前线程。关闭时逐项恢复，不清空目标线程原先就有的上下文。 */
  public Scope openInCurrentThread() {
    TraceContext.Scope traceScope = null;
    if (trace != null && !trace.isEmpty()) {
      traceScope = trace.openInCurrentThread();
    }
    Profile previousProfile = ProfileContext.replace(profile);
    String previousAgent = ToolExecutionContext.replace(toolAgentName);
    PrincipalContext.Scope principalScope = PrincipalContext.open(principal);
    RunContext.Scope runScope = RunContext.open(runContext);
    TaskWorkspaceContext.Scope workspaceScope = TaskWorkspaceContext.open(taskWorkspace);
    return new Scope(
        traceScope, previousProfile, previousAgent, principalScope, runScope, workspaceScope);
  }

  public Runnable wrapRunnable(Runnable task) {
    return () -> {
      try (Scope ignored = openInCurrentThread()) {
        task.run();
      }
    };
  }

  public <T> Callable<T> wrapCallable(Callable<T> task) {
    return () -> {
      try (Scope ignored = openInCurrentThread()) {
        return task.call();
      }
    };
  }

  /** 一次安装的作用域。 */
  public static final class Scope implements AutoCloseable {

    private final TraceContext.Scope traceScope;
    private final Profile previousProfile;
    private final String previousAgent;
    private final PrincipalContext.Scope principalScope;
    private final RunContext.Scope runScope;
    private final TaskWorkspaceContext.Scope workspaceScope;

    private Scope(
        TraceContext.Scope traceScope,
        Profile previousProfile,
        String previousAgent,
        PrincipalContext.Scope principalScope,
        RunContext.Scope runScope,
        TaskWorkspaceContext.Scope workspaceScope) {
      this.traceScope = traceScope;
      this.previousProfile = previousProfile;
      this.previousAgent = previousAgent;
      this.principalScope = principalScope;
      this.runScope = runScope;
      this.workspaceScope = workspaceScope;
    }

    @Override
    public void close() {
      workspaceScope.close();
      runScope.close();
      principalScope.close();
      ToolExecutionContext.restore(previousAgent);
      ProfileContext.restore(previousProfile);
      if (traceScope != null) {
        traceScope.close();
      }
    }
  }
}
