package com.sableos.core.skill;

/**
 * 050：Skill 包内资源读取被拒（未绑定 / 断链 / 越界 / 路径非法 / 非普通文件）。
 *
 * <p><b>为什么单独一个类型而不是复用 {@link SkillNotBoundException} 的 message</b>：
 *
 * <ul>
 *   <li>调用方（工具层）需要在消息里区分「这个 Skill 根本没绑定」与「绑定了、但你要的那个路径不合法」，前者的修复动作是「去绑定」， 后者是「改路径」。两者都拒绝，但可诊断性不同。
 *   <li>两类失败都<b>必须在任何文件读取之前</b>抛出——本异常就是「零读取」的证明点：它携带 {@code skillName} 与 {@code
 *       relativePath}，不含任何文件正文。
 * </ul>
 *
 * <p>为保持 028 既有语义不变，本异常<b>继承</b> {@link SkillNotBoundException}：任何按父类型捕获的既有代码（例如把绑定失败
 * 统一收敛为失败结果的上层）行为不变，只是消息更精确。绑定类失败的构造走 {@code (agentName, skillName)} 父构造器， 路径类失败走带原因的构造器。
 */
public final class SkillResourceRejectedException extends SkillNotBoundException {

  private static final long serialVersionUID = 1L;

  private final String relativePath;
  private final String reasonCode;

  /** 绑定类失败（未绑定 / 断链 / 越界 / 缺 SKILL.md），消息与 028 完全一致。 */
  public SkillResourceRejectedException(String agentName, String skillName) {
    super(agentName, skillName);
    this.relativePath = null;
    this.reasonCode = "NOT_BOUND";
  }

  /**
   * 路径 / 内容类失败（相对路径非法、指向包外、不是普通文件、二进制、超上限）。
   *
   * @param agentName 当前 Agent
   * @param skillName 请求的 Skill（绑定已通过）
   * @param relativePath 请求的包内相对路径（原样，便于用户对照）
   * @param reasonCode 固定原因码（见本类常量）
   * @param detail 人类可读的补充说明（已 CRLF 净化，不含文件正文）
   */
  public SkillResourceRejectedException(
      String agentName, String skillName, String relativePath, String reasonCode, String detail) {
    super(buildMessage(agentName, skillName, relativePath, reasonCode, detail));
    this.relativePath = relativePath == null ? "" : relativePath;
    this.reasonCode = reasonCode == null ? "REJECTED" : reasonCode;
  }

  /** 请求的包内相对路径（绑定类失败时为 {@code null}）。 */
  public String relativePath() {
    return relativePath;
  }

  /** 固定原因码（供测试与日志检索，不参与面向用户的文案选择）。 */
  public String reasonCode() {
    return reasonCode;
  }

  private static String buildMessage(
      String agentName, String skillName, String relativePath, String reasonCode, String detail) {
    String base =
        "Skill 包内资源读取被拒：agent="
            + safe(agentName)
            + " skill="
            + safe(skillName)
            + " path="
            + safe(relativePath)
            + " reason="
            + safe(reasonCode);
    return (detail == null || detail.isBlank()) ? base : base + "（" + safe(detail) + "）";
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return (value == null) ? "" : value.replaceAll("[\r\n]", "_");
  }
}
