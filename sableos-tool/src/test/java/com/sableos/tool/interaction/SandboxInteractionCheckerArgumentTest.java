package com.sableos.tool.interaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.notify.NotifyChannelStore;
import com.sableos.core.notify.NotifyChannelView;
import com.sableos.tool.sandbox.SandboxViolationException;
import com.sableos.tool.sandbox.ShellArgumentPolicy;
import com.sableos.tool.sandbox.WhitelistPolicy;
import com.sableos.tool.sandbox.WhitelistSandbox;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 043：022 的「批准后执行前沙箱预检」必须和正式执行一样过参数策略。
 *
 * <p>否则「人工批准」会变成绕过参数级授权的通道——审批人看到的是目标摘要，执行侧却按未收窄的程序白名单放行。
 * 本类钉住：同一份程序白名单下，获准参数放行、未获准参数在<b>派发之前</b>被拒。
 */
class SandboxInteractionCheckerArgumentTest {

  private static final ShellArgumentPolicy POLICY =
      ShellArgumentPolicy.of(
          Map.of(
              "git",
              new ShellArgumentPolicy.ExecutableRule(
                  List.of(),
                  List.of(),
                  List.of("-c", "--upload-pack="),
                  Map.of(
                      "status",
                      new ShellArgumentPolicy.SubCommandRule(List.of("--short"), false)))));

  private static final ResolvedTarget TARGET =
      new ResolvedTarget("shell", "git", "git", "exec:abc", "params:abc", "git status", false);

  @Test
  @DisplayName("获准参数_预检放行")
  void allowedArguments_passPrecheck() {
    assertThatCode(
            () -> checker().verifyBeforeDispatch("shell", arguments("status", "--short"), TARGET))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("未获准参数_预检拒绝（审批不是绕过参数策略的通道）")
  void unallowedArguments_deniedBeforeDispatch() {
    assertThatCode(() -> checker().verifyBeforeDispatch("shell", arguments("push"), TARGET))
        .isInstanceOf(SandboxViolationException.class)
        .hasMessageContaining("参数策略拒绝");
  }

  @Test
  @DisplayName("危险选项_预检拒绝")
  void dangerousOption_deniedBeforeDispatch() {
    assertThatCode(
            () ->
                checker()
                    .verifyBeforeDispatch("shell", arguments("status", "--upload-pack=x"), TARGET))
        .isInstanceOf(SandboxViolationException.class)
        .hasMessageContaining("危险选项");
  }

  @Test
  @DisplayName("非 shell 工具_预检仍只按自己的动作类型校验，参数策略不参与")
  void nonShellTool_unaffected() {
    // 本夹具的程序白名单只放行 git、没有任何文件路径：write_file 的拒绝来自 FILE_WRITE 校验（24 节），
    // 而不是参数策略——断言消息里没有「参数策略」即可区分两条路径。
    com.sableos.tool.sandbox.SandboxViolationException denied =
        org.junit.jupiter.api.Assertions.assertThrows(
            com.sableos.tool.sandbox.SandboxViolationException.class,
            () ->
                checker()
                    .verifyBeforeDispatch("write_file", "{\"path\":\"whatever.txt\"}", TARGET));

    assertThat(denied.getMessage()).contains("路径不在白名单内").doesNotContain("参数策略");
  }

  // ---------- 夹具 ----------

  private static SandboxInteractionChecker checker() {
    WhitelistSandbox sandbox =
        WhitelistSandbox.withPolicy(new WhitelistPolicy(List.of(), Set.of("git"), List.of()));
    sandbox.installShellArguments(POLICY);
    return new SandboxInteractionChecker(sandbox, emptyChannelStore());
  }

  private static String arguments(String... argv) {
    StringBuilder builder = new StringBuilder("{\"executable\":\"git\",\"arguments\":[");
    for (int index = 0; index < argv.length; index++) {
      if (index > 0) {
        builder.append(',');
      }
      builder.append('"').append(argv[index]).append('"');
    }
    return builder.append("]}").toString();
  }

  private static NotifyChannelStore emptyChannelStore() {
    return new NotifyChannelStore() {
      @Override
      public List<NotifyChannelView> list() {
        return List.of();
      }

      @Override
      public Optional<NotifyChannelView> find(String name) {
        return Optional.empty();
      }

      @Override
      public void save(NotifyChannelView channel) {
        throw new UnsupportedOperationException();
      }

      @Override
      public boolean delete(String name) {
        throw new UnsupportedOperationException();
      }
    };
  }
}
