package com.sableos.tool.builtin;

import com.sableos.core.context.ContextLoader;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.skill.BoundSkillContent;
import com.sableos.core.skill.BoundSkillResource;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAttributes;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 按需披露 Skill 正文与包内参考资料的内置工具（028 + 050）。
 *
 * <p><b>权限边界</b>：两个工具都只能读「当前 Agent 通过受控相对软链接绑定」的 Skill——路径与软链归属全部由 {@link
 * ContextLoader#readBoundSkillBody} / {@link ContextLoader#readBoundSkillResource} 强制校验；不接受任意文件路径、
 * 不执行目录内任何脚本。因此不走全局 {@code WhitelistSandbox.FILE_READ}——若把公共 skills 根加入全局文件白名单，反而会让未绑定该 Skill 的
 * Agent 借通用 {@code read_file} 越权读取。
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

  /**
   * 050：读取当前 Agent 已绑定 Skill 包内的文本参考资料（例如 {@code references/debugging.md}）。
   *
   * <p><b>返回内容带来源</b>：首行是 {@code [skill=<名> path=<包内相对路径>]} 的形式，便于模型引用与审计核对；
   * <b>绝不回显真实绝对路径</b>（会把主机文件系统布局暴露给模型）。空文件返回来源行 + 明确的「（空文件）」提示，而不是空串—— 空串会被上层当成「没有结果」。
   *
   * @param skillName 已绑定的 Skill 名
   * @param path 包内相对路径（{@code /} 分隔；拒绝绝对路径、盘符、{@code ..}、NUL）
   * @return 来源行 + 文本内容
   */
  @Tool(
      name = "load_skill_resource",
      description =
          "按 Skill 名称与包内相对路径读取当前 Agent 已绑定 Skill 包内的文本参考资料（如 references/debugging.md；只读、不执行脚本、拒绝二进制与包外路径）")
  @ToolAttributes(
      readOnly = true,
      parallelizable = true,
      sideEffectClass = SideEffectClass.READ_ONLY)
  public String loadSkillResource(
      @ToolParam(required = true, description = "已绑定的 Skill 名称") String skillName,
      @ToolParam(required = true, description = "Skill 包内相对路径，例如 references/debugging.md")
          String path) {
    Profile profile = ProfileContext.current();
    if (profile == null || profile.name() == null) {
      throw new IllegalStateException("当前无 Agent 上下文，无法读取 Skill 参考资料");
    }
    BoundSkillResource resource =
        contextLoader.readBoundSkillResource(profile.name(), skillName, path);
    StringBuilder rendered = new StringBuilder();
    rendered
        .append("[skill=")
        .append(resource.skillName())
        .append(" path=")
        .append(resource.relativePath())
        .append(" type=")
        .append(resource.mediaType())
        .append(" bytes=")
        .append(resource.bytes())
        .append(']');
    if (resource.content().isEmpty()) {
      rendered.append("\n（空文件）");
    } else {
      rendered.append('\n').append(resource.content());
    }
    return rendered.toString();
  }
}
