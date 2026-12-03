package com.sableos.core.tool;

import com.sableos.core.provider.ToolCallRequest;
import java.util.ArrayList;
import java.util.List;

/**
 * 单轮工具调用的批次执行计划（021）：相邻且经验证可并行的只读调用合成一个 {@link ParallelBatch}，其余全部为 {@link SerialStep}（天然执行屏障）。
 *
 * <p>不变量：所有 {@link IndexedCall#originalIndex()} 严格按 {@code 0..n-1} 覆盖本轮调用，无遗漏、无重排；只有 {@code tool !=
 * null && catalog.isAvailable(name) && executionAttributes().isParallelReadOnly()} 的调用才能进入并行批次；
 * 孤立的只读调用退化为串行步骤（零线程开销）。
 *
 * @param steps 按原顺序切分出的执行步骤
 */
public record ToolBatchPlan(List<Step> steps) {

  /** 并行批的最小调用数：少于两个没有并发收益，退化为串行步骤。 */
  static final int MIN_PARALLEL_BATCH_SIZE = 2;

  public ToolBatchPlan {
    steps = (steps == null) ? List.of() : List.copyOf(steps);
  }

  /** 一个执行步骤：并行只读批或串行屏障。 */
  public sealed interface Step permits ParallelBatch, SerialStep {

    /** 本步骤包含的调用（保原序）。 */
    List<IndexedCall> calls();

    /** 本步骤涉及的调用数。 */
    default int size() {
      return calls().size();
    }
  }

  /** 连续可并行只读调用（长度恒 ≥ 2）。 */
  public record ParallelBatch(List<IndexedCall> calls) implements Step {

    public ParallelBatch {
      calls = (calls == null) ? List.of() : List.copyOf(calls);
    }
  }

  /** 必须串行执行的单个调用（写 / 外发 / 未知 / 未注册 / 不可用 / 孤立只读）。 */
  public record SerialStep(IndexedCall call) implements Step {

    @Override
    public List<IndexedCall> calls() {
      return List.of(call);
    }
  }

  /**
   * 带原始下标的一次调用。
   *
   * @param originalIndex 在模型本轮 {@code toolCalls} 中的下标（回填顺序依据）
   * @param request 原始调用请求
   */
  public record IndexedCall(int originalIndex, ToolCallRequest request) {}

  /**
   * 按调用顺序切分批次。
   *
   * @param calls 本轮模型返回的调用（保原序）
   * @param catalog 工具目录；null 时全部按串行处理（纯单测场景）
   * @return 不可变计划
   */
  public static ToolBatchPlan plan(List<ToolCallRequest> calls, ToolCatalog catalog) {
    if (calls == null || calls.isEmpty()) {
      return new ToolBatchPlan(List.of());
    }
    List<Step> steps = new ArrayList<>();
    List<IndexedCall> pending = new ArrayList<>();
    for (int index = 0; index < calls.size(); index++) {
      ToolCallRequest request = calls.get(index);
      IndexedCall indexed = new IndexedCall(index, request);
      if (isParallelCandidate(catalog, request.name())) {
        pending.add(indexed);
        continue;
      }
      flush(steps, pending);
      steps.add(new SerialStep(indexed));
    }
    flush(steps, pending);
    return new ToolBatchPlan(steps);
  }

  private static void flush(List<Step> steps, List<IndexedCall> pending) {
    if (pending.isEmpty()) {
      return;
    }
    if (pending.size() >= MIN_PARALLEL_BATCH_SIZE) {
      steps.add(new ParallelBatch(List.copyOf(pending)));
    } else {
      steps.add(new SerialStep(pending.get(0)));
    }
    pending.clear();
  }

  private static boolean isParallelCandidate(ToolCatalog catalog, String name) {
    if (catalog == null) {
      return false;
    }
    SableTool tool = catalog.find(name);
    return tool != null
        && catalog.isAvailable(name)
        && tool.executionAttributes().isParallelReadOnly();
  }
}
