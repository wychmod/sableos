package com.sableos.core.checkpoint;

/**
 * 运行快照的完整度状态（057 FR-013）。
 *
 * <p>{@link #COMPLETE} 是「同一 run 的最后一份完整快照」标记：一旦写入，同一 {@code runId} 不再接受任何 {@link #RUNNING} 写入，因此旧
 * {@code RUNNING} 快照的延迟写入不会覆盖最终快照。
 */
public enum CheckpointStatus {

  /** 运行中写入的过程快照；同一 run 在此状态下仍可继续追加版本。 */
  RUNNING,

  /** 收尾快照（终态或取消）；同一 run 至多一条，写入后拒绝后续 {@code RUNNING}。 */
  COMPLETE;

  /**
   * 解析持久化值；未知值返回 {@code null}（读取侧按「不可识别」处理）。
   *
   * @param raw 数据库中读到的字符串
   * @return 匹配的枚举值或 {@code null}
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification =
          "确认误报：入参只与固定的枚举常量名比较，大小写折叠显式指定 Locale.ROOT，不参与任何安全判定；"
              + "库内写入的值一律是本枚举的 name()，不存在 Unicode 混淆空间。撤销条件：把该解析用于用户可控的标识符。")
  public static CheckpointStatus fromDb(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    for (CheckpointStatus status : values()) {
      if (status.name().equals(raw.trim().toUpperCase(java.util.Locale.ROOT))) {
        return status;
      }
    }
    return null;
  }
}
