package com.sableos.core.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 059 FR-008：提示词 / 工具配置指纹稳定可复现。 */
class EvalFingerprintsTest {

  @Test
  @DisplayName("同一输入得到同一指纹，改题面即变化")
  void promptFingerprintChangesWithPrompt() {
    EvalQuestion a = question("q", "请读取 A");
    EvalQuestion b = question("q", "请读取 B");

    String fa = EvalFingerprints.questionFingerprint("suite@1", "sys", a);
    String fb = EvalFingerprints.questionFingerprint("suite@1", "sys", b);
    String repeat = EvalFingerprints.questionFingerprint("suite@1", "sys", a);

    assertThat(fa).isEqualTo(repeat).hasSize(16);
    assertThat(fa).isNotEqualTo(fb);
  }

  @Test
  @DisplayName("改 system prompt 也会变指纹")
  void promptFingerprintChangesWithSystemPrompt() {
    EvalQuestion q = question("q", "题面");

    assertThat(EvalFingerprints.questionFingerprint("suite@1", "sys-a", q))
        .isNotEqualTo(EvalFingerprints.questionFingerprint("suite@1", "sys-b", q));
  }

  @Test
  @DisplayName("工具配置指纹与顺序无关")
  void toolConfigFingerprintIgnoresOrder() {
    assertThat(EvalFingerprints.toolConfigFingerprint(List.of("read_file", "grep")))
        .isEqualTo(EvalFingerprints.toolConfigFingerprint(List.of("grep", "read_file")));
  }

  @Test
  @DisplayName("改工具集即改工具指纹")
  void toolConfigFingerprintChangesWithTools() {
    assertThat(EvalFingerprints.toolConfigFingerprint(List.of("read_file")))
        .isNotEqualTo(EvalFingerprints.toolConfigFingerprint(List.of("read_file", "write_file")));
  }

  @Test
  @DisplayName("整集指纹随任一题变化")
  void suiteFingerprintCoversAllQuestions() {
    EvalQuestion a = question("a", "A");
    EvalQuestion b = question("b", "B");
    String first = EvalFingerprints.suitePromptFingerprint("suite@1", "sys", List.of(a, b));
    String changed =
        EvalFingerprints.suitePromptFingerprint("suite@1", "sys", List.of(a, question("b", "B2")));

    assertThat(first).isNotEqualTo(changed);
  }

  @Test
  @DisplayName("内容 SHA-256 为 64 位小写 hex 且对同一字节稳定")
  void sha256IsStable() {
    String one = EvalFingerprints.sha256("abc".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    String two = EvalFingerprints.sha256("abc".getBytes(java.nio.charset.StandardCharsets.UTF_8));

    assertThat(one).isEqualTo(two).hasSize(64);
    assertThat(one).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
  }

  private static EvalQuestion question(String id, String prompt) {
    return new EvalQuestion(
        id,
        id,
        prompt,
        "",
        List.of("read_file"),
        List.of(),
        new ExpectedOutcome(List.of(), List.of(), null, null, false, false),
        null,
        EvalQuestion.DEFAULT_TIMEOUT_MS);
  }
}
