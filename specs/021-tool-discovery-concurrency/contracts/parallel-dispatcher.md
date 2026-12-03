# Contract: 并行只读调度器（`ParallelToolDispatcher`）

> 定义 021 中同轮工具调用的批次切分、写入屏障、有界虚拟线程并发、上下文传播、018 事件与原序回填、取消与预算门禁契约。

## 1. 核心契约（`sableos-core` / `com.sableos.core.tool`）

### 1.1 `ParallelToolDispatcher` 接口与默认实现

```java
package com.sableos.core.tool;

import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ToolCallRequest;
import java.util.List;

public final class ParallelToolDispatcher {

  /** 调度结果：严格按原请求顺序排列的已执行条目 + 是否因取消/预算中止。 */
  public record DispatchOutcome(
      List<DispatchedCallResult> results,
      boolean haltedEarly,
      int skippedCount) {}

  public record DispatchedCallResult(
      int originalIndex,
      ToolCallRequest request,
      ToolResult result) {}

  /** 运行门禁（由 018 RunContext / CancellationToken / Clock 适配）。 */
  public interface ExecutionGate {
    boolean isHalted();
    String haltReason();

    /** 注册取消唤醒回调，返回可关闭句柄（finally 移除避免泄漏）。 */
    default AutoCloseable onCancel(Runnable callback) {
      return () -> {};
    }

    static ExecutionGate open() {
      return new ExecutionGate() {
        @Override public boolean isHalted() { return false; }
        @Override public String haltReason() { return null; }
      };
    }
  }

  /**
   * 调度并执行本轮模型请求的全部工具调用。
   *
   * @param sessionId 会话标识
   * @param profile 当前 Agent Profile
   * @param grant 本次运行授权
   * @param calls 本轮模型返回的调用列表（保持原始顺序）
   * @param gate 取消/超时/预算门禁
   * @return 按原请求顺序回填的结果集合（若中途中止，只包含已启动并完成的项）
   */
  public DispatchOutcome dispatch(
      String sessionId,
      Profile profile,
      ToolGrant grant,
      List<ToolCallRequest> calls,
      ExecutionGate gate);
}
```

## 2. 配置属性（`sableos-boot` / `application.yaml`）

```yaml
sableos:
  tool:
    parallel:
      # 单轮连续只读批次的最大虚拟线程并发度；必须 >= 1，默认 4；设为 1 等价全串行
      max-concurrency: 4
```

- 绑定类：`com.sableos.boot.tool.ToolParallelProperties`（`@ConfigurationProperties("sableos.tool.parallel")`）。
- 校验：`maxConcurrency < 1` 启动期快速失败（抛 `IllegalArgumentException`）。

## 3. 批次切分与屏障规则（`ToolBatchPlan`）

给定单轮调用序列 $C = [c_0, c_1, \dots, c_{n-1}]$：

1. **逐项判定**：查 `SableTool tool = toolCatalog.find(c_i.name())` 且 `toolCatalog.isAvailable(c_i.name())`。
   - 若 `tool != null && isAvailable && tool.executionAttributes().isParallelReadOnly()`，记为**并行候选（P）**。
   - 否则（`WRITE` / `EXTERNAL_NOTIFY` / `UNKNOWN` / 未注册 / 不可用），记为**串行屏障（S）**。
2. **连续聚合**：
   - 将连续 ≥ 2 个 **P** 归入一个 `ParallelBatch`。
   - 孤立的单个 **P** 与每个 **S** 各自归入一个 `SerialStep`。
3. **屏障不变量**：
   - 任意 `Step_k` 必须在其全部已启动任务**彻底完成并落完审计**后，才允许进入 `Step_{k+1}`。
   - 任何只读调用绝不跨越其前方的 `SerialStep` 提前启动，也绝不跨越其后方的 `SerialStep` 延后合并。
   - 示例输入 `[read_1(P), read_2(P), unknown_3(S), write_4(S), write_5(S), read_6(P), read_7(P)]`：
     - `Step 0`：`ParallelBatch(read_1, read_2)`（可并发重叠，受 `maxConcurrency` 约束）
     - `Step 1`：`SerialStep(unknown_3)`（等 Step 0 全完后顺序执行）
     - `Step 2`：`SerialStep(write_4)`（等 Step 1 完后顺序执行）
     - `Step 3`：`SerialStep(write_5)`（等 Step 2 完后顺序执行）
     - `Step 4`：`ParallelBatch(read_6, read_7)`（等 Step 3 完后并发执行）

## 4. 并发执行、锁纪律与上下文传播

1. **虚拟线程与有界 `Semaphore`**：
   - 每个 `ParallelBatch` 使用 `Semaphore(maxConcurrency)` 控流，工作任务跑在 JDK 21 虚拟线程（`Executors.newVirtualThreadPerTaskExecutor()`）。
   - 严禁在 `synchronized` 块内执行 `semaphore.acquire()`、`future.get()`、`toolExecutor.execute(...)` 或任何阻塞 I/O（AGENTS.md §5.2）。
   - 严禁注册第二个 `TaskDecorator` bean。
2. **显式 `RuntimeContextSnapshot` 传播**：
   - 派发前在主线程捕获 `RuntimeContextSnapshot`（涵盖 `TraceContext.snapshot()`、`ProfileContext.current()`、`ToolExecutionContext.agentName()`、`PrincipalContext.current()`、`RunContext.current()`）。
   - 每个虚拟线程启动后执行：
     ```java
     try (RuntimeContextSnapshot.Scope scope = snapshot.installWithChildSpan()) {
       // 1) 同 traceId + 独立子 spanId + 完整 sessionId/profileName/channel MDC
       // 2) 完整 ProfileContext / ToolExecutionContext / PrincipalContext / RunContext
       // 3) 发布 TOOL_STARTED → toolExecutor.execute(...) → 发布 TOOL_FINISHED
     } // finally 严格恢复/清空所有 ThreadLocal 与 MDC
     ```
   - 禁止使用 `InheritableThreadLocal` 或依赖 MDC 隐式继承。

## 5. 018 事件顺序 vs `Session` 回填顺序

| 通道 | 顺序语义 | 关联字段 |
| --- | --- | --- |
| 018 `RunEvent`（`TOOL_STARTED` / `TOOL_FINISHED`） | 按**真实开始 / 真实完成**时间由工作线程即时发往线程安全的 `RunEventSink`（单调递增 `seq`） | `runId`、`sessionId`、`traceId`、`payload.toolCallId`、`payload.toolName`、`payload.executionMode`、`payload.success` |
| `DispatchOutcome.results()` → `ReActLoop` → `Session.appendToolResult` | 严格按模型原始 `ToolCallRequest` 下标 `0, 1, ..., n-1` 顺序回填 | `toolCallId`（020 原生消息配对）、`toolName`、`ToolResult` |
| `tool_invocations` 持久化审计 | 每条已启动调用在各自执行线程内 fail-closed 写入 | `run_id`、`tool_call_id`、`session_id`、`trace_id`、`execution_mode`、`success`、`error_message`、`duration_ms` |

- **验证判据（TC-021-03）**：若同批次 `[read_A, read_B]` 中 `read_B` 故意先于 `read_A` 完成：
  - `RunEvent` 中 `TOOL_FINISHED(read_B).seq < TOOL_FINISHED(read_A).seq`（可辨认真实完成顺序）；
  - `DispatchOutcome.results()` 与 `Session` 中工具结果顺序严格为 `[result(read_A), result(read_B)]`（原调用顺序回填）；
  - `tool_invocations` 中两行记录均携带相同的 `run_id`、`session_id`、`trace_id` 及各自唯一的 `tool_call_id`。

## 6. 取消与预算耗尽语义（TC-021-04）

1. **派发前控流（零排队偷跑）**：
   - 在 `ParallelBatch` 中，主线程逐项迭代 `calls`：
     1. 检查 `gate.isHalted()`；为真立即跳出循环，标记 `haltedEarly = true`，剩余项计入 `skippedCount`。
     2. 尝试获取 `Semaphore` 许可（同时注册 `gate.onCancel(dispatcherThread::interrupt)`，或在有截止时间时按剩余时间 `tryAcquire(remainingMs, MILLISECONDS)`）。
     3. 拿到许可后、提交虚拟线程前**再次检查** `gate.isHalted()`；若此时已中止，立即 `semaphore.release()` 并跳出循环，**绝不启动该任务**。
     4. 未中止则启动虚拟线程执行该项；工作线程入口在进入 `ToolExecutor.execute(...)` 前做第三道 `gate.isHalted()` 守卫，释放许可恒在 `finally`。
2. **在途任务收尾**：
   - 跳出派发循环后，主线程等待所有**已经启动**的虚拟线程完成（若是取消触发，018 `CancellationToken` 的中断回调可通知支持中断的在途任务尽早返回），确保每个已启动任务都把**真实结果（成功或被中断失败）完整落入 `tool_invocations` 与 `TOOL_FINISHED`**。
   - 未启动的排队项（例如限额 2、共 3 个只读调用时的第 3 项）：
     - `ToolExecutor.execute(...)` 调用次数 = **0**；
     - 目标 `SableTool.execute(...)` 调用次数 = **0**；
     - `TOOL_STARTED` 事件数 = **0**；
     - `tool_invocations` 中不产生该项的 `REAL` 执行记录。
3. **`ReActLoop` 收口**：
   - 收到 `outcome.haltedEarly() == true` 时，将已完成的在途结果按原序处理后**立即退出循环**，不再发起下一轮模型调用，交由 018 `RunCoordinator` 落唯一终态（`CANCELLED` 或 `TIMED_OUT` / `FAILED`）。
