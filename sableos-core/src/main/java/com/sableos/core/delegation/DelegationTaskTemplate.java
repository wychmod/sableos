package com.sableos.core.delegation;

/**
 * 调查类工单的任务模板（052）：在调用方给出的 {@code taskPrompt} 末尾<b>追加</b>固定回传要求。
 *
 * <p>三个二级标题是主 Agent 复核与后续交接的唯一锚点：
 *
 * <ol>
 *   <li>{@code ## 结论} —— 先给可执行 / 可判断的结论；
 *   <li>{@code ## 依据} —— 每条依据给 {@code 路径:行号} 或引用片段；只查过配置 / 源码的必须写明「未实跑」；
 *   <li>{@code ## 未验证项} —— 没做过、拿不到证据、需要人复核的事项。
 * </ol>
 *
 * <p>模板是<b>追加</b>，不改调用方提供的原文；它也不参与 {@code request_fingerprint} （{@link
 * DefaultDelegationServiceImpl#fingerprint} 只覆盖原始 {@code taskPrompt}），因此既有的幂等键与重放语义不变。
 *
 * <p>模板对 v1 的全部工单生效（v1 工单恒为只读调查类），可用 {@code sableos.delegation.evidence-contract-enabled=false}
 * 关闭；关闭后子运行收到的 prompt 与 023 完全一致。
 */
public final class DelegationTaskTemplate {

  /** 结论段标题。 */
  public static final String HEADING_CONCLUSION = "## 结论";

  /** 依据段标题。 */
  public static final String HEADING_EVIDENCE = "## 依据";

  /** 未验证项段标题。 */
  public static final String HEADING_UNVERIFIED = "## 未验证项";

  /** 追加在任务指令末尾的固定要求。 */
  public static final String INSTRUCTION =
      "【回传要求】调查完成后，请在最终答复中严格按以下三个二级标题回传，缺一不可：\n"
          + HEADING_CONCLUSION
          + "\n先给出可执行、可判断的结论（一句话说清「能不能 / 是不是 / 怎么办」）。\n"
          + HEADING_EVIDENCE
          + "\n逐条列出支撑结论的文件依据：`路径:行号` 或引用关键片段；"
          + "只查过配置或源码的，必须写明「未实跑」，不得声称已实际运行验证。\n"
          + HEADING_UNVERIFIED
          + "\n列出没有做过的、拿不到证据的、需要人复核的事项；没有则写「无」。";

  private static final String SEPARATOR = "\n\n";

  private DelegationTaskTemplate() {}

  /**
   * 在原始任务指令后追加回传模板；原文逐字保留，空指令只返回模板本身。
   *
   * @param taskPrompt 调用方给出的任务指令（不会被修改）
   * @return 交给子运行的完整指令
   */
  public static String apply(String taskPrompt) {
    if (taskPrompt == null || taskPrompt.isBlank()) {
      return INSTRUCTION;
    }
    return taskPrompt + SEPARATOR + INSTRUCTION;
  }
}
