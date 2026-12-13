package com.sableos.core.prompt;

import com.sableos.core.context.ContextLoader;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.skill.BoundSkillContent;
import com.sableos.core.skill.SkillNotBoundException;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 本轮点名 Skill 的系统指令附加段（051）。
 *
 * <p>用户通过 {@code --skill} 点名的 Skill 已经在入口处过了绑定校验，这里只负责把「请先读它们」写进<b>模型可见副本</b>。 三条纪律：
 *
 * <ul>
 *   <li><b>只影响提示</b>：不写 {@code Session}、不改 {@code sessions.messages_json}、不碰 {@code
 *       tool_invocations}（与 044 「只改模型可见副本」同一口径）；
 *   <li><b>注入文本不可信</b>：Skill 名先过合法名判定（不合法一律不注入），描述经 {@link SensitiveDataSanitizer} 脱敏 + CRLF 净化 +
 *       长度上限；
 *   <li><b>撤绑定即跳过</b>：校验发生在入口、渲染发生在组装提示（中间可能有运行期删绑）， {@link SkillNotBoundException} 只跳过该条并记
 *       WARN，绝不回退到任意路径读取，也不阻断其余点名。
 * </ul>
 *
 * <p>名字口径与校验一致：只认绑定目录名（{@link ContextLoader#readBoundSkillBody} 的 {@code skillName}）， frontmatter
 * 的声明名只用于展示。
 */
public final class SkillFocusPrompt {

  private static final Logger LOG = LoggerFactory.getLogger(SkillFocusPrompt.class);

  /** 单个 Skill 描述注入前的字符上限（超长描述对「去读它」这件事没有增量价值）。 */
  public static final int MAX_DESCRIPTION_CHARS = 200;

  /** 一次注入最多渲染的 Skill 数（与 {@code SkillSelection.MAX_SKILLS} 同值）。 */
  public static final int MAX_SKILLS = 8;

  private static final String HEADING = "## 本轮点名的 Skill";

  private static final String INSTRUCTION =
      "本轮用户在提交任务时点名了下列 Skill。请**先**调用 `load_skill_body`（参数 `skillName` 取下面的名字）"
          + "读取它的完整说明，再按该说明开始任务；不要凭名称猜测内容，也不要用其他方式读取 Skill 目录。";

  private static final SensitiveDataSanitizer SANITIZER = new SensitiveDataSanitizer(List.of());

  private SkillFocusPrompt() {}

  /**
   * 按 Agent 与点名名单渲染注入段。
   *
   * @param loader 绑定解析器（可空）
   * @param agentName 当前 Agent 名
   * @param selected 点名名单（已去重；为 {@code null} / 空时返回 {@code null}）
   * @return 附加段文本；无可渲染条目时 {@code null}
   */
  public static String render(ContextLoader loader, String agentName, List<String> selected) {
    if (selected == null || selected.isEmpty()) {
      return null;
    }
    List<String> lines = new ArrayList<>(Math.min(selected.size(), MAX_SKILLS));
    int rendered = 0;
    for (String skill : selected) {
      if (rendered >= MAX_SKILLS) {
        break;
      }
      if (!com.sableos.core.agent.AgentStore.isValidName(skill)) {
        // 入口已拦过非法名；这里再兜一次，防止未来有别的调用方绕过校验把任意文本塞进提示。
        LOG.warn("点名 Skill 名非法，已跳过注入：agent={} skill={}", safe(agentName), safe(skill));
        continue;
      }
      Lookup lookup = descriptionOf(loader, agentName, skill);
      if (lookup.skip()) {
        // 校验后被撤绑定：整条跳过。只丢描述、保留名字会让模型去读一个已经读不到的东西。
        continue;
      }
      lines.add(
          "- `" + skill + "`" + (lookup.description() == null ? "" : "：" + lookup.description()));
      rendered++;
    }
    if (lines.isEmpty()) {
      return null;
    }
    StringBuilder block = new StringBuilder(HEADING);
    block.append('\n').append(INSTRUCTION);
    for (String line : lines) {
      block.append('\n').append(line);
    }
    return block.toString();
  }

  /**
   * 取描述；撤绑定 / 读失败时按 {@link Lookup} 说明处理（绝不抛出、绝不阻断其余条目的注入）。
   *
   * <p>「撤绑定」与「读失败」的语义不同：前者说明这个 Skill 已经不存在可用绑定，整条跳过；后者绑定仍在，只是描述 读不出来，按名字保留（模型仍可调 {@code
   * load_skill_body} 自己读）。
   *
   * <p>无 loader 时静默返回「无描述」：入口的绑定校验在无 loader 时已 fail-closed 拒绝，能走到这里的只有单测或 轻量装配，此时按名字渲染即可。
   */
  private static Lookup descriptionOf(ContextLoader loader, String agentName, String skill) {
    if (loader == null) {
      return Lookup.withDescription(null);
    }
    try {
      BoundSkillContent content = loader.readBoundSkillBody(agentName, skill);
      String description = content.description();
      if (description == null || description.isBlank()) {
        return Lookup.withDescription(null);
      }
      return Lookup.withDescription(sanitizeAndTruncate(description));
    } catch (SkillNotBoundException unbound) {
      LOG.warn("点名 Skill 在校验后被撤绑定，已跳过注入：agent={} skill={}", safe(agentName), safe(skill));
      return Lookup.SKIP;
    } catch (RuntimeException failure) {
      LOG.warn(
          "点名 Skill 描述读取失败，已按名字保留：agent={} skill={} reason={}",
          safe(agentName),
          safe(skill),
          safe(failure.getMessage()));
      return Lookup.withDescription(null);
    }
  }

  /**
   * 单个 Skill 的取描述结论。
   *
   * @param description 已脱敏截断的描述；{@code null} 表示只渲染名字
   * @param skip 是否整条跳过（只用于「校验后被撤绑定」）
   */
  private record Lookup(String description, boolean skip) {

    private static final Lookup SKIP = new Lookup(null, true);

    private static Lookup withDescription(String description) {
      return new Lookup(description, false);
    }
  }

  /**
   * 脱敏 + CRLF 净化 + 首行化 + 截断。
   *
   * <p>描述里换行会把「一行一个 Skill」的列表结构打乱，因此折叠成单行；CRLF 净化保持 {@code replaceAll("[\r\n]", "_")}
   * 字面写法（findsecbugs 只认这种形态）。
   */
  private static String sanitizeAndTruncate(String description) {
    String text = SANITIZER.sanitize(description).text().replaceAll("[\r\n]", "_").strip();
    return text.length() > MAX_DESCRIPTION_CHARS ? text.substring(0, MAX_DESCRIPTION_CHARS) : text;
  }

  private static String safe(String value) {
    return (value == null) ? null : value.replaceAll("[\r\n]", "_");
  }
}
