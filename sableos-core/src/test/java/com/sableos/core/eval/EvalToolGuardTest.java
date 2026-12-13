package com.sableos.core.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import com.sableos.core.tool.ToolPreExecutionGuard;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 059 FR-007 / SC-006：评测运行里副作用类工具无条件拒绝，其它运行零影响。 */
class EvalToolGuardTest {

  private final EvalToolGuard guard = new EvalToolGuard();

  @Test
  @DisplayName("评测运行：写 / 外发 / Shell 一律拒绝并带固定前缀")
  void deniesSideEffectToolsDuringEval() {
    try (RunContext.Scope ignored = RunContext.open(context("eval"))) {
      for (String tool :
          new String[] {"write_file", "edit_file", "multi_edit", "shell", "notify", "http_post"}) {
        ToolPreExecutionGuard.Decision decision = guard.check(tool, "{}");
        assertThat(decision.allowed()).as(tool).isFalse();
        assertThat(decision.reason()).as(tool).startsWith(EvalToolGuard.REASON_CODE);
      }
    }
  }

  @Test
  @DisplayName("评测运行：只读工具放行")
  void allowsReadOnlyToolsDuringEval() {
    try (RunContext.Scope ignored = RunContext.open(context("eval"))) {
      for (String tool : new String[] {"read_file", "list_dir", "grep", "glob", "http_get"}) {
        assertThat(guard.check(tool, "{}").allowed()).as(tool).isTrue();
      }
    }
  }

  @Test
  @DisplayName("非评测运行：守卫零影响（试跑 / 普通都放行）")
  void allowsEverythingOutsideEval() {
    try (RunContext.Scope ignored = RunContext.open(context("web_preflight"))) {
      assertThat(guard.check("write_file", "{}").allowed()).isTrue();
    }
    try (RunContext.Scope ignored = RunContext.open(context("cli_run"))) {
      assertThat(guard.check("shell", "{}").allowed()).isTrue();
    }
  }

  @Test
  @DisplayName("没有运行上下文时放行（守卫不改变既有语义）")
  void allowsWhenNoRunContext() {
    assertThat(guard.check("write_file", "{}").allowed()).isTrue();
  }

  private static RunContext context(String entryPoint) {
    return new RunContext(
        "run-1",
        null,
        "session-1",
        entryPoint,
        RunMode.PREFLIGHT,
        null,
        new CancellationToken(),
        null);
  }
}
