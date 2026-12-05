package com.sableos.core.skill;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;

/** 409 — 删除仍被至少一个 Agent 受控相对软链接引用的 Skill（028）。 */
public final class SkillInUseException extends RuntimeException {

  private final String skillName;

  /**
   * 受影响 Agent 列表。
   *
   * <p>不加 {@code transient}：transient 会让任何序列化往返后该字段变 null，而 Web 层需要它构造 409 响应体。
   */
  @SuppressFBWarnings(
      value = "SE_BAD_FIELD",
      justification =
          "确认误报：字段类型 List 本身可序列化，且该异常只在进程内传播（Web 层直接读 getter），"
              + "不做 Java 序列化往返。撤销条件：一旦改为跨进程序列化传输。")
  private final List<String> boundAgents;

  public SkillInUseException(String skillName, List<String> boundAgents) {
    super("Skill 仍被以下 Agent 绑定，拒绝移除: " + boundAgents + "（skill=" + skillName + "）");
    this.skillName = skillName;
    this.boundAgents = (boundAgents == null) ? List.of() : List.copyOf(boundAgents);
  }

  public String skillName() {
    return skillName;
  }

  public List<String> boundAgents() {
    return boundAgents;
  }
}
