package com.sableos.persona;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** PERSONA.md 的唯一解析入口必须严格处理编码、大小、YAML 与凭据键。 */
class PersonaMarkdownCodecTest {

  private final PersonaMarkdownCodec codec = new PersonaMarkdownCodec();

  @Test
  @DisplayName("CRLF 输入按同一语义解析且正文保留")
  void parsesCrlfMarkdown() {
    String markdown = PersonaTestFixtures.markdown("team-reviewer").replace("\n", "\r\n");

    Persona persona = codec.parse(markdown, PersonaSource.CUSTOM);

    assertThat(persona.id()).isEqualTo("team-reviewer");
    assertThat(persona.body()).contains("按团队规范完成只读审查");
    assertThat(persona.readonly()).isFalse();
  }

  @Test
  @DisplayName("非法 UTF-8 与非正大小上限内容被拒绝")
  void rejectsInvalidUtf8AndOversizedContent() {
    byte[] invalidUtf8 = new byte[] {(byte) 0xC3, (byte) 0x28};

    assertThatThrownBy(() -> codec.parse(invalidUtf8, PersonaSource.CUSTOM, 1024))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.INVALID_UTF8);

    byte[] tooLarge =
        PersonaTestFixtures.markdown("team-reviewer").getBytes(StandardCharsets.UTF_8);
    assertThatThrownBy(() -> codec.parse(tooLarge, PersonaSource.CUSTOM, 8))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.CONTENT_TOO_LARGE);
  }

  @Test
  @DisplayName("frontmatter 任意层级出现凭据键立即拒绝")
  void rejectsNestedCredentialKeys() {
    String markdown =
        """
        ---
        id: team-reviewer
        name: 团队审查员
        category: engineering
        summary: 摘要
        recommended_settings:
          provider:
            client-secret: should-not-land
        ---

        正文
        """;

    assertThatThrownBy(() -> codec.parse(markdown, PersonaSource.CUSTOM))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.CREDENTIAL_KEY_FORBIDDEN);
  }

  @Test
  @DisplayName("YAML 重复键被拒绝而不是后者覆盖前者")
  void rejectsDuplicateYamlKeys() {
    String markdown =
        """
        ---
        id: team-reviewer
        name: 团队审查员
        category: engineering
        summary: 摘要
        version: 2
        version: 3
        ---

        正文
        """;

    assertThatThrownBy(() -> codec.parse(markdown, PersonaSource.CUSTOM))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.INVALID_PERSONA_DEFINITION);
  }

  @Test
  @DisplayName("草稿序列化后可无损读回")
  void serializesDraftRoundTrip() {
    PersonaDraft draft = PersonaTestFixtures.draft("team-reviewer");

    String markdown = codec.serialize(draft, PersonaMarkdownCodec.DEFAULT_MAX_FILE_BYTES);
    Persona persona = codec.parse(markdown, PersonaSource.CUSTOM);

    assertThat(persona.id()).isEqualTo(draft.id());
    assertThat(persona.name()).isEqualTo(draft.name());
    assertThat(persona.tags()).containsExactlyElementsOf(draft.tags());
    assertThat(persona.recommendedSettings()).containsEntry("max_iterations", 8);
    assertThat(persona.body()).isEqualTo(draft.body());
    assertThat(persona.readonly()).isFalse();
  }

  @Test
  @DisplayName("递归 YAML 别名被拒绝为 INVALID_PERSONA_DEFINITION，而不是 StackOverflowError")
  void rejectsRecursiveYamlAliases() {
    String markdown =
        """
        ---
        id: aa
        name: x
        category: c
        summary: s
        recommended_settings: &a
          self: *a
        ---

        body
        """;

    assertThatThrownBy(() -> codec.parse(markdown, PersonaSource.CUSTOM))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.INVALID_PERSONA_DEFINITION);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "auth_token",
        "authToken",
        "authtoken",
        "refresh_token",
        "refreshtoken",
        "bearer_token",
        "bearertoken",
        "access_token",
        "accesstoken",
        "id_token",
        "idtoken",
        "session_token",
        "sessiontoken",
        "api_token",
        "apitoken",
        "csrf_token",
        "csrftoken",
        "oauth_token",
        "oauthtoken",
        "token",
        "api_key",
        "apiKey",
        "apikey",
        "secret",
        "client_secret",
        "clientsecret",
        "webhook_secret",
        "webhooksecret",
        "password",
        "db_password",
        "dbpassword",
        "authPassword",
        "authpassword",
        "secret_max_tokens",
        "max_tokens_password",
        "private_key",
        "privateKey",
        "privatekey",
        "passphrase",
        "credentials"
      })
  @DisplayName("常见明文凭据键及其分隔符/驼峰变体全部拒绝")
  void rejectsCredentialKeyVariants(String key) {
    String markdown = personaWithSettings(key + ": should-not-land");

    assertThatThrownBy(() -> codec.parse(markdown, PersonaSource.CUSTOM))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.CREDENTIAL_KEY_FORBIDDEN);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "max_tokens",
        "token_budget",
        "token_limit",
        "max_output_tokens",
        "input_tokens",
        "outputTokens",
        "tokenizer",
        "temperature",
        "max_iterations",
        "max_history_turns",
        "top_p"
      })
  @DisplayName("合法 LLM 计数与运行参数键不被凭据规则误伤")
  void acceptsLegitimateSettingKeys(String key) {
    Persona persona = codec.parse(personaWithSettings(key + ": 8"), PersonaSource.CUSTOM);

    assertThat(persona.recommendedSettings()).containsKey(key);
  }

  private static String personaWithSettings(String settingLine) {
    return """
        ---
        id: team-reviewer
        name: 团队审查员
        category: engineering
        summary: 摘要
        recommended_settings:
          %s
        ---

        正文
        """
        .formatted(settingLine);
  }
}
