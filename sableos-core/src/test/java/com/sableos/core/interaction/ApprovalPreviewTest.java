package com.sableos.core.interaction;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.filechange.UnifiedDiffGenerator;
import com.sableos.core.security.SensitiveDataSanitizer;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 042 / FR-007 ~ FR-010：审批 diff 预览的「生成 + 截断 + 脱敏 + 指纹一致」。
 *
 * <p>四个断言分别对应四件可能静默出错的事：预览看不见增删行、超限预览没有截断提示、凭据原样进预览、 预览的指纹与 025 审批绑定串的 {@code #diffSha256}
 * 对不上（那会让「审批人看到的 diff」与「批准绑定的 diff」不是同一份）。
 */
class ApprovalPreviewTest {

  private static final String BEFORE = "line-1\nline-2\nline-3\n";
  private static final String AFTER = "line-1\nline-CHANGED\nline-3\n";

  @Test
  @DisplayName("预览含预期增删行，且 fingerprints 与 025 绑定串同源")
  void previewShowsAddedAndRemovedLinesWithSameFingerprintAsBinding() {
    ApprovalPreview preview = ApprovalPreview.create("notes.txt", BEFORE, AFTER, sanitizer(), 8192);

    assertThat(preview.diffPreview())
        .startsWith("--- a/notes.txt")
        .contains("+++ b/notes.txt")
        // 删除行与新增行都在：审批人就是靠这两行判断要不要批。
        .contains("-line-2")
        .contains("+line-CHANGED");
    assertThat(preview.truncated()).isFalse();
    assertThat(preview.redacted()).isFalse();
    // 与 025 绑定串同源：预览指纹就是目标版本里的 # 分量。
    assertThat(preview.diffFingerprint())
        .isEqualTo(UnifiedDiffGenerator.fingerprint("notes.txt", BEFORE, AFTER))
        .isNotBlank();
  }

  @Test
  @DisplayName("超限预览被截断：保留可识别标记，truncated=true，且指纹仍按原始 diff 计算")
  void oversizedPreviewIsTruncatedAndStillFingerprintsTheFullDiff() {
    StringBuilder wide = new StringBuilder();
    for (int i = 0; i < 400; i++) {
      wide.append("第 ").append(i).append(" 行内容用于把预览撑过上限\n");
    }
    String after = wide.toString();

    ApprovalPreview preview = ApprovalPreview.create("big.txt", null, after, sanitizer(), 512);

    assertThat(preview.truncated()).isTrue();
    assertThat(preview.diffPreview()).endsWith(UnifiedDiffGenerator.TRUNCATION_MARKER);
    // 截断的只是「给人看的预览」；指纹必须覆盖完整 diff，否则与绑定串对不上。
    assertThat(preview.diffFingerprint())
        .isEqualTo(UnifiedDiffGenerator.fingerprint("big.txt", null, after));
  }

  @Test
  @DisplayName("凭据形态在预览里被替换为 [REDACTED]，redacted=true")
  void credentialsAreRedactedInPreview() {
    String before = "service:\n  password=super-secret-value\n  timeout: 30\n";
    String after = "service:\n  password=super-secret-value-changed\n  timeout: 30\n";

    ApprovalPreview preview =
        ApprovalPreview.create("config.yaml", before, after, sanitizer(), 8192);

    assertThat(preview.diffPreview())
        .contains(SensitiveDataSanitizer.REDACTED)
        .doesNotContain("super-secret-value");
    assertThat(preview.redacted()).isTrue();
    // 干净片段仍在：脱敏不能把整段预览糊掉。
    assertThat(preview.diffPreview()).contains("timeout: 30");
  }

  @Test
  @DisplayName("脱敏后的预览与指纹解耦：指纹不受脱敏影响")
  void fingerprintIsComputedFromRawDiffNotRedactedText() {
    String before = "token=abcdef123456";
    String after = "token=zzzzzz999999";

    ApprovalPreview preview =
        ApprovalPreview.create("secrets.txt", before, after, sanitizer(), 8192);

    assertThat(preview.redacted()).isTrue();
    // 指纹按原始 diff 算：与 025 绑定串口径一致，脱敏只影响给人看的文本。
    assertThat(preview.diffFingerprint())
        .isEqualTo(UnifiedDiffGenerator.fingerprint("secrets.txt", before, after));
  }

  @Test
  @DisplayName("从审批载荷里读回预览；无预览字段 / 非法 JSON 时返回空而不是抛")
  void previewRoundTripsThroughApprovalPayload() {
    ApprovalPreview expected =
        ApprovalPreview.create("notes.txt", BEFORE, AFTER, sanitizer(), 8192);
    String payload =
        "{\"toolName\":\"edit_file\",\"targetVersion\":\"file:/ws/notes.txt@h#d\","
            + "\"diffPreview\":"
            + jsonString(expected.diffPreview())
            + ",\"diffPreviewTruncated\":false,\"diffPreviewRedacted\":false,"
            + "\"diffFingerprint\":\""
            + expected.diffFingerprint()
            + "\"}";

    assertThat(ApprovalPreview.fromPayload(payload)).contains(expected);
    // 旧载荷（裸 ResolvedTarget）与非法 JSON：按「无预览」处理，展示层不能因此打不开。
    assertThat(ApprovalPreview.fromPayload("{\"toolName\":\"http_post\"}")).isEmpty();
    assertThat(ApprovalPreview.fromPayload("{not json")).isEmpty();
    assertThat(ApprovalPreview.fromPayload(null)).isEmpty();
  }

  private static SensitiveDataSanitizer sanitizer() {
    return new SensitiveDataSanitizer(List.of());
  }

  /** 把文本转成 JSON 字符串字面量（含换行转义），避免在测试里手写引号。 */
  private static String jsonString(String value) {
    try {
      return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(value);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }
}
