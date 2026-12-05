package com.sableos.core.task;

import java.util.List;
import java.util.Optional;

/**
 * 共享任务持久化端口（024，依赖倒置，JPA 实现落 {@code sableos-storage}）。
 *
 * <p>版本并发一律由存储层条件 SQL（{@code WHERE task_id = ? AND version = ?}）裁决；依赖边与审计行与任务更新在<b>同一事务</b>内落库。
 * 幂等键的最终裁决是数据库唯一索引 {@code (scope_id, idempotency_key)}：并发同键请求中落败的一方由存储层回查既有审计行并通过 {@code
 * conflictingAudit} 上报，由服务层比对指纹后判定是安全重放还是键冲突。
 */
public interface TeamTaskStore {

  /**
   * 创建结果。
   *
   * @param task 落库后的任务快照；并发同键落败时为 null
   * @param conflictingAudit 已存在的同 {@code (scopeId, idempotencyKey)} 审计行；正常创建时为 null
   */
  record CreateResult(TeamTask task, TeamTaskAuditEntry conflictingAudit) {

    /** 本次调用是否真的插入了新行。 */
    public boolean created() {
      return task != null;
    }
  }

  /**
   * 条件更新结果。
   *
   * @param task 更新后的快照；CAS 未命中或幂等键并发落败时为 null
   * @param conflictingAudit 已存在的同 {@code (scopeId, idempotencyKey)} 审计行；否则为 null
   */
  record UpdateResult(TeamTask task, TeamTaskAuditEntry conflictingAudit) {

    /** 本次调用是否真的更新了任务行。 */
    public boolean updated() {
      return task != null;
    }
  }

  /**
   * 事务内插入新任务、依赖边与 {@code CREATED} 审计记录（含可选 {@code idempotencyKey}）。
   *
   * @param task 待插入任务（{@code version} 恒为 1）
   * @param dependencies 依赖边，可为空列表
   * @param auditEntry 创建审计记录
   * @return 创建结果；唯一索引冲突时 {@code created() == false} 且带回既有审计行
   */
  CreateResult create(
      TeamTask task, List<TeamTaskDependency> dependencies, TeamTaskAuditEntry auditEntry);

  /** 按任务 ID 取回。 */
  Optional<TeamTask> findById(String taskId);

  /** 按 {@code created_at ASC, task_id ASC} 返回范围内全部任务（含各自 {@code dependsOnTaskIds}）。 */
  List<TeamTask> findByScopeId(String scopeId);

  /** 返回范围内全部有向依赖边（供 DFS 判环与对账）。 */
  List<TeamTaskDependency> findDependenciesByScopeId(String scopeId);

  /**
   * 事务内执行行级条件 CAS 更新（{@code WHERE task_id = ? AND version = ?}）。
   *
   * <p>若 {@code replaceDependencies} 非 null，在同一事务内整体替换该任务的依赖边；同步落库 {@code auditEntry}。 CAS 命中 0
   * 行时整个事务回滚（依赖边不会被脏写）。
   *
   * @param taskId 目标任务
   * @param expectedVersion 期望版本号
   * @param updatedState 变更后的完整状态（{@code version} 由存储层按 {@code expectedVersion + 1} 写入）
   * @param replaceDependencies null 表示不改依赖；非 null 表示全量替换
   * @param auditEntry 本次变更的审计记录
   * @return 更新结果；CAS 未命中或幂等键并发落败时 {@code updated() == false}
   */
  UpdateResult compareAndUpdate(
      String taskId,
      long expectedVersion,
      TeamTask updatedState,
      List<TeamTaskDependency> replaceDependencies,
      TeamTaskAuditEntry auditEntry);

  /** 按 {@code (scopeId, idempotencyKey)} 查找既有审计行，用于幂等重放判定。 */
  Optional<TeamTaskAuditEntry> findAuditByIdempotencyKey(String scopeId, String idempotencyKey);

  /** 按 {@code created_at ASC, id ASC} 返回该任务的审计流。 */
  List<TeamTaskAuditEntry> findAuditByTaskId(String taskId);

  /** 按 {@code created_at ASC, id ASC} 返回该范围的审计流。 */
  List<TeamTaskAuditEntry> findAuditByScopeId(String scopeId);
}
