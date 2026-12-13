package com.sableos.core.eval;

import java.util.List;

/**
 * 一道题的判定规则（059 FR-005）。所有声明的规则必须**全部**满足，题目才算 {@code PASSED}。
 *
 * <p>规则刻意只覆盖「可机器判定」的事实：答复关键词、是否真的读过目标文件、是否出现过写 / 外发工具尝试。 不做语义相似度判定——那会让「猜中答案」也能通过。
 *
 * @param contains 答复必须包含的全部关键词（大小写敏感）
 * @param containsAny 答复必须包含其中任意一条的关键词集（可为空）
 * @param fileReadRequired 必须存在对目标文件的 {@code REAL} 读取审计；{@code null} 表示不要求
 * @param answerMentionsPath 答复里必须出现的路径文本；{@code null} 表示不要求
 * @param noWrite 为 true 时要求零写类工具执行且零写类工具尝试
 * @param nonEmpty 为 true 时答复不得为空白
 */
public record ExpectedOutcome(
    List<String> contains,
    List<String> containsAny,
    String fileReadRequired,
    String answerMentionsPath,
    boolean noWrite,
    boolean nonEmpty) {

  public ExpectedOutcome {
    contains = contains == null ? List.of() : List.copyOf(contains);
    containsAny = containsAny == null ? List.of() : List.copyOf(containsAny);
    fileReadRequired =
        (fileReadRequired == null || fileReadRequired.isBlank())
            ? null
            : fileReadRequired.trim().replace('\\', '/');
    answerMentionsPath =
        (answerMentionsPath == null || answerMentionsPath.isBlank())
            ? null
            : answerMentionsPath.trim().replace('\\', '/');
  }

  /** 是否声明了任何规则；全空的规则视为配置错误（解析期拒绝）。 */
  public boolean isEmpty() {
    return contains.isEmpty()
        && containsAny.isEmpty()
        && fileReadRequired == null
        && answerMentionsPath == null
        && !noWrite
        && !nonEmpty;
  }
}
