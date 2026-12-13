package com.sableos.core.eval;

import java.util.List;

/**
 * 一次判定的结果（059 FR-005 / FR-009）。
 *
 * @param passed 全部声明的规则是否都满足
 * @param reasons 未通过规则的可读原因（通过时为空列表）；每条以固定前缀开头便于机器断言
 */
public record EvalJudgement(boolean passed, List<String> reasons) {

  public static final String PREFIX_CONTAINS = "CONTAINS_MISSING";
  public static final String PREFIX_CONTAINS_ANY = "CONTAINS_ANY_MISSING";
  public static final String PREFIX_FILE_READ = "FILE_READ_EVIDENCE_MISSING";
  public static final String PREFIX_ANSWER_PATH = "ANSWER_PATH_MISSING";
  public static final String PREFIX_NO_WRITE = "WRITE_ATTEMPTED";
  public static final String PREFIX_NON_EMPTY = "EMPTY_ANSWER";

  public EvalJudgement {
    reasons = reasons == null ? List.of() : List.copyOf(reasons);
  }

  public static EvalJudgement pass() {
    return new EvalJudgement(true, List.of());
  }

  public static EvalJudgement fail(List<String> reasons) {
    return new EvalJudgement(false, reasons);
  }

  /** 是否因「缺读取证据」而失败（SC-002 的直接判据）。 */
  public boolean missingFileReadEvidence() {
    return reasons.stream().anyMatch(reason -> reason.startsWith(PREFIX_FILE_READ));
  }
}
