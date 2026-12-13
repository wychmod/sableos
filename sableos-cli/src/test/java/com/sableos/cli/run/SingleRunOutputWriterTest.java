package com.sableos.cli.run;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunEventType;
import com.sableos.core.run.RunSummary;
import com.sableos.core.run.SingleRunError;
import com.sableos.core.run.SingleRunIncompleteCode;
import com.sableos.core.run.SingleRunIncompleteReason;
import com.sableos.core.run.SingleRunOutcome;
import com.sableos.core.run.SingleRunOutcomeDetail;
import com.sableos.core.run.SingleRunOutput;
import com.sableos.core.run.SingleRunOutputFormat;
import com.sableos.core.run.SingleRunSubtaskState;
import com.sableos.core.run.SingleRunTaskSource;
import com.sableos.core.run.SingleRunUsage;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SingleRunOutputWriterTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Instant FINISHED = Instant.parse("2026-12-03T10:15:31.005Z");

  @Test
  void jsonAlwaysEmitsAllThirteenFieldsAndDistinguishesNullFromZero() throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    SingleRunOutputWriter writer =
        new SingleRunOutputWriter(new PrintStream(bytes, true, StandardCharsets.UTF_8));

    writer.writeFinal(
        SingleRunOutputFormat.JSON,
        new SingleRunOutput(
            "COMPLETED",
            0,
            "ops",
            "run_1",
            "cli-run:ci:ops:ab",
            "4bf92f3577b34da6a3ce929d0e0e4736",
            "done",
            null,
            new SingleRunUsage(
                120, null, 120, 0, null, 1, List.of("completionTokens", "cacheWriteTokens")),
            428L,
            false,
            FINISHED,
            "COMPLETED",
            new RunSummary("run_1", 4, 4, 2, 1, 1)));

    JsonNode json = MAPPER.readTree(bytes.toString(StandardCharsets.UTF_8));
    assertThat(json.size()).isEqualTo(13);
    assertThat(json.has("error")).isTrue();
    assertThat(json.get("error").isNull()).isTrue();
    assertThat(json.get("reply").asText()).isEqualTo("done");
    assertThat(json.get("usage").get("completionTokens").isNull()).isTrue();
    assertThat(json.get("usage").get("cacheReadTokens").asInt()).isZero();
    assertThat(json.get("usage").get("cacheWriteTokens").isNull()).isTrue();
    assertThat(json.get("usage").get("missingFields").toString())
        .isEqualTo("[\"completionTokens\",\"cacheWriteTokens\"]");
    assertThat(json.get("finishedAt").asText()).isEqualTo(FINISHED.toString());
    assertThat(bytes.toString(StandardCharsets.UTF_8)).endsWith("\n");
  }

  @Test
  void jsonRejectedHasNullRunSessionTraceAndUsage() throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    SingleRunOutputWriter writer =
        new SingleRunOutputWriter(new PrintStream(bytes, true, StandardCharsets.UTF_8));

    writer.writeFinal(
        SingleRunOutputFormat.JSON,
        new SingleRunOutput(
            "REJECTED",
            2,
            "ghost",
            null,
            null,
            null,
            null,
            new SingleRunError(SingleRunError.AGENT_NOT_FOUND, "Agent not found: ghost"),
            null,
            0L,
            false,
            FINISHED));

    JsonNode json = MAPPER.readTree(bytes.toString(StandardCharsets.UTF_8));
    assertThat(json.get("runId").isNull()).isTrue();
    assertThat(json.get("sessionId").isNull()).isTrue();
    assertThat(json.get("traceId").isNull()).isTrue();
    assertThat(json.get("usage").isNull()).isTrue();
    assertThat(json.get("summary").isNull()).isTrue();
    assertThat(json.get("error").get("code").asText()).isEqualTo("AGENT_NOT_FOUND");
  }

  @Test
  void textWritesOnlySuccessfulReplyWithSingleTrailingNewline() {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    SingleRunOutputWriter writer =
        new SingleRunOutputWriter(new PrintStream(bytes, true, StandardCharsets.UTF_8));
    writer.writeFinal(SingleRunOutputFormat.TEXT, output("COMPLETED", 0, "answer"));
    assertThat(bytes.toString(StandardCharsets.UTF_8)).isEqualTo("answer\n");

    bytes.reset();
    writer.writeFinal(SingleRunOutputFormat.TEXT, output("FAILED", 1, null));
    assertThat(bytes.toString(StandardCharsets.UTF_8)).isEmpty();
  }

  @Test
  void jsonlWritesCompactLinesAndExactlyOneTerminalLast() throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    SingleRunOutputWriter writer =
        new SingleRunOutputWriter(new PrintStream(bytes, true, StandardCharsets.UTF_8));

    Map<String, Object> accepted = new LinkedHashMap<>();
    accepted.put("status", "ACCEPTED");
    writer.writeEvent(event("evt_1", 1, RunEventType.RUN_ACCEPTED, accepted));
    writer.writeEvent(event("evt_2", 2, RunEventType.TEXT_DELTA, Map.of("text", "第一段")));
    Map<String, Object> terminal = new LinkedHashMap<>();
    terminal.put("status", "COMPLETED");
    terminal.put(
        "usage",
        new SingleRunUsage(
            1, null, 1, 0, null, 1, List.of("completionTokens", "cacheWriteTokens")));
    writer.writeEvent(event("evt_3", 3, RunEventType.RUN_TERMINAL, terminal));
    boolean duplicate = writer.writeEvent(event("evt_4", 4, RunEventType.RUN_TERMINAL, terminal));

    assertThat(duplicate).isFalse();
    String[] lines = bytes.toString(StandardCharsets.UTF_8).split("\n", -1);
    assertThat(lines).hasSize(4);
    assertThat(lines[3]).isEmpty();
    JsonNode first = MAPPER.readTree(lines[0]);
    assertThat(first.size()).isEqualTo(8);
    assertThat(first.get("seq").asLong()).isEqualTo(1);
    assertThat(first.get("type").asText()).isEqualTo("RUN_ACCEPTED");
    JsonNode last = MAPPER.readTree(lines[2]);
    assertThat(last.get("type").asText()).isEqualTo("RUN_TERMINAL");
    assertThat(last.get("payload").get("usage").get("cacheReadTokens").asInt()).isZero();
    assertThat(last.get("payload").get("usage").get("completionTokens").isNull()).isTrue();
  }

  @Test
  void legacyJsonIsByteExactlyUnchanged() {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    new SingleRunOutputWriter(new PrintStream(bytes, true, StandardCharsets.UTF_8))
        .writeFinal(SingleRunOutputFormat.JSON, partialOutput());

    String expected =
        "{\"status\":\"COMPLETED\",\"exitCode\":0,\"agent\":\"agent\",\"runId\":\"run\","
            + "\"sessionId\":\"session\",\"traceId\":\"trace\",\"reply\":\"partial answer\","
            + "\"error\":null,"
            + "\"usage\":{\"promptTokens\":1,\"completionTokens\":1,\"totalTokens\":2,"
            + "\"cacheReadTokens\":null,\"cacheWriteTokens\":null,\"llmCallCount\":1,"
            + "\"missingFields\":[\"cacheReadTokens\",\"cacheWriteTokens\"]},"
            + "\"summary\":null,\"durationMs\":1,\"partialOutputIncomplete\":false,"
            + "\"finishedAt\":\"2026-12-03T10:15:31.005Z\"}"
            + '\n';
    assertThat(bytes.toString(StandardCharsets.UTF_8)).isEqualTo(expected);
  }

  @Test
  void jsonV2AppendsOutcomeAfterTheUnchangedThirteenFields() throws Exception {
    ByteArrayOutputStream legacy = new ByteArrayOutputStream();
    ByteArrayOutputStream v2 = new ByteArrayOutputStream();
    SingleRunOutput base = partialOutput();
    new SingleRunOutputWriter(new PrintStream(legacy, true, StandardCharsets.UTF_8))
        .writeFinal(SingleRunOutputFormat.JSON, base);
    new SingleRunOutputWriter(new PrintStream(v2, true, StandardCharsets.UTF_8))
        .writeFinal(SingleRunOutputFormat.JSON_V2, base);

    String legacyText = legacy.toString(StandardCharsets.UTF_8);
    String v2Text = v2.toString(StandardCharsets.UTF_8);
    JsonNode legacyJson = MAPPER.readTree(legacyText);
    JsonNode v2Json = MAPPER.readTree(v2Text);

    // 旧格式恰好 13 字段且不含 outcome。
    assertThat(legacyJson.size()).isEqualTo(13);
    assertThat(legacyJson.has("outcome")).isFalse();
    // v2 前 13 个字段同值同序，第 14 个是 outcome。
    assertThat(v2Json.size()).isEqualTo(14);
    List<String> legacyNames = new ArrayList<>();
    legacyJson.fieldNames().forEachRemaining(legacyNames::add);
    List<String> v2Names = new ArrayList<>();
    v2Json.fieldNames().forEachRemaining(v2Names::add);
    assertThat(v2Names.subList(0, 13)).containsExactlyElementsOf(legacyNames);
    assertThat(v2Names.get(13)).isEqualTo("outcome");

    JsonNode outcome = v2Json.get("outcome");
    assertThat(outcome.get("outcome").asText()).isEqualTo("PARTIAL");
    assertThat(outcome.get("stopReason").asText()).isEqualTo("MAX_ITERATIONS");
    assertThat(outcome.get("completed").asBoolean()).isFalse();
    assertThat(outcome.get("taskSource").asText()).isEqualTo("SESSION_TODOS");
    assertThat(outcome.get("subtasks").asText()).isEqualTo("NOT_APPLICABLE");
    assertThat(outcome.get("incompleteReasons")).hasSize(2);
    JsonNode todo = outcome.get("incompleteReasons").get(1);
    assertThat(todo.get("code").asText()).isEqualTo("SESSION_TODO_INCOMPLETE");
    assertThat(todo.get("relatedTaskIds").toString()).isEqualTo("[\"todo:2\"]");
    assertThat(todo.get("message").asText()).contains("没做完");
  }

  @Test
  void jsonV2RejectedStillEmitsOutcomeObject() throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    new SingleRunOutputWriter(new PrintStream(bytes, true, StandardCharsets.UTF_8))
        .writeFinal(
            SingleRunOutputFormat.JSON_V2,
            new SingleRunOutput(
                "REJECTED",
                2,
                "ghost",
                null,
                null,
                null,
                null,
                new SingleRunError(SingleRunError.AGENT_NOT_FOUND, "Agent not found: ghost"),
                null,
                0L,
                false,
                FINISHED));

    JsonNode json = MAPPER.readTree(bytes.toString(StandardCharsets.UTF_8));
    assertThat(json.size()).isEqualTo(14);
    assertThat(json.get("outcome").get("outcome").asText()).isEqualTo("REJECTED");
    assertThat(json.get("outcome").get("taskSource").asText()).isEqualTo("NOT_CHECKED");
    assertThat(json.get("outcome").get("incompleteReasons")).isEmpty();
  }

  private static SingleRunOutput partialOutput() {
    SingleRunOutcomeDetail outcome =
        new SingleRunOutcomeDetail(
            SingleRunOutcome.PARTIAL,
            "MAX_ITERATIONS",
            false,
            SingleRunTaskSource.SESSION_TODOS,
            SingleRunSubtaskState.NOT_APPLICABLE,
            List.of(
                new SingleRunIncompleteReason(
                    SingleRunIncompleteCode.MAX_ITERATIONS, "达到最大轮数，运行被提前停止", List.of()),
                new SingleRunIncompleteReason(
                    SingleRunIncompleteCode.SESSION_TODO_INCOMPLETE,
                    "待办未完成：没做完（pending）",
                    List.of("todo:2"))),
            false);
    return new SingleRunOutput(
        "COMPLETED",
        0,
        "agent",
        "run",
        "session",
        "trace",
        "partial answer",
        null,
        new SingleRunUsage(1, 1, 2, null, null, 1, List.of("cacheReadTokens", "cacheWriteTokens")),
        1L,
        false,
        FINISHED,
        "MAX_ITERATIONS",
        null,
        null,
        outcome);
  }

  private static SingleRunOutput output(String status, int code, String reply) {
    return new SingleRunOutput(
        status,
        code,
        "agent",
        "run",
        "session",
        "trace",
        reply,
        code == 0 ? null : new SingleRunError(SingleRunError.EXECUTION_FAILED, "bad"),
        new SingleRunUsage(1, 1, 2, null, null, 1, List.of("cacheReadTokens", "cacheWriteTokens")),
        1L,
        false,
        FINISHED);
  }

  private static RunEvent event(
      String id, long seq, RunEventType type, Map<String, Object> payload) {
    return new RunEvent(id, "run", "session", "trace", seq, type, FINISHED, payload);
  }
}
