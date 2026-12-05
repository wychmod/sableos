package com.sableos.core.delegation;

import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunRecord;

/**
 * 工单级审计下钻视图：子运行真实记录 + 该子 {@code runId} 专属的模型 / 工具审计（零串账）。
 *
 * @param workOrder 工单
 * @param childRun 子运行记录；不存在时为 null
 * @param auditSnapshot 按子 runId 读取的审计快照
 */
public record WorkOrderAuditView(
    WorkOrder workOrder, RunRecord childRun, RunAuditReader.RunAuditSnapshot auditSnapshot) {}
