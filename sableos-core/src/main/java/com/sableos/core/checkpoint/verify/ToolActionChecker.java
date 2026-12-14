package com.sableos.core.checkpoint.verify;

import com.sableos.core.checkpoint.CheckpointPayload;
import com.sableos.core.checkpoint.ToolActionOutcome;
import com.sableos.core.checkpoint.ToolActionSideEffect;
import com.sableos.core.checkpoint.ToolActionState;
import com.sableos.core.filechange.FileChangeRecord;
import com.sableos.core.filechange.FileVersion;
import com.sableos.core.filechange.ReadVersionProbe;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 工具动作与结果不明的核对（058 检查 7，本 feature 的核心）。
 *
 * <p>逐个判定「结果未知」的调用，按副作用类别给出不同结论：
 *
 * <ul>
 *   <li><b>只读</b>：不产生副作用，恢复后重新读取即可；
 *   <li><b>文件写入</b>：用 025 的 {@code file_change_records} 与当前文件内容比对——已生效则按已确认处理、<b>不重放</b>；
 *       记录与现盘不一致说明文件被改过，拦下；
 *   <li><b>对外通知</b>：回执丢失就永远不能证明「没发过」，<b>绝不自动重发</b>，一律拦下；
 *   <li><b>脚本</b>：命令可能已执行，拦下；
 *   <li><b>未知副作用</b>：保守按「可能改过东西」处理，拦下。
 * </ul>
 *
 * <p>另外核对<b>已确认</b>的写入：快照记的是「写完之后文件长什么样」，如果现盘已经不是那个样子（同一提交下手改过）， 恢复后继续基于该文件工作会得到错误结论，同样拦下。
 */
public final class ToolActionChecker implements VerificationChecker {

  /** 已确认调用在恢复时的替代状态（结果已被现场证据核实）。 */
  private static final ToolActionOutcome VERIFIED = ToolActionOutcome.CONFIRMED;

  private final ReadVersionProbe probe;

  /**
   * @param probe 当前文件版本读取口；null 时无法比对文件内容，写类核对一律按「结果不明」拦下
   */
  public ToolActionChecker(ReadVersionProbe probe) {
    this.probe = probe;
  }

  @Override
  public String name() {
    return "工具动作与结果";
  }

  @Override
  public CheckOutcome check(VerificationFacts facts) {
    CheckpointPayload payload = facts.resume() == null ? null : facts.resume().payload();
    if (payload == null) {
      return CheckOutcome.ok();
    }
    Map<String, FileChangeRecord> changes = indexByToolCall(facts.fileChanges());
    List<ToolActionState> verified = new ArrayList<>();
    for (ToolActionState action : payload.toolActions()) {
      if (action.outcome() == ToolActionOutcome.CONFIRMED) {
        CheckOutcome confirmed = checkConfirmedWrite(action, changes);
        if (!confirmed.passed()) {
          return confirmed;
        }
        continue;
      }
      if (action.sideEffect() == ToolActionSideEffect.NONE) {
        // 只读调用没有副作用，恢复后模型可以直接重新读取；缺结果由中断说明补齐。
        continue;
      }
      CheckOutcome unknown = checkUnknownAction(action, changes);
      if (!unknown.passed()) {
        return unknown;
      }
      verified.addAll(unknown.verifiedCalls());
    }
    return CheckOutcome.ok(verified);
  }

  /** 已确认写入：现盘必须仍等于快照记录写后的版本。 */
  private CheckOutcome checkConfirmedWrite(
      ToolActionState action, Map<String, FileChangeRecord> changes) {
    if (action.sideEffect() != ToolActionSideEffect.FILE_WRITE) {
      return CheckOutcome.ok();
    }
    FileChangeRecord record = changes.get(action.toolCallId());
    if (record == null || record.postVersion() == null) {
      // 没有变更记录（例如非受保护写入）：无从核对现盘，但它是已确认调用，不重放即可。
      return CheckOutcome.ok();
    }
    CurrentState current = currentState(record.postVersion());
    if (current == CurrentState.UNREADABLE) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.WORKTREE_CHANGED,
          "无法核对已确认写入的文件当前内容",
          "无法确认文件是否仍与快照一致，继续执行可能基于错误的内容",
          "检查该文件的权限与是否存在；确认内容后重新发起恢复");
    }
    if (current == CurrentState.MISMATCH) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.WORKTREE_CHANGED,
          "已确认写入的文件当前内容与快照记录不一致",
          "文件在中断后被手工修改过，恢复继续执行会基于与计划不符的内容",
          "核对文件当前内容；确认无误后重新发起恢复，或回退该文件后重试");
    }
    return CheckOutcome.ok();
  }

  /** 结果未知的调用。 */
  private CheckOutcome checkUnknownAction(
      ToolActionState action, Map<String, FileChangeRecord> changes) {
    return switch (action.sideEffect()) {
      case FILE_WRITE -> checkUnknownWrite(action, changes);
      case NOTIFY ->
          CheckOutcome.blocked(
              ResumeReasonCodes.AMBIGUOUS_NOTIFY,
              "通知类调用已发出但未拿到回执",
              "消息可能已经送达，重发会造成重复通知",
              "请到目标渠道核对是否已收到该消息；确认后重新发起恢复，系统不会自动重发");
      case SHELL ->
          CheckOutcome.blocked(
              ResumeReasonCodes.AMBIGUOUS_COMMAND,
              "脚本类调用可能已经执行，但没有拿到结果",
              "命令可能已改动文件或外部系统，重跑等于重复执行",
              "请核对命令涉及的文件与外部状态；确认命令未生效或可安全重试后再发起恢复");
      case UNKNOWN ->
          CheckOutcome.blocked(
              ResumeReasonCodes.UNKNOWN_EFFECT,
              "未声明副作用的工具结果不明",
              "无法判断该工具是否已改动文件或外部状态",
              "请核对该工具的实际影响范围；确认后再发起恢复");
      case NONE -> CheckOutcome.ok();
    };
  }

  /**
   * 结果未知的文件写入。
   *
   * <p>「已写入但结果没来得及保存」是这条链路要救回来的场景：变更记录在工具返回之前就已经落库，只要现盘内容等于记录里的 {@code
   * postVersion}，就证明写入确实生效，按已确认处理、恢复时不重放。没有记录或内容对不上则一律拦下。
   */
  private CheckOutcome checkUnknownWrite(
      ToolActionState action, Map<String, FileChangeRecord> changes) {
    FileChangeRecord record = changes.get(action.toolCallId());
    if (record == null || record.postVersion() == null) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.AMBIGUOUS_WRITE,
          "文件写入结果不明，且没有可核对的变更记录",
          "写入可能已生效，也可能没有；重放可能造成重复修改",
          "请直接核对目标文件内容是否已包含预期修改；确认后重新发起恢复");
    }
    CurrentState current = currentState(record.postVersion());
    if (current == CurrentState.MATCH) {
      return CheckOutcome.ok(
          List.of(
              new ToolActionState(
                  action.toolCallId(), action.toolName(), action.sideEffect(), VERIFIED)));
    }
    if (current == CurrentState.MISMATCH) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.WORKTREE_CHANGED,
          "写入记录与当前文件内容不一致",
          "文件可能已被手工修改，或写入没有真正落盘；继续执行会基于错误的内容",
          "请直接核对目标文件内容；确认无误后重新发起恢复");
    }
    return CheckOutcome.blocked(
        ResumeReasonCodes.AMBIGUOUS_WRITE,
        "无法读取写入目标以核对结果",
        "无法确认写入是否已生效",
        "检查该文件的权限与是否存在；确认内容后重新发起恢复");
  }

  /** 文件名 → 最新一条变更记录（同一次调用可能有多条，取序号最大者）。 */
  private static Map<String, FileChangeRecord> indexByToolCall(List<FileChangeRecord> changes) {
    Map<String, FileChangeRecord> byCall = new LinkedHashMap<>();
    for (FileChangeRecord record : changes) {
      if (record == null || record.toolCallId() == null) {
        continue;
      }
      byCall.merge(
          record.toolCallId(),
          record,
          (left, right) -> left.changeSeq() >= right.changeSeq() ? left : right);
    }
    return byCall;
  }

  private CurrentState currentState(FileVersion recorded) {
    if (probe == null) {
      return CurrentState.UNREADABLE;
    }
    Optional<FileVersion> current;
    try {
      current = probe.currentVersion(recorded.resolvedRealPath());
    } catch (RuntimeException failure) {
      return CurrentState.UNREADABLE;
    }
    if (current.isEmpty()) {
      return CurrentState.UNREADABLE;
    }
    return recorded.matches(current.get()) ? CurrentState.MATCH : CurrentState.MISMATCH;
  }

  /** 现盘与快照记录的比较结论。 */
  private enum CurrentState {
    MATCH,
    MISMATCH,
    UNREADABLE
  }
}
