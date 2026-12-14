package com.sableos.core.run;

import java.util.List;
import java.util.Objects;

/**
 * v2 结果里的「停止原因 + 任务完成情况」（056）。
 *
 * <p>只在 {@code --output json2|jsonl2} 下出现：旧 13 字段契约不变，本对象是显式选择的第 14 个字段 （或唯一 {@code RUN_TERMINAL}
 * 的额外 payload 键）。它<b>不新增运行状态</b>，全部由既有终态视图推导。
 *
 * <p>{@link #completed()} 表示<b>任务完成情况</b>，不是「运行结束」：{@code outcome=COMPLETED} 但会话清单仍有未完成项时， {@code
 * completed=false}——这正是「主 Agent 声称完成但必要子任务没做完」的机器可读表达。
 *
 * @param outcome 结果分类（派生态）
 * @param stopReason 原始 {@code terminalReason}；缺失时取 {@link SingleRunOutcome#defaultStopReason()}
 * @param completed 任务是否完成；见上文
 * @param taskSource 未完成任务的来源
 * @param subtasks 委派子任务完成情况（本版本恒为 {@link SingleRunSubtaskState#NOT_APPLICABLE}）
 * @param incompleteReasons 未完成原因，按固定顺序排列
 * @param partialOutputIncomplete 既有字段：非完成态且曾产生输出
 */
public record SingleRunOutcomeDetail(
    SingleRunOutcome outcome,
    String stopReason,
    boolean completed,
    SingleRunTaskSource taskSource,
    SingleRunSubtaskState subtasks,
    List<SingleRunIncompleteReason> incompleteReasons,
    boolean partialOutputIncomplete) {

  public SingleRunOutcomeDetail {
    Objects.requireNonNull(outcome, "outcome 不能为空");
    Objects.requireNonNull(taskSource, "taskSource 不能为空");
    Objects.requireNonNull(subtasks, "subtasks 不能为空");
    incompleteReasons = incompleteReasons == null ? List.of() : List.copyOf(incompleteReasons);
  }

  /** 是否存在「会话待办没做完」这条原因。 */
  public boolean hasIncompleteSessionTodos() {
    for (SingleRunIncompleteReason reason : incompleteReasons) {
      if (reason.code() == SingleRunIncompleteCode.SESSION_TODO_INCOMPLETE) {
        return true;
      }
    }
    return false;
  }
}
