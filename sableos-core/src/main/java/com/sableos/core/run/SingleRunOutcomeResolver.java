package com.sableos.core.run;

import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.task.SessionTodoItem;
import com.sableos.core.task.SessionTodoStore;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.List;

/**
 * 把既有终态视图（{@link RunRecord}）解释成 v2 的「停止原因 + 任务完成情况」（056）。
 *
 * <p><b>只读</b>：任务来源是 024 {@code session_todos} 的当前快照（与 {@code read_todos} 同一口径），本类绝不写清单、
 * 绝不改运行状态。清单读取有明确边界：
 *
 * <ul>
 *   <li>只有 {@code COMPLETED} 状态（含 {@code MAX_ITERATIONS} / {@code REPEATED_FAILURE} 收尾）才读清单；
 *   <li>取消 / 超时 / 失败 / 前置拒绝<b>不读</b>，{@code taskSource=NOT_CHECKED}——「先停住」优先于「补全任务信息」；
 *   <li>清单存储未装配或读取抛异常时 {@code taskSource=NOT_AVAILABLE}，不产生未完成原因。
 * </ul>
 *
 * <p>会话待办没有稳定 ID，原因项用终端快照内的 1 起序号 {@code todo:<n>} 作为 {@code relatedTaskIds}，条目内容写进 {@code
 * message}（先脱敏、再 CRLF 净化、再截断）。
 */
public final class SingleRunOutcomeResolver {

  /** 未完成原因条数上限；超出部分合并成一条「另有 N 条未列出」提示。 */
  public static final int MAX_INCOMPLETE_REASONS = 50;

  /** 单条原因摘要的字符上限。 */
  static final int MESSAGE_LIMIT = 240;

  /** 033 既有语义：前置拒绝的 {@link SingleRunOutput#status()} 字面量（不是 {@link RunStatus} 取值）。 */
  private static final String STATUS_REJECTED = "REJECTED";

  private final SessionTodoStore todoStore;
  private final SensitiveDataSanitizer sanitizer;
  private final int maxReasons;

  /**
   * @param todoStore 会话清单存储；null 表示本部署未装配（结果降级为 {@code NOT_AVAILABLE}）
   * @param sanitizer 脱敏器；null 时使用无自定义密钥的默认实现
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：清单存储与脱敏器都是注入的协作者，本类只调用其只读方法、不返回它们，也不暴露其内部集合。" + "撤销条件：新增暴露任一字段的 getter。")
  public SingleRunOutcomeResolver(SessionTodoStore todoStore, SensitiveDataSanitizer sanitizer) {
    this(todoStore, sanitizer, MAX_INCOMPLETE_REASONS);
  }

  SingleRunOutcomeResolver(
      SessionTodoStore todoStore, SensitiveDataSanitizer sanitizer, int maxReasons) {
    this.todoStore = todoStore;
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
    this.maxReasons = Math.max(1, maxReasons);
  }

  /**
   * 从终态记录推导 v2 结果详情。
   *
   * @param record 已收敛的运行记录；null 按失败且不检查任务处理
   * @return 不含 null 字段的结果详情
   */
  public SingleRunOutcomeDetail resolve(RunRecord record) {
    if (record == null) {
      return notChecked(
          SingleRunOutcome.FAILED, SingleRunOutcome.FAILED.defaultStopReason(), false);
    }
    SingleRunOutcome outcome = SingleRunOutcome.from(record.status(), record.terminalReason());
    String stopReason = stopReasonOf(outcome, record.terminalReason());
    if (record.status() != RunStatus.COMPLETED) {
      return notChecked(outcome, stopReason, record.partialOutputIncomplete());
    }
    List<SingleRunIncompleteReason> reasons = new ArrayList<>();
    addStopReasons(reasons, stopReason);
    SingleRunTaskSource taskSource = addSessionTodoReasons(reasons, record.sessionId());
    boolean completed = outcome == SingleRunOutcome.COMPLETED && !hasSessionTodoReason(reasons);
    return new SingleRunOutcomeDetail(
        outcome,
        stopReason,
        completed,
        taskSource,
        SingleRunSubtaskState.NOT_APPLICABLE,
        reasons,
        record.partialOutputIncomplete());
  }

  /** 前置拒绝视图：退出码 2、无运行、不检查任务。 */
  public static SingleRunOutcomeDetail rejected() {
    return notChecked(
        SingleRunOutcome.REJECTED, SingleRunOutcome.REJECTED.defaultStopReason(), false);
  }

  /** 运行记录不可见时的失败视图：不检查任务，不伪造零值。 */
  public static SingleRunOutcomeDetail failed(String stopReason, boolean partialOutputIncomplete) {
    return notChecked(SingleRunOutcome.FAILED, stopReason, partialOutputIncomplete);
  }

  /**
   * 兼容构造器的缺省推导：只有状态名与终态原因、没有运行记录时使用。
   *
   * <p>不读会话清单（{@code taskSource=NOT_CHECKED}），不改变任何退出码；用于让旧的 {@link SingleRunOutput} 构造路径 也能产出结构合法的
   * {@code outcome} 对象，而不是一个缺键的空对象。
   *
   * @param status {@link SingleRunOutput#status()} 的字面量
   * @param terminalReason 终态原因；null 时按状态给默认值
   * @param partialOutputIncomplete 既有字段
   * @return 结果详情；{@code status} 为 {@code REJECTED} 时返回拒绝视图
   */
  public static SingleRunOutcomeDetail fromStatusName(
      String status, String terminalReason, boolean partialOutputIncomplete) {
    if (STATUS_REJECTED.equals(status)) {
      return rejected();
    }
    SingleRunOutcome outcome = SingleRunOutcome.from(runStatusOf(status), terminalReason);
    String stopReason =
        terminalReason == null || terminalReason.isBlank()
            ? outcome.defaultStopReason()
            : terminalReason;
    return notChecked(outcome, stopReason, partialOutputIncomplete);
  }

  /** 状态名到 {@link RunStatus} 的容错映射；未知按 null（结果侧回落 {@code FAILED}）。 */
  private static RunStatus runStatusOf(String status) {
    if (status == null) {
      return null;
    }
    for (RunStatus candidate : RunStatus.values()) {
      if (candidate.name().equals(status)) {
        return candidate;
      }
    }
    return null;
  }

  private static SingleRunOutcomeDetail notChecked(
      SingleRunOutcome outcome, String stopReason, boolean partialOutputIncomplete) {
    return new SingleRunOutcomeDetail(
        outcome,
        stopReason,
        outcome == SingleRunOutcome.COMPLETED,
        SingleRunTaskSource.NOT_CHECKED,
        SingleRunSubtaskState.NOT_APPLICABLE,
        List.of(),
        partialOutputIncomplete);
  }

  private static String stopReasonOf(SingleRunOutcome outcome, String terminalReason) {
    return terminalReason == null || terminalReason.isBlank()
        ? outcome.defaultStopReason()
        : terminalReason;
  }

  /** 035 的两个提前收尾原因与 {@code terminalReason} 同值，直接映射成原因项。 */
  private static void addStopReasons(List<SingleRunIncompleteReason> reasons, String stopReason) {
    if (RunStopReason.MAX_ITERATIONS.terminalReason().equals(stopReason)) {
      reasons.add(
          new SingleRunIncompleteReason(
              SingleRunIncompleteCode.MAX_ITERATIONS, "达到最大轮数，运行被提前停止", List.of()));
    } else if (RunStopReason.REPEATED_FAILURE.terminalReason().equals(stopReason)) {
      reasons.add(
          new SingleRunIncompleteReason(
              SingleRunIncompleteCode.REPEATED_FAILURE, "同一只读工具连续失败达到阈值，运行被提前停止", List.of()));
    }
  }

  /** 读取会话清单并追加未完成项；返回本次实际使用的任务来源。 */
  private SingleRunTaskSource addSessionTodoReasons(
      List<SingleRunIncompleteReason> reasons, String sessionId) {
    if (todoStore == null || sessionId == null || sessionId.isBlank()) {
      return SingleRunTaskSource.NOT_AVAILABLE;
    }
    List<SessionTodoItem> items;
    try {
      items = todoStore.get(sessionId);
    } catch (RuntimeException unavailable) {
      return SingleRunTaskSource.NOT_AVAILABLE;
    }
    int added = 0;
    int omitted = 0;
    List<SessionTodoItem> snapshot = items == null ? List.of() : items;
    for (int index = 0; index < snapshot.size(); index++) {
      SessionTodoItem item = snapshot.get(index);
      if (item == null || !isUnfinished(item.status())) {
        continue;
      }
      if (added >= maxReasons) {
        omitted++;
        continue;
      }
      reasons.add(
          new SingleRunIncompleteReason(
              SingleRunIncompleteCode.SESSION_TODO_INCOMPLETE,
              todoMessage(index + 1, item),
              List.of("todo:" + (index + 1))));
      added++;
    }
    if (omitted > 0) {
      reasons.add(
          new SingleRunIncompleteReason(
              SingleRunIncompleteCode.NOT_LISTED, "另有 " + omitted + " 条未完成待办未列出", List.of()));
    }
    return SingleRunTaskSource.SESSION_TODOS;
  }

  private static boolean isUnfinished(String status) {
    return SessionTodoItem.PENDING.equals(status) || SessionTodoItem.IN_PROGRESS.equals(status);
  }

  private String todoMessage(int sequence, SessionTodoItem item) {
    String content = item.content() == null ? "" : item.content();
    String text =
        "待办未完成："
            + content
            + "（"
            + item.status()
            + "）"
            + (item.activeForm() == null ? "" : " 进行中：" + item.activeForm());
    return truncate(sanitizer.sanitizeForLog(text));
  }

  private static String truncate(String text) {
    return text.length() > MESSAGE_LIMIT ? text.substring(0, MESSAGE_LIMIT) : text;
  }

  private static boolean hasSessionTodoReason(List<SingleRunIncompleteReason> reasons) {
    for (SingleRunIncompleteReason reason : reasons) {
      if (reason.code() == SingleRunIncompleteCode.SESSION_TODO_INCOMPLETE) {
        return true;
      }
    }
    return false;
  }

  /** 解析器是否已接入会话清单存储。 */
  public boolean todoStoreAvailable() {
    return todoStore != null;
  }
}
