package com.sableos.core.artifact;

/**
 * 可对账的原因码（契约 §2、§3）。
 *
 * <p>只这些字符串会出现在对外响应、逐项流水与日志里；路径、存储键与正文一律不外泄。
 */
public final class ArtifactReasonCodes {

  /** 保留期已过且无保护。 */
  public static final String RETENTION_ELAPSED = "RETENTION_ELAPSED";

  /** 保留期尚未到。 */
  public static final String RETENTION_NOT_ELAPSED = "RETENTION_NOT_ELAPSED";

  /** 单件保留期被显式延长。 */
  public static final String RETENTION_EXTENDED = "RETENTION_EXTENDED";

  /** 来源运行仍可推进。 */
  public static final String ACTIVE_SOURCE_RUN = "ACTIVE_SOURCE_RUN";

  /** 存在有效保护引用。 */
  public static final String PROTECTED_REFERENCE = "PROTECTED_REFERENCE";

  /** 已进入删除流程。 */
  public static final String CLEANUP_IN_PROGRESS = "CLEANUP_IN_PROGRESS";

  /** 已确认过期（登记终态）。 */
  public static final String ALREADY_EXPIRED = "ALREADY_EXPIRED";

  /** 无法核实工作区或登记归属。 */
  public static final String SCOPE_UNVERIFIED = "SCOPE_UNVERIFIED";

  /** 沙箱拒绝删除。 */
  public static final String SANDBOX_DENIED = "SANDBOX_DENIED";

  /** 物理对象身份（大小 / 指纹 / 类型）与登记不符。 */
  public static final String OBJECT_IDENTITY_MISMATCH = "OBJECT_IDENTITY_MISMATCH";

  /** 存储状态不可验证。 */
  public static final String STORAGE_UNVERIFIED = "STORAGE_UNVERIFIED";

  /** 旧实例遗留资格在启动对账时按中断结算。 */
  public static final String RESTART_INTERRUPTED = "RESTART_INTERRUPTED";

  /** 删除调用失败但对象仍完好。 */
  public static final String DELETE_FAILED = "DELETE_FAILED";

  /** 删除结果存疑。 */
  public static final String DELETE_RESULT_UNKNOWN = "DELETE_RESULT_UNKNOWN";

  private ArtifactReasonCodes() {}
}
