package com.sableos.core.task;

import java.util.List;

/**
 * 409 — DAG 成环、跨范围依赖、前置任务未完成阻止启动，或终态 / 非法状态流转（024）。
 *
 * <p>message 由服务层按原因码构造，<b>不含任务标题、说明等业务内容</b>（那些可由调用方写入，不得反射进异常消息）。 会出现在 message 里的只有任务 ID
 * 与状态枚举——任务 ID 由 {@code TeamTaskIds} 生成，状态是固定枚举，二者都不是自由文本。
 */
public final class TaskDependencyException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** 依赖图出现环。 */
  public static final String DEPENDENCY_CYCLE = "DEPENDENCY_CYCLE";

  /** 存在未完成的前置依赖，阻止进入执行。 */
  public static final String UNMET_DEPENDENCIES = "UNMET_DEPENDENCIES";

  /** 状态流转非法（含终态不可逆）。 */
  public static final String INVALID_TRANSITION = "INVALID_TRANSITION";

  /** 依赖边本身非法（自依赖、指向不存在任务、跨范围）。 */
  public static final String INVALID_DEPENDENCY = "INVALID_DEPENDENCY";

  private final String taskId;
  private final String reasonCode;
  private final List<String> relatedTaskIds;

  private TaskDependencyException(
      String message, String taskId, String reasonCode, List<String> relatedTaskIds) {
    super(message);
    this.taskId = taskId;
    this.reasonCode = reasonCode;
    this.relatedTaskIds = (relatedTaskIds == null) ? List.of() : List.copyOf(relatedTaskIds);
  }

  /** 依赖成环；{@code cyclePath} 是形如 {@code T1 -> T2 -> T1} 的可读环路径。 */
  public static TaskDependencyException cycle(String taskId, String cyclePath) {
    return new TaskDependencyException(
        "共享任务依赖成环，已拒绝：" + cyclePath, taskId, DEPENDENCY_CYCLE, List.of());
  }

  /** 存在未满足前置；{@code descriptions} 逐项点名前置任务 ID 与当前状态，{@code relatedTaskIds} 是纯 ID 列表。 */
  public static TaskDependencyException unmet(
      String taskId, List<String> descriptions, List<String> relatedTaskIds) {
    return new TaskDependencyException(
        "共享任务的前置依赖尚未全部完成，不能进入执行：" + String.join("；", descriptions),
        taskId,
        UNMET_DEPENDENCIES,
        relatedTaskIds);
  }

  /** 非法状态流转。 */
  public static TaskDependencyException invalidTransition(
      String taskId, TeamTaskStatus from, TeamTaskStatus to) {
    String fromText = from == null ? "null" : from.name();
    String toText = to == null ? "null" : to.name();
    return new TaskDependencyException(
        "共享任务状态流转非法：" + fromText + " -> " + toText + "（终态不可逆）",
        taskId,
        INVALID_TRANSITION,
        List.of());
  }

  /** 依赖边非法。 */
  public static TaskDependencyException invalidDependency(
      String taskId, String reason, List<String> relatedTaskIds) {
    return new TaskDependencyException(
        "共享任务依赖非法：" + reason, taskId, INVALID_DEPENDENCY, relatedTaskIds);
  }

  /** 目标任务标识（只进日志）。 */
  public String taskId() {
    return taskId;
  }

  /** 原因码。 */
  public String reasonCode() {
    return reasonCode;
  }

  /** 相关任务 ID 列表（未满足前置或非法依赖涉及的任务）。 */
  public List<String> relatedTaskIds() {
    return relatedTaskIds;
  }
}
