package com.sableos.tool.sandbox;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 参数级授权策略（043）：在可执行程序白名单之上，按结构化 {@code arguments} 判定子命令与参数范围是否获准。
 *
 * <p><b>为什么单独一层而不是扩 {@link ActionType}</b>：动作类型是 24 节定死的四值（文件读写 / Shell / HTTP），参数范围是
 * 同一动作内部的收窄维度。把两者混进一个枚举会让 {@link WhitelistSandbox#enforce} 的 switch 与全部调用点跟着改，且语义上
 * 「能不能启动这个名字的进程」与「用这组参数启动算不算获准」本是两个问题。
 *
 * <p><b>只收窄不放大</b>：某个可执行文件<b>没有</b>规则时直接放行——默认部署（零配置）的行为与 043 之前逐项等价；一旦登记了规则，
 * 未命中即拒绝。因此「配置为空」不等于「全部拒绝」，这一点与程序白名单的 deny-all 口径刻意不同。
 *
 * <p><b>判定单位是 argv token，不是命令行字符串</b>：{@code ShellTools} 的 {@code arguments} 是结构化数组、不经 Shell 解释，这里逐
 * token 比对，不做空白切分、不做通配展开，也不做 trim——带前后空白的 token 不会被当成获准子命令。
 *
 * <p><b>大小写</b>：可执行文件名、子命令、选项全部<b>大小写敏感</b>精确比对，与 {@code WhitelistSandbox} 对程序名的既有口径一致；不做 Unicode
 * 大小写折叠（安全判定不叠加字符集语义）。
 *
 * <p><b>无锁</b>：策略是不可变快照，校验只读，可在虚拟线程上并发调用。
 */
public final class ShellArgumentPolicy {

  /** 拒绝原因前缀；{@code ShellArgumentGuard} 在其上再加 {@code [DENIED:ARGUMENT_POLICY]} 原因码。 */
  public static final String REASON_PREFIX = "参数策略拒绝：";

  /** {@code --} 终止符：其后一律视为位置参数。 */
  private static final String TERMINATOR = "--";

  /** 前缀型条目（以 {@code =} 结尾）的判别符。 */
  private static final char PREFIX_SUFFIX = '=';

  /** 选项 token 的前缀字符；裸 {@code -} 视为位置参数（stdin 占位），不算选项。 */
  private static final char OPTION_PREFIX = '-';

  /** 空策略：不登记任何可执行文件，一切调用保持 043 之前的可见行为。 */
  public static final ShellArgumentPolicy EMPTY = new ShellArgumentPolicy(Map.of());

  private final Map<String, ExecutableRule> rules;

  private ShellArgumentPolicy(Map<String, ExecutableRule> rules) {
    this.rules = Map.copyOf(rules);
  }

  /**
   * 由「可执行文件 → 规则」构造不可变策略。
   *
   * <p>校验在此一次性完成（构造期失败即启动期失败）：可执行文件键、子命令名、各类选项条目都不允许空白或含空白字符； 子命令名不得以 {@code -} 开头（否则永远抢不到「首
   * token」位置，是配置错误而非策略）；全局 / 取值 / 危险选项一律以 {@code -} 开头；{@code value-options} 必须是 {@code
   * global-options} 的子集，否则那一条永远不会被消费到。
   *
   * @param executableRules 可执行文件名 → 规则；空 Map 表示不启用参数策略
   * @throws IllegalArgumentException 配置非法
   */
  public static ShellArgumentPolicy of(Map<String, ExecutableRule> executableRules) {
    if (executableRules == null || executableRules.isEmpty()) {
      return EMPTY;
    }
    Map<String, ExecutableRule> copy = new LinkedHashMap<>();
    for (Map.Entry<String, ExecutableRule> entry : executableRules.entrySet()) {
      String executable = entry.getKey();
      ExecutableRule rule = entry.getValue();
      requireNoWhitespace("可执行文件名", executable);
      if (rule == null) {
        throw new IllegalArgumentException("可执行文件 " + executable + " 的规则不能为空");
      }
      requireSubset(executable, rule);
      copy.put(executable, rule);
    }
    return new ShellArgumentPolicy(copy);
  }

  /** 是否登记了任何可执行文件的规则（供装配层与测试判断策略是否生效）。 */
  public boolean isEmpty() {
    return rules.isEmpty();
  }

  /**
   * 判定一次 shell 调用。
   *
   * @param executable 可执行文件（与程序白名单同口径的首 token）
   * @param arguments 结构化 argv（不含可执行文件本身）
   * @return {@link Decision#allowed()} 为假时 {@link Decision#reason()} 给出可读拒绝原因
   */
  public Decision check(String executable, List<String> arguments) {
    ExecutableRule rule = (executable == null) ? null : rules.get(executable);
    if (rule == null) {
      // 无条目 = 不收紧（向后兼容）。空配置不等于全拒，只有"登记了规则"才进入判定。
      return Decision.allow();
    }
    List<String> argv = (arguments == null) ? List.of() : arguments;
    String subCommand = null;
    SubCommandRule subRule = null;
    for (int index = 0; index < argv.size(); index++) {
      String token = argv.get(index);
      if (token == null) {
        return deny(executable, "参数数组含空元素");
      }
      if (TERMINATOR.equals(token)) {
        // -- 之后全按位置参数处理；要求此前已识别子命令，且该子命令允许位置参数。
        if (subRule == null) {
          return deny(executable, "终止符 -- 之前必须先给出获准子命令");
        }
        if (!subRule.allowPositionals()) {
          return deny(executable, "子命令 " + subCommand + " 不允许位置参数");
        }
        return Decision.allow();
      }
      if (matchesDenied(rule.deniedOptions(), token)) {
        // 危险选项先于一切白名单：即使它出现在获准选项中，也必须在这里被拦下。
        return deny(executable, "危险选项 " + token);
      }
      if (subRule == null) {
        if (isOption(token)) {
          if (!matchesAny(rule.globalOptions(), token)) {
            return deny(executable, "子命令之前只允许全局选项，未获准的是 " + token);
          }
          if (rule.valueOptions().contains(token)) {
            if (index + 1 >= argv.size()) {
              return deny(executable, "全局选项 " + token + " 缺少取值");
            }
            // 取值只跳过、不校验内容：路径边界由任务工作区与文件沙箱负责，不在参数策略里重复。
            index++;
          }
          continue;
        }
        subCommand = token;
        subRule = rule.subCommands().get(token);
        if (subRule == null) {
          return deny(executable, "子命令未获准 " + token);
        }
        continue;
      }
      if (isOption(token)) {
        if (!matchesAny(subRule.options(), token)) {
          if (matchesAny(rule.globalOptions(), token)) {
            // 043 FR-006：全局选项只允许出现在子命令之前。单独给理由，否则会被读成「这个选项根本没被允许」，
            // 运维照着改配置也改不对——它确实登记了，只是位置错了。
            return deny(executable, "全局选项 " + token + " 必须位于子命令 " + subCommand + " 之前");
          }
          return deny(executable, "子命令 " + subCommand + " 未获准选项 " + token);
        }
        continue;
      }
      if (!subRule.allowPositionals()) {
        return deny(executable, "子命令 " + subCommand + " 不允许位置参数 " + token);
      }
    }
    if (subRule == null) {
      return deny(executable, "缺少子命令");
    }
    return Decision.allow();
  }

  private static Decision deny(String executable, String detail) {
    return Decision.deny(REASON_PREFIX + safe(executable) + " " + safe(detail));
  }

  private static boolean isOption(String token) {
    return token.length() > 1 && token.charAt(0) == OPTION_PREFIX;
  }

  /**
   * 选项条目匹配：条目以 {@code =} 结尾时按前缀（{@code --max-count=} 命中 {@code --max-count=10}），否则整 token 相等。
   *
   * <p>刻意不做拆解：{@code --opt=value} 不拆成两段，短选项合并（{@code -am}）不展开，粘连写法（{@code -C/path}）不识别——
   * 这些简化都让判定更保守（未登记即拒绝），不会意外放宽。
   */
  private static boolean matchesAny(List<String> entries, String token) {
    for (String entry : entries) {
      if (isPrefixEntry(entry)) {
        if (token.startsWith(entry)) {
          return true;
        }
      } else if (token.equals(entry)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isPrefixEntry(String entry) {
    return entry.length() > 0 && entry.charAt(entry.length() - 1) == PREFIX_SUFFIX;
  }

  /**
   * 危险选项匹配：比白名单匹配更宽一档——整 token 相等、条目前缀（条目以 {@code =} 结尾）， 以及<b>长选项的取值形态</b> {@code 条目 + "="}（{@code
   * --exec-path} 命中 {@code --exec-path=/tmp/evil}）。
   *
   * <p>为什么这里要更宽：{@code --exec-path=/tmp/evil} 在语义上就是「把 exec-path 指向别处」，若只按整 token 比对，登记 {@code
   * --exec-path} 反而挡不住最常见的写法。宽在这里不会误伤——除非某条获准选项正好以危险选项名为前缀 且后面紧跟 {@code =}，那本就该由运维显式登记前缀条目来放行。
   */
  private static boolean matchesDenied(List<String> entries, String token) {
    for (String entry : entries) {
      if (isPrefixEntry(entry)) {
        if (token.startsWith(entry)) {
          return true;
        }
        continue;
      }
      if (token.equals(entry) || token.startsWith(entry + PREFIX_SUFFIX)) {
        return true;
      }
    }
    return false;
  }

  /** CRLF 净化：拒绝原因会落审计与日志，用户可控 token 不得带出换行（保持 replaceAll 字面形态）。 */
  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }

  private static void requireSubset(String executable, ExecutableRule rule) {
    Set<String> globals = new LinkedHashSet<>(rule.globalOptions());
    for (String valueOption : rule.valueOptions()) {
      if (!globals.contains(valueOption)) {
        throw new IllegalArgumentException(
            "可执行文件 "
                + executable
                + " 的 value-options 条目 "
                + valueOption
                + " 不在 global-options 内，永远不会被消费到");
      }
    }
  }

  private static void requireNoWhitespace(String field, String value) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(field + "不能为空");
    }
    for (int index = 0; index < value.length(); index++) {
      if (Character.isWhitespace(value.charAt(index))) {
        throw new IllegalArgumentException(field + "不能含空白字符: " + value);
      }
    }
  }

  /** 一次判定的结果；拒绝时 {@code reason} 非空且已净化 CR/LF。 */
  public record Decision(boolean allowed, String reason) {

    public static Decision allow() {
      return new Decision(true, null);
    }

    public static Decision deny(String reason) {
      return new Decision(false, reason);
    }
  }

  /**
   * 一个可执行文件的规则。
   *
   * @param globalOptions 允许出现在子命令<b>之前</b>的选项；条目以 {@code =} 结尾表示前缀匹配
   * @param valueOptions 需要消费后一个 token 作为取值的全局选项（如 {@code -C}），必须是 {@code globalOptions} 的子集
   * @param deniedOptions 无论位置一律先拒绝的危险选项；条目以 {@code =} 结尾表示前缀匹配
   * @param subCommands 获准子命令 → 该子命令的规则；键为大小写敏感的字面子命令名
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "确认误报：紧凑构造器已把三个选项列表折成 List.copyOf、把 subCommands 折成 Map.copyOf，"
              + "对外返回的都是不可变副本，调用方无法借访问器改到内部状态（record 访问器由编译器生成，标注只能落在类型上）。"
              + "撤销条件：改为直接保存入参可变集合。")
  public record ExecutableRule(
      List<String> globalOptions,
      List<String> valueOptions,
      List<String> deniedOptions,
      Map<String, SubCommandRule> subCommands) {

    public ExecutableRule {
      globalOptions = normalizeOptions("global-options", globalOptions, true);
      valueOptions = normalizeOptions("value-options", valueOptions, true);
      deniedOptions = normalizeOptions("denied-options", deniedOptions, true);
      if (subCommands == null) {
        subCommands = Map.of();
      }
      if (subCommands.isEmpty()) {
        throw new IllegalArgumentException("sub-commands 不能为空：没有子命令的规则会让该程序全部调用被拒");
      }
      Map<String, SubCommandRule> copy = new LinkedHashMap<>();
      for (Map.Entry<String, SubCommandRule> entry : subCommands.entrySet()) {
        String name = entry.getKey();
        requireNoWhitespace("子命令名", name);
        if (name.charAt(0) == OPTION_PREFIX) {
          throw new IllegalArgumentException("子命令名不能以 - 开头: " + name);
        }
        if (entry.getValue() == null) {
          throw new IllegalArgumentException("子命令 " + name + " 的规则不能为空");
        }
        copy.put(name, entry.getValue());
      }
      subCommands = Map.copyOf(copy);
    }

    private static List<String> normalizeOptions(
        String field, List<String> entries, boolean mustStartWithDash) {
      if (entries == null) {
        return List.of();
      }
      List<String> copy = new ArrayList<>(entries.size());
      for (String entry : entries) {
        requireNoWhitespace(field, entry);
        if (mustStartWithDash && entry.charAt(0) != OPTION_PREFIX) {
          throw new IllegalArgumentException(field + "条目必须以 - 开头: " + entry);
        }
        copy.add(entry);
      }
      return List.copyOf(copy);
    }
  }

  /**
   * 一个子命令的规则。
   *
   * @param options 子命令之后允许出现的选项；条目以 {@code =} 结尾表示前缀匹配
   * @param allowPositionals 是否允许位置参数（含 {@code --} 之后的 token）；默认 {@code false}
   */
  public record SubCommandRule(List<String> options, boolean allowPositionals) {

    public SubCommandRule {
      if (options == null) {
        options = List.of();
      } else {
        List<String> copy = new ArrayList<>(options.size());
        for (String option : options) {
          requireNoWhitespace("options", option);
          if (option.charAt(0) != OPTION_PREFIX) {
            throw new IllegalArgumentException("options 条目必须以 - 开头: " + option);
          }
          copy.add(option);
        }
        options = List.copyOf(copy);
      }
    }
  }
}
