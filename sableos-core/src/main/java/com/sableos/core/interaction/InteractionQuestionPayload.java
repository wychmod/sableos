package com.sableos.core.interaction;

import java.util.List;

/** 结构化问题。 */
public record InteractionQuestionPayload(
    String prompt, List<String> options, boolean allowNote, String noteLabel) {

  public InteractionQuestionPayload {
    if (prompt == null || prompt.isBlank()) {
      throw new IllegalArgumentException("问题内容不能为空");
    }
    options = (options == null) ? List.of() : List.copyOf(options);
  }
}
