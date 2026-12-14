package com.sableos.core.checkpoint.verify;

import com.sableos.core.checkpoint.CheckpointPayload;
import com.sableos.core.task.SessionTodoItem;
import java.util.HashSet;
import java.util.Set;

/**
 * 未完成待办的现场状态（058 检查 6）。
 *
 * <p>快照里有未完成待办、现场却一条都没有，说明清单在中断后被清空或整表替换过——恢复会按一份不存在的计划继续执行。
 * 只做「未完成项现在仍然存在」这一条判定：允许用户在此期间把某项标成完成（那是合理推进），不允许清单整体消失。
 */
public final class TodoStateChecker implements VerificationChecker {

  @Override
  public String name() {
    return "待办状态";
  }

  @Override
  public CheckOutcome check(VerificationFacts facts) {
    CheckpointPayload payload = facts.resume() == null ? null : facts.resume().payload();
    if (payload == null) {
      return CheckOutcome.ok();
    }
    boolean hasUnfinished =
        payload.todos().stream().anyMatch(todo -> !SessionTodoItem.COMPLETED.equals(todo.status()));
    if (!hasUnfinished) {
      return CheckOutcome.ok();
    }
    if (!facts.todosResolved()) {
      return CheckOutcome.skipped("本次装配没有待办读取口，未核对未完成待办");
    }
    if (facts.todos().isEmpty()) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.TODO_STATE_MISSING,
          "快照记录未完成待办，但现场清单已不存在",
          "恢复会按一份不存在的计划继续执行",
          "确认会话清单是否被清空；请先恢复清单或重新规划任务，再发起恢复");
    }
    Set<String> current = new HashSet<>();
    for (SessionTodoItem item : facts.todos()) {
      if (item != null && item.content() != null) {
        current.add(item.content());
      }
    }
    for (CheckpointPayload.TodoSnapshot todo : payload.todos()) {
      if (SessionTodoItem.COMPLETED.equals(todo.status()) || todo.content() == null) {
        continue;
      }
      if (!current.contains(todo.content())) {
        return CheckOutcome.blocked(
            ResumeReasonCodes.TODO_STATE_MISSING,
            "快照里的未完成待办在现场已不存在",
            "恢复会按与实际清单不符的计划继续执行",
            "确认会话清单是否被改写；请先恢复清单或重新规划任务，再发起恢复");
      }
    }
    return CheckOutcome.ok();
  }
}
