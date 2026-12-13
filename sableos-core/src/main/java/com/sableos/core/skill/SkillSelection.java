package com.sableos.core.skill;

import com.sableos.core.agent.AgentStore;
import com.sableos.core.context.ContextLoader;
import com.sableos.core.security.SensitiveDataSanitizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 单轮 Skill 点名的解析与绑定校验（051）。
 *
 * <p>两个阶段刻意分开，因为它们的成本与放置位置不同：
 *
 * <ul>
 *   <li>{@link #normalize(List)} 只做语法校验（空白、安全名、数量上限、去重），<b>零文件 IO</b>，因此可以放在 {@code sableos run}
 *       的阶段 A（零 Spring）；
 *   <li>{@link #checkBindings(ContextLoader, String, List)} 需要读软链与 {@code SKILL.md}，只能放在运行期，但仍必须
 *       早于会话创建 / 运行受理（零会话、零运行、零审计）。
 * </ul>
 *
 * <p><b>名字口径</b>：只认绑定目录名（{@code skills/<name>}），与 {@link ContextLoader#readBoundSkillBody} 的 {@code
 * skillName} 入参一致。frontmatter 里声明的 {@code name} 只用于展示，不参与匹配——否则会出现「校验通过的 名字运行期读不到」的死角。
 *
 * <p><b>不是授权扩张</b>：本类只回答「这个 Agent 是否绑定了该 Skill」，不改变任何工具权限；工具执行仍走 021 授权交叉，正文仍由 {@code
 * readBoundSkillBody} 强校验软链归属与越界。
 */
public final class SkillSelection {

  /** 一次最多点名的 Skill 数（超出即拒绝，避免把系统指令段撑成第二个工具清单）。 */
  public static final int MAX_SKILLS = 8;

  /** 错误消息里最多列出的已绑定 Skill 数（其余以「等 N 个」收尾）。 */
  public static final int MAX_LISTED_BOUND_SKILLS = 20;

  /** 错误消息长度上限（与 {@code DefaultSingleRunService} 的 ERROR_LIMIT 同量级）。 */
  public static final int MAX_ERROR_CHARS = 500;

  private static final SensitiveDataSanitizer SANITIZER = new SensitiveDataSanitizer(List.of());

  private SkillSelection() {}

  /**
   * 语法校验与去重（零文件 IO）。
   *
   * <p>输入里的每个 token 会先 {@code trim()}；空 token（如 {@code --skill a,,b} 或纯空白）一律拒绝而不是静默丢弃——
   * 用户写了逗号却没写名字，大概率是笔误，静默继续会让「我明明点了两个」变成只生效一个。
   *
   * @param requested 原始名字列表；{@code null} 视为空
   * @return 去重保序后的名单；失败时 {@link Result#error()} 非空
   */
  public static Result normalize(List<String> requested) {
    if (requested == null || requested.isEmpty()) {
      return Result.ok(List.of());
    }
    Set<String> unique = new LinkedHashSet<>();
    for (String raw : requested) {
      String name = raw == null ? "" : raw.trim();
      if (name.isEmpty()) {
        return Result.failed("Skill 名不能为空（检查 --skill 的逗号前后是否漏写了名字）");
      }
      if (!AgentStore.isValidName(name)) {
        return Result.failed("非法的 Skill 名：" + safe(name) + "（只允许字母、数字、下划线、点与连字符，且不超过 64 个字符）");
      }
      unique.add(name);
    }
    if (unique.size() > MAX_SKILLS) {
      return Result.failed("一次最多点名 " + MAX_SKILLS + " 个 Skill，实际给出 " + unique.size() + " 个");
    }
    return Result.ok(List.copyOf(unique));
  }

  /**
   * 绑定校验：每个名字都必须是目标 Agent 的有效绑定目录名。
   *
   * <p>先按 {@link #normalize(List)} 去重与做语法校验（重复调用幂等），再做需要读盘的绑定判定——调用方不必自己 记得先归一，避免「阶段 A
   * 校验过、但请求对象里仍是重复原始值」导致同一 Skill 被注入两次。
   *
   * <p>失败消息同时点名 Skill、Agent 与「已绑定的 Skill 有：…」，方便用户直接改正；绑定清单本身来自 {@link
   * ContextLoader#boundSkillNames(String)}，与 031 诊断、028 运行期读取同一套解析。
   *
   * <p><b>fail-closed</b>：拿不到 {@link ContextLoader}（轻量上下文）时拒绝而不是放行——放行等于跳过全部校验。
   *
   * @param loader 绑定解析器；{@code null} 表示当前环境无法校验
   * @param agentName 目标 Agent（会话所属 Agent 或命令行 {@code --agent}）
   * @param skills 原始名单（可含重复 / 首尾空白）；空表示未点名
   * @return 去重后的名单或失败消息
   */
  public static Result checkBindings(ContextLoader loader, String agentName, List<String> skills) {
    Result normalized = normalize(skills);
    if (normalized.failed()) {
      return normalized;
    }
    List<String> requested = normalized.skills();
    if (requested.isEmpty()) {
      return normalized;
    }
    if (loader == null) {
      return Result.failed("当前环境无法校验 Skill 绑定（缺少上下文加载器），已拒绝点名 Skill");
    }
    if (!AgentStore.isValidName(agentName)) {
      return Result.failed("非法的 Agent 名：" + safe(agentName) + "，无法校验 Skill 绑定");
    }
    List<String> bound = loader.boundSkillNames(agentName);
    List<String> unbound = new ArrayList<>();
    for (String skill : requested) {
      if (!bound.contains(skill)) {
        unbound.add(skill);
      }
    }
    if (unbound.isEmpty()) {
      return Result.ok(requested);
    }
    return Result.notBound(
        "Skill 未绑定："
            + String.join("、", unbound)
            + "（Agent："
            + safe(agentName)
            + "）。已绑定的 Skill 有："
            + renderBound(bound));
  }

  /** 绑定清单渲染：只列前 {@link #MAX_LISTED_BOUND_SKILLS} 个，空集合给出明确文案。 */
  static String renderBound(List<String> bound) {
    if (bound == null || bound.isEmpty()) {
      return "（无）";
    }
    List<String> shown = new ArrayList<>(MAX_LISTED_BOUND_SKILLS);
    for (int index = 0; index < bound.size() && index < MAX_LISTED_BOUND_SKILLS; index++) {
      shown.add(safe(bound.get(index)));
    }
    String joined = String.join("、", shown);
    return bound.size() > shown.size() ? joined + " 等 " + bound.size() + " 个" : joined;
  }

  /** 净化 + 截断：错误消息会进 CLI stderr 与运行结果，形状与 {@code DefaultSingleRunService} 同一口径。 */
  static String safe(String value) {
    if (value == null) {
      return "";
    }
    String text = SANITIZER.sanitizeForLog(value);
    return text.length() > MAX_ERROR_CHARS ? text.substring(0, MAX_ERROR_CHARS) : text;
  }

  /**
   * 校验结果。
   *
   * @param skills 通过校验的名单（去重保序；失败时为空）
   * @param error 固定中文错误消息；通过时为 {@code null}
   * @param errorCode 失败时的稳定错误码（{@code INVALID_ARGUMENT} / {@code SKILL_NOT_BOUND}）；通过时为 {@code
   *     null}
   */
  public record Result(List<String> skills, String error, String errorCode) {

    public Result {
      skills = (skills == null) ? List.of() : List.copyOf(skills);
    }

    static Result ok(List<String> skills) {
      return new Result(skills, null, null);
    }

    static Result failed(String error) {
      return new Result(List.of(), error, "INVALID_ARGUMENT");
    }

    static Result notBound(String error) {
      return new Result(List.of(), error, "SKILL_NOT_BOUND");
    }

    public boolean failed() {
      return error != null;
    }
  }
}
