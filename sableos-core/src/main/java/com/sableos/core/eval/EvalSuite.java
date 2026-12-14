package com.sableos.core.eval;

import java.util.List;
import java.util.Objects;

/**
 * 一份版本化的固定题库（059 FR-001）。
 *
 * @param schemaVersion 题库 schema 版本（解析器只接受受支持的版本）
 * @param suiteVersion 题库版本（改动题面或判定必须升级它）
 * @param questions 题目列表（非空，{@code id} 唯一）
 */
public record EvalSuite(int schemaVersion, String suiteVersion, List<EvalQuestion> questions) {

  /** 解析器支持的 schema 版本。 */
  public static final int SUPPORTED_SCHEMA = 1;

  public EvalSuite {
    Objects.requireNonNull(questions, "questions 不能为空");
    questions = List.copyOf(questions);
    suiteVersion = suiteVersion == null ? "" : suiteVersion.trim();
  }

  /** 按 id 查题；未命中返回 null。 */
  public EvalQuestion find(String id) {
    if (id == null) {
      return null;
    }
    for (EvalQuestion question : questions) {
      if (id.equals(question.id())) {
        return question;
      }
    }
    return null;
  }

  /** 题数。 */
  public int size() {
    return questions.size();
  }
}
