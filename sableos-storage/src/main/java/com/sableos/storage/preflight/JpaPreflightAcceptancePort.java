package com.sableos.storage.preflight;

import com.sableos.core.preflight.PreflightAcceptancePort;
import com.sableos.core.preflight.PreflightStore;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.session.Session;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 受理事务端口的生产实现（030）：试跑会话、018 接受行与 V18 扩展行在同一个数据库事务内写入。
 *
 * <p>三步都成功且提交完成后才登记活跃运行；任一步失败整体回滚，调用方不会提交执行线程——「事务回滚时没有已接受的试跑」 （data-model「状态与事务」），也不会留下能被 watchdog
 * 扫到、却查不到持久化行的空活跃运行。
 */
public class JpaPreflightAcceptancePort implements PreflightAcceptancePort {

  private final RunCoordinator coordinator;
  private final PreflightStore store;
  private final TransactionTemplate transaction;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：协调器、存储与事务管理器都是注入的共享协作者，本类不返回它们、也不暴露其内部集合。" + "撤销条件：新增暴露这些字段的 getter。")
  public JpaPreflightAcceptancePort(
      RunCoordinator coordinator,
      PreflightStore store,
      PlatformTransactionManager transactionManager) {
    this.coordinator = Objects.requireNonNull(coordinator, "coordinator 不能为空");
    this.store = Objects.requireNonNull(store, "store 不能为空");
    this.transaction = new TransactionTemplate(transactionManager);
  }

  @Override
  public Accepted accept(Acceptance acceptance) {
    Objects.requireNonNull(acceptance, "acceptance 不能为空");
    Objects.requireNonNull(acceptance.sessionFactory(), "sessionFactory 不能为空");
    Objects.requireNonNull(acceptance.requestFactory(), "requestFactory 不能为空");
    TxResult result =
        transaction.execute(
            status -> {
              Session session = acceptance.sessionFactory().get();
              if (session == null || session.id() == null) {
                throw new IllegalStateException("试跑会话创建失败");
              }
              RunCoordinator.Request request = acceptance.requestFactory().apply(session);
              RunCoordinator.PreparedRun prepared =
                  coordinator.prepare(request, acceptance.runId());
              store.insert(acceptance.run());
              return new TxResult(new Accepted(session, prepared.record()), prepared);
            });
    if (result == null || result.prepared() == null) {
      throw new IllegalStateException("试跑受理事务未返回结果");
    }
    try {
      // 只有 commit 成功（TransactionTemplate 正常返回）后才登记活跃运行。
      coordinator.activate(result.prepared());
    } catch (RuntimeException activationFailure) {
      // 提交已成功但内存登记失败：把已提交的运行收敛为失败终态，避免永久 ACCEPTED。
      coordinator.fail(result.prepared().runId(), activationFailure);
      throw activationFailure;
    }
    return result.accepted();
  }

  private record TxResult(Accepted accepted, RunCoordinator.PreparedRun prepared) {}
}
