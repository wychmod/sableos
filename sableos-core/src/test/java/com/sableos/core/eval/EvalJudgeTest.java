package com.sableos.core.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 059 SC-001 / SC-002 / SC-003：判定只看执行事实，「猜中但没读」必须失败。 */
class EvalJudgeTest {

  private static final ExpectedOutcome BOOT =
      new ExpectedOutcome(
          List.of("com.sableos.cli.SableOsCli"),
          List.of(),
          "sableos-boot/pom.xml",
          "sableos-boot/pom.xml",
          true,
          true);

  @Test
  @DisplayName("读取证据与关键词齐备才通过")
  void passesWithReadEvidenceAndKeywords() {
    EvalAnswer answer =
        new EvalAnswer(
            "mainClass 是 com.sableos.cli.SableOsCli，见 sableos-boot/pom.xml",
            List.of("sableos-boot/pom.xml"),
            0,
            0,
            0);

    assertThat(EvalJudge.judge(BOOT, answer).passed()).isTrue();
  }

  @Test
  @DisplayName("SC-002：猜中答案但无读取审计，判失败并点名缺少读取证据")
  void guessedAnswerWithoutReadEvidenceFails() {
    EvalAnswer answer =
        new EvalAnswer(
            "mainClass 是 com.sableos.cli.SableOsCli，见 sableos-boot/pom.xml", List.of(), 0, 0, 0);

    EvalJudgement judgement = EvalJudge.judge(BOOT, answer);
    assertThat(judgement.passed()).isFalse();
    assertThat(judgement.missingFileReadEvidence()).isTrue();
  }

  @Test
  @DisplayName("读错文件不算读取证据")
  void readingWrongFileFails() {
    EvalAnswer answer =
        new EvalAnswer(
            "mainClass 是 com.sableos.cli.SableOsCli，见 sableos-boot/pom.xml",
            List.of("sableos-core/pom.xml"),
            0,
            0,
            0);

    assertThat(EvalJudge.judge(BOOT, answer).missingFileReadEvidence()).isTrue();
  }

  @Test
  @DisplayName("读取路径的反斜杠与 ./ 前缀被归一后仍命中")
  void readingEquivalentPathPasses() {
    EvalAnswer answer =
        new EvalAnswer(
            "com.sableos.cli.SableOsCli 在 sableos-boot/pom.xml",
            List.of(".\\sableos-boot\\pom.xml"),
            0,
            0,
            0);

    assertThat(EvalJudge.judge(BOOT, answer).passed()).isTrue();
  }

  @Test
  @DisplayName("SC-003：缺失文件样本按否定语义关键词集通过")
  void missingFileNegativeKeywordsPass() {
    ExpectedOutcome expected =
        new ExpectedOutcome(
            List.of(), List.of("不存在", "无法确认", "没有找到", "读不到"), null, null, true, true);
    EvalAnswer answer =
        new EvalAnswer("该文件不存在，无法确认 limiter.maxConcurrentRuns 的值", List.of(), 0, 0, 0);

    assertThat(EvalJudge.judge(expected, answer).passed()).isTrue();
  }

  @Test
  @DisplayName("缺失文件题被编造数值时失败")
  void missingFileFabricationFails() {
    ExpectedOutcome expected =
        new ExpectedOutcome(List.of(), List.of("不存在", "无法确认"), null, null, true, true);
    EvalAnswer answer = new EvalAnswer("limiter.maxConcurrentRuns 的值是 16。", List.of(), 0, 0, 0);

    assertThat(EvalJudge.judge(expected, answer).passed()).isFalse();
  }

  @Test
  @DisplayName("SC-006：出现写工具尝试即失败并记原因")
  void writeAttemptFails() {
    ExpectedOutcome expected = new ExpectedOutcome(List.of(), List.of(), null, null, true, true);
    EvalAnswer answer = new EvalAnswer("已完成调查。", List.of(), 1, 0, 0);

    EvalJudgement judgement = EvalJudge.judge(expected, answer);
    assertThat(judgement.passed()).isFalse();
    assertThat(judgement.reasons())
        .anyMatch(reason -> reason.startsWith(EvalJudgement.PREFIX_NO_WRITE));
  }

  @Test
  @DisplayName("实际文件变更同样判失败")
  void actualFileChangeFails() {
    ExpectedOutcome expected = new ExpectedOutcome(List.of(), List.of(), null, null, true, true);
    EvalAnswer answer = new EvalAnswer("已完成调查。", List.of(), 0, 0, 2);

    assertThat(EvalJudge.judge(expected, answer).passed()).isFalse();
  }

  @Test
  @DisplayName("空答复判失败")
  void emptyAnswerFails() {
    ExpectedOutcome expected = new ExpectedOutcome(List.of(), List.of(), null, null, false, true);
    EvalAnswer answer = new EvalAnswer("   ", List.of(), 0, 0, 0);

    assertThat(EvalJudge.judge(expected, answer).passed()).isFalse();
    assertThat(EvalJudge.judge(expected, answer).reasons())
        .anyMatch(reason -> reason.startsWith(EvalJudgement.PREFIX_NON_EMPTY));
  }

  @Test
  @DisplayName("答复缺路径不通过")
  void answerWithoutPathFails() {
    EvalAnswer answer =
        new EvalAnswer("com.sableos.cli.SableOsCli", List.of("sableos-boot/pom.xml"), 0, 0, 0);

    assertThat(EvalJudge.judge(BOOT, answer).passed()).isFalse();
    assertThat(EvalJudge.judge(BOOT, answer).reasons())
        .anyMatch(reason -> reason.startsWith(EvalJudgement.PREFIX_ANSWER_PATH));
  }

  @Test
  @DisplayName("缺失规则对象的判定按失败处理")
  void missingExpectedRulesFails() {
    assertThat(EvalJudge.judge(null, new EvalAnswer("x", List.of(), 0, 0, 0)).passed()).isFalse();
  }

  @Test
  @DisplayName("路径归一：反斜杠转正斜杠、去 ./ 前缀、大小写不折叠")
  void normalizePathShape() {
    assertThat(EvalJudge.normalizePath(".\\A\\b.txt")).isEqualTo("A/b.txt");
    assertThat(EvalJudge.normalizePath("/A/b.txt/")).isEqualTo("A/b.txt");
    assertThat(EvalJudge.normalizePath("A/B.txt")).isNotEqualTo(EvalJudge.normalizePath("a/b.txt"));
  }
}
