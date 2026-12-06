package com.sableos.core.hook;

/**
 * 受控内置动作处理器 SPI。
 *
 * <p>三种内置动作各有一个实现；自动化测试可注入同 {@code actionType} 的替身覆盖内置实现。 本接口不向 REST API 暴露任意代码加载能力。
 */
public interface HookActionHandler {

  HookActionType actionType();

  /**
   * 执行单条规则动作。
   *
   * <p>{@code PRE_TOOL} 必须返回明确决定（ALLOW / DENY）；返回 null 或抛出异常时引擎统一按 fail-closed 阻断。{@code POST_TOOL}
   * / {@code RUN_END} 忽略决定，仅消费状态、执行方式与原因。
   */
  HandlerOutcome execute(HookRule rule, HookContext context);

  /** 单条动作的执行结果。 */
  record HandlerOutcome(
      HookDecision decision,
      HookExecutionStatus status,
      HookExecutionMode executionMode,
      String reason) {}
}
