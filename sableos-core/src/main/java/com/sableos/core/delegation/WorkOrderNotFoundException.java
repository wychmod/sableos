package com.sableos.core.delegation;

/** 工单不存在（Web 层映射为 404）。 */
public final class WorkOrderNotFoundException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public WorkOrderNotFoundException(String workOrderId) {
    super("工单不存在");
  }
}
