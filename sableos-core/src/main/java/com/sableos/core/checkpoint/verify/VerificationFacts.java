package com.sableos.core.checkpoint.verify;

import com.sableos.core.checkpoint.ResumeContext;
import com.sableos.core.delegation.WorkOrder;
import com.sableos.core.filechange.FileChangeRecord;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.profile.Profile;
import com.sableos.core.run.RunRecord;
import com.sableos.core.session.Session;
import com.sableos.core.task.SessionTodoItem;
import com.sableos.core.tool.ToolGrant;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;

/**
 * 一次现场核对所需的事实快照（058）。
 *
 * <p>把「去哪个端口取什么」集中在 {@link ResumeFactsCollector}，让每个 {@link VerificationChecker} 只做纯判定、可独立单测。
 *
 * <p><b>可空与可用性标记分开</b>：{@code session == null} 既可能是「会话真的不存在」，也可能是「本次装配没有会话端口」。前者要拦截、 后者只能跳过；{@code
 * sessionResolved} 就是这条区分线。把两者混成一个 null 会让轻量上下文误判为「会话丢了」。
 *
 * @param resume 恢复上下文
 * @param record 运行记录（可为 null：运行不存在）
 * @param session 会话（可空）
 * @param profile 当前 Agent 配置（可空）
 * @param workspace 快照绑定的任务工作区（可空）
 * @param grant 当前运行授权（可空：按 Profile 派生）
 * @param fileChanges 该运行的文件变更记录（按序号升序）
 * @param childOrders 该运行的子工单
 * @param todos 该会话当前待办
 * @param sessionResolved 是否装配了会话读取口
 * @param workspaceResolved 是否装配了工作区读取口
 * @param fileChangesResolved 是否装配了文件变更读取口
 * @param childOrdersResolved 是否装配了工单读取口
 * @param todosResolved 是否装配了待办读取口
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP",
    justification =
        "确认误报：四个列表字段在紧凑构造器里都过 List.copyOf 或 List.of()，对外只返回不可变视图。" + "撤销条件：任一处改成直接存参数集合。")
public record VerificationFacts(
    ResumeContext resume,
    RunRecord record,
    Session session,
    Profile profile,
    TaskWorkspace workspace,
    ToolGrant grant,
    List<FileChangeRecord> fileChanges,
    List<WorkOrder> childOrders,
    List<SessionTodoItem> todos,
    boolean sessionResolved,
    boolean workspaceResolved,
    boolean fileChangesResolved,
    boolean childOrdersResolved,
    boolean todosResolved) {

  public VerificationFacts {
    fileChanges = fileChanges == null ? List.of() : List.copyOf(fileChanges);
    childOrders = childOrders == null ? List.of() : List.copyOf(childOrders);
    todos = todos == null ? List.of() : List.copyOf(todos);
  }

  /** 该运行标识（取恢复上下文）。 */
  public String runId() {
    return resume == null ? null : resume.runId();
  }
}
