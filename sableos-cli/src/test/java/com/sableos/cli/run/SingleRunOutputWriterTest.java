package com.sableos.cli.run;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunEventType;
import com.sableos.core.run.RunSummary;
import com.sableos.core.run.SingleRunError;
import com.sableos.core.run.SingleRunOutput;
import com.sableos.core.run.SingleRunOutputFormat;
import com.sableos.core.run.SingleRunUsage;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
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
