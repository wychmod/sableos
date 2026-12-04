package com.sableos.core.delegation;

import com.sableos.core.run.CancellationToken;
import com.sableos.core.security.Principal;
import java.util.List;

/** 受控子 Agent 委派主编排契约。 */
public interface DelegationService {

  /**
   * 在当前父运行上下文内派发受控工单：校验 → 幂等落单 → 并发槽位 → 建子会话 / 子运行 → 同步共享预算执行 → 单终态收敛。
   *
   * @param request 派工请求
   * @return 仅含引用 / 状态 / 脱敏摘要的结果（绝不回灌子会话原始历史）
   */
  WorkOrderOutcome dispatch(WorkOrderRequest request);

  /** 查询单张工单（含 018 鉴权）。 */
  WorkOrder getWorkOrder(Principal principal, String workOrderId);

  /** 按父运行列出全部子工单（含 018 鉴权）。 */
  List<WorkOrder> listByParentRun(Principal principal, String parentRunId);

  /** 下钻读取该工单对应子运行的真实记录与模型 / 工具审计（零串账）。 */
  WorkOrderAuditView readAudit(Principal principal, String workOrderId);

  /** 幂等取消单张工单及其控制的子运行。 */
  WorkOrder cancelWorkOrder(Principal principal, String workOrderId);

  /**
   * 父运行取消时调用：停止新派发并向所有仍由父运行控制的活跃子运行传播取消。
   *
   * @return 被级联取消的工单数
   */
  int cancelControlledChildren(String parentRunId, CancellationToken.Cause cause);
}
