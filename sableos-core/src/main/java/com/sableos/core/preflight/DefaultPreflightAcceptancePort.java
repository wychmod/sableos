package com.sableos.core.preflight;

import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunRecord;
import java.util.Objects;

/**
 * 无外部事务管理时的受理实现：先由 018 受理，再写 V18 扩展行。
 *
 * <p>生产装配应替换为在单个数据库事务内完成两步的实现（例如 {@code sableos-storage} 的 JPA 事务端口）。本实现保证 V18
 * 写入失败时运行收敛为失败终态，不会留下永久停在 {@code ACCEPTED} 的空试跑。
 */
public final class DefaultPreflightAcceptancePort implements PreflightAcceptancePort {

  private final RunCoordinator coordinator;
  private final PreflightStore store;

  public DefaultPreflightAcceptancePort(RunCoordinator coordinator, PreflightStore store) {
    this.coordinator = Objects.requireNonNull(coordinator, "coordinator 不能为空");
    this.store = Objects.requireNonNull(store, "store 不能为空");
  }

  @Override
  public RunRecord accept(RunCoordinator.Request request, String runId, PreflightRun run) {
    coordinator.accept(request, runId);
    try {
      store.insert(run);
    } catch (RuntimeException writeFailure) {
      coordinator.fail(runId, writeFailure);
      throw writeFailure;
    }
    return coordinator
        .find(runId)
        .orElseThrow(() -> new IllegalStateException("受理后的运行记录缺失：" + runId));
  }
}
