package com.sableos.persona;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 062 TC-062-01：12 个内置预设必须完整、只读且可稳定检索。 */
class PersonaPresetCatalogTest {

  @Test
  @DisplayName("内置目录固定加载 12 份只读预设且字段完整")
  void loadsExactlyTwelveReadonlyPresets() {
    PersonaPresetCatalog catalog = new PersonaPresetCatalog();

    assertThat(catalog.all()).hasSize(12);
    assertThat(catalog.all())
        .extracting(Persona::id)
        .containsExactlyElementsOf(PersonaPresetCatalog.PRESET_IDS);
    assertThat(catalog.all())
        .allSatisfy(
            persona -> {
              assertThat(persona.source()).isEqualTo(PersonaSource.BUILTIN);
              assertThat(persona.readonly()).isTrue();
              assertThat(persona.name()).isNotBlank();
              assertThat(persona.category()).isNotBlank();
              assertThat(persona.summary()).isNotBlank();
              assertThat(persona.tags()).isNotEmpty();
              assertThat(persona.version()).isPositive();
              assertThat(persona.body()).isNotBlank();
            });

    Persona reviewer = catalog.find("code-reviewer").orElseThrow();
    assertThat(reviewer.category()).isEqualTo("engineering");
    assertThat(reviewer.recommendedTools())
        .containsExactly("read_file", "grep", "glob", "list_dir", "shell");
    assertThat(catalog.conflictsIgnoreCase("CODE-REVIEWER")).isTrue();
    assertThat(catalog.conflictsIgnoreCase("unknown-persona")).isFalse();
  }

  @Test
  @DisplayName("任一固定预设缺失时启动期快速失败")
  void missingPresetFailsFast() {
    Map<String, String> resources = validResources();
    resources.remove("security-auditor");

    assertThatThrownBy(() -> PersonaPresetCatalog.fromMarkdown(resources))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("缺失");
  }

  @Test
  @DisplayName("预设 Schema 或 id 漂移时启动期快速失败")
  void invalidPresetFailsFast() {
    Map<String, String> resources = validResources();
    resources.put(
        "technical-writer",
        """
        ---
        id: different-id
        name: 文档写手
        category: content
        summary: 摘要
        ---

        正文
        """);

    assertThatThrownBy(() -> PersonaPresetCatalog.fromMarkdown(resources))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("technical-writer");
  }

  @Test
  @DisplayName("预设超过配置的单文件上限时启动期快速失败")
  void oversizedCatalogFailsFast() {
    assertThatThrownBy(() -> new PersonaPresetCatalog(1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("超过上限");
  }

  private static Map<String, String> validResources() {
    Map<String, String> resources = new LinkedHashMap<>();
    for (String id : PersonaPresetCatalog.PRESET_IDS) {
      resources.put(id, PersonaTestFixtures.markdown(id));
    }
    return resources;
  }
}
