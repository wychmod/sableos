package com.sableos.core.interaction;

import java.util.Objects;

/** 提交答复 / 批准 / 拒绝的值对象。 */
public record InteractionDecision(
    InteractionDecisionType decision, String selectedOption, String answerText, String note) {

  public InteractionDecision {
    Objects.requireNonNull(decision, "decision 不能为空");
  }
}
