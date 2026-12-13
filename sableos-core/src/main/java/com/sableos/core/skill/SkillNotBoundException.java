package com.sableos.core.skill;

/** 运行期拒绝 — 当前 Agent 未通过受控相对软链接绑定该 Skill（028）。 */
public class SkillNotBoundException extends RuntimeException {

  public SkillNotBoundException(String agentName, String skillName) {
    super("当前 Agent 未绑定该 Skill: agent=" + agentName + " skill=" + skillName);
  }

  /**
   * 050：带自定义 message 的扩展构造器，供子类 {@link SkillResourceRejectedException} 复用同一父类型。
   *
   * <p>刻意只收一个 {@code String}：父类型已有 {@code (String, String)} 与 {@code (String, Throwable)}，再加一个
   * {@code (String, Throwable)} 会让子类 {@code super(msg, null)} 的调用产生歧义。
   *
   * @param message 完整拒绝消息（子类已做 CRLF 净化）
   */
  protected SkillNotBoundException(String message) {
    super(message);
  }
}
