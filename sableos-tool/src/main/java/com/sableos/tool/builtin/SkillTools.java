package com.sableos.tool.builtin;

import com.sableos.core.context.ContextLoader;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.skill.BoundSkillContent;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAttributes;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 按需披露 Skill 正文的内置工具（028）。
 *
 * <p><b>权限边界</b>：只能读「当前 Agent 通过受控相对软链接绑定」的 Skill，路径与软链归属全部由 {@link
 * ContextLoader#readBoundSkillBody} 强制校验；不接受任意文件路径、不执行目录内任何脚本。因此不走全局 {@code
 * WhitelistSandbox.FILE_READ}——若把公共 skills 根加入全局文件白名单，反而会让未绑定该 Skill 的 Agent 借通用 {@code read_file}
 * 越权读取。
 *
 * <p>执行权、审计与并行分批仍由 021 的 {@code ToolExecutor} / {@code ToolInvocationAuditor} 统一负责。
 */
public class SkillTools {

  private final ContextLoader contextLoader;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：ContextLoader 是本类依赖注入的只读协作者，本类不返回它也不暴露其内部表示；"
              + "共享同一实例是装配层的设计目标。撤销条件：新增暴露该字段的 getter。")
  public SkillTools(ContextLoader contextLoader) {
    this.contextLoader = contextLoader;
  }

  @Tool(name = "load_skill_body", description = "按名称读取当前 Agent 已绑定 Skill 的完整说明正文（按需披露，不执行脚本）")
  @ToolAttributes(
      readOnly = true,
      parallelizable = true,
      sideEffectClass = SideEffectClass.READ_ONLY)
  public String loadSkillBody(
      @ToolParam(required = true, description = "已绑定的 Skill 名称") String skillName) {
    Profile profile = ProfileContext.current();
    if (profile == null || profile.name() == null) {
      throw new IllegalStateException("当前无 Agent 上下文，无法读取 Skill 正文");
    }
    BoundSkillContent content = contextLoader.readBoundSkillBody(profile.name(), skillName);
    StringBuilder rendered = new StringBuilder();
    if (content.description() != null && !content.description().isBlank()) {
      rendered.append(content.description()).append("\n\n");
    }
    rendered.append(content.bodyMarkdown() == null ? "" : content.bodyMarkdown());
    return rendered.toString().strip();
  }
}
