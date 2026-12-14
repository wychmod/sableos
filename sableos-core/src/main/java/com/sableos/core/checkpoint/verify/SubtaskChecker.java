package com.sableos.core.checkpoint.verify;

import com.sableos.core.delegation.WorkOrder;
import java.util.List;

/**
 * 子任务状态（058 检查 5）。
 *
 * <p>父运行中断时如果还有未终结的子工单，说明子运行可能仍在推进（或已产生副作用而父方没拿到结果）。此时恢复父运行会让父子 两条链路同时写同一批文件——必须等子任务有确定结论。
 */
public final class SubtaskChecker implements VerificationChecker {

  @Override
  public String name() {
    return "子任务状态";
  }

  @Override
  public CheckOutcome check(VerificationFacts facts) {
    if (!facts.childOrdersResolved()) {
      return CheckOutcome.skipped("本次装配没有工单读取口，未核对了任务状态");
    }
    List<WorkOrder> orders = facts.childOrders();
    if (orders.isEmpty()) {
      return CheckOutcome.ok();
    }
    for (WorkOrder order : orders) {
      if (!order.status().isTerminal()) {
        String workOrderId = order.workOrderId();
        return CheckOutcome.blocked(
            ResumeReasonCodes.SUBTASK_UNFINISHED,
            "子任务仍在推进：" + safe(workOrderId),
            "子运行可能仍在写同一批文件，恢复父运行会并发产生副作用",
            "等待子任务结束；确认其结论后再发起恢复");
      }
    }
    return CheckOutcome.ok();
  }

  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }
}
