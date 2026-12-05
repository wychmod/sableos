package com.sableos.boot.task;

import com.sableos.core.task.TaskScopeRole;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 共享任务范围成员配置（024）：{@code sableos.tasks.scopes.<scopeId>.members.<principalId>=<role>}。
 *
 * <p>配置之外仍会继承 023 工单归属（工单发起人视为 {@code LEAD}），见 {@code TaskConfiguration} 的成员解析器。 刻意不做多租户组织树与 SSO（宪章
 * VIII 范围收敛）。
 */
@ConfigurationProperties(prefix = "sableos.tasks")
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP",
    justification =
        "确认误报：setter 已把入参折成 Collections.unmodifiableMap(new LinkedHashMap<>(...))，"
            + "对外返回的是只读快照（Spring Boot 的 JavaBean 配置绑定本就需要读访问器）。"
            + "撤销条件：改为直接保存并返回可变的入参 Map。")
public class TaskScopeProperties {

  private Map<String, ScopeMembers> scopes = new LinkedHashMap<>();

  /** 按范围标识索引的成员表（只读快照）。 */
  public Map<String, ScopeMembers> getScopes() {
    return scopes;
  }

  public void setScopes(Map<String, ScopeMembers> scopes) {
    this.scopes =
        (scopes == null)
            ? new LinkedHashMap<>()
            : Collections.unmodifiableMap(new LinkedHashMap<>(scopes));
  }

  /** 单个范围的成员与角色。 */
  public static class ScopeMembers {

    private Map<String, String> members = new LinkedHashMap<>();

    /** {@code principalId} → 角色名（{@code VIEWER} / {@code MEMBER} / {@code LEAD}，大小写不敏感）。 */
    public Map<String, String> getMembers() {
      return members;
    }

    public void setMembers(Map<String, String> members) {
      this.members =
          (members == null)
              ? new LinkedHashMap<>()
              : Collections.unmodifiableMap(new LinkedHashMap<>(members));
    }

    /** 解析角色；未登记返回 null。 */
    public TaskScopeRole roleOf(String principalId) {
      if (principalId == null) {
        return null;
      }
      String raw = members.get(principalId);
      if (raw == null || raw.isBlank()) {
        return null;
      }
      try {
        return TaskScopeRole.valueOf(raw.trim().toUpperCase(Locale.ROOT));
      } catch (IllegalArgumentException e) {
        throw new IllegalArgumentException(
            "sableos.tasks.scopes 成员角色非法：" + raw + "（只允许 VIEWER / MEMBER / LEAD）");
      }
    }
  }
}
