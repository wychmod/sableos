package com.sableos.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.cli.SableOsRuntime;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 017 显式新建会话在 018 之后仍然成立。 */
@Tag("integration")
@SpringBootTest(
    classes = SableOsRuntime.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LegacySessionRegressionIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Path WORKSPACE = temp();

  static {
    try {
      Path file = WORKSPACE.resolve("agents").resolve("mock-agent").resolve("AGENT.md");
      Files.createDirectories(file.getParent());
      Files.writeString(
          file,
          """
          ---
          name: mock-agent
          description: 017
          provider:
            name: mock
            model: mock-model
          settings:
            max_iterations: 2
          ---
          回归。
          """);
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("sableos.providers[0].name", () -> "mock");
    registry.add("sableos.providers[0].type", () -> "mock");
    registry.add("sableos.security.mode", () -> "unauthenticated-local");
  }

  @Autowired private TestRestTemplate rest;

  @Test
  void explicitNewConversationStillOpensAnotherSession() throws Exception {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    ResponseEntity<String> first =
        rest.exchange(
            "/api/v1/sessions",
            HttpMethod.POST,
            new HttpEntity<>(
                Map.of("profile", "mock-agent", "userId", "han", "newConversation", true), headers),
            String.class);
    ResponseEntity<String> second =
        rest.exchange(
            "/api/v1/sessions",
            HttpMethod.POST,
            new HttpEntity<>(
                Map.of("profile", "mock-agent", "userId", "han", "newConversation", true), headers),
            String.class);
    JsonNode a = MAPPER.readTree(first.getBody()).path("data");
    JsonNode b = MAPPER.readTree(second.getBody()).path("data");
    assertThat(first.getStatusCode().value()).isEqualTo(200);
    assertThat(a.path("id").asText()).isNotEqualTo(b.path("id").asText());
    assertThat(a.path("messages")).isEmpty();
  }

  private static Path temp() {
    try {
      return Files.createTempDirectory("sableos-018-legacy");
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }
}
