package com.sableos.core.preflight;

import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunRecord;
import com.sableos.core.session.Session;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 受理事务端口（030）：允许存储实现把试跑会话、018 接受行与 V18 扩展行放进同一事务。
 *
 * <p>只有本方法成功返回后，调用方才提交执行线程；任何异常都代表「没有已接受的试跑」。存储实现必须在事务提交成功后才登记 {@link
 * RunCoordinator#activate(RunCoordinator.PreparedRun)}。
 */
@FunctionalInterface
public interface PreflightAcceptancePort {

  /**
   * 在受理事务内建立会话、018 接受行与 V18 扩展行，并在提交成功后登记活跃运行。
   *
   * @param acceptance 会话工厂与运行参数工厂（会话标识要等会话创建后才能确定）
   * @return 已提交的会话与运行记录
   */
  Accepted accept(Acceptance acceptance);

  /**
   * 一次受理所需材料。
   *
   * @param runId 预先生成的运行标识
   * @param run 受理时创建的扩展行
   * @param sessionFactory 在事务内创建受保护临时会话
   * @param requestFactory 用已创建的会话构造 018 受理参数
   */
  record Acceptance(
      String runId,
      PreflightRun run,
      Supplier<Session> sessionFactory,
      Function<Session, RunCoordinator.Request> requestFactory) {}

  /**
   * 受理结果。
   *
   * @param session 事务内创建并已提交的受保护会话
   * @param record 已提交的 018 运行记录
   */
  @SuppressFBWarnings(
      value = {"EI_EXPOSE_REP", "EI_EXPOSE_REP2"},
      justification = "确认误报：session 是本次事务内刚创建、按契约交给调用方继续执行的会话聚合，调用方本就持有同一引用；" + "record 是不可变快照。")
  record Accepted(Session session, RunRecord record) {}
}
