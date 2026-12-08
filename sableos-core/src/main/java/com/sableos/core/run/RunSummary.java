package com.sableos.core.run;

import com.sableos.core.recovery.RecoveryAction;
import java.util.List;
import java.util.Objects;

/**
 * 一次运行「花了多少力气」的摘要（035 FR-005）。
 *
 * <p>严格按 {@code runId} 归属（FR-007）：只聚合 {@code llm_calls.run_id} 与 {@code tool_invocations.run_id}
 * 等于本运行的审计行，绝不把同会话的其它运行算进来。摘要不新建审计表，也不新增数据库列——全部由既有审计推导。
 *
 * <h2>五个计数各自的口径</h2>
 *
 * <ul>
 *   <li>{@link #llmCallCount()}：{@code llm_calls} 中归属本运行的行数（含失败尝试），即发出过的全部模型请求条数。
 *   <li>{@link #attemptCount()}：与 {@code llmCallCount} 同口径的「实际模型尝试次数」，<b>逐条审计计数</b>：本运行每发出一次
 *       模型请求（含失败、含重试、含 019 摘要压缩的辅助调用）都恰有一条审计，条数就是尝试次数。
 *   <li>{@link #retryCount()}：逐条识别出来的重试次数，见下文「为什么不能取 {@code attempt_index} 最大值」。
 *   <li>{@link #toolExecutedCount()}：{@code execution_mode = REAL} 的条数。035 起 {@code REAL} 只由真正调用
 *       {@code SableTool.execute} 的路径写入（工具不存在、入参解析失败落 {@code NOT_EXECUTED}，人工答复回填 / 试跑投递 / 文件回退
 *       同样不写 {@code REAL}），因此不需要按 {@code errorMessage} 前缀排除任何分支（FR-006）。
 *   <li>{@link #toolDeniedCount()}：{@code execution_mode = DENIED}
 *       的条数，即执行前被拒绝的次数（授权、Hook、取消/超时、审批拒绝、 无人值守、试跑拒绝），这些路径 {@code execute()} 零调用。
 * </ul>
 *
 * <h2>为什么重试次数不能取 {@code attempt_index} 的最大值，也不能用「尝试数 − 1」</h2>
 *
 * <p>{@code attempt_index} 由 {@code ProviderRecoveryCoordinator} 在<b>每个模型步骤</b>各自新建的 {@code
 * StepState} 里从 1 开始计数，整个运行内<b>并不单调递增</b>：
 *
 * <pre>
 *   步骤 1：attempt_index = 1（初始）、2（限流重试）
 *   步骤 2：attempt_index = 1（初始）、2（限流重试）
 * </pre>
 *
 * <p>取最大值只会得到 2，把 4 次尝试误判为 2 次；按「全局尝试数 − 1」又会得到 3，凭空多算一次。正确口径是<b>逐条</b>判断某次请求是不是 一次重试：{@code
 * llm_calls.recovery_action} 除 {@link RecoveryAction#NONE}（初始尝试）与 {@link
 * RecoveryAction#SUMMARY_COMPRESSION}（019 规则的辅助摘要，不产生下一次主尝试）以外的取值，都是一次为恢复而上报的追加尝试。上例中有 两条 {@code
 * RETRY_AFTER_BACKOFF}，于是重试 2 次，与验收场景一致。
 *
 * <p>032 之前的审计行 {@code recovery_action} 为 null，那时也不存在自动重试；为防历史数据混入，仅当此类行显式标了 {@code attempt_index >
 * 1} 时才计为一次重试。
 *
 * @param runId 运行标识
 * @param llmCallCount 本运行的模型请求审计行数（含失败尝试）
 * @param attemptCount 实际模型尝试次数（逐条审计计数，与 {@code llmCallCount} 同口径）
 * @param retryCount 逐条识别出的重试次数
 * @param toolExecutedCount 真正进入工具 {@code execute()} 的次数（{@code execution_mode = REAL}）
 * @param toolDeniedCount 执行前被拒绝的次数（{@code execution_mode = DENIED}）
 */
public record RunSummary(
    String runId,
    int llmCallCount,
    int attemptCount,
    int retryCount,
    int toolExecutedCount,
    int toolDeniedCount) {

  public RunSummary {
    Objects.requireNonNull(runId, "runId 不能为空");
    if (llmCallCount < 0
        || attemptCount < 0
        || retryCount < 0
        || toolExecutedCount < 0
        || toolDeniedCount < 0) {
      throw new IllegalArgumentException("运行摘要的各项计数不得为负");
    }
  }

  /**
   * 从按 {@code runId} 读出的审计快照汇总摘要。
   *
   * @param snapshot 按 runId 读出的模型与工具审计；列表为 null 时视为没有任何审计行
   * @return 五字段摘要（口径见类注释）
   */
  public static RunSummary aggregate(RunAuditReader.RunAuditSnapshot snapshot) {
    Objects.requireNonNull(snapshot, "snapshot 不能为空");
    List<RunAuditReader.LlmCallAuditRecord> calls =
        snapshot.llmCalls() == null ? List.of() : snapshot.llmCalls();
    List<RunAuditReader.ToolInvocationAuditRecord> tools =
        snapshot.toolInvocations() == null ? List.of() : snapshot.toolInvocations();
    return new RunSummary(
        snapshot.runId(),
        calls.size(),
        calls.size(),
        countRetries(calls),
        countMode(tools, "REAL"),
        countMode(tools, "DENIED"));
  }

  /** 逐条判定是否为一次重试（原因见类注释）。 */
  private static int countRetries(List<RunAuditReader.LlmCallAuditRecord> calls) {
    int retries = 0;
    for (RunAuditReader.LlmCallAuditRecord call : calls) {
      if (call != null && isRetry(call)) {
        retries++;
      }
    }
    return retries;
  }

  private static boolean isRetry(RunAuditReader.LlmCallAuditRecord call) {
    RecoveryAction action = call.recoveryAction();
    if (action != null) {
      return action != RecoveryAction.NONE && action != RecoveryAction.SUMMARY_COMPRESSION;
    }
    // 032 之前的审计行没有恢复动作；只有显式 attempt_index > 1 才说明它是在同一步骤内追加的尝试。
    return call.attemptIndex() != null && call.attemptIndex() > 1;
  }

  private static int countMode(
      List<RunAuditReader.ToolInvocationAuditRecord> tools, String executionMode) {
    int count = 0;
    for (RunAuditReader.ToolInvocationAuditRecord tool : tools) {
      if (tool != null && executionMode.equals(tool.executionMode())) {
        count++;
      }
    }
    return count;
  }
}
