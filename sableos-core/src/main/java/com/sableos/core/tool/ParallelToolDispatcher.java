package com.sableos.core.tool;

import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RuntimeContextSnapshot;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 单轮工具调用的并行调度器（021）：连续只读批次在有界虚拟线程上并发，写入 / 外发 / 未知类别保持串行屏障， 结果严格按模型原请求顺序回填。
 *
 * <p><b>并发控制</b>：主线程逐项「检查门禁 → 取信号量许可 → 再检查门禁 → 提交虚拟线程」，工作线程进入 {@link ToolExecutor#execute}
 * 前做第三道检查。取消或截止时间到达后，排队中的调用一次也不会启动。
 *
 * <p><b>上下文传播</b>：派发前捕获 {@link RuntimeContextSnapshot}，每个工作线程安装后再执行——同 traceId、 同 RunContext，工具里的
 * {@code recall_memory}、审计 {@code trace_id}、018 事件都不断链。绝不使用 {@code InheritableThreadLocal}，也不注册第二个
 * {@code TaskDecorator}。
 *
 * <p><b>锁纪律</b>：{@code Semaphore.acquire} 与 {@code Future.get} 都在主线程上、无任何 {@code synchronized}
 * 包裹（AGENTS.md §5.2）。
 */
public final class ParallelToolDispatcher {

  /** 许可轮询切片：取消/截止检查的响应上限，避免长时间阻塞在不可中断的 acquire 上。 */
  private static final long PERMIT_POLL_MILLIS = 25L;

  private static final Logger LOG = LoggerFactory.getLogger(ParallelToolDispatcher.class);

  private final ToolExecutor toolExecutor;
  private final ToolCatalog toolCatalog;
  private final int maxConcurrency;
  private final Clock clock;

  /**
   * @param toolExecutor 工具执行唯一出口
   * @param toolCatalog 工具目录（批次切分依据）
   * @param maxConcurrency 单批最大并发（≥ 1，1 等价全串行）
   * @param clock 截止时间判定时钟（可注入，测试可推进）
   */
  public ParallelToolDispatcher(
      ToolExecutor toolExecutor, ToolCatalog toolCatalog, int maxConcurrency, Clock clock) {
    if (maxConcurrency < 1) {
      throw new IllegalArgumentException("maxConcurrency 必须 ≥ 1");
    }
    this.toolExecutor = toolExecutor;
    this.toolCatalog = toolCatalog;
    this.maxConcurrency = maxConcurrency;
    this.clock = (clock == null) ? Clock.systemUTC() : clock;
  }

  /** 调度结果：严格按原请求顺序排列的已执行条目 + 是否提前中止。 */
  public record DispatchOutcome(
      List<DispatchedCallResult> results, boolean haltedEarly, int skippedCount) {

    public DispatchOutcome {
      results = (results == null) ? List.of() : List.copyOf(results);
    }
  }

  /** 一次已启动并完成的调用（带原始下标，供对账）。 */
  public record DispatchedCallResult(
      int originalIndex, ToolCallRequest request, ToolResult result) {}

  /** 运行门禁：取消 / 截止时间 / 运行预算耗尽任一成立即停止派发后续调用。 */
  public interface ExecutionGate {

    /** 是否已中止。 */
    boolean isHalted();

    /** 中止原因（可读，用于日志）。 */
    String haltReason();

    /** 开放门禁（无取消、无截止限制）。 */
    static ExecutionGate open() {
      return new ExecutionGate() {
        @Override
        public boolean isHalted() {
          return false;
        }

        @Override
        public String haltReason() {
          return null;
        }
      };
    }
  }

  /**
   * 从 {@link RunContext} 派生门禁：取消令牌已触发或当前时间已达截止时间即中止。
   *
   * @param context 当前运行上下文（可为 null，表示无门禁）
   * @param clock 判定时钟
   */
  public static ExecutionGate gateFor(RunContext context, Clock clock) {
    if (context == null) {
      return ExecutionGate.open();
    }
    Clock effectiveClock = (clock == null) ? Clock.systemUTC() : clock;
    return new ExecutionGate() {
      @Override
      public boolean isHalted() {
        CancellationToken token = context.cancellationToken();
        if (token != null && token.isCancelled()) {
          return true;
        }
        Instant deadline = context.deadlineAt();
        if (deadline != null && !effectiveClock.instant().isBefore(deadline)) {
          // 截止时间由门禁自行判定，必须同步取消运行令牌：AgentService 只有看到 token 已取消
          // 才会把本次运行收敛为 TIMED_OUT，否则会被当作正常完成落库。
          if (token != null) {
            token.cancel(CancellationToken.Cause.TIMED_OUT);
          }
          return true;
        }
        return false;
      }

      @Override
      public String haltReason() {
        CancellationToken token = context.cancellationToken();
        if (token != null && token.isCancelled()) {
          return token.cause() == CancellationToken.Cause.TIMED_OUT ? "已超过运行截止时间" : "运行已取消";
        }
        return "已超过运行截止时间";
      }
    };
  }

  /**
   * 调度并执行本轮全部工具调用。
   *
   * @param sessionId 会话标识
   * @param profile 当前 Agent 配置（保持签名对齐，执行期由 ToolExecutor 读取上下文）
   * @param grant 本次运行授权的上限；执行期只缩不扩（与 RunContext / Profile 派生授权求交）
   * @param calls 本轮模型返回的调用列表（原序）
   * @param gate 取消 / 截止门禁；null 时按当前 {@link RunContext} 派生
   * @return 原序结果与提前中止标记
   */
  @SuppressWarnings("PMD.ThreadPoolCreationRule")
  public DispatchOutcome dispatch(
      String sessionId,
      Profile profile,
      ToolGrant grant,
      List<ToolCallRequest> calls,
      ExecutionGate gate) {
    if (calls == null || calls.isEmpty()) {
      return new DispatchOutcome(List.of(), false, 0);
    }
    ExecutionGate effectiveGate = (gate != null) ? gate : gateFor(RunContext.current(), clock);
    ToolBatchPlan plan = ToolBatchPlan.plan(calls, toolCatalog);
    RuntimeContextSnapshot snapshot = RuntimeContextSnapshot.capture();
    List<DispatchedCallResult> results = new ArrayList<>(calls.size());
    int skipped = 0;
    boolean halted = false;
    try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
      for (ToolBatchPlan.Step step : plan.steps()) {
        if (halted) {
          skipped += step.size();
          continue;
        }
        if (effectiveGate.isHalted()) {
          halted = true;
          skipped += step.size();
          LOG.info("工具派发提前中止：reason={} 跳过={}", safe(effectiveGate.haltReason()), step.size());
          continue;
        }
        if (step instanceof ToolBatchPlan.ParallelBatch batch) {
          BatchOutcome batchOutcome =
              runBatch(sessionId, batch, snapshot, effectiveGate, workers, grant);
          results.addAll(batchOutcome.results());
          skipped += batchOutcome.skipped();
          halted = batchOutcome.halted();
        } else {
          ToolBatchPlan.IndexedCall call = ((ToolBatchPlan.SerialStep) step).call();
          ToolResult result = toolExecutor.execute(sessionId, call.request(), grant);
          results.add(new DispatchedCallResult(call.originalIndex(), call.request(), result));
        }
        if (!halted && effectiveGate.isHalted()) {
          // 门禁可能在最后一个 step 执行期间才触发：此刻必须补标 haltedEarly，
          // 否则 ReActLoop 会继续发起下一轮模型调用，违反「超时/取消后不再发起后续调用」。
          halted = true;
          LOG.info("工具派发在 step 结束后中止：reason={}", safe(effectiveGate.haltReason()));
        }
      }
    }
    return new DispatchOutcome(results, halted, skipped);
  }

  private record BatchOutcome(List<DispatchedCallResult> results, boolean halted, int skipped) {}

  /** 执行一个并行批次：主线程控流（检查门禁 → 取许可 → 再检查 → 提交），工作线程执行后按原下标归位。 */
  private BatchOutcome runBatch(
      String sessionId,
      ToolBatchPlan.ParallelBatch batch,
      RuntimeContextSnapshot snapshot,
      ExecutionGate gate,
      ExecutorService workers,
      ToolGrant grant) {
    Semaphore permits = new Semaphore(maxConcurrency);
    List<Future<ToolResult>> futures = new ArrayList<>(batch.size());
    List<ToolBatchPlan.IndexedCall> started = new ArrayList<>(batch.size());
    int skipped = 0;
    boolean halted = false;
    for (ToolBatchPlan.IndexedCall call : batch.calls()) {
      if (gate.isHalted() || !acquirePermit(permits, gate)) {
        halted = true;
        skipped++;
        continue;
      }
      if (gate.isHalted()) {
        // 拿到许可后、启动前再次检查：此刻已中止就绝不启动（许可由本线程释放）。
        permits.release();
        halted = true;
        skipped++;
        continue;
      }
      ToolBatchPlan.IndexedCall submitted = call;
      futures.add(
          workers.submit(() -> runWorker(sessionId, submitted, snapshot, gate, permits, grant)));
      started.add(call);
    }
    List<DispatchedCallResult> results = new ArrayList<>(futures.size());
    for (int i = 0; i < futures.size(); i++) {
      ToolBatchPlan.IndexedCall call = started.get(i);
      ToolResult result;
      try {
        result = futures.get(i).get();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        halted = true;
        skipped += futures.size() - i;
        break;
      } catch (ExecutionException failure) {
        Throwable cause = (failure.getCause() == null) ? failure : failure.getCause();
        result = ToolResult.failure("工具执行异常：" + cause.getMessage(), true);
      }
      if (result != null) {
        results.add(new DispatchedCallResult(call.originalIndex(), call.request(), result));
      } else {
        skipped++;
      }
    }
    if (gate.isHalted()) {
      // 覆盖「提交后第三道检查返回 null」的路径：门禁已中止时必须把 halted 传播出去。
      halted = true;
    }
    return new BatchOutcome(results, halted, skipped);
  }

  /**
   * 工作线程体：安装上下文快照 → 第三道门禁检查 → 执行 → 释放许可。
   *
   * @return 工具结果；第三道检查确认已中止时返回 null（不启动、不落 REAL 审计）
   */
  private ToolResult runWorker(
      String sessionId,
      ToolBatchPlan.IndexedCall call,
      RuntimeContextSnapshot snapshot,
      ExecutionGate gate,
      Semaphore permits,
      ToolGrant grant) {
    try (RuntimeContextSnapshot.Scope ignored = snapshot.openInCurrentThread()) {
      if (gate.isHalted()) {
        return null;
      }
      return toolExecutor.execute(sessionId, call.request(), grant);
    } finally {
      permits.release();
    }
  }

  /** 轮询取许可：每次等待一个切片后复查门禁，取消 / 截止可在 {@value #PERMIT_POLL_MILLIS}ms 内响应。 */
  private static boolean acquirePermit(Semaphore permits, ExecutionGate gate) {
    try {
      while (!gate.isHalted()) {
        if (permits.tryAcquire(PERMIT_POLL_MILLIS, TimeUnit.MILLISECONDS)) {
          return true;
        }
      }
      return false;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /** 小工具：同时向 futures 与 started 追加，保持下标一致。 */
  private static String safe(String value) {
    return (value == null) ? null : value.replaceAll("[\r\n]", "_");
  }
}
