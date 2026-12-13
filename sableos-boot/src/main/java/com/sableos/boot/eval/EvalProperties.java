package com.sableos.boot.eval;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 评测部署配置（{@code sableos.eval.*}，059）。
 *
 * <p>刻意只保留两项：并发度与默认 Agent。题库与判定规则都在文件里（{@code evals/**}），不进配置—— 题库是运行期资产，改题面应当改文件并升级版本，而不是改部署配置。
 *
 * <p><b>工作区根不在此配置</b>：评测复用 025 的 {@code TaskWorkspaceService}，目录根由 {@code
 * sableos.filechange.workspaces-root}（缺省 {@code <workspace.root>/workspaces}）决定。评测只在运行期探测该根是否被沙箱
 * 文件白名单覆盖，未覆盖则整集记 {@code ERROR}（{@code EVAL_WORKSPACE_NOT_IN_SANDBOX}）。把根另配一份只会造出「配了却没生效」。
 *
 * @param concurrency 同时在跑的题目数（1..8）；越界在绑定期折到最近合法值，不静默接受 0
 * @param agent 默认评测 Agent 名（CLI 的 {@code --agent} 优先）
 */
@ConfigurationProperties(prefix = "sableos.eval")
public record EvalProperties(Integer concurrency, String agent) {

  /** 并发度默认值：串行最稳，也最容易在 CI 上复现。 */
  public static final int DEFAULT_CONCURRENCY = 1;

  /** 并发度上限（与 {@link com.sableos.core.eval.EvalRunPlan#MAX_CONCURRENCY} 一致）。 */
  public static final int MAX_CONCURRENCY = 8;

  public EvalProperties {
    concurrency = normalizeConcurrency(concurrency);
    agent = (agent == null || agent.isBlank()) ? null : agent.trim();
  }

  private static int normalizeConcurrency(Integer value) {
    if (value == null || value <= 0) {
      return DEFAULT_CONCURRENCY;
    }
    return Math.min(value, MAX_CONCURRENCY);
  }
}
