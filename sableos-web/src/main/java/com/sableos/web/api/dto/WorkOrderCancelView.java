package com.sableos.web.api.dto;

/** 023：取消工单结果。重复取消保持 alreadyTerminal。 */
public record WorkOrderCancelView(
    String workOrderId,
    String status,
    boolean cancelAccepted,
    boolean alreadyTerminal,
    String finishedAt) {}
