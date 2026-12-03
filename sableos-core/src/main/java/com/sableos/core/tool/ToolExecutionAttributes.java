package com.sableos.core.tool;

/**
 * 工具执行属性（021）：只读性、可并行性与副作用类别。
 *
 * <p>构造期强校验从类型层面杜绝「写工具被误标为可并行」：{@code parallelizable} 为真时必须同时满足 {@code readOnly} 与 {@link
 * SideEffectClass#READ_ONLY}；{@code readOnly} 为真时类别也必须是只读。
 *
 * @param readOnly 是否只读
 * @param parallelizable 是否允许在单轮只读批次内并发
 * @param sideEffectClass 副作用类别（不得为 null）
 */
public record ToolExecutionAttributes(
    boolean readOnly, boolean parallelizable, SideEffectClass sideEffectClass) {

  /** 未声明工具的保守默认：非只读、不可并行、类别未知（串行屏障）。 */
  public static final ToolExecutionAttributes DEFAULT_UNKNOWN =
      new ToolExecutionAttributes(false, false, SideEffectClass.UNKNOWN);

  /** 只读且经验证可并行。 */
  public static final ToolExecutionAttributes READ_ONLY_PARALLEL =
      new ToolExecutionAttributes(true, true, SideEffectClass.READ_ONLY);

  /** 只读但暂不并行（保守串行）。 */
  public static final ToolExecutionAttributes READ_ONLY_SERIAL =
      new ToolExecutionAttributes(true, false, SideEffectClass.READ_ONLY);

  /** 写操作串行屏障。 */
  public static final ToolExecutionAttributes WRITE_SERIAL =
      new ToolExecutionAttributes(false, false, SideEffectClass.WRITE);

  /** 外发通知串行屏障。 */
  public static final ToolExecutionAttributes EXTERNAL_NOTIFY_SERIAL =
      new ToolExecutionAttributes(false, false, SideEffectClass.EXTERNAL_NOTIFY);

  public ToolExecutionAttributes {
    if (sideEffectClass == null) {
      throw new IllegalArgumentException("sideEffectClass 不能为空");
    }
    if (readOnly && !isReadOnlyClass(sideEffectClass)) {
      throw new IllegalArgumentException("readOnly=true 时 sideEffectClass 必须为 READ_ONLY");
    }
    if (parallelizable && !isReadOnlyClass(sideEffectClass)) {
      throw new IllegalArgumentException("仅允许已验证的 READ_ONLY 工具声明 parallelizable=true");
    }
    if (parallelizable && !readOnly) {
      throw new IllegalArgumentException("parallelizable=true 时 readOnly 必须为 true");
    }
  }

  /** 是否允许进入单轮只读并行批次。 */
  public boolean isParallelReadOnly() {
    return readOnly && parallelizable && isReadOnlyClass(sideEffectClass);
  }

  private static boolean isReadOnlyClass(SideEffectClass value) {
    return value == SideEffectClass.READ_ONLY;
  }
}
