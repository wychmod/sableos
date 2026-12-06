package com.sableos.storage.preflight;

import com.sableos.core.preflight.PreflightAcceptancePort;
import com.sableos.core.preflight.PreflightRun;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunRecord;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 受理事务端口的生产实现（030）：把 018 接受行与 V18 扩展行放进同一个数据库事务。
 *
 * <p>两步都成功才返回；任一步失败整体回滚，调用方不会提交执行线程——「事务回滚时没有已接受的试跑」（data-model「状态与事务」）。
 *
 * <p>{@code RunCoordinator.accept} 只写运行存储，扩展行由本类在同一事务内插入；协调器的内存活跃表在提交成功后才由服务层推进（{@code
 * publishAccepted}），因此回滚不会留下可执行的空运行。
 */
public class JpaPreflightAcceptancePort implements PreflightAcceptancePort {

  private final RunCoordinator coordinator;
  private final JpaPreflightStore store;
  private final TransactionTemplate transaction;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：协调器、存储与事务管理器都是注入的共享协作者，本类不返回它们、也不暴露其内部集合。" + "撤销条件：新增暴露这些字段的 getter。")
  public JpaPreflightAcceptancePort(
      RunCoordinator coordinator,
      JpaPreflightStore store,
      PlatformTransactionManager transactionManager) {
    this.coordinator = Objects.requireNonNull(coordinator, "coordinator 不能为空");
    this.store = Objects.requireNonNull(store, "store 不能为空");
    this.transaction = new TransactionTemplate(transactionManager);
  }

  @Override
  public RunRecord accept(RunCoordinator.Request request, String runId, PreflightRun run) {
    return transaction.execute(
        status -> {
          coordinator.accept(request, runId);
          store.insert(run);
          return coordinator
              .find(runId)
              .orElseThrow(() -> new IllegalStateException("受理后的运行记录缺失：" + runId));
        });
  }
}
