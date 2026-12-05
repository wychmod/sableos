package com.sableos.core.memory;

import com.sableos.core.profile.Profile;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunStatus;
import com.sableos.core.session.Session;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;

/**
 * 终态后有界异步候选提取契约（027）。
 *
 * <p>由 {@code sableos-memory} 的 {@code LlmMemoryExtractor} + {@code MemoryExtractionExecutor} 实现。
 * <b>确认前正式写入为零</b>：本契约只写 {@code memory_candidates}，绝不调用长期记忆后端。
 */
public interface MemoryExtractor {

  /**
   * 一次提取请求。
   *
   * <p>{@code sessionSnapshot} 与 {@code profile} 都是<b>只读快照语义</b>：提取路径只读不写，且必须在主运行终态之后才读取，
   * 这里按引用传递是本契约的设计意图（拷贝整段历史会违背「零额外同步开销」）。SpotBugs 对 record 组件的 {@code EI_EXPOSE_REP} 属固有误判。
   *
   * @param runId 来源运行 ID（同步入口可为空）
   * @param runMode 运行模式（{@code PREFLIGHT} 由内核硬排除）
   * @param terminalStatus 主运行终态（仅 {@code COMPLETED} 触发）
   * @param sessionSnapshot 终态后的会话快照（只读）
   * @param profile 本次运行的 Agent 配置
   */
  @SuppressFBWarnings(
      value = {"EI_EXPOSE_REP", "EI_EXPOSE_REP2"},
      justification =
          "确认误报：sessionSnapshot / profile 是终态后只读快照，提取路径只读取不修改，"
              + "按引用传递是本契约「主运行零额外同步开销」的设计要求。"
              + "撤销条件：一旦提取路径开始写会话或修改 Profile。")
  record ExtractionRequest(
      String runId,
      RunMode runMode,
      RunStatus terminalStatus,
      Session sessionSnapshot,
      Profile profile) {}

  /** 提交结论。 */
  enum SubmitOutcome {
    /** 已入队。 */
    SUBMITTED,
    /** 实例级或 Agent 级开关未开启。 */
    SKIPPED_DISABLED,
    /** 试验运行，硬排除。 */
    SKIPPED_PREFLIGHT,
    /** 非 COMPLETED 终态。 */
    SKIPPED_NON_COMPLETED,
    /** 渠道 / 可见性 / 敏感策略排除。 */
    SKIPPED_SCOPE_EXCLUDED,
    /** 有界队列已满，非阻塞丢弃。 */
    SKIPPED_QUEUE_FULL
  }

  /** 非阻塞提交后台提取任务；<b>绝不向上抛出异常</b>，不影响主运行终态。 */
  SubmitOutcome submitAsync(ExtractionRequest request);

  /** 同步执行入口（供提取执行器工作线程与受控门闩集成测试调用）。 */
  List<MemoryCandidate> extractNow(ExtractionRequest request);
}
