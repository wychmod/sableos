package com.sableos.core.eval;

import java.time.Instant;

/**
 * 一次评测的执行计划（059 FR-003 / FR-016）。
 *
 * @param suite 已解析并校验过的题库
 * @param agentName 执行评测的 Agent 名（每个 Agent 自己的 provider / 模型）
 * @param concurrency 并发度（1..8）；题目之间互不共享会话与工作区
 * @param repositoryRoot 样本来源的解析根（{@code fixtures.source} 相对于它）；生产为当前工作目录
 * @param operatorId 本地操作者标识（会话属主、运行属主）
 * @param startedAt 计划开始时刻（报告的时间下限）
 */
public record EvalRunPlan(
    EvalSuite suite,
    String agentName,
    int concurrency,
    String repositoryRoot,
    String operatorId,
    Instant startedAt) {

  /** 并发度上限：再多也不会更快，只会同时压模型与磁盘。 */
  public static final int MAX_CONCURRENCY = 8;

  public EvalRunPlan {
    concurrency = concurrency <= 0 ? 1 : Math.min(concurrency, MAX_CONCURRENCY);
    agentName = agentName == null ? "" : agentName.trim();
    repositoryRoot = (repositoryRoot == null || repositoryRoot.isBlank()) ? "." : repositoryRoot;
    operatorId = (operatorId == null || operatorId.isBlank()) ? "eval-operator" : operatorId;
    startedAt = startedAt == null ? Instant.now() : startedAt;
  }
}
