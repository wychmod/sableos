package com.sableos.core.checkpoint;

/** 收尾快照的终态阶段（057 FR-002）。非收尾快照固定为 {@code null}。 */
public enum CheckpointTerminalPhase {

  /** 取消收尾：已经派发的工具可能在途，无法确认结果的在外副作用标 {@code UNKNOWN}。 */
  CANCELLED,

  /** 失败收尾：包含超时、内部错误、Provider 故障等一切非取消的失败。 */
  FAILED,

  /** 正常完成。 */
  COMPLETED;

  /**
   * 由运行终态推导收尾阶段。
   *
   * @param status 运行终态；非终态或 {@code null} 返回 {@code null}
   * @return 对应阶段或 {@code null}
   */
  public static CheckpointTerminalPhase fromRunStatus(com.sableos.core.run.RunStatus status) {
    if (status == null) {
      return null;
    }
    return switch (status) {
      case COMPLETED -> COMPLETED;
      case CANCELLED -> CANCELLED;
      case FAILED, TIMED_OUT -> FAILED;
      default -> null;
    };
  }

  /**
   * 解析持久化值；未知值返回 {@code null}。
   *
   * @param raw 数据库中读到的字符串
   * @return 匹配的枚举值或 {@code null}
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification =
          "确认误报：入参只与固定的枚举常量名比较，大小写折叠显式指定 Locale.ROOT，不参与任何安全判定；"
              + "库内写入的值一律是本枚举的 name()，不存在 Unicode 混淆空间。撤销条件：把该解析用于用户可控的标识符。")
  public static CheckpointTerminalPhase fromDb(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    for (CheckpointTerminalPhase phase : values()) {
      if (phase.name().equals(raw.trim().toUpperCase(java.util.Locale.ROOT))) {
        return phase;
      }
    }
    return null;
  }
}
