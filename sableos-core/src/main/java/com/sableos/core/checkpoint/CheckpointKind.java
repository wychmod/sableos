package com.sableos.core.checkpoint;

/**
 * 运行快照的写入时机（057 FR-001）。
 *
 * <p>五个取值对应四处最低写入点：任务开始、工具执行前、工具结果写入历史后、终态 / 取消。终态与取消分开是为了让消费方在读取最新快照时就能
 * 直接知道「这次是被取消收尾还是以其它方式终态」，而不必再回查 {@code runs.terminal_reason}。
 */
public enum CheckpointKind {

  /** {@code RunCoordinator.accept} 成功后立即写入：原任务摘要 + 初始待办 + 剩余预算。 */
  TASK_START,

  /** {@code ToolExecutor} 真正进入 {@code tool.execute()} 之前写入：本次待执行调用。 */
  PRE_TOOL,

  /** 工具结果写回 {@code Session} 之后、下一轮模型调用之前写入：已确认结果。 */
  POST_TOOL_RESULT,

  /** 任何终态（完成 / 失败 / 超时）赢得唯一 CAS 后写入：最后一份完整快照。 */
  TERMINAL,

  /** 用户取消路径写入：{@code status=COMPLETE}、{@code terminal_phase=CANCELLED}。 */
  CANCEL;

  /** 是否为收尾类快照（终态 / 取消）：收尾类写 {@code status=COMPLETE}，此后不再接受 {@code RUNNING} 写入。 */
  public boolean isTerminalKind() {
    return this == TERMINAL || this == CANCEL;
  }

  /**
   * 解析持久化值；未知值返回 {@code null}（读取侧按「不可识别」处理，绝不猜测）。
   *
   * @param raw 数据库中读到的小写 / 大写字符串
   * @return 匹配的枚举值或 {@code null}
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification =
          "确认误报：入参只与固定的枚举常量名比较，大小写折叠显式指定 Locale.ROOT，不参与任何安全判定；"
              + "库内写入的值一律是本枚举的 name()，不存在 Unicode 混淆空间。撤销条件：把该解析用于用户可控的标识符。")
  public static CheckpointKind fromDb(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    for (CheckpointKind kind : values()) {
      if (kind.name().equals(raw.trim().toUpperCase(java.util.Locale.ROOT))) {
        return kind;
      }
    }
    return null;
  }
}
