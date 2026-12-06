package com.sableos.core.preflight;

import com.sableos.core.run.RunCoordinator;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import java.util.Objects;

/**
 * 无外部事务管理时的受理实现：先建会话，再受理 018 运行，最后写 V18 扩展行。
 *
 * <p>生产装配应替换为在单个数据库事务内完成三步的实现（例如 {@code sableos-storage} 的 JPA 事务端口）。本实现保证 V18
 * 写入失败时运行收敛为失败终态、临时会话被软归档，不会留下永久停在 {@code ACCEPTED} 的空试跑，也不会让未提交的运行进入活跃表 （活跃登记只在三步都成功之后）。
 */
public final class DefaultPreflightAcceptancePort implements PreflightAcceptancePort {

  private final RunCoordinator coordinator;
  private final PreflightStore store;
  private final SessionManager sessions;

  public DefaultPreflightAcceptancePort(
      RunCoordinator coordinator, PreflightStore store, SessionManager sessions) {
    this.coordinator = Objects.requireNonNull(coordinator, "coordinator 不能为空");
    this.store = Objects.requireNonNull(store, "store 不能为空");
    this.sessions = Objects.requireNonNull(sessions, "sessions 不能为空");
  }

  @Override
  public Accepted accept(Acceptance acceptance) {
    Objects.requireNonNull(acceptance, "acceptance 不能为空");
    Session session = acceptance.sessionFactory().get();
    if (session == null || session.id() == null) {
      throw new IllegalStateException("试跑会话创建失败");
    }
    RunCoordinator.Request request = acceptance.requestFactory().apply(session);
    RunCoordinator.PreparedRun prepared = coordinator.prepare(request, acceptance.runId());
    try {
      store.insert(acceptance.run());
    } catch (RuntimeException writeFailure) {
      coordinator.fail(acceptance.runId(), writeFailure);
      sessions.archive(session.id());
      throw writeFailure;
    }
    coordinator.activate(prepared);
    return new Accepted(session, prepared.record());
  }
}
