package com.sableos.core.delegation;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.security.SensitiveDataSanitizer;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 052：摘要三段收口——齐全、缺段标注、超限折叠依据、脱敏后判结构。 */
class DelegationResultSummaryTest {

  private static final String CHILD_SESSION = "web:u1:agent:wo-wo_abc";
  private static final String COMPLETE =
      "调查完成。\n\n"
          + "## 结论\n启动入口在 ServeCommand.run。\n\n"
          + "## 依据\n- ServeCommand.java:88\n- SableOsApplication.java:12（未实跑）\n\n"
          + "## 未验证项\n- 未实际启动进程，环境变量未验证。";

  @Test
  @DisplayName("子运行按模板回传：三段齐全且正文原样保留")
  void completeReplyKeepsAllThreeSections() {
    String summary = DelegationResultSummary.render(COMPLETE, CHILD_SESSION, 1024);

    assertThat(summary).contains("## 结论").contains("启动入口在 ServeCommand.run");
    assertThat(summary).contains("## 依据").contains("ServeCommand.java:88");
    assertThat(summary).contains("## 未验证项").contains("未实际启动进程");
    assertThat(summary).doesNotContain(DelegationResultSummary.MISSING_EVIDENCE);
  }

  @Test
  @DisplayName("子运行乱答：三段全部标缺失，而不是静默省略")
  void unstructuredReplyMarksAllSectionsMissing() {
    String summary = DelegationResultSummary.render("我觉得大概能跑起来吧。", CHILD_SESSION, 1024);

    assertThat(summary).contains(DelegationResultSummary.MISSING_EVIDENCE);
    assertThat(summary).contains(DelegationResultSummary.MISSING_UNVERIFIED);
    // 无标题时把整段答复放进「结论」，不丢信息。
    assertThat(summary).contains("我觉得大概能跑起来吧。");
  }

  @Test
  @DisplayName("只缺依据段：其余两段保留，缺失处有明确标注")
  void missingEvidenceIsAnnotatedWithoutDroppingOtherSections() {
    String reply = "## 结论\n可以直接复用。\n\n## 未验证项\n需要人复核依赖版本。";
    String summary = DelegationResultSummary.render(reply, CHILD_SESSION, 1024);

    assertThat(summary).contains(DelegationResultSummary.MISSING_EVIDENCE);
    assertThat(summary).contains("可以直接复用");
    assertThat(summary).contains("需要人复核依赖版本");
  }

  @Test
  @DisplayName("上限极小：保留结论与未验证项，依据折叠为子会话回查，总长不超过上限")
  void tinyLimitFoldsEvidenceAndKeepsConclusionAndUnverified() {
    String summary = DelegationResultSummary.render(COMPLETE, CHILD_SESSION, 120);

    assertThat(summary.length()).isLessThanOrEqualTo(120);
    assertThat(summary).contains("## 结论").contains("## 未验证项");
    assertThat(summary).contains(DelegationResultSummary.EVIDENCE_FOLD_PREFIX + CHILD_SESSION);
    // 折叠后不应再带任何行号依据。
    assertThat(summary).doesNotContain("ServeCommand.java:88");
  }

  @Test
  @DisplayName("上限不足以容纳折叠提示时仍硬保证长度上限")
  void extremeLimitStillRespectsLengthBound() {
    String summary = DelegationResultSummary.render(COMPLETE, CHILD_SESSION, 40);
    assertThat(summary.length()).isLessThanOrEqualTo(40);
  }

  @Test
  @DisplayName("脱敏后判结构：凭据被替换不会让「依据」段被误判缺失")
  void structureIsJudgedAfterRedaction() {
    SensitiveDataSanitizer sanitizer = new SensitiveDataSanitizer(List.of());
    String raw = "## 结论\n配置可启动。\n\n## 依据\napplication.yaml:160 password=hunter2\n\n## 未验证项\n无";
    String sanitized = sanitizer.sanitize(raw).text();
    String summary = DelegationResultSummary.render(sanitized, CHILD_SESSION, 1024);

    assertThat(sanitized).contains(SensitiveDataSanitizer.REDACTED);
    assertThat(summary).contains("## 依据");
    assertThat(summary).doesNotContain(DelegationResultSummary.MISSING_EVIDENCE);
    assertThat(summary).doesNotContain("hunter2");
  }

  @Test
  @DisplayName("空答复：返回空串，不产生只有标题的空壳")
  void blankReplyYieldsEmptySummary() {
    assertThat(DelegationResultSummary.render("", CHILD_SESSION, 1024)).isEmpty();
    assertThat(DelegationResultSummary.render(null, CHILD_SESSION, 1024)).isEmpty();
  }
}
