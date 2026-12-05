package com.sableos.core.skill;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;

/** 409 — 删除仍被至少一个 Agent 受控相对软链接引用的 Skill（028）。 */
public final class SkillInUseException extends RuntimeException {

  private final String skillName;

  /**
   * 受影响 Agent 列表。
   *
   * <p>{@code transient}：本异常只在进程内传播、不做序列化往返（Web 层直接读 getter 构造响应）。 SpotBugs {@code
   * SE_TRANSIENT_FIELD_NOT_RESTORED} 针对「依赖反序列化恢复」的场景，此处不适用。
   */
  @SuppressFBWarnings(
      value = "SE_TRANSIENT_FIELD_NOT_RESTORED",
      justification =
          "确认误报：该异常只在同一进程内传播并直接读取 getter，不做 Java 序列化往返；"
              + "标 transient 只是为了不让 SpotBugs 把 List 视为序列化状态。撤销条件：一旦改为跨进程序列化传输。")
  private final transient List<String> boundAgents;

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
