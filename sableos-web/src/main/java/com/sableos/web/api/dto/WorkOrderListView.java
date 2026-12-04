package com.sableos.web.api.dto;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;

/** 023：按父运行列出的子工单集合。 */
@SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "items 为不可变列表，记录只读展示。")
public record WorkOrderListView(String parentRunId, int count, List<WorkOrderView> items) {}
