package com.sableos.core.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.task.SessionTodoItem;
import com.sableos.core.task.SessionTodoStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SingleRunOutcomeResolverTest {

  private static final Instant NOW = Instant.parse("2026-12-13T00:00:00Z");
  private static final String SESSION_ID = "cli-run:alice:agent:abc";

  @Test
  @DisplayName("自然答完且清单全完成：COMPLETED / completed=true / SESSION_TODOS")
  void naturalCompletionWithAllTodosDone() {
    SessionTodoStore store = mock(SessionTodoStore.class);
    when(store.get(SESSION_ID))
        .thenReturn(List.of(new SessionTodoItem("读代码", SessionTodoItem.COMPLETED, null)));
    SingleRunOutcomeDetail detail =
        resolver(store).resolve(record(RunStatus.COMPLETED, "COMPLETED"));

    assertThat(detail.outcome()).isEqualTo(SingleRunOutcome.COMPLETED);
    assertThat(detail.stopReason()).isEqualTo("COMPLETED");
    assertThat(detail.completed()).isTrue();
    assertThat(detail.taskSource()).isEqualTo(SingleRunTaskSource.SESSION_TODOS);
    assertThat(detail.subtasks()).isEqualTo(SingleRunSubtaskState.NOT_APPLICABLE);
    assertThat(detail.incompleteReasons()).isEmpty();
  }

  @Test
  @DisplayName("声称完成但清单仍有 pending / in_progress：COMPLETED 但 completed=false")
  void claimedCompletionWithUnfinishedTodos() {
    SessionTodoStore store = mock(SessionTodoStore.class);
    when(store.get(SESSION_ID))
        .thenReturn(
            List.of(
                new SessionTodoItem("做完了", SessionTodoItem.COMPLETED, null),
                new SessionTodoItem("没做完", SessionTodoItem.PENDING, null),
                new SessionTodoItem("正在做", SessionTodoItem.IN_PROGRESS, "执行中")));
    SingleRunOutcomeDetail detail =
        resolver(store).resolve(record(RunStatus.COMPLETED, "COMPLETED"));

    assertThat(detail.outcome()).isEqualTo(SingleRunOutcome.COMPLETED);
    assertThat(detail.completed()).isFalse();
    assertThat(detail.incompleteReasons()).hasSize(2);
    assertThat(detail.incompleteReasons())
        .extracting(SingleRunIncompleteReason::code)
        .containsOnly(SingleRunIncompleteCode.SESSION_TODO_INCOMPLETE);
    assertThat(detail.incompleteReasons().get(0).relatedTaskIds()).containsExactly("todo:2");
    assertThat(detail.incompleteReasons().get(1).relatedTaskIds()).containsExactly("todo:3");
    assertThat(detail.incompleteReasons().get(1).message()).contains("正在做").contains("执行中");
  }

  @Test
  @DisplayName("撞满轮数：PARTIAL + MAX_ITERATIONS 原因 + 未完成待办原因")
  void maxIterationsAddsStopReasonAndTodos() {
    SessionTodoStore store = mock(SessionTodoStore.class);
    when(store.get(SESSION_ID))
        .thenReturn(List.of(new SessionTodoItem("未完成", SessionTodoItem.PENDING, null)));
    SingleRunOutcomeDetail detail =
        resolver(store).resolve(record(RunStatus.COMPLETED, "MAX_ITERATIONS"));

    assertThat(detail.outcome()).isEqualTo(SingleRunOutcome.PARTIAL);
    assertThat(detail.stopReason()).isEqualTo("MAX_ITERATIONS");
    assertThat(detail.completed()).isFalse();
    assertThat(detail.incompleteReasons())
        .extracting(SingleRunIncompleteReason::code)
        .containsExactly(
            SingleRunIncompleteCode.MAX_ITERATIONS,
            SingleRunIncompleteCode.SESSION_TODO_INCOMPLETE);
  }

  @Test
  @DisplayName("连续失败：PARTIAL + REPEATED_FAILURE 原因，不再读待办也不改 completed")
  void repeatedFailureAddsStopReason() {
    SessionTodoStore store = mock(SessionTodoStore.class);
    when(store.get(SESSION_ID)).thenReturn(List.of());
    SingleRunOutcomeDetail detail =
        resolver(store).resolve(record(RunStatus.COMPLETED, "REPEATED_FAILURE"));

    assertThat(detail.outcome()).isEqualTo(SingleRunOutcome.PARTIAL);
    assertThat(detail.completed()).isFalse();
    assertThat(detail.incompleteReasons())
        .extracting(SingleRunIncompleteReason::code)
        .containsExactly(SingleRunIncompleteCode.REPEATED_FAILURE);
  }

  @Test
  @DisplayName("取消 / 超时 / 失败不读待办，taskSource=NOT_CHECKED，outcome 优先保留")
  void nonCompletedStatesDoNotReadTodos() {
    SessionTodoStore store = mock(SessionTodoStore.class);
    SingleRunOutcomeResolver resolver = resolver(store);

    for (RunStatus status : List.of(RunStatus.CANCELLED, RunStatus.TIMED_OUT, RunStatus.FAILED)) {
      SingleRunOutcomeDetail detail = resolver.resolve(record(status, status.name()));
      assertThat(detail.outcome().name()).isEqualTo(status.name());
      assertThat(detail.taskSource()).isEqualTo(SingleRunTaskSource.NOT_CHECKED);
      assertThat(detail.incompleteReasons()).isEmpty();
      assertThat(detail.completed()).isFalse();
    }
    verify(store, never()).get(anyString());
  }

  @Test
  @DisplayName("待办存储未装配：NOT_AVAILABLE，outcome 与 completed 不受影响")
  void missingStoreDegradesToNotAvailable() {
    SingleRunOutcomeDetail natural =
        resolver(null).resolve(record(RunStatus.COMPLETED, "COMPLETED"));
    assertThat(natural.taskSource()).isEqualTo(SingleRunTaskSource.NOT_AVAILABLE);
    assertThat(natural.completed()).isTrue();
    assertThat(natural.incompleteReasons()).isEmpty();

    SingleRunOutcomeDetail partial =
        resolver(null).resolve(record(RunStatus.COMPLETED, "MAX_ITERATIONS"));
    assertThat(partial.taskSource()).isEqualTo(SingleRunTaskSource.NOT_AVAILABLE);
    assertThat(partial.outcome()).isEqualTo(SingleRunOutcome.PARTIAL);
    assertThat(partial.incompleteReasons())
        .extracting(SingleRunIncompleteReason::code)
        .containsExactly(SingleRunIncompleteCode.MAX_ITERATIONS);
  }

  @Test
  @DisplayName("待办读取抛异常：降级 NOT_AVAILABLE，不把异常抛出")
  void storeFailureDegradesToNotAvailable() {
    SessionTodoStore store = mock(SessionTodoStore.class);
    when(store.get(SESSION_ID)).thenThrow(new IllegalStateException("db down"));

    SingleRunOutcomeDetail detail =
        resolver(store).resolve(record(RunStatus.COMPLETED, "COMPLETED"));

    assertThat(detail.taskSource()).isEqualTo(SingleRunTaskSource.NOT_AVAILABLE);
    assertThat(detail.completed()).isTrue();
  }

  @Test
  @DisplayName("待办内容先脱敏再净化换行并截断")
  void todoMessageIsSanitized() {
    SessionTodoStore store = mock(SessionTodoStore.class);
    String content = "调用 api_key=sk-abcdefghijklmnop\n下一行";
    when(store.get(SESSION_ID))
        .thenReturn(List.of(new SessionTodoItem(content, SessionTodoItem.PENDING, null)));

    SingleRunOutcomeDetail detail =
        resolver(store).resolve(record(RunStatus.COMPLETED, "COMPLETED"));

    String message = detail.incompleteReasons().get(0).message();
    assertThat(message).doesNotContain("sk-abcdefghijklmnop").doesNotContain("\n");
    assertThat(message).contains("[REDACTED]");
  }

  @Test
  @DisplayName("未完成待办超过上限：只列前 N 条，并追加一条 NOT_LISTED 提示")
  void tooManyTodosAreBounded() {
    SessionTodoStore store = mock(SessionTodoStore.class);
    List<SessionTodoItem> items = new ArrayList<>();
    for (int index = 0; index < 5; index++) {
      items.add(new SessionTodoItem("task-" + index, SessionTodoItem.PENDING, null));
    }
    when(store.get(SESSION_ID)).thenReturn(items);

    SingleRunOutcomeDetail detail =
        new SingleRunOutcomeResolver(store, new SensitiveDataSanitizer(List.of()), 3)
            .resolve(record(RunStatus.COMPLETED, "COMPLETED"));

    assertThat(detail.incompleteReasons()).hasSize(4);
    assertThat(detail.incompleteReasons().get(3).code())
        .isEqualTo(SingleRunIncompleteCode.NOT_LISTED);
    assertThat(detail.incompleteReasons().get(3).message()).contains("另有 2 条");
  }

  @Test
  @DisplayName("运行记录不可见：FAILED / NOT_CHECKED，不伪造任务信息")
  void nullRecordIsFailedWithoutTaskInfo() {
    SingleRunOutcomeDetail detail = resolver(null).resolve(null);
    assertThat(detail.outcome()).isEqualTo(SingleRunOutcome.FAILED);
    assertThat(detail.taskSource()).isEqualTo(SingleRunTaskSource.NOT_CHECKED);
    assertThat(detail.incompleteReasons()).isEmpty();
  }

  @Test
  @DisplayName("前置拒绝视图：REJECTED / NOT_CHECKED / 无原因")
  void rejectedDetailHasNoTaskInfo() {
    SingleRunOutcomeDetail detail = SingleRunOutcomeResolver.rejected();
    assertThat(detail.outcome()).isEqualTo(SingleRunOutcome.REJECTED);
    assertThat(detail.stopReason()).isEqualTo("REJECTED");
    assertThat(detail.completed()).isFalse();
    assertThat(detail.taskSource()).isEqualTo(SingleRunTaskSource.NOT_CHECKED);
    assertThat(detail.incompleteReasons()).isEmpty();
  }

  private static SingleRunOutcomeResolver resolver(SessionTodoStore store) {
    return new SingleRunOutcomeResolver(store, new SensitiveDataSanitizer(List.of()));
  }

  private static RunRecord record(RunStatus status, String reason) {
    return new RunRecord(
        "run_test",
        SESSION_ID,
        null,
        "agent",
        SingleRunService.ENTRY_POINT,
        RunMode.NORMAL,
        "local:alice",
        "trace",
        status,
        reason,
        null,
        false,
        2,
        NOW,
        NOW,
        NOW.plusSeconds(60),
        NOW.plusMillis(250),
        NOW.plusMillis(250));
  }
}
