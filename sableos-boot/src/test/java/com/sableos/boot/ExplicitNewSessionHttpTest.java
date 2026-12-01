package com.sableos.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.channel.cli.CliChannel;
import com.sableos.cli.SableOsRuntime;
import com.sableos.core.scheduler.AgentScheduler;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionMessage;
import com.sableos.storage.LlmCall;
import com.sableos.storage.LlmCallRepository;
import com.sableos.storage.SessionRepository;
import com.sableos.storage.ToolInvocation;
import com.sableos.storage.ToolInvocationRepository;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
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

/**
 * 显式新建会话的整机验收：真 HTTP、真 SQLite、真命令行通道、mock provider。
 *
 * <p>身份和是否接着旧会话都由 {@link SessionManager} 的持久化实现决定，测试不替换它。
 */
@SpringBootTest(
    classes = SableOsRuntime.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ExplicitNewSessionHttpTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Path WORKSPACE = tempWorkspace();
  private static final String PROFILE = "mock-agent";
  private static final String SCHEDULE_PROFILE = "schedule-agent";
  private static final String SCHEDULE_KEY = "daily-demo";
  private static final String FACT_A = "事实甲";
  private static final String FACT_B = "事实乙";

  static {
    writeAgent(WORKSPACE.resolve("agents").resolve(PROFILE).resolve("AGENT.md"), PROFILE, false);
    writeAgent(
        WORKSPACE.resolve("agents").resolve(SCHEDULE_PROFILE).resolve("AGENT.md"),
        SCHEDULE_PROFILE,
        true);
  }

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("sableos.providers[0].name", () -> "mock");
    registry.add("sableos.providers[0].type", () -> "mock");
  }

  @Autowired private TestRestTemplate rest;
  @Autowired private SessionManager sessionManager;
  @Autowired private SessionRepository sessionRepository;
  @Autowired private LlmCallRepository llmCallRepository;
  @Autowired private ToolInvocationRepository toolInvocationRepository;
  @Autowired private CliChannel cliChannel;
  @Autowired private AgentScheduler scheduler;

  @BeforeAll
  void registerSchedules() {
    scheduler.registerAll();
  }

  @Test
  @DisplayName("场景1_活动粘性会话被接着用_显式新开两条空历史且不调模型")
  void scene1_resumesActiveSticky_thenTwoExplicitNewsStayEmptyUntilAMessage() throws Exception {
    String user = "scene1";
    JsonNode first = post("/api/v1/sessions", Map.of("profile", PROFILE, "userId", user));
    String stickyId = first.path("data").path("id").asText();
    assertThat(stickyId).isEqualTo("web:" + user + ":" + PROFILE);

    post("/api/v1/sessions/" + stickyId + "/messages", Map.of("content", "记住：" + FACT_A));
    JsonNode second = post("/api/v1/sessions", Map.of("profile", PROFILE, "userId", user));
    assertThat(second.path("data").path("id").asText()).isEqualTo(stickyId);
    assertThat(messagesOf(stickyId).toString()).contains(FACT_A);
    int stickyLlm = llmCallsOf(stickyId).size();
    assertThat(stickyLlm).isEqualTo(2);

    JsonNode fresh = post("/api/v1/sessions", body(user, true));
    String freshId = fresh.path("data").path("id").asText();
    JsonNode another = post("/api/v1/sessions", body(user, true));
    String anotherId = another.path("data").path("id").asText();

    assertThat(freshId).isNotEqualTo(stickyId).isNotEqualTo(anotherId);
    assertThat(anotherId).isNotEqualTo(stickyId);
    assertThat(fresh.path("data").path("messages")).isEmpty();
    assertThat(another.path("data").path("messages")).isEmpty();
    assertThat(fresh.path("data").path("status").asText()).isEqualTo("active");
    assertThat(llmCallsOf(freshId)).isEmpty();
    assertThat(llmCallsOf(anotherId)).isEmpty();
    assertThat(messagesOf(stickyId).toString()).contains(FACT_A);
    assertThat(get("/api/v1/sessions/" + stickyId).path("data").path("status").asText())
        .isEqualTo("active");

    post("/api/v1/sessions/" + freshId + "/messages", Map.of("content", "记住：" + FACT_B));

    JsonNode memory = get("/api/v1/agents/" + PROFILE + "/memory").path("data");
    assertThat(memory.path("content").asText()).contains(FACT_A).contains(FACT_B);
    assertThat(llmCallsOf(freshId)).hasSize(2);
    assertThat(toolCallsOf(freshId)).hasSize(1);
    assertThat(toolCallsOf(freshId).get(0).getToolName()).isEqualTo("save_memory");
    assertThat(llmCallsOf(stickyId)).hasSize(stickyLlm);
    assertThat(toolCallsOf(stickyId)).hasSize(1);
    assertThat(messagesOf(anotherId)).isEmpty();
  }

  @Test
  @DisplayName("场景2_归档后的默认创建另开_按旧标识仍能读能发")
  void scene2_archivedStickySplits_butByIdStillReceives() throws Exception {
    String user = "scene2";
    String stickyId =
        post("/api/v1/sessions", Map.of("profile", PROFILE, "userId", user))
            .path("data")
            .path("id")
            .asText();
    post("/api/v1/sessions/" + stickyId + "/messages", Map.of("content", "记住：留下"));
    int beforeArchive = messagesOf(stickyId).size();
    delete("/api/v1/sessions/" + stickyId);

    String splitId =
        post("/api/v1/sessions", Map.of("profile", PROFILE, "userId", user))
            .path("data")
            .path("id")
            .asText();
    String splitAgainId =
        post("/api/v1/sessions", Map.of("profile", PROFILE, "userId", user))
            .path("data")
            .path("id")
            .asText();

    assertThat(splitId).isNotEqualTo(stickyId);
    assertThat(splitAgainId).isNotEqualTo(splitId).isNotEqualTo(stickyId);
    assertThat(messagesOf(splitId)).isEmpty();
    JsonNode archived = get("/api/v1/sessions/" + stickyId).path("data");
    assertThat(archived.path("status").asText()).isEqualTo("archived");
    assertThat(archived.path("messages")).hasSize(beforeArchive);
    assertThat(archived.path("messages").toString()).contains("留下");

    post("/api/v1/sessions/" + stickyId + "/messages", Map.of("content", "记住：归档后追加"));

    assertThat(messagesOf(stickyId).size()).isGreaterThan(beforeArchive);
    assertThat(messagesOf(stickyId).toString()).contains("留下").contains("归档后追加");
    assertThat(messagesOf(splitId)).isEmpty();
    assertThat(messagesOf(splitAgainId)).isEmpty();
  }

  @Test
  @DisplayName("预先插入的三段式标识在新开会话之后仍能按标识读写")
  void preexistingThreePartId_isAddressableAfterExplicitNew() throws Exception {
    String legacyId = "web:prechange:" + PROFILE;
    Instant created = Instant.parse("2024-06-01T00:00:00Z");
    sessionManager.save(
        Session.rehydrate(
            legacyId,
            PROFILE,
            "web",
            "prechange",
            "active",
            created,
            created,
            List.of(SessionMessage.user("改造前"))));

    JsonNode loaded = get("/api/v1/sessions/" + legacyId).path("data");
    assertThat(loaded.path("messages").toString()).contains("改造前");

    String freshId =
        post("/api/v1/sessions", body("prechange", true)).path("data").path("id").asText();
    assertThat(freshId).isNotEqualTo(legacyId);
    assertThat(llmCallsOf(freshId)).isEmpty();

    post("/api/v1/sessions/" + legacyId + "/messages", Map.of("content", "记住：仍写旧行"));

    assertThat(messagesOf(legacyId).toString()).contains("改造前").contains("仍写旧行");
    assertThat(messagesOf(freshId)).isEmpty();
    assertThat(llmCallsOf(freshId)).isEmpty();
  }

  @Test
  @DisplayName("管理台固定会话归档后仍是同一条")
  void adminFixedSession_staysStickyAfterArchive() throws Exception {
    String adminId = "admin:console:" + PROFILE;
    assertThat(get("/api/v1/agents/" + PROFILE + "/session").path("data").path("id").asText())
        .isEqualTo(adminId);
    assertThat(get("/api/v1/agents/" + PROFILE + "/session").path("data").path("id").asText())
        .isEqualTo(adminId);

    post("/api/v1/agents/" + PROFILE + "/session/messages", Map.of("content", "记住：管理台甲"));
    int afterFirst = messagesOf(adminId).size();
    post("/api/v1/agents/" + PROFILE + "/session/messages", Map.of("content", "记住：管理台乙"));
    assertThat(messagesOf(adminId).size()).isGreaterThan(afterFirst);
    assertThat(get("/api/v1/agents/" + PROFILE + "/session").path("data").path("id").asText())
        .isEqualTo(adminId);

    delete("/api/v1/sessions/" + adminId);
    JsonNode archived = get("/api/v1/agents/" + PROFILE + "/session").path("data");
    assertThat(archived.path("id").asText()).isEqualTo(adminId);
    int archivedCount = archived.path("messages").size();

    post("/api/v1/agents/" + PROFILE + "/session/messages", Map.of("content", "记住：管理台归档后"));
    JsonNode after = get("/api/v1/sessions/" + adminId).path("data");
    assertThat(after.path("id").asText()).isEqualTo(adminId);
    assertThat(after.path("messages").size()).isGreaterThan(archivedCount);
  }

  @Test
  @DisplayName("定时任务归档后仍写回同一条会话")
  void scheduler_staysStickyAfterArchive() throws Exception {
    long scheduleId = scheduleId();
    String sessionId = runSchedule(scheduleId);
    assertThat(sessionId).isEqualTo("scheduler:scheduler:" + SCHEDULE_PROFILE);
    int afterFirst = messagesOf(sessionId).size();
    assertThat(afterFirst).isPositive();

    assertThat(runSchedule(scheduleId)).isEqualTo(sessionId);
    int afterSecond = messagesOf(sessionId).size();
    assertThat(afterSecond).isGreaterThan(afterFirst);

    delete("/api/v1/sessions/" + sessionId);
    assertThat(get("/api/v1/sessions/" + sessionId).path("data").path("status").asText())
        .isEqualTo("archived");
    assertThat(runSchedule(scheduleId)).isEqualTo(sessionId);
    JsonNode after = get("/api/v1/sessions/" + sessionId).path("data");
    assertThat(after.path("id").asText()).isEqualTo(sessionId);
    assertThat(after.path("messages").size()).isGreaterThan(afterSecond);
    assertThat(
            get("/api/v1/agents/" + SCHEDULE_PROFILE + "/memory")
                .path("data")
                .path("content")
                .asText())
        .contains("定时事实");
  }

  @Test
  @DisplayName("会话列表能分行显示同一Agent且最多100条")
  void list_showsDistinctRows_andCapsAtNewest100() throws Exception {
    String user = "listed";
    String firstId =
        post("/api/v1/sessions", Map.of("profile", PROFILE, "userId", user))
            .path("data")
            .path("id")
            .asText();
    String secondId = post("/api/v1/sessions", body(user, true)).path("data").path("id").asText();
    JsonNode listed = get("/api/v1/sessions").path("data");
    JsonNode firstRow = findById(listed, firstId).orElseThrow();
    JsonNode secondRow = findById(listed, secondId).orElseThrow();
    assertThat(firstRow.path("id").asText()).isNotEqualTo(secondRow.path("id").asText());
    assertThat(firstRow.path("profileName").asText()).isEqualTo(PROFILE);
    assertThat(secondRow.path("profileName").asText()).isEqualTo(PROFILE);
    assertThat(firstRow.path("status").asText()).isNotBlank();
    assertThat(secondRow.path("status").asText()).isNotBlank();
    assertThat(firstRow.path("lastActiveAt").asText()).isNotBlank();
    assertThat(secondRow.path("lastActiveAt").asText()).isNotBlank();

    Instant base = Instant.parse("2099-01-01T00:00:00Z");
    for (int index = 0; index <= 100; index++) {
      sessionManager.save(
          Session.rehydrate(
              String.format("cap:list:agent:%03d", index),
              "cap-agent",
              "cap",
              "list",
              "active",
              base,
              base.plusSeconds(index),
              List.of()));
    }

    JsonNode capped = get("/api/v1/sessions").path("data");
    assertThat(capped).hasSize(100);
    assertThat(findById(capped, "cap:list:agent:100")).isPresent();
    assertThat(findById(capped, "cap:list:agent:000")).isEmpty();
    assertThat(findById(capped, "cap:list:agent:099").orElseThrow().path("profileName").asText())
        .isEqualTo("cap-agent");
    assertThat(findById(capped, "cap:list:agent:100").orElseThrow().path("status").asText())
        .isEqualTo("active");
    assertThat(findById(capped, "cap:list:agent:100").orElseThrow().path("lastActiveAt").asText())
        .isNotBlank();
  }

  @Test
  @DisplayName("命令行新开继续和缺失标识_不调模型")
  void cli_newResumeAndMissingIdentity_doNotCallModel() throws Exception {
    long before = sessionRepository.count();
    ByteArrayOutputStream rejected = new ByteArrayOutputStream();
    PrintStream rejectedOut = new PrintStream(rejected, true, StandardCharsets.UTF_8);

    assertThat(
            cliChannel.openConversation(
                PROFILE, "cli-missing", false, "cli:nobody:missing", rejectedOut))
        .isNull();
    assertThat(
            cliChannel.openConversation(
                PROFILE, "cli-missing", true, "cli:nobody:somewhere", rejectedOut))
        .isNull();
    assertThat(cliChannel.openConversation(PROFILE, "cli-missing", false, "", rejectedOut))
        .isNull();
    String rejection = rejected.toString(StandardCharsets.UTF_8);
    assertThat(rejection).contains("会话不存在: cli:nobody:missing");
    assertThat(rejection).contains("不能同时新开并指定会话。");
    assertThat(rejection).contains("会话不存在: ");
    assertThat(sessionRepository.count()).isEqualTo(before);

    String stickyId = "cli:cli-user:" + PROFILE;
    ByteArrayOutputStream firstOut = new ByteArrayOutputStream();
    cliChannel.run(
        PROFILE,
        "cli-user",
        false,
        null,
        reader("/quit\n"),
        new PrintStream(firstOut, true, StandardCharsets.UTF_8));
    ByteArrayOutputStream secondOut = new ByteArrayOutputStream();
    cliChannel.run(
        PROFILE,
        "cli-user",
        false,
        null,
        reader("/quit\n"),
        new PrintStream(secondOut, true, StandardCharsets.UTF_8));

    String firstTranscript = firstOut.toString(StandardCharsets.UTF_8);
    String secondTranscript = secondOut.toString(StandardCharsets.UTF_8);
    assertThat(firstTranscript).contains("已连接").contains("再见。");
    assertThat(secondTranscript).contains("已连接").contains("再见。");
    Session sticky = sessionManager.get(stickyId).orElseThrow();
    assertThat(sticky.messages()).isEmpty();
    assertThat(llmCallsOf(stickyId)).isEmpty();
    assertThat(sessionRepository.findById(stickyId)).isPresent();

    ByteArrayOutputStream freshOut = new ByteArrayOutputStream();
    Session fresh =
        cliChannel.openConversation(
            PROFILE,
            "cli-user",
            true,
            null,
            new PrintStream(freshOut, true, StandardCharsets.UTF_8));
    assertThat(fresh).isNotNull();
    assertThat(fresh.id()).isNotEqualTo(stickyId);
    assertThat(fresh.messages()).isEmpty();
    assertThat(fresh.status()).isEqualTo("active");
    assertThat(llmCallsOf(fresh.id())).isEmpty();

    fresh.appendUserMessage("指定这一条");
    sessionManager.save(fresh);
    Session resumed =
        cliChannel.openConversation(
            PROFILE,
            "cli-user",
            false,
            fresh.id(),
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    assertThat(resumed.id()).isEqualTo(fresh.id());
    assertThat(resumed.messages()).hasSize(1);
    assertThat(resumed.messages().get(0).content()).isEqualTo("指定这一条");

    sessionManager.archive(stickyId);
    Session split =
        cliChannel.openConversation(
            PROFILE,
            "cli-user",
            false,
            null,
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    assertThat(split.id()).isNotEqualTo(stickyId).isNotEqualTo(fresh.id());
    assertThat(split.messages()).isEmpty();
    assertThat(sessionManager.get(stickyId).orElseThrow().messages()).isEmpty();
    assertThat(sessionManager.get(stickyId).orElseThrow().status()).isEqualTo("archived");
    System.out.println(
        "cli-session sticky="
            + stickyId
            + " resumed="
            + stickyId
            + " fresh="
            + fresh.id()
            + " split="
            + split.id());
    System.out.println("cli-session transcript=" + firstTranscript.replace('\n', '|'));
  }

  private long scheduleId() throws IOException {
    JsonNode tasks = get("/api/v2/schedules").path("data");
    for (JsonNode task : tasks) {
      if (SCHEDULE_PROFILE.equals(task.path("profileName").asText())
          && SCHEDULE_KEY.equals(task.path("scheduleKey").asText())) {
        return task.path("scheduleId").asLong();
      }
    }
    throw new AssertionError("未登记定时任务: " + SCHEDULE_PROFILE);
  }

  private String runSchedule(long scheduleId) throws IOException {
    return post("/api/v2/schedules/" + scheduleId + "/run", Map.of())
        .path("data")
        .path("sessionId")
        .asText();
  }

  private JsonNode messagesOf(String sessionId) throws IOException {
    return get("/api/v1/sessions/" + sessionId).path("data").path("messages");
  }

  private static Map<String, Object> body(String userId, boolean newConversation) {
    return Map.of("profile", PROFILE, "userId", userId, "newConversation", newConversation);
  }

  private JsonNode post(String path, Object body) throws IOException {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    ResponseEntity<String> response =
        rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    assertThat(response.getStatusCode().is2xxSuccessful())
        .as("POST %s 应成功，实际 %s，body=%s", path, response.getStatusCode(), response.getBody())
        .isTrue();
    return MAPPER.readTree(response.getBody());
  }

  private JsonNode get(String path) throws IOException {
    ResponseEntity<String> response = rest.getForEntity(path, String.class);
    assertThat(response.getStatusCode().is2xxSuccessful())
        .as("GET %s 应成功，实际 %s，body=%s", path, response.getStatusCode(), response.getBody())
        .isTrue();
    return MAPPER.readTree(response.getBody());
  }

  private void delete(String path) {
    ResponseEntity<String> response =
        rest.exchange(path, HttpMethod.DELETE, HttpEntity.EMPTY, String.class);
    assertThat(response.getStatusCode().is2xxSuccessful())
        .as("DELETE %s 应成功，实际 %s，body=%s", path, response.getStatusCode(), response.getBody())
        .isTrue();
  }

  private List<LlmCall> llmCallsOf(String sessionId) {
    return llmCallRepository.findAll().stream()
        .filter(row -> sessionId.equals(row.getSessionId()))
        .toList();
  }

  private List<ToolInvocation> toolCallsOf(String sessionId) {
    return toolInvocationRepository.findAll().stream()
        .filter(row -> sessionId.equals(row.getSessionId()))
        .toList();
  }

  private static Optional<JsonNode> findById(JsonNode array, String id) {
    for (JsonNode node : array) {
      if (id.equals(node.path("id").asText())) {
        return Optional.of(node);
      }
    }
    return Optional.empty();
  }

  private static BufferedReader reader(String script) {
    return new BufferedReader(
        new InputStreamReader(
            new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)),
            StandardCharsets.UTF_8));
  }

  private static Path tempWorkspace() {
    try {
      Path path = Files.createTempDirectory("sableos-explicit-new-");
      path.toFile().deleteOnExit();
      return path;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void writeAgent(Path agentFile, String name, boolean scheduled) {
    String schedule =
        scheduled
            ? "schedules:\n"
                + "  - id: "
                + SCHEDULE_KEY
                + "\n"
                + "    cron: \"0 0 8 * * *\"\n"
                + "    zone: Asia/Shanghai\n"
                + "    message: \"记住：定时事实\"\n"
            : "";
    String markdown =
        "---\n"
            + "name: "
            + name
            + "\n"
            + "description: 显式新建会话验收 Agent\n"
            + "provider:\n"
            + "  name: mock\n"
            + "  model: mock-model\n"
            + "tools:\n"
            + "  - save_memory\n"
            + schedule
            + "settings:\n"
            + "  max_iterations: 5\n"
            + "  max_history_turns: 20\n"
            + "---\n\n"
            + "你是 "
            + name
            + "，只用于验证显式新建会话。\n";
    try {
      Files.createDirectories(agentFile.getParent());
      Files.writeString(agentFile, markdown, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
