package com.sableos.core.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.tool.ToolResult;
import java.util.List;
import org.junit.jupiter.api.Test;

class SensitiveDataSanitizerTest {

  @Test
  void redactsConfiguredSecretsAndCommonCredentials() {
    SensitiveDataSanitizer sanitizer =
        new SensitiveDataSanitizer(
            List.of("providers-key-123456", "sk-test-secret-1234567890abcdef"));
    String raw =
        "token=sk-test-secret-1234567890abcdef Authorization: Bearer providers-key-123456 password=hunter2";
    SensitiveDataSanitizer.SanitizeResult result = sanitizer.sanitize(raw);
    assertThat(result.redacted()).isTrue();
    assertThat(result.text()).doesNotContain("sk-test-secret-1234567890abcdef");
    assertThat(result.text()).doesNotContain("providers-key-123456");
    assertThat(result.text()).doesNotContain("hunter2");
    assertThat(sanitizer.sanitizeForLog("line\r\nnext")).doesNotContain("\n").doesNotContain("\r");
  }

  @Test
  void toolSummaryStaysWithinLimits() {
    SensitiveDataSanitizer sanitizer = new SensitiveDataSanitizer(List.of());
    String longText = "x".repeat(500);
    SensitiveDataSanitizer.ToolResultSummary summary =
        sanitizer.summarizeToolResult("http_get", ToolResult.success(longText));
    assertThat(summary.summary()).hasSizeLessThanOrEqualTo(240);
    assertThat(summary.truncated()).isTrue();
    SensitiveDataSanitizer.ToolArgumentSummary arguments =
        sanitizer.summarizeArguments(
            "http_get", "{\"url\":\"https://example.test\",\"token\":\"abc\"}");
    assertThat(arguments.keys()).contains("url", "token");
    assertThat(arguments.preview().length()).isLessThanOrEqualTo(120);
  }
}
