package com.sableos.core.run;

import java.util.List;
import java.util.Objects;

/**
 * 一条「没做完」的结构化原因（056）。
 *
 * <p>{@link #message()} 是脱敏、CRLF 净化并截断后可读摘要；{@link #relatedTaskIds()} 是该原因关联的任务标识。 会话待办没有稳定
 * ID，使用终端快照内的 1 起序号 {@code todo:<n>}——同一次结果里可稳定引用，跨运行不承诺相同。
 *
 * @param code 原因类型
 * @param message 人可读摘要（不含凭据、不含换行）
 * @param relatedTaskIds 关联任务标识；无关联任务时为空列表
 */
public record SingleRunIncompleteReason(
    SingleRunIncompleteCode code, String message, List<String> relatedTaskIds) {

  public SingleRunIncompleteReason {
    Objects.requireNonNull(code, "code 不能为空");
    relatedTaskIds = relatedTaskIds == null ? List.of() : List.copyOf(relatedTaskIds);
  }
}
