package com.sableos.core.prompt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 按 {@code runId} 暂存上下文诊断（047）。
 *
 * <p><b>进程内、有界、不落库</b>：诊断只在运行存活期间有意义，落库会引入新表与新迁移，而待办明确要求「优先选不新增迁移的方案」。
 * 因此这里只保存最近若干次运行的内存快照，按运行数上限淘汰最早受理的运行，防止长跑进程无界增长。
 *
 * <p>读入口在 Web 侧（{@code GET /api/v1/runs/{runId}/context-diagnostics}），复用 018 的 {@code
 * AccessAuthorizer} 做对象级鉴权。
 */
public final class ContextDiagnosticsStore {

  /** 默认最多保留的运行数（每个运行只保留最近若干轮）。 */
  public static final int DEFAULT_MAX_RUNS = 64;

  /** 默认每个运行最多保留的轮次诊断数。 */
  public static final int DEFAULT_MAX_TURNS_PER_RUN = 32;

  private final int maxRuns;
  private final int maxTurnsPerRun;

  /**
   * 配置开关的镜像（{@code sableos.context.diagnostics.enabled}），只用于让读端点区分「开关关着」与「没有诊断」。 真正的收集由 {@link
   * PromptBuilder} 与 {@link ContextDiagnosticsContext} 决定。
   */
  private final boolean enabled;

  /** 插入顺序即受理顺序：淘汰时移除最早的那个。 */
  private final ConcurrentMap<String, RunDiagnostics> runs = new ConcurrentHashMap<>();

  public ContextDiagnosticsStore() {
    this(DEFAULT_MAX_RUNS, DEFAULT_MAX_TURNS_PER_RUN);
  }

  /**
   * @param maxRuns 最多保留的运行数（{@code >= 1}）
   * @param maxTurnsPerRun 每个运行最多保留的轮次数（{@code >= 1}）
   */
  public ContextDiagnosticsStore(int maxRuns, int maxTurnsPerRun) {
    this(maxRuns, maxTurnsPerRun, false);
  }

  /**
   * 047 完整装配。
   *
   * @param maxRuns 最多保留的运行数（{@code >= 1}）
   * @param maxTurnsPerRun 每个运行最多保留的轮次数（{@code >= 1}）
   * @param enabled 配置开关（仅供读端点回报，不改变收集逻辑）
   */
  public ContextDiagnosticsStore(int maxRuns, int maxTurnsPerRun, boolean enabled) {
    if (maxRuns < 1) {
      throw new IllegalArgumentException("maxRuns 不能小于 1");
    }
    if (maxTurnsPerRun < 1) {
      throw new IllegalArgumentException("maxTurnsPerRun 不能小于 1");
    }
    this.maxRuns = maxRuns;
    this.maxTurnsPerRun = maxTurnsPerRun;
    this.enabled = enabled;
  }

  /** 配置开关的当前值（仅供读端点回报）。 */
  public boolean enabled() {
    return enabled;
  }

  /**
   * 记录一次请求的取舍诊断（同一运行内按请求顺序追加）。
   *
   * @param diagnostics 待记录诊断
   * @return 带请求序号的副本（未记录时原样返回）
   */
  public ContextDiagnostics record(ContextDiagnostics diagnostics) {
    if (diagnostics == null || diagnostics.runId() == null) {
      return diagnostics;
    }
    evictIfNeeded(diagnostics.runId());
    return runs.computeIfAbsent(
            diagnostics.runId(), runId -> new RunDiagnostics(diagnostics.sessionId()))
        .add(diagnostics, maxTurnsPerRun);
  }

  /** 读某次运行的全部诊断（按轮次升序）；运行不存在或已被淘汰时为空。 */
  public Optional<RunContext> find(String runId) {
    if (runId == null || runId.isBlank()) {
      return Optional.empty();
    }
    RunDiagnostics entry = runs.get(runId);
    if (entry == null) {
      return Optional.empty();
    }
    return Optional.of(new RunContext(runId, entry.sessionId, entry.snapshot()));
  }

  /** 清空（测试 / 停机用；生产不应调用）。 */
  public void clear() {
    runs.clear();
  }

  /** 新运行到来且已满：按受理序号淘汰最早的一条（不阻塞，也不持有任何锁做 IO）。 */
  private void evictIfNeeded(String incomingRunId) {
    if (runs.containsKey(incomingRunId) || runs.size() < maxRuns) {
      return;
    }
    String oldest = null;
    long oldestSeq = Long.MAX_VALUE;
    for (var entry : runs.entrySet()) {
      long seq = entry.getValue().firstSeq;
      if (seq < oldestSeq) {
        oldestSeq = seq;
        oldest = entry.getKey();
      }
    }
    if (oldest != null) {
      runs.remove(oldest);
    }
  }

  /**
   * 一次运行的诊断快照。
   *
   * @param runId 运行 ID
   * @param sessionId 会话标识（首次记录时捕获）
   * @param turns 按轮次升序的请求诊断
   */
  public record RunContext(String runId, String sessionId, List<ContextDiagnostics> turns) {
    public RunContext {
      turns = turns == null ? List.of() : List.copyOf(turns);
    }
  }

  /** 单次运行的诊断容器（只保留最近 N 轮）。用 {@link ReentrantLock}，不把列表操作放进 {@code synchronized}。 */
  private static final class RunDiagnostics {

    private static final AtomicLong SEQ = new AtomicLong();

    private final String sessionId;
    private final long firstSeq = SEQ.incrementAndGet();
    private final List<ContextDiagnostics> turns = new ArrayList<>();
    private final ReentrantLock lock = new ReentrantLock();
    private int nextRequestSeq;

    private RunDiagnostics(String sessionId) {
      this.sessionId = sessionId;
    }

    private ContextDiagnostics add(ContextDiagnostics diagnostics, int maxTurns) {
      lock.lock();
      try {
        // 请求序号按「实际记录顺序」分配：这就是同一次运行内定位单次模型请求的权威标识。
        nextRequestSeq++;
        ContextDiagnostics recorded = diagnostics.withRequestSeq(nextRequestSeq);
        turns.add(recorded);
        while (turns.size() > maxTurns) {
          turns.remove(0);
        }
        return recorded;
      } finally {
        lock.unlock();
      }
    }

    private List<ContextDiagnostics> snapshot() {
      lock.lock();
      try {
        List<ContextDiagnostics> copy = new ArrayList<>(turns);
        copy.sort(Comparator.comparingInt(ContextDiagnostics::requestSeq));
        return copy;
      } finally {
        lock.unlock();
      }
    }
  }
}
