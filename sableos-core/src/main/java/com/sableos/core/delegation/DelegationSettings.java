package com.sableos.core.delegation;

/**
 * 委派运行参数（由 {@code sableos.delegation.*} 绑定后映射成本记录，core 不依赖 Spring 配置绑定）。
 *
 * @param enabled 全局总开关（仍需单 Agent frontmatter {@code delegation.enabled=true} 才可派工）
 * @param maxDepth 最大嵌套深度；v1 硬限 1
 * @param maxWorkOrdersPerRun 单父运行最大工单数（幂等重放不重复计）
 * @param maxConcurrentPerParent 单父运行同时活跃子工单数
 * @param maxConcurrentGlobal 实例级全局并发子工单上限
 * @param summaryMaxChars 回传父会话的摘要截断上限
 * @param crossAgentEnabled 条件门禁：跨业务 Agent 委派
 * @param asyncEnabled 条件门禁：异步工单
 * @param defaultAsyncBudgetMs 异步工单独立预算的默认上限（毫秒）
 * @param parallelWriteEnabled 条件门禁：允许写工具进入工单交集，并为每张工单分配 025 任务工作区。关闭时工单恒为只读硬过滤且不分配工作区；
 *     开启后含写工具的工单拿不到工作区即拒绝（{@code WRITE_REQUIRES_TASK_WORKSPACE}）
 * @param evidenceContractEnabled 调查类回传模板开关（052）：开启时在子运行任务指令末尾追加「结论 / 依据 / 未验证项」三段要求，
 *     并对摘要做结构化收口；关闭时行为与 023 完全一致。模板不参与请求指纹，开关不影响幂等键
 */
public record DelegationSettings(
    boolean enabled,
    int maxDepth,
    int maxWorkOrdersPerRun,
    int maxConcurrentPerParent,
    int maxConcurrentGlobal,
    int summaryMaxChars,
    boolean crossAgentEnabled,
    boolean asyncEnabled,
    long defaultAsyncBudgetMs,
    boolean parallelWriteEnabled,
    boolean evidenceContractEnabled) {

  /**
   * 10 参兼容重载（052 之前的调用方）：回传模板默认开启。
   *
   * <p>默认开启是有意取舍——主 Agent 拿不到依据就无法复核，而模板只是追加一段固定要求，不改原文、不影响幂等。
   */
  public DelegationSettings(
      boolean enabled,
      int maxDepth,
      int maxWorkOrdersPerRun,
      int maxConcurrentPerParent,
      int maxConcurrentGlobal,
      int summaryMaxChars,
      boolean crossAgentEnabled,
      boolean asyncEnabled,
      long defaultAsyncBudgetMs,
      boolean parallelWriteEnabled) {
    this(
        enabled,
        maxDepth,
        maxWorkOrdersPerRun,
        maxConcurrentPerParent,
        maxConcurrentGlobal,
        summaryMaxChars,
        crossAgentEnabled,
        asyncEnabled,
        defaultAsyncBudgetMs,
        parallelWriteEnabled,
        true);
  }

  /** v1 默认：三项条件门禁全关，回传模板开启。 */
  public static DelegationSettings defaults() {
    return new DelegationSettings(true, 1, 8, 2, 16, 1024, false, false, 60_000L, false, true);
  }

  public DelegationSettings {
    maxDepth = Math.max(1, maxDepth);
    maxWorkOrdersPerRun = Math.max(1, maxWorkOrdersPerRun);
    maxConcurrentPerParent = Math.max(1, maxConcurrentPerParent);
    maxConcurrentGlobal = Math.max(1, maxConcurrentGlobal);
    summaryMaxChars = Math.max(64, summaryMaxChars);
    defaultAsyncBudgetMs = Math.max(1L, defaultAsyncBudgetMs);
  }
}
