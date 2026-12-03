package com.sableos.core.interaction;

import com.sableos.core.run.RunStatus;
import com.sableos.core.security.Principal;
import java.util.List;

/** 交互请求的查询、决定、取消、到期与启动期恢复契约。 */
public interface InteractionService {

  List<RunInteraction> listByRunId(String runId, Principal principal);

  InteractionRespondResult respond(
      String requestId, InteractionDecision decision, Principal principal);

  /** 取消联动：关闭运行上尚未离开 PENDING 的交互。 */
  void onRunCancelled(String runId, String cancelledByPrincipalId);

  int sweepExpired(int batchSize);

  void reconcileOnStartup();

  /** 内部使用：查询运行当前待处理请求。 */
  RunInteraction pendingForRun(String runId);

  RunStatus runStatus(String runId);

  RunInteraction find(String requestId);
}
