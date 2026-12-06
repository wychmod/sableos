package com.sableos.core.preflight;

import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunRecord;

/**
 * 受理事务端口（030）：允许存储实现把 018 接受行与 V18 扩展行放进同一事务。
 *
 * <p>只有本方法成功返回后，调用方才提交执行线程；任何异常都代表「没有已接受的试跑」。
 */
@FunctionalInterface
public interface PreflightAcceptancePort {

  /**
   * 建立受保护会话对应的 018 接受行与 V18 扩展行。
   *
   * @param request 已固化的试跑受理参数（服务端设置 mode / entryPoint / deadline）
   * @param runId 预先生成的运行标识
   * @param run 受理时创建的扩展行
   * @return 已受理的运行记录
   */
  RunRecord accept(RunCoordinator.Request request, String runId, PreflightRun run);
}
