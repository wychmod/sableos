package com.sableos.core.delegation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 052：调查类工单模板与摘要结构化收口的纯函数行为。 */
class DelegationTaskTemplateTest {

  @Test
  @DisplayName("模板是追加：原文逐字保留在前，三个标题齐全")
  void templateAppendsWithoutRewritingPrompt() {
    String prompt = "调查启动入口：先看 ServeCommand，再看 boot 主类。";
    String applied = DelegationTaskTemplate.apply(prompt);

    assertThat(applied).startsWith(prompt);
    assertThat(applied).contains("## 结论").contains("## 依据").contains("## 未验证项");
    // 追加段必须明确要求「只查过配置 / 源码的写未实跑」，否则子运行会虚报。
    assertThat(applied).contains("未实跑");
    assertThat(applied).contains("路径:行号");
  }

  @Test
  @DisplayName("空指令：只返回模板本身，不产生前导空行")
  void blankPromptReturnsInstructionOnly() {
    assertThat(DelegationTaskTemplate.apply(null)).isEqualTo(DelegationTaskTemplate.INSTRUCTION);
    assertThat(DelegationTaskTemplate.apply("  ")).isEqualTo(DelegationTaskTemplate.INSTRUCTION);
  }
}
