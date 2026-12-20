package com.sableos.boot.persona;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.cli.SableOsRuntime;
import com.sableos.core.agent.AgentLifecycleService;
import com.sableos.core.agent.AgentLoader;
import com.sableos.core.profile.Profile;
import com.sableos.persona.Persona;
import com.sableos.persona.PersonaBoundaryValidator;
import com.sableos.persona.PersonaMarkdownCodec;
import com.sableos.persona.PersonaStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** 062 TC-062-01..04：真 Spring / 真文件系统 / 真鉴权 / 真 mock Provider 的整机验收。 */
@Tag("integration")
@SpringBootTest(classes = SableOsRuntime.class)
@AutoConfigureMockMvc
class PersonaIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Path WORKSPACE = tempDir("sableos-062-workspace-");
  private static final String ADMIN_TOKEN = "tok-062-admin";
  private static final String USER_TOKEN = "tok-062-user";

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("sableos.persona.dir", () -> WORKSPACE.resolve("personas").toString());
    registry.add(
        "spring.datasource.url",
        () ->
            "jdbc:sqlite:"
                + WORKSPACE.resolve("sableos.db")
                + "?transaction_mode=IMMEDIATE&foreign_keys=on");
    registry.add("sableos.providers[0].name", () -> "mock");
    registry.add("sableos.providers[0].type", () -> "mock");
    registry.add("sableos.security.mode", () -> "enforced");
    registry.add("sableos.security.tokens[0].id", () -> "persona-admin");
    registry.add("sableos.security.tokens[0].token", () -> ADMIN_TOKEN);
    registry.add("sableos.security.tokens[0].type", () -> "ADMIN");
    registry.add("sableos.security.tokens[1].id", () -> "persona-user");
    registry.add("sableos.security.tokens[1].token", () -> USER_TOKEN);
    registry.add("sableos.security.tokens[1].type", () -> "USER");
  }

  @Autowired private MockMvc mvc;
  @Autowired private AgentLoader agentLoader;
  @Autowired private AgentLifecycleService lifecycle;

  @BeforeEach
  void cleanIsolatedWorkspaceState() throws IOException {
    clearChildren(WORKSPACE.resolve("personas"));
    clearChildren(WORKSPACE.resolve("agents"));
    clearChildren(WORKSPACE.resolve("outside-personas"));
  }

  @Test
  @DisplayName("TC-062-01 未认证 401；管理员读取 12 个内置预设并稳定过滤")
  void listsAndFiltersBuiltinPresets() throws Exception {
    JsonNode unauthorized = request(get("/api/v1/personas"), null, 401);
    assertThat(unauthorized.path("code").asInt()).isEqualTo(401);
    assertThat(fieldNames(unauthorized))
        .containsExactlyInAnyOrder("code", "message", "data", "timestamp", "traceId");

    JsonNode all = request(get("/api/v1/personas"), ADMIN_TOKEN, 200);
    JsonNode items = all.path("data").path("items");
    assertThat(items.size()).isEqualTo(12);
    for (JsonNode item : items) {
      assertThat(item.path("source").asText()).isEqualTo("BUILTIN");
      assertThat(item.path("readonly").asBoolean()).isTrue();
      assertThat(item.path("name").asText()).isNotBlank();
      assertThat(item.path("category").asText()).isNotBlank();
      assertThat(item.path("summary").asText()).isNotBlank();
    }

    JsonNode filtered =
        request(
            get("/api/v1/personas")
                .param("source", "builtin")
                .param("category", "engineering")
                .param("keyword", "review"),
            ADMIN_TOKEN,
            200);
    JsonNode filteredItems = filtered.path("data").path("items");
    assertThat(ids(filteredItems))
        .contains("code-reviewer", "system-architect")
        .doesNotContain("general-assistant");
    for (JsonNode node : filteredItems) {
      assertThat(node.path("category").asText()).isEqualTo("engineering");
      assertThat(node.path("source").asText()).isEqualTo("BUILTIN");
    }

    JsonNode detail = request(get("/api/v1/personas/code-reviewer"), ADMIN_TOKEN, 200);
    assertThat(detail.path("data").path("id").asText()).isEqualTo("code-reviewer");
    assertThat(texts(detail.path("data").path("recommendedTools")))
        .containsExactly("read_file", "grep", "glob", "list_dir", "shell");

    JsonNode missing = request(get("/api/v1/personas/missing-persona"), ADMIN_TOKEN, 404);
    assertThat(missing.path("message").asText()).contains("PERSONA_NOT_FOUND");
  }

  @Test
  @DisplayName("TC-062-02 自定义 CRUD 跨 store 读回，内置改删 409，普通用户写 403")
  void customCrudPersistsAndBuiltinsStayReadonly() throws Exception {
    JsonNode created =
        request(
            post("/api/v1/personas")
                .contentType(MediaType.APPLICATION_JSON)
                .content(customPayload("tc02-persona", "TC02 人格", "原始摘要", "# 原始正文")),
            ADMIN_TOKEN,
            200);
    assertThat(created.path("data").path("source").asText()).isEqualTo("CUSTOM");
    assertThat(created.path("data").path("readonly").asBoolean()).isFalse();

    Path personaFile = WORKSPACE.resolve("personas").resolve("tc02-persona").resolve("PERSONA.md");
    assertThat(personaFile).isRegularFile();

    JsonNode updated =
        request(
            put("/api/v1/personas/tc02-persona")
                .contentType(MediaType.APPLICATION_JSON)
                .content(customPayload("tc02-persona", "TC02 人格 v2", "更新摘要", "# 更新正文")),
            ADMIN_TOKEN,
            200);
    assertThat(updated.path("data").path("name").asText()).isEqualTo("TC02 人格 v2");

    PersonaStore restartedStore =
        new PersonaStore(
            new PersonaBoundaryValidator(
                WORKSPACE.resolve("personas"), PersonaMarkdownCodec.DEFAULT_MAX_FILE_BYTES));
    Persona persisted = restartedStore.find("tc02-persona").orElseThrow();
    assertThat(persisted.name()).isEqualTo("TC02 人格 v2");
    assertThat(persisted.body()).contains("# 更新正文");

    JsonNode builtinUpdate =
        request(
            put("/api/v1/personas/code-reviewer")
                .contentType(MediaType.APPLICATION_JSON)
                .content(customPayload("code-reviewer", "覆盖内置", "不允许", "# 不允许")),
            ADMIN_TOKEN,
            409);
    assertThat(builtinUpdate.path("message").asText()).contains("BUILTIN_READONLY");

    JsonNode builtinDelete = request(delete("/api/v1/personas/code-reviewer"), ADMIN_TOKEN, 409);
    assertThat(builtinDelete.path("message").asText()).contains("BUILTIN_READONLY");
    assertThat(
            request(get("/api/v1/personas/code-reviewer"), ADMIN_TOKEN, 200)
                .path("data")
                .path("readonly")
                .asBoolean())
        .isTrue();

    request(get("/api/v1/personas"), USER_TOKEN, 200);
    JsonNode forbidden =
        request(
            post("/api/v1/personas")
                .contentType(MediaType.APPLICATION_JSON)
                .content(customPayload("tc02-forbidden", "禁止", "摘要", "# 正文")),
            USER_TOKEN,
            403);
    assertThat(forbidden.path("code").asInt()).isEqualTo(403);

    request(delete("/api/v1/personas/tc02-persona"), ADMIN_TOKEN, 200);
    assertThat(WORKSPACE.resolve("personas").resolve("tc02-persona")).doesNotExist();
    assertThat(restartedStore.find("tc02-persona")).isEmpty();
  }

  @Test
  @DisplayName("TC-062-03 路径穿越、绝对路径、盘符、撞名、凭据、超限与软链全部拒绝")
  void rejectsUnsafePersonaInputs() throws Exception {
    assertInvalidCreate("../tc062-outside", "INVALID_PERSONA_ID");
    assertInvalidCreate("/etc/tc062-persona", "INVALID_PERSONA_ID");
    assertInvalidCreate("C:\\tc062\\persona", "INVALID_PERSONA_ID");
    assertInvalidCreate("Software-Engineer", "INVALID_PERSONA_ID");

    JsonNode conflict =
        request(
            post("/api/v1/personas")
                .contentType(MediaType.APPLICATION_JSON)
                .content(customPayload("software-engineer", "撞名", "摘要", "# 正文")),
            ADMIN_TOKEN,
            409);
    assertThat(conflict.path("message").asText()).contains("PERSONA_ID_CONFLICT");

    String credentialContent =
        """
        ---
        id: tc03-credential
        name: 凭据测试
        category: security
        summary: 不应落盘
        recommended_settings:
          api-key: not-a-real-secret
        ---

        正文
        """;
    JsonNode credential =
        request(
            post("/api/v1/personas")
                .contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(Map.of("content", credentialContent))),
            ADMIN_TOKEN,
            400);
    assertThat(credential.path("message").asText()).contains("CREDENTIAL_KEY_FORBIDDEN");
    assertThat(WORKSPACE.resolve("personas").resolve("tc03-credential")).doesNotExist();

    String oversized = "x".repeat(PersonaMarkdownCodec.DEFAULT_MAX_FILE_BYTES + 1);
    JsonNode tooLarge =
        request(
            post("/api/v1/personas")
                .contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(Map.of("content", oversized))),
            ADMIN_TOKEN,
            400);
    assertThat(tooLarge.path("message").asText()).contains("CONTENT_TOO_LARGE");
    assertThat(WORKSPACE.getParent().resolve("tc062-outside")).doesNotExist();

    Path outside = Files.createDirectories(WORKSPACE.resolve("outside-personas"));
    Files.writeString(outside.resolve("PERSONA.md"), validMarkdown("tc03-linked", "软链外部人格"));
    Path linked = WORKSPACE.resolve("personas").resolve("tc03-linked");
    Files.createDirectories(linked.getParent());
    Files.createSymbolicLink(linked, outside);
    JsonNode symlink = request(get("/api/v1/personas/tc03-linked"), ADMIN_TOKEN, 400);
    assertThat(symlink.path("message").asText()).contains("SYMLINK_ESCAPE");
    JsonNode listing = request(get("/api/v1/personas"), ADMIN_TOKEN, 200);
    boolean symlinkDiagnostic = false;
    for (JsonNode node : listing.path("data").path("diagnostics")) {
      if ("tc03-linked".equals(node.path("id").asText())
          && "SYMLINK_ESCAPE".equals(node.path("code").asText())) {
        symlinkDiagnostic = true;
      }
    }
    assertThat(symlinkDiagnostic).isTrue();
    Files.delete(linked);
  }

  @Test
  @DisplayName("TC-062-04 预览零写盘、实例化解耦、源删除后仍可运行，重复实例化 409")
  void previewInstantiateAndDecouple() throws Exception {
    request(
        post("/api/v1/personas")
            .contentType(MediaType.APPLICATION_JSON)
            .content(copyInPersonaPayload()),
        ADMIN_TOKEN,
        200);
    Path agentDir = WORKSPACE.resolve("agents").resolve("tc04-agent");
    Path sourceDir = WORKSPACE.resolve("personas").resolve("tc04-persona");
    assertThat(agentDir).doesNotExist();

    JsonNode preview =
        request(
            post("/api/v1/personas/tc04-persona/instantiate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(instantiatePayload("tc04-agent", true)),
            ADMIN_TOKEN,
            200);
    assertThat(preview.path("data").path("previewOnly").asBoolean()).isTrue();
    assertThat(preview.path("data").path("created").asBoolean()).isFalse();
    assertThat(preview.path("data").path("agentMarkdown").asText())
        .contains("<!-- instantiated-from: CUSTOM:tc04-persona -->")
        .doesNotContain("persona_id");
    assertThat(texts(preview.path("data").path("warnings")))
        .contains("tool not registered: ghost_tool");
    assertThat(agentDir).doesNotExist();

    JsonNode missingProvider =
        request(
            post("/api/v1/personas/tc04-persona/instantiate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    MAPPER.writeValueAsString(
                        Map.of("agentName", "tc04-no-provider", "previewOnly", false))),
            ADMIN_TOKEN,
            400);
    assertThat(missingProvider.path("message").asText()).contains("PROVIDER_REQUIRED");
    assertThat(WORKSPACE.resolve("agents").resolve("tc04-no-provider")).doesNotExist();

    JsonNode created =
        request(
            post("/api/v1/personas/tc04-persona/instantiate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(instantiatePayload("tc04-agent", false)),
            ADMIN_TOKEN,
            200);
    assertThat(created.path("data").path("created").asBoolean()).isTrue();

    Path agentFile = agentDir.resolve("AGENT.md");
    assertThat(agentFile).isRegularFile();
    String beforeHash = sha256(agentFile);
    assertThat(lifecycle.get("tc04-agent")).isPresent();
    assertThat(
            request(get("/api/v1/agents/tc04-agent"), ADMIN_TOKEN, 200)
                .path("data")
                .path("agent")
                .path("name")
                .asText())
        .isEqualTo("tc04-agent");

    request(
        put("/api/v1/personas/tc04-persona")
            .contentType(MediaType.APPLICATION_JSON)
            .content(customPayload("tc04-persona", "TC04 v2", "修改后", "# 修改后正文")),
        ADMIN_TOKEN,
        200);
    assertThat(sourceDir).isDirectory();
    assertThat(sha256(agentFile)).isEqualTo(beforeHash);

    request(delete("/api/v1/personas/tc04-persona"), ADMIN_TOKEN, 200);
    assertThat(sourceDir).doesNotExist();
    assertThat(sha256(agentFile)).isEqualTo(beforeHash);
    assertThat(Files.readString(agentFile, StandardCharsets.UTF_8))
        .contains("# TC04 原始正文")
        .doesNotContain("修改后正文")
        .doesNotContain("persona_id");

    Profile derived = agentLoader.deriveProfile(agentDir);
    assertThat(derived.name()).isEqualTo("tc04-agent");
    assertThat(derived.provider().name()).isEqualTo("mock");
    assertThat(derived.provider().model()).isEqualTo("mock-model");

    JsonNode reply =
        request(
            post("/api/v1/agents/tc04-agent/invoke")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":\"记住：TC04 解耦后仍可运行\"}"),
            ADMIN_TOKEN,
            200);
    assertThat(reply.path("data").path("reply").asText()).contains("mock");

    JsonNode duplicate =
        request(
            post("/api/v1/personas/general-assistant/instantiate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(instantiatePayload("tc04-agent", false)),
            ADMIN_TOKEN,
            409);
    assertThat(duplicate.path("message").asText()).contains("AGENT_ALREADY_EXISTS");
    assertThat(sha256(agentFile)).isEqualTo(beforeHash);
  }

  private void assertInvalidCreate(String id, String expectedCode) throws Exception {
    JsonNode response =
        request(
            post("/api/v1/personas")
                .contentType(MediaType.APPLICATION_JSON)
                .content(customPayload(id, "非法", "摘要", "# 正文")),
            ADMIN_TOKEN,
            400);
    assertThat(response.path("message").asText()).contains(expectedCode);
  }

  private JsonNode request(MockHttpServletRequestBuilder builder, String token, int expectedStatus)
      throws Exception {
    if (token != null) {
      builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }
    MvcResult result = mvc.perform(builder).andReturn();
    String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    assertThat(result.getResponse().getStatus())
        .as("HTTP %s -> %s", result.getRequest().getRequestURI(), body)
        .isEqualTo(expectedStatus);
    return body.isBlank() ? MAPPER.nullNode() : MAPPER.readTree(body);
  }

  private static String customPayload(String id, String name, String summary, String body)
      throws IOException {
    return MAPPER.writeValueAsString(
        Map.of(
            "id",
            id,
            "name",
            name,
            "category",
            "team",
            "summary",
            summary,
            "tags",
            List.of("team", "copy-in"),
            "version",
            1,
            "recommendedTools",
            List.of("save_memory", "ghost_tool"),
            "recommendedSettings",
            Map.of("max_iterations", 8, "temperature", 0.2),
            "body",
            body));
  }

  private static String copyInPersonaPayload() throws IOException {
    return MAPPER.writeValueAsString(
        Map.of(
            "id", "tc04-persona",
            "name", "TC04 人格",
            "category", "team",
            "summary", "copy-in 解耦验收",
            "tags", List.of("copy-in"),
            "version", 1,
            "recommendedTools", List.of("save_memory", "ghost_tool"),
            "recommendedSettings", Map.of("max_iterations", 8, "temperature", 0.2),
            "body", "# TC04 原始正文\n\n执行原始任务。"));
  }

  private static String instantiatePayload(String agentName, boolean previewOnly)
      throws IOException {
    return MAPPER.writeValueAsString(
        Map.of(
            "agentName", agentName,
            "provider", Map.of("name", "mock", "model", "mock-model"),
            "previewOnly", previewOnly));
  }

  private static String validMarkdown(String id, String name) {
    return """
        ---
        id: %s
        name: %s
        category: team
        summary: 软链测试
        recommended_tools: [read_file]
        ---

        正文
        """
        .formatted(id, name);
  }

  private static String sha256(Path file) throws IOException {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
      StringBuilder text = new StringBuilder(digest.length * 2);
      for (byte value : digest) {
        text.append(Character.forDigit((value >> 4) & 0xF, 16));
        text.append(Character.forDigit(value & 0xF, 16));
      }
      return text.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static List<String> fieldNames(JsonNode node) {
    List<String> names = new ArrayList<>();
    node.fieldNames().forEachRemaining(names::add);
    return names;
  }

  private static List<String> ids(JsonNode array) {
    List<String> values = new ArrayList<>();
    for (JsonNode node : array) {
      values.add(node.path("id").asText());
    }
    return values;
  }

  private static List<String> texts(JsonNode array) {
    List<String> values = new ArrayList<>();
    for (JsonNode node : array) {
      values.add(node.asText());
    }
    return values;
  }

  private static void clearChildren(Path root) throws IOException {
    if (!Files.isDirectory(root)) {
      return;
    }
    try (Stream<Path> children = Files.list(root)) {
      for (Path child : children.toList()) {
        try (Stream<Path> walk = Files.walk(child)) {
          for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
            Files.deleteIfExists(path);
          }
        }
      }
    }
  }

  private static Path tempDir(String prefix) {
    try {
      Path path = Files.createTempDirectory(prefix);
      path.toFile().deleteOnExit();
      return path;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
