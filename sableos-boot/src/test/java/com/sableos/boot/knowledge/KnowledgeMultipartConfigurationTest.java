package com.sableos.boot.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.web.servlet.MultipartProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.unit.DataSize;

/** multipart 外层上限必须覆盖 20 MiB 知识库契约，同时不改变 028 的应用层 Skill 包限制。 */
class KnowledgeMultipartConfigurationTest {

  @Test
  @DisplayName("spring.servlet.multipart 上限绑定到 MultipartProperties 且支持 20 MiB 文档")
  void multipartLimitsAllowKnowledgeDocuments() throws Exception {
    StandardEnvironment env = new StandardEnvironment();
    for (var ps :
        new YamlPropertySourceLoader()
            .load("application", new ClassPathResource("application.yaml"))) {
      env.getPropertySources().addFirst(ps);
    }

    MultipartProperties props =
        new Binder(ConfigurationPropertySources.get(env))
            .bind("spring.servlet.multipart", MultipartProperties.class)
            .get();

    assertThat(props.getMaxFileSize()).isEqualTo(DataSize.ofMegabytes(25));
    assertThat(props.getMaxRequestSize()).isEqualTo(DataSize.ofMegabytes(28));
    assertThat(com.sableos.core.skill.SkillStagingValidator.DEFAULT_MAX_PACKAGE_BYTES)
        .isEqualTo(5L * 1024L * 1024L);
  }
}
