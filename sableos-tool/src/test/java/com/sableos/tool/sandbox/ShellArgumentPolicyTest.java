package com.sableos.tool.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 043 参数级策略的行为基线：获准 / 未获准 / 危险选项 / 顺序规则 / 终止符 / 向后兼容。
 *
 * <p>每个用例都按住 spec 的一条 FR；拒绝断言不仅看 {@code allowed=false}，还看理由里有没有点明违规 token—— 「拒绝了但说不清为什么」在运维现场等于没拒绝。
 */
class ShellArgumentPolicyTest {

  /** 只读仓库的参考策略：status / diff / log 获准，push / clean 未登记。 */
  private static final ShellArgumentPolicy GIT =
      ShellArgumentPolicy.of(
          Map.of(
              "git",
              new ShellArgumentPolicy.ExecutableRule(
                  List.of("-C", "--no-pager"),
                  List.of("-C"),
                  List.of("-c", "--exec-path", "--upload-pack="),
                  Map.of(
                      "status",
                          new ShellArgumentPolicy.SubCommandRule(
                              List.of("--short", "--porcelain", "-s"), false),
                      "diff",
                          new ShellArgumentPolicy.SubCommandRule(
                              List.of("--stat", "--name-only", "--max-count="), true),
                      "log", new ShellArgumentPolicy.SubCommandRule(List.of("--oneline"), true)))));

  // ---------- FR-002：只收窄不放大 ----------

  @Test
  @DisplayName("未登记的可执行文件_保持原行为（程序白名单通过即放行）")
  void unregisteredExecutable_isAllowed() {
    assertThat(GIT.check("ls", List.of("-la", "/")).allowed()).isTrue();
    assertThat(ShellArgumentPolicy.EMPTY.check("git", List.of("push", "origin", "main")).allowed())
        .as("空策略 = 完全不收紧，不是 deny-all")
        .isTrue();
  }

  // ---------- FR-003：子命令是首个非选项 token ----------

  @Test
  @DisplayName("获准子命令_放行")
  void allowedSubCommand_passes() {
    assertThat(GIT.check("git", List.of("status", "--short")).allowed()).isTrue();
    assertThat(GIT.check("git", List.of("status")).allowed()).isTrue();
  }

  @Test
  @DisplayName("未获准子命令_拒绝且点名 token")
  void unallowedSubCommand_isDenied() {
    ShellArgumentPolicy.Decision decision = GIT.check("git", List.of("push", "origin", "main"));

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.reason()).startsWith(ShellArgumentPolicy.REASON_PREFIX).contains("push");
  }

  @Test
  @DisplayName("子命令大小写敏感：STATUS 不等于 status")
  void subCommandIsCaseSensitive() {
    ShellArgumentPolicy.Decision decision = GIT.check("git", List.of("STATUS"));

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.reason()).contains("STATUS");
  }

  @Test
  @DisplayName("缺少子命令_拒绝")
  void missingSubCommand_isDenied() {
    ShellArgumentPolicy.Decision decision = GIT.check("git", List.of());

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.reason()).contains("缺少子命令");
  }

  // ---------- FR-004：选项白名单与前缀 ----------

  @Test
  @DisplayName("子命令选项_精确匹配放行、未登记选项拒绝")
  void subCommandOptions_exactMatch() {
    assertThat(GIT.check("git", List.of("status", "--short")).allowed()).isTrue();

    ShellArgumentPolicy.Decision denied = GIT.check("git", List.of("status", "--long"));
    assertThat(denied.allowed()).isFalse();
    assertThat(denied.reason()).contains("--long");
  }

  @Test
  @DisplayName("以 = 结尾的条目按前缀匹配（--max-count= 命中 --max-count=10）")
  void prefixEntry_matchesValueForm() {
    assertThat(GIT.check("git", List.of("diff", "--max-count=10")).allowed()).isTrue();

    ShellArgumentPolicy.Decision denied = GIT.check("git", List.of("diff", "--max-count10"));
    assertThat(denied.allowed()).as("前缀条目必须带 = 边界，否则 --max-count10 会被误放行").isFalse();
  }

  @Test
  @DisplayName("选项名不做缩写展开：--stat 不接受 --sta")
  void optionAbbreviation_isNotExpanded() {
    assertThat(GIT.check("git", List.of("diff", "--stat")).allowed()).isTrue();
    assertThat(GIT.check("git", List.of("diff", "--sta")).allowed()).isFalse();
  }

  // ---------- FR-005：危险选项优先于白名单 ----------

  @Test
  @DisplayName("危险选项 -c / --exec-path / --upload-pack= 一律拒绝，理由点明危险选项")
  void dangerousOptions_areDeniedEvenIfLooksHarmless() {
    for (List<String> argv :
        List.of(
            List.of("status", "-c"),
            List.of("status", "--exec-path=/tmp/evil"),
            List.of("diff", "--upload-pack=git://evil/x"))) {
      ShellArgumentPolicy.Decision decision = GIT.check("git", argv);
      assertThat(decision.allowed()).as("危险选项必须拒绝: %s", argv).isFalse();
      assertThat(decision.reason()).contains("危险选项");
    }
  }

  @Test
  @DisplayName("危险选项即使被登记进获准选项也仍然拒绝")
  void dangerousOption_winsOverAllowList() {
    ShellArgumentPolicy permissive =
        ShellArgumentPolicy.of(
            Map.of(
                "git",
                new ShellArgumentPolicy.ExecutableRule(
                    List.of("-c"),
                    List.of(),
                    List.of("-c"),
                    Map.of(
                        "status", new ShellArgumentPolicy.SubCommandRule(List.of("-c"), false)))));

    ShellArgumentPolicy.Decision decision = permissive.check("git", List.of("status", "-c"));

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.reason()).contains("危险选项");
  }

  @Test
  @DisplayName("危险选项在子命令之前也被拦下")
  void dangerousOption_beforeSubCommandIsDenied() {
    ShellArgumentPolicy.Decision decision =
        GIT.check("git", List.of("-c", "core.sshCommand=x", "status"));

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.reason()).contains("危险选项").contains("-c");
  }

  // ---------- FR-006：全局选项与顺序 ----------

  @Test
  @DisplayName("git -C <path> status 放行（全局选项及其取值消费正确）")
  void globalOptionWithValue_beforeSubCommandPasses() {
    assertThat(GIT.check("git", List.of("-C", "/repo", "status")).allowed()).isTrue();
    assertThat(GIT.check("git", List.of("--no-pager", "log", "--oneline")).allowed()).isTrue();
  }

  @Test
  @DisplayName("全局选项出现在子命令之后_拒绝且说明位置规则")
  void globalOption_afterSubCommandIsDenied() {
    ShellArgumentPolicy.Decision decision = GIT.check("git", List.of("status", "-C", "/repo"));

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.reason()).contains("status").contains("-C");
    // 049（N-1）：理由必须点明「全局选项必须位于子命令之前」，不能只写「未获准选项」——
    // 后者会让运维去改 global-options，而它本来就登记过，真正的问题是位置。
    assertThat(decision.reason()).contains("全局选项").contains("必须位于子命令").contains("之前");
    assertThat(decision.reason()).as("不能退化成「未获准选项」的理由").doesNotContain("未获准选项");
  }

  @Test
  @DisplayName("子命令之前的非全局选项_拒绝")
  void unknownOptionBeforeSubCommand_isDenied() {
    ShellArgumentPolicy.Decision decision = GIT.check("git", List.of("--git-dir=/x", "status"));

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.reason()).contains("全局选项").contains("--git-dir=/x");
  }

  @Test
  @DisplayName("取值型选项缺取值_拒绝（不会把下一个 token 当成子命令）")
  void valueOptionMissingValue_isDenied() {
    ShellArgumentPolicy.Decision decision = GIT.check("git", List.of("status", "-C"));

    assertThat(decision.allowed()).as("子命令之后的取值型全局选项同样拒绝（位置规则，见 N-1）").isFalse();

    ShellArgumentPolicy.Decision trailing = GIT.check("git", List.of("-C"));
    assertThat(trailing.allowed()).isFalse();
    assertThat(trailing.reason()).contains("缺少取值");
  }

  // ---------- FR-007：位置参数与 -- 终止符 ----------

  @Test
  @DisplayName("allow-positionals=false 时位置参数被拒；true 时放行")
  void positionalArguments_followSwitch() {
    assertThat(GIT.check("git", List.of("status", "README.md")).allowed()).isFalse();
    assertThat(GIT.check("git", List.of("diff", "src/Main.java")).allowed()).isTrue();
  }

  @Test
  @DisplayName("-- 之后的 token 一律按位置参数：两种开关各验一次")
  void terminator_treatsRestAsPositional() {
    assertThat(GIT.check("git", List.of("diff", "--", "path/to/file")).allowed()).isTrue();

    ShellArgumentPolicy.Decision denied = GIT.check("git", List.of("status", "--", "path"));
    assertThat(denied.allowed()).isFalse();
    assertThat(denied.reason()).contains("status").contains("位置参数");
  }

  @Test
  @DisplayName("-- 之前没有子命令_拒绝（终止符不能用来跳过子命令判定）")
  void terminatorWithoutSubCommand_isDenied() {
    ShellArgumentPolicy.Decision decision = GIT.check("git", List.of("--", "status"));

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.reason()).contains("终止符");
  }

  @Test
  @DisplayName("裸 - 视为位置参数而不是选项")
  void loneDash_isPositional() {
    assertThat(GIT.check("git", List.of("diff", "-")).allowed()).as("diff 允许位置参数，故裸 - 放行").isTrue();
    assertThat(GIT.check("git", List.of("status", "-")).allowed()).isFalse();
  }

  // ---------- FR-011：配置期校验 ----------

  @Test
  @DisplayName("非法配置在构造期失败：空子命令名 / 以 - 开头 / 空白选项 / value 不在 global")
  void invalidConfiguration_failsFast() {
    assertThatThrownBy(
            () ->
                ShellArgumentPolicy.of(
                    Map.of(
                        "git",
                        new ShellArgumentPolicy.ExecutableRule(
                            List.of(), List.of(), List.of(), Map.of("", rule())))))
        .isInstanceOf(IllegalArgumentException.class);

    assertThatThrownBy(
            () ->
                ShellArgumentPolicy.of(
                    Map.of(
                        "git",
                        new ShellArgumentPolicy.ExecutableRule(
                            List.of(), List.of(), List.of(), Map.of("--flag", rule())))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("- 开头");

    assertThatThrownBy(
            () ->
                ShellArgumentPolicy.of(
                    Map.of(
                        "git",
                        new ShellArgumentPolicy.ExecutableRule(
                            List.of(),
                            List.of(),
                            List.of(),
                            Map.of("status", rule(List.of("a b")))))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("空白");

    assertThatThrownBy(
            () ->
                ShellArgumentPolicy.of(
                    Map.of(
                        "git",
                        new ShellArgumentPolicy.ExecutableRule(
                            List.of("-C"), List.of("-c"), List.of(), Map.of("status", rule())))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("value-options");

    assertThatThrownBy(
            () ->
                ShellArgumentPolicy.of(
                    Map.of(
                        "git",
                        new ShellArgumentPolicy.ExecutableRule(
                            List.of(), List.of(), List.of(), Map.of()))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("sub-commands");
  }

  @Test
  @DisplayName("拒绝原因里的 token 已净化 CR/LF（会落审计与日志）")
  void reasonSanitizesCrlf() {
    ShellArgumentPolicy.Decision decision = GIT.check("git", List.of("push\nfake-log-line"));

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.reason()).doesNotContain("\n");
  }

  private static ShellArgumentPolicy.SubCommandRule rule() {
    return new ShellArgumentPolicy.SubCommandRule(List.of(), false);
  }

  private static ShellArgumentPolicy.SubCommandRule rule(List<String> options) {
    return new ShellArgumentPolicy.SubCommandRule(options, false);
  }
}
