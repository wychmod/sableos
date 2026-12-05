package com.sableos.core.task;

/**
 * 会话任务清单的单条待办项，字段与既有 {@code todo_write} 的 {@code TodoItem} 一一对应（024）。
 *
 * <p>{@code status} 只允许 {@link #PENDING}、{@link #IN_PROGRESS}、{@link #COMPLETED}；{@code activeForm}
 * 是进行中时的可选展示文案，其它状态下忽略。
 *
 * @param content 任务描述（非空白）
 * @param status {@code pending} | {@code in_progress} | {@code completed}
 * @param activeForm 进行中时的展示文案，可空
 */
public record SessionTodoItem(String content, String status, String activeForm) {

  /** 待办。 */
  public static final String PENDING = "pending";

  /** 进行中。同一份清单里最多一个。 */
  public static final String IN_PROGRESS = "in_progress";

  /** 已完成。 */
  public static final String COMPLETED = "completed";

  /** {@code status} 是否为三值之一。null 与其它写法（含大小写不同）都不是。 */
  public static boolean isAllowedStatus(String status) {
    return PENDING.equals(status) || IN_PROGRESS.equals(status) || COMPLETED.equals(status);
  }
}
