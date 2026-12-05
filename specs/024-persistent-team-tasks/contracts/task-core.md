# Core & Tool Contracts: `com.sableos.core.task` & `TeamTaskTools`

> 本契约定义 `sableos-core` 的会话清单与共享任务领域抽象，以及 `sableos-tool` 中与 `todo_write` 严格分离的共享任务工具协议。所有类型严守 `ArchitectureTest` 红线（`com.sableos.core..` 零反向依赖 `storage`/`tool`/`web`/`cli`/`boot`）与 PMD 6.55 `targetJdk=17` 语法边界。

## 1. 会话清单持久化契约（`SessionTodoItem` / `SessionTodoStore`）

```java
package com.sableos.core.task;

import java.util.List;

/**
 * 会话任务清单的单条待办项，字段与既有 {@code todo_write} 的 {@code TodoItem} 一一对应。
 *
 * @param content 任务描述（非空白）
 * @param status {@code pending} | {@code in_progress} | {@code completed}
 * @param activeForm 进行中时的可选展示文案，可空
 */
public record SessionTodoItem(String content, String status, String activeForm) {

  public static final String PENDING = "pending";
  public static final String IN_PROGRESS = "in_progress";
  public static final String COMPLETED = "completed";

  public static boolean isAllowedStatus(String status) {
    return PENDING.equals(status) || IN_PROGRESS.equals(status) || COMPLETED.equals(status);
  }
}

/**
 * 按 {@code sessionId} 隔离的会话任务清单持久化契约。
 *
 * <p>生产实现为 {@code com.sableos.storage.task.JpaSessionTodoStore}（Flyway V13 {@code session_todos}）。
 * 每次写入整表替换当前会话清单，空列表清空当前会话；绝不影响其它会话，也绝不影响 {@code team_tasks}。
 * 会话软归档（017）不得删除对应记录。
 */
public interface SessionTodoStore {

  /** 用完整清单覆盖该会话记录；{@code todos} 为空列表时清除该会话记录。 */
  void replace(String sessionId, List<SessionTodoItem> todos);

  /** 读取该会话最新清单（含软归档会话）；从未写入或已清空时返回不可变空列表。 */
  List<SessionTodoItem> get(String sessionId);
}
```

### `TodoTools` 向后兼容约定

- `com.sableos.tool.builtin.TodoTools` 保留既有构造 `public TodoTools(TodoStore store)`，并新增构造 `public TodoTools(SessionTodoStore store)`（内部将 `TodoStore` 适配为 `SessionTodoStore`）。
- `@Tool(name = "todo_write", description = "创建或更新当前会话的任务清单（每次传全量列表）")` 与参数 `@ToolParam(description = "任务列表，整体替换旧清单") List<TodoItem> todos`、错误提示语、渲染输出（`[ ] 待办` / `[~] 进行中` / `[x] 已完成` / `已完成 done/total`）**100% 保持原样**。

## 2. 共享任务核心领域模型（`com.sableos.core.task`）

```java
package com.sableos.core.task;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public enum TaskScopeType {
  WORK_ORDER,
  TEAM
}

public enum TeamTaskStatus {
  PENDING,
  CLAIMED,
  IN_PROGRESS,
  BLOCKED,
  COMPLETED,
  CANCELLED;

  public boolean isTerminal() {
    return this == COMPLETED || this == CANCELLED;
  }

  /** 是否允许从当前状态流转到 target（不含前置依赖与角色校验）。 */
  public boolean canTransitionTo(TeamTaskStatus target) {
    if (target == null || this.isTerminal()) {
      return false;
    }
    if (this == target) {
      return true;
    }
    return switch (this) {
      case PENDING ->
          target == CLAIMED || target == IN_PROGRESS || target == BLOCKED || target == CANCELLED;
      case CLAIMED ->
          target == PENDING || target == IN_PROGRESS || target == BLOCKED || target == CANCELLED;
      case IN_PROGRESS ->
          target == BLOCKED || target == COMPLETED || target == CANCELLED;
      case BLOCKED ->
          target == PENDING || target == CLAIMED || target == IN_PROGRESS || target == CANCELLED;
      case COMPLETED, CANCELLED -> false;
    };
  }
}

public enum TaskAction {
  VIEW,
  CREATE,
  ASSIGN,
  CLAIM,
  UPDATE,
  ADJUST_DEPENDENCIES,
  CANCEL, // 取消任务进入 CANCELLED 终态；要求 LEAD
  RECONCILE
}

public enum TaskScopeRole {
  VIEWER,
  MEMBER,
  LEAD
}

public record TeamTask(
    String taskId,
    String scopeId,
    TaskScopeType scopeType,
    String workOrderId,
    String childRunId,
    String sessionId,
    String title,
    String description,
    TeamTaskStatus status,
    String assigneePrincipalId,
    String createdByPrincipalId,
    String blockedReason,
    long version,
    List<String> dependsOnTaskIds,
    Instant createdAt,
    Instant updatedAt,
    Instant completedAt) {

  public TeamTask {
    dependsOnTaskIds = (dependsOnTaskIds == null) ? List.of() : List.copyOf(dependsOnTaskIds);
  }
}

public record TeamTaskDependency(
    String taskId,
    String dependsOnTaskId,
    String scopeId,
    Instant createdAt) {}

public record TeamTaskAuditEntry(
    long id,
    String taskId,
    String scopeId,
    String action,
    String actorPrincipalId,
    TeamTaskStatus fromStatus,
    TeamTaskStatus toStatus,
    Long fromVersion,
    long toVersion,
    Map<String, Object> detail,
    String idempotencyKey,
    String requestFingerprint,
    String traceId,
    Instant createdAt) {

  public TeamTaskAuditEntry {
    detail = (detail == null) ? Map.of() : Map.copyOf(detail);
  }
}

public record TaskMutationResult(TeamTask task, boolean idempotentReplay) {}
```

## 3. 异常契约（映射至 `GlobalExceptionHandler`）

```java
package com.sableos.core.task;

/** 404 — 目标共享任务不存在。 */
public final class TaskNotFoundException extends RuntimeException {
  private final String taskId;
  // getter + 清晰无用户输入反射的错误消息
}

/** 409 — 乐观并发版本冲突或 Idempotency-Key 指纹不匹配。 */
public final class TaskConflictException extends RuntimeException {
  private final String taskId;
  private final Long expectedVersion;
  private final Long currentVersion;
  private final String conflictCode; // "VERSION_CONFLICT" | "IDEMPOTENCY_KEY_CONFLICT"
}

/** 409 — DAG 成环、跨范围依赖、前置任务未完成阻止启动或终态不可变更。 */
public final class TaskDependencyException extends RuntimeException {
  private final String taskId;
  private final String reasonCode; // "DEPENDENCY_CYCLE" | "UNMET_DEPENDENCIES" | "INVALID_TRANSITION" | "INVALID_DEPENDENCY"
  private final List<String> relatedTaskIds;
}
```

## 4. 存储、授权与编排接口

### 4.1 `TeamTaskStore`（由 `sableos-storage` 的 `JpaTeamTaskStore` 实现）

```java
package com.sableos.core.task;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface TeamTaskStore {

  /**
   * 创建结果。
   *
   * <p>幂等键的最终裁决是数据库唯一索引 (scope_id, idempotency_key)：并发同键请求中落败的一方由存储层回查既有审计行，
   * 通过 conflictingAudit 上报，由服务层比对指纹后判定是安全重放还是键冲突。
   */
  record CreateResult(TeamTask task, TeamTaskAuditEntry conflictingAudit) {
    boolean created(); // task != null
  }

  /** 条件更新结果。task == null 且 conflictingAudit == null 表示 CAS 未命中（版本冲突）。 */
  record UpdateResult(TeamTask task, TeamTaskAuditEntry conflictingAudit) {
    boolean updated(); // task != null
  }

  /** 事务内插入新任务、依赖边与 CREATED 审计记录（含可选 idempotencyKey）。 */
  CreateResult create(
      TeamTask task,
      List<TeamTaskDependency> dependencies,
      TeamTaskAuditEntry auditEntry);

  Optional<TeamTask> findById(String taskId);

  /** 按 created_at ASC, task_id ASC 返回范围内全部任务（含各自 dependsOnTaskIds）。 */
  List<TeamTask> findByScopeId(String scopeId);

  /** 返回范围内全部有向依赖边（供 DFS 判环与对账）。 */
  List<TeamTaskDependency> findDependenciesByScopeId(String scopeId);

  /**
   * 事务内执行行级条件 CAS 更新（WHERE task_id = ? AND version = ?）。
   * 若 {@code replaceDependencies} 非空，在同一事务内替换该任务的依赖边。
   * 同步落库 {@code auditEntry}；命中 0 行返回 {@code updated() == false}（调用方转抛 TaskConflictException）。
   */
  UpdateResult compareAndUpdate(
      String taskId,
      long expectedVersion,
      TeamTask updatedState,
      List<TeamTaskDependency> replaceDependencies, // null 表示不改依赖
      TeamTaskAuditEntry auditEntry);

  /** 按 (scopeId, idempotencyKey) 查找既有审计行，用于幂等重放判定。 */
  Optional<TeamTaskAuditEntry> findAuditByIdempotencyKey(String scopeId, String idempotencyKey);

  List<TeamTaskAuditEntry> findAuditByTaskId(String taskId);

  List<TeamTaskAuditEntry> findAuditByScopeId(String scopeId);
}
```

### 4.2 `TaskScopeAuthorizer` 与 `TaskScopeMembershipResolver`

```java
package com.sableos.core.task;

import com.sableos.core.security.Principal;
import java.util.Optional;

public interface TaskScopeMembershipResolver {
  /**
   * 解析主体在指定协作范围内的角色；非成员返回 Optional.empty()。
   * 实现顺序：admin -> 配置/注册表显式角色 -> 023 WorkOrder 归属人（自动视为 LEAD）。
   */
  Optional<TaskScopeRole> resolveRole(Principal principal, String scopeId, TaskScopeType scopeType);
}

public interface TaskScopeAuthorizer {
  /**
   * 强制校验可信身份（复用 018 AccessAuthorizer.requireAuthenticated -> 401）与范围对象权限（-> 403）。
   *
   * @param task 当动作为 CLAIM / UPDATE / VIEW 单任务时传入目标任务，用于核验归属人边界；范围级动作传 null
   */
  void requireScopeAccess(
      Principal principal,
      String scopeId,
      TaskScopeType scopeType,
      TaskAction action,
      TeamTask task);
}
```

### 4.3 `TeamTaskService` 与对账视图模型

```java
package com.sableos.core.task;

import com.sableos.core.security.Principal;
import java.time.Instant;
import java.util.List;

public record CreateTeamTaskCommand(
    String scopeId,
    TaskScopeType scopeType,
    String workOrderId,
    String childRunId,
    String sessionId,
    String title,
    String description,
    String assigneePrincipalId,
    List<String> dependsOnTaskIds,
    String idempotencyKey) {}

public record ClaimTeamTaskCommand(
    String taskId,
    long expectedVersion,
    boolean startImmediately,
    String idempotencyKey) {}

public record UpdateTeamTaskCommand(
    String taskId,
    long expectedVersion,
    String title,                  // null 表示不修改
    String description,            // null 表示不修改
    TeamTaskStatus status,         // null 表示不修改
    String assigneePrincipalId,    // null 表示不修改；显式 clearAssignee=true 时清空
    boolean clearAssignee,
    String blockedReason,          // null 表示不修改
    boolean clearBlockedReason,
    String childRunId,             // null 表示不修改
    List<String> dependsOnTaskIds, // null 表示不修改；非 null 表示全量替换为新前置集合（需 LEAD + DFS 判环）
    String idempotencyKey) {}

public record TeamTaskReconcileView(
    String scopeId,
    TaskScopeType scopeType,
    WorkOrderSummary workOrder,    // 可空：来自 023 WorkOrderStore 只读聚合
    List<ReconciledTaskItem> tasks,
    List<TeamTaskAuditEntry> recentAudit,
    Instant generatedAt) {

  public record WorkOrderSummary(
      String workOrderId,
      String status,
      String parentRunId,
      String childSessionId,
      String childRunId) {}

  public record ChildRunSummary(
      String runId,
      String status,
      String terminalReason,
      String sessionId,
      Instant finishedAt) {}

  public record UnmetDependency(
      String taskId,
      String title,
      TeamTaskStatus status,
      String blockedReason) {}

  public record ReconciledTaskItem(
      TeamTask task,
      boolean effectiveBlocked,
      List<UnmetDependency> unmetDependencies,
      List<String> blockingReasons,
      ChildRunSummary childRun,
      List<TeamTaskAuditEntry> auditEntries) {}
}

public interface TeamTaskService {
  TaskMutationResult createTask(Principal principal, CreateTeamTaskCommand command);
  TeamTask getTask(Principal principal, String taskId);
  List<TeamTask> listScopeTasks(Principal principal, String scopeId);
  TaskMutationResult claimTask(Principal principal, ClaimTeamTaskCommand command);
  TaskMutationResult updateTask(Principal principal, UpdateTeamTaskCommand command);
  TeamTaskReconcileView reconcileScope(Principal principal, String scopeId);
}
```

## 5. 面向 Agent 的共享任务工具契约（`com.sableos.tool.builtin.TeamTaskTools`）

> 严格与 `todo_write` 分离，留在唯一 `sableos-tool` 模块内（宪章 V）。每个方法均从 `PrincipalContext.current()` 获取经 018 校验的可信主体，缺主体直接拒绝（绝不回退匿名）；所有执行与失败审计继续由 `ToolExecutor` 自动落 `tool_invocations`。

| 工具名（`@Tool`） | 入参 | 语义 | 与 `todo_write` 隔离保证 |
| --- | --- | --- | --- |
| `team_task_list` | `scopeId` | 列出该协作范围下的共享任务、负责人、版本号、状态与未满足依赖 | 只读 `team_tasks`，绝不触碰 `session_todos` |
| `team_task_create` | `scopeId`, `scopeType`, `title`, `description`, `assigneePrincipalId`, `dependsOnTaskIds`, `workOrderId`, `idempotencyKey` | 在范围内创建一项带稳定 ID 与前置依赖的共享任务（需 `LEAD` 权 + DFS 判环） | 仅写 `team_tasks` / `team_task_dependencies` / `team_task_audit` |
| `team_task_claim` | `taskId`, `expectedVersion`, `startImmediately`, `idempotencyKey` | 领取指定共享任务（需 `MEMBER`/`LEAD` 权 + `version` CAS；`startImmediately=true` 需全部前置 `COMPLETED`） | 仅按单 `taskId` CAS 更新，不影响 `session_todos` |
| `team_task_update` | `taskId`, `expectedVersion`, `status`, `blockedReason`, `assigneePrincipalId`, `dependsOnTaskIds`, `idempotencyKey` | 单项更新共享任务状态、阻塞原因、负责人或依赖（严格校验角色、DAG、CAS 与幂等） | 仅按单 `taskId` CAS 更新，绝不做整表覆盖 |

### `ToolSandboxWiringTest` 豁免要求

`TeamTaskTools` 位于 `com.sableos.tool.builtin`，因此其 4 个公开 `@Tool` 方法必须在 `sableos-tool/src/test/java/com/sableos/tool/sandbox/ToolSandboxWiringTest.java` 的 `EXEMPTIONS` 映射中逐条登记，理由统一注明：

> 仅读写内部关系库中的共享任务表，不产生文件、进程或网络涉外动作；访问边界由 018 `PrincipalContext` 与 `TaskScopeAuthorizer` 在服务端强制校验，工具执行审计仍由 `ToolExecutor` 落 `tool_invocations`。
