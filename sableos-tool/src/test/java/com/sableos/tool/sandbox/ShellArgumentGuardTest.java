package com.sableos.tool.sandbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.tool.ToolPreExecutionGuard;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 043 守卫：从工具入参取 executable + arguments，套用参数策略，并给出带原因码的拒绝理由。
 *
 * <p>拒绝理由要能直接落 {@code tool_invocations.error_message}：前缀是可 grep 的原因码，其后是点明 token 的人话。
 */
class ShellArgumentGuardTest {

  private static final ShellArgumentGuard GUARD = new ShellArgumentGuard(gitPolicy());

  @Test
  @DisplayName("获准参数_放行")
  void allowedArguments_pass() {
    ToolPreExecutionGuard.Decision decision =
        GUARD.check("shell", "{\"executable\":\"git\",\"arguments\":[\"status\",\"--short\"]}");

    assertThat(decision.allowed()).isTrue();
    assertThat(decision.reason()).isNull();
  }

  @Test
  @DisplayName("未获准子命令_拒绝且带 ARGUMENT_POLICY 原因码与可读原因")
  void unallowedSubCommand_deniedWithReadableReason() {
    ToolPreExecutionGuard.Decision decision =
        GUARD.check("shell", "{\"executable\":\"git\",\"arguments\":[\"push\"]}");

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.reason()).startsWith(ShellArgumentGuard.REASON_CODE);
    assertThat(decision.reason()).contains("git").contains("push");
  }

  @Test
  @DisplayName("危险选项_拒绝")
  void dangerousOption_denied() {
    ToolPreExecutionGuard.Decision decision =
        GUARD.check("shell", "{\"executable\":\"git\",\"arguments\":[\"status\",\"-c\"]}");

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.reason()).contains("危险选项");
  }

  @Test
  @DisplayName("非 shell 工具_一律放行（参数策略是 Shell argv 专属）")
  void nonShellTool_isAllowed() {
    assertThat(GUARD.check("write_file", "{\"path\":\"/etc/passwd\"}").allowed()).isTrue();
    assertThat(GUARD.check("http_post", "{\"url\":\"https://x\"}").allowed()).isTrue();
  }

  @Test
  @DisplayName("旧形态 command 字段_同样参与判定")
  void legacyCommandField_isChecked() {
    ToolPreExecutionGuard.Decision decision =
        GUARD.check("shell_exec", "{\"command\":\"git\",\"arguments\":[\"push\"]}");

    assertThat(decision.allowed()).isFalse();
  }

  @Test
  @DisplayName("入参缺 executable / 非法 JSON_不拦截（交回工具与 037 的入参校验）")
  void malformedArguments_doNotBlock() {
    assertThat(GUARD.check("shell", "{}").allowed()).isTrue();
    assertThat(GUARD.check("shell", "not-json").allowed()).isTrue();
    assertThat(GUARD.check("shell", null).allowed()).isTrue();
  }

  @Test
  @DisplayName("未登记的可执行文件_放行（只收窄不放大）")
  void unregisteredExecutable_isAllowed() {
    assertThat(GUARD.check("shell", "{\"executable\":\"ls\",\"arguments\":[\"-la\"]}").allowed())
        .isTrue();
  }

  @Test
  @DisplayName("executable 字段带空白形态时按首 token 取策略键（与沙箱同源，两层结论一致）")
  void executableWithArguments_usesFirstToken() {
    // 沙箱侧同样取首 token，若守卫用原样字段，这条就会被误判成"未登记 → 放行"。
    ToolPreExecutionGuard.Decision decision =
        GUARD.check("shell", "{\"executable\":\"git status\",\"arguments\":[\"push\"]}");

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.reason()).contains("push");
  }

  private static ShellArgumentPolicy gitPolicy() {
    return ShellArgumentPolicy.of(
        Map.of(
            "git",
            new ShellArgumentPolicy.ExecutableRule(
                List.of("-C"),
                List.of("-C"),
                List.of("-c", "--exec-path", "--upload-pack="),
                Map.of(
                    "status", new ShellArgumentPolicy.SubCommandRule(List.of("--short"), false)))));
  }
}
