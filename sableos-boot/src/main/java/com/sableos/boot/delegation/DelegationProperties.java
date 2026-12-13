package com.sableos.boot.delegation;

import com.sableos.core.delegation.DelegationSettings;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 023：受控子 Agent 委派的运行参数（{@code sableos.delegation.*}）。
 *
 * <p>三项条件门禁默认关闭：{@code cross-agent-enabled} / {@code async-enabled} / {@code
 * parallel-write-enabled}。{@code parallel-write-enabled=true} 时写工具才可能进入工单交集，且每张工单都会分配 025 任务工作区并绑定到
 * 子运行；含写工具的工单在 {@code TaskWorkspaceService} 未装配或无法确定属主时直接拒绝（原因码 {@code
 * WRITE_REQUIRES_TASK_WORKSPACE}）。
 */
@ConfigurationProperties(prefix = "sableos.delegation")
public class DelegationProperties {

  /** 全局总开关；仍需单 Agent frontmatter {@code delegation.enabled=true} 才具备派工权。 */
  private boolean enabled = true;

  /** 最大嵌套深度；v1 硬限 1。 */
  private int maxDepth = 1;

  /** 单父运行最大工单数（幂等重放不重复计）。 */
  private int maxWorkOrdersPerRun = 8;

  /** 单父运行同时活跃子工单数。 */
  private int maxConcurrentPerParent = 2;

  /** 实例级全局并发子工单上限。 */
  private int maxConcurrentGlobal = 16;

  /** 回传父会话的摘要截断上限（字符）。 */
  private int summaryMaxChars = 1024;

  /** 条件门禁：跨业务 Agent 委派。 */
  private boolean crossAgentEnabled = false;

  /** 条件门禁：异步工单。 */
  private boolean asyncEnabled = false;

  /** 异步工单独立预算的默认上限（毫秒）。 */
  private long defaultAsyncBudgetMs = 60_000L;

  /** 条件门禁：允许写工具进入工单交集。开启后每张写工单分配并绑定 025 任务工作区，拿不到即拒绝。 */
  private boolean parallelWriteEnabled = false;

  /**
   * 052：调查类回传模板。开启时在子运行任务指令末尾追加「结论 / 依据 / 未验证项」三段要求，并把摘要按三段收口； 关闭时与 023
   * 完全一致。模板是追加、且不参与请求指纹，不影响既有幂等键。
   */
  private boolean evidenceContractEnabled = true;

  /** 映射为 core 侧不可变设置。 */
  public DelegationSettings toSettings() {
    return new DelegationSettings(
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
        evidenceContractEnabled);
  }

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public int getMaxDepth() {
    return maxDepth;
  }

  public void setMaxDepth(int maxDepth) {
    this.maxDepth = maxDepth;
  }

  public int getMaxWorkOrdersPerRun() {
    return maxWorkOrdersPerRun;
  }

  public void setMaxWorkOrdersPerRun(int maxWorkOrdersPerRun) {
    this.maxWorkOrdersPerRun = maxWorkOrdersPerRun;
  }

  public int getMaxConcurrentPerParent() {
    return maxConcurrentPerParent;
  }

  public void setMaxConcurrentPerParent(int maxConcurrentPerParent) {
    this.maxConcurrentPerParent = maxConcurrentPerParent;
  }

  public int getMaxConcurrentGlobal() {
    return maxConcurrentGlobal;
  }

  public void setMaxConcurrentGlobal(int maxConcurrentGlobal) {
    this.maxConcurrentGlobal = maxConcurrentGlobal;
  }

  public int getSummaryMaxChars() {
    return summaryMaxChars;
  }

  public void setSummaryMaxChars(int summaryMaxChars) {
    this.summaryMaxChars = summaryMaxChars;
  }

  public boolean isCrossAgentEnabled() {
    return crossAgentEnabled;
  }

  public void setCrossAgentEnabled(boolean crossAgentEnabled) {
    this.crossAgentEnabled = crossAgentEnabled;
  }

  public boolean isAsyncEnabled() {
    return asyncEnabled;
  }

  public void setAsyncEnabled(boolean asyncEnabled) {
    this.asyncEnabled = asyncEnabled;
  }

  public long getDefaultAsyncBudgetMs() {
    return defaultAsyncBudgetMs;
  }

  public void setDefaultAsyncBudgetMs(long defaultAsyncBudgetMs) {
    this.defaultAsyncBudgetMs = defaultAsyncBudgetMs;
  }

  public boolean isParallelWriteEnabled() {
    return parallelWriteEnabled;
  }

  public void setParallelWriteEnabled(boolean parallelWriteEnabled) {
    this.parallelWriteEnabled = parallelWriteEnabled;
  }

  public boolean isEvidenceContractEnabled() {
    return evidenceContractEnabled;
  }

  public void setEvidenceContractEnabled(boolean evidenceContractEnabled) {
    this.evidenceContractEnabled = evidenceContractEnabled;
  }
}
