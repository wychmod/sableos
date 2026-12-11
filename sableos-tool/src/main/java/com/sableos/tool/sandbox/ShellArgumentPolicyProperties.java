package com.sableos.tool.sandbox;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 参数级授权配置（{@code sableos.tools.shell.arguments.*}，043 的 FR-012）。
 *
 * <pre>
 * sableos:
 *   tools:
 *     shell:
 *       arguments:
 *         executables:
 *           git:
 *             global-options: ["-C", "--no-pager"]
 *             value-options: ["-C"]
 *             denied-options: ["-c", "--exec-path", "--upload-pack="]
 *             sub-commands:
 *               status:
 *                 options: ["--short", "--porcelain"]
 *               diff:
 *                 options: ["--stat", "--max-count="]
 *                 allow-positionals: true
 * </pre>
 *
 * <p><b>为什么用嵌套 Map 而不是扁平字符串</b>：一行一个「可执行文件 → 子命令 → 选项」的扁平键迟早会被拼错或漏改； 层级形态由 Spring Boot 的宽松绑定直接落到
 * record，子命令与选项的归属在 YAML 里一眼可见。
 *
 * <p><b>为什么默认空</b>：零配置必须与 043 之前的可见行为逐项等价（FR-002）。空 {@code executables} 不做任何收窄。
 *
 * <p>非法值在<b>构造期</b>快速失败（委托 {@link ShellArgumentPolicy#of}）——配错的策略若能启动，症状会延迟到某次
 * 命令被莫名拒绝才暴露，比启动失败难查得多。
 */
@ConfigurationProperties(prefix = "sableos.tools.shell.arguments")
@edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
    value = "EI_EXPOSE_REP",
    justification =
        "确认误报：紧凑构造器已把 executables 折成 unmodifiableMap(new LinkedHashMap<>(...))，"
            + "对外返回的是只读快照（Spring Boot 配置绑定本就需要读访问器）。"
            + "撤销条件：改为直接保存并返回可变的入参 Map。")
public record ShellArgumentPolicyProperties(Map<String, Executable> executables) {

  public ShellArgumentPolicyProperties {
    executables =
        (executables == null)
            ? Map.of()
            : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(executables));
  }

  /** 折成运行时不可变策略；空配置返回 {@link ShellArgumentPolicy#EMPTY}。 */
  public ShellArgumentPolicy toPolicy() {
    if (executables.isEmpty()) {
      return ShellArgumentPolicy.EMPTY;
    }
    Map<String, ShellArgumentPolicy.ExecutableRule> rules = new LinkedHashMap<>();
    for (Map.Entry<String, Executable> entry : executables.entrySet()) {
      rules.put(entry.getKey(), entry.getValue().toRule());
    }
    return ShellArgumentPolicy.of(rules);
  }

  /**
   * 一个可执行文件的配置。
   *
   * @param globalOptions 允许出现在子命令之前的选项
   * @param valueOptions 需要消费后一个 token 作为取值的全局选项
   * @param deniedOptions 无论位置一律先拒绝的危险选项
   * @param subCommands 获准子命令 → 规则
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "确认误报：紧凑构造器已把三个选项列表折成 List.copyOf、把 subCommands 折成"
              + " unmodifiableMap(new LinkedHashMap<>(...))，访问器返回的均为不可变副本。"
              + "撤销条件：改为直接保存入参可变集合。")
  public record Executable(
      List<String> globalOptions,
      List<String> valueOptions,
      List<String> deniedOptions,
      Map<String, SubCommand> subCommands) {

    public Executable {
      globalOptions = copy(globalOptions);
      valueOptions = copy(valueOptions);
      deniedOptions = copy(deniedOptions);
      subCommands =
          (subCommands == null)
              ? Map.of()
              : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(subCommands));
    }

    ShellArgumentPolicy.ExecutableRule toRule() {
      Map<String, ShellArgumentPolicy.SubCommandRule> rules = new LinkedHashMap<>();
      for (Map.Entry<String, SubCommand> entry : subCommands.entrySet()) {
        if (entry.getValue() == null) {
          throw new IllegalArgumentException("子命令 " + entry.getKey() + " 的规则不能为空");
        }
        rules.put(entry.getKey(), entry.getValue().toRule());
      }
      return new ShellArgumentPolicy.ExecutableRule(
          globalOptions, valueOptions, deniedOptions, rules);
    }

    private static List<String> copy(List<String> values) {
      return (values == null) ? List.of() : List.copyOf(values);
    }
  }

  /**
   * 一个子命令的配置。
   *
   * @param options 子命令之后允许出现的选项；条目以 {@code =} 结尾表示前缀匹配
   * @param allowPositionals 是否允许位置参数，默认 {@code false}
   */
  public record SubCommand(List<String> options, Boolean allowPositionals) {

    public SubCommand {
      options = (options == null) ? List.of() : List.copyOf(options);
    }

    ShellArgumentPolicy.SubCommandRule toRule() {
      // 包装类型：零配置部署下 record 的原始 boolean 会被绑成 false（027 踩过，见 AGENTS §10-C）。
      return new ShellArgumentPolicy.SubCommandRule(options, Boolean.TRUE.equals(allowPositionals));
    }
  }
}
