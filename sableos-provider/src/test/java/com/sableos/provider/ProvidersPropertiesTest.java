package com.sableos.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 全局清单启动期校验验收：任何违规直接点名报错，不存在「静默跳过某个 provider」。 */
class ProvidersPropertiesTest {

  private static ProvidersProperties.Provider provider(
      String name, String type, String apiKey, String baseUrl) {
    return new ProvidersProperties.Provider(name, type, apiKey, baseUrl);
  }

  @Test
  @DisplayName("空清单合法_零key环境可启动")
  void validate_emptyList_passes() {
    assertThatCode(() -> new ProvidersProperties(List.of()).validate()).doesNotThrowAnyException();
    assertThatCode(() -> new ProvidersProperties(null).validate()).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("可选 default-model 规范化后保留，供 CLI 省略 --model 时解析")
  void provider_defaultModel_isNormalized() {
    ProvidersProperties.Provider provider =
        new ProvidersProperties.Provider("mock", "mock", null, null, Map.of(), "  mock-model  ");

    assertThat(provider.defaultModel()).isEqualTo("mock-model");
    assertThat(provider("mock", "mock", null, null).defaultModel()).isEmpty();
  }

  @Test
  @DisplayName("合法条目_缺省type为openai且dashscope无需base_url")
  void validate_legalEntries_pass() {
    ProvidersProperties properties =
        new ProvidersProperties(
            List.of(
                provider("deepseek", null, "test-key", "https://api.deepseek.com"),
                provider("qwen", "dashscope", "test-key-2", null)));

    assertThatCode(properties::validate).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("名字空白_报错点名条目序号")
  void validate_blankName_reportsIndex() {
    assertThatThrownBy(
            () ->
                new ProvidersProperties(List.of(provider("  ", null, "test-key", "https://x.com")))
                    .validate())
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("providers[0]");
  }

  @Test
  @DisplayName("名字重复_报错点名provider")
  void validate_duplicateName_reportsProvider() {
    assertThatThrownBy(
            () ->
                new ProvidersProperties(
                        List.of(
                            provider("deepseek", null, "test-key", "https://a.com"),
                            provider("deepseek", null, "test-key-2", "https://b.com")))
                    .validate())
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("deepseek");
  }

  @Test
  @DisplayName("api_key空白_报错点名provider")
  void validate_blankApiKey_reportsProvider() {
    assertThatThrownBy(
            () ->
                new ProvidersProperties(List.of(provider("deepseek", null, "  ", "https://x.com")))
                    .validate())
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("deepseek");
  }

  @Test
  @DisplayName("api_key含未展开占位符_报错点名provider")
  void validate_unresolvedPlaceholder_reportsProvider() {
    assertThatThrownBy(
            () ->
                new ProvidersProperties(
                        List.of(
                            provider("deepseek", null, "${DEEPSEEK_API_KEY:}", "https://x.com")))
                    .validate())
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("deepseek");
  }

  @Test
  @DisplayName("部分覆写与合并基线冲突_报错点名provider与模型")
  void validate_partialOverrideConflictWithBaseline_reportsProviderAndModel() {
    ProvidersProperties.Provider qwen =
        new ProvidersProperties.Provider(
            "qwen",
            "dashscope",
            "test-key",
            null,
            Map.of(
                "qwen-plus", new ProvidersProperties.ModelConfig(null, 200_000, null, null, null)));

    assertThatThrownBy(() -> new ProvidersProperties(List.of(qwen)).validate())
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("qwen", "qwen-plus");
  }

  @Test
  @DisplayName("部分覆写合并后合法_通过校验")
  void validate_partialOverrideWithinBaseline_passes() {
    ProvidersProperties.Provider qwen =
        new ProvidersProperties.Provider(
            "qwen",
            "dashscope",
            "test-key",
            null,
            Map.of("qwen-plus", new ProvidersProperties.ModelConfig(null, 4096, null, null, null)));

    assertThatCode(() -> new ProvidersProperties(List.of(qwen)).validate())
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("mock型_无key无base_url也合法")
  void validate_mockProviderWithoutKeyOrBaseUrl_passes() {
    ProvidersProperties properties =
        new ProvidersProperties(List.of(provider("mock", "mock", null, null)));

    assertThatCode(properties::validate).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("openai型缺base_url_报错点名provider")
  void validate_openAiMissingBaseUrl_reportsProvider() {
    assertThatThrownBy(
            () ->
                new ProvidersProperties(List.of(provider("deepseek", "openai", "test-key", null)))
                    .validate())
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("deepseek");
  }

  @Test
  @DisplayName("type非法_报错点名provider")
  void validate_illegalType_reportsProvider() {
    assertThatThrownBy(
            () ->
                new ProvidersProperties(
                        List.of(provider("deepseek", "anthropic", "test-key", "https://x.com")))
                    .validate())
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("deepseek");
  }
}
