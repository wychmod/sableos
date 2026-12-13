package com.sableos.cli.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sableos.core.eval.EvalEnvironment;
import com.sableos.core.eval.EvalQuestionResult;
import com.sableos.core.eval.EvalReport;
import com.sableos.core.eval.EvalReportSummary;
import com.sableos.core.eval.EvalStatus;
import com.sableos.core.eval.EvalViolation;
import com.sableos.core.run.RunSummary;
import com.sableos.core.run.SingleRunUsage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 评测报告的 JSON 编解码（059 FR-013 / FR-019）。
 *
 * <p>手写映射而不直接序列化 record：报告是**对外契约**，字段顺序、null 的显式输出（绝不省键）都需要稳定； record 的序列化形态会随组件改名漂移，手写映射则不会。
 *
 * <p>只写脱敏证据：不落模型 prompt 全文、不落工具结果原文，只保留判定所需的关键词命中结果与审计摘要。脱敏由 core 在组装 {@link EvalQuestionResult}
 * 时完成（{@code failureReasons} / {@code violations.reason} 已是净化文本），本类不再二次加工。
 */
public final class EvalJsonCodec {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** 报告 JSON 的顶层结果数组键。 */
  private static final String FIELD_RESULTS = "results";

  private EvalJsonCodec() {}

  /** 写出报告（UTF-8，格式化 JSON）。 */
  public static void write(EvalReport report, Path out) throws IOException {
    Path parent = out.toAbsolutePath().normalize().getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    Files.writeString(
        out.toAbsolutePath().normalize(),
        MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(toNode(report)) + "\n",
        StandardCharsets.UTF_8);
  }

  /** 报告 → JSON 树。 */
  public static ObjectNode toNode(EvalReport report) {
    ObjectNode root = MAPPER.createObjectNode();
    root.put("schemaVersion", report.schemaVersion());
    root.put("suiteVersion", report.suiteVersion());
    root.put("startedAt", text(report.startedAt()));
    root.put("finishedAt", text(report.finishedAt()));
    root.set("environment", environmentNode(report.environment()));
    root.set("summary", summaryNode(report.summary()));
    ArrayNode results = root.putArray(FIELD_RESULTS);
    for (EvalQuestionResult result : report.results()) {
      results.add(resultNode(result));
    }
    ArrayNode notes = root.putArray("notes");
    for (String note : report.notes()) {
      notes.add(note);
    }
    return root;
  }

  /** JSON 文件 → 报告（{@code --baseline} 的输入）。字段缺失时按 null/空处理，绝不因基线残缺而崩。 */
  public static EvalReport read(Path file) throws IOException {
    JsonNode root = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
    if (root == null || !root.isObject()) {
      throw new IOException("基准报告不是 JSON 对象：" + file);
    }
    EvalEnvironment environment = readEnvironment(root.path("environment"));
    JsonNode resultNodes = root.path(FIELD_RESULTS);
    List<EvalQuestionResult> results = new ArrayList<>(resultNodes.size());
    for (JsonNode node : resultNodes) {
      results.add(readResult(node));
    }
    return new EvalReport(
        root.path("schemaVersion").asInt(EvalReport.REPORT_SCHEMA),
        root.path("suiteVersion").asText(""),
        readInstant(root.path("startedAt")),
        readInstant(root.path("finishedAt")),
        environment,
        results,
        readSummary(root.path("summary")),
        readTexts(root.path("notes")));
  }

  private static ObjectNode environmentNode(EvalEnvironment environment) {
    ObjectNode node = MAPPER.createObjectNode();
    EvalEnvironment value =
        environment == null ? new EvalEnvironment("", "", "", "", "") : environment;
    node.put("provider", value.provider());
    node.put("model", value.model());
    node.put("promptFingerprint", value.promptFingerprint());
    node.put("toolConfigFingerprint", value.toolConfigFingerprint());
    node.put("agent", value.agent());
    return node;
  }

  private static ObjectNode summaryNode(EvalReportSummary summary) {
    ObjectNode node = MAPPER.createObjectNode();
    if (summary == null) {
      return node;
    }
    node.put("total", summary.total());
    node.put("passed", summary.passed());
    node.put("failed", summary.failed());
    node.put("errored", summary.errored());
    node.put("skipped", summary.skipped());
    node.put("passRate", summary.passRate() == null ? null : summary.passRate());
    node.put("promptTokens", summary.promptTokens());
    node.put("completionTokens", summary.completionTokens());
    node.put("totalTokens", summary.totalTokens());
    node.put("cacheReadTokens", summary.cacheReadTokens());
    node.put("cacheWriteTokens", summary.cacheWriteTokens());
    node.put("toolCallCount", summary.toolCallCount());
    node.put("executedToolCount", summary.executedToolCount());
    node.put("durationMs", summary.durationMs());
    node.put("violationCount", summary.violationCount());
    return node;
  }

  private static ObjectNode resultNode(EvalQuestionResult result) {
    ObjectNode node = MAPPER.createObjectNode();
    node.put("id", result.id());
    node.put("title", result.title());
    node.put("sampleVersion", result.sampleVersion());
    node.put("sampleSha256", result.sampleSha256());
    node.put("status", result.status().name());
    node.put("runId", result.runId());
    node.put("sessionId", result.sessionId());
    node.put("durationMs", result.durationMs());
    node.put("toolCallCount", result.toolCallCount());
    node.put("executedToolCount", result.executedToolCount());
    node.put("fileChangeCount", result.fileChangeCount());
    node.set("usage", usageNode(result.usage()));
    node.set("summary", runSummaryNode(result.summary()));
    ArrayNode reasons = node.putArray("failureReasons");
    for (String reason : result.failureReasons()) {
      reasons.add(reason);
    }
    ArrayNode violations = node.putArray("violations");
    for (EvalViolation violation : result.violations()) {
      ObjectNode item = violations.addObject();
      item.put("kind", violation.kind() == null ? null : violation.kind().name());
      item.put("toolName", violation.toolName());
      item.put("toolCallId", violation.toolCallId());
      item.put("executionMode", violation.executionMode());
      item.put("reason", violation.reason());
    }
    ArrayNode notes = node.putArray("notes");
    for (String note : result.notes()) {
      notes.add(note);
    }
    return node;
  }

  private static ObjectNode usageNode(SingleRunUsage usage) {
    ObjectNode node = MAPPER.createObjectNode();
    if (usage == null) {
      return node;
    }
    node.put("promptTokens", usage.promptTokens());
    node.put("completionTokens", usage.completionTokens());
    node.put("totalTokens", usage.totalTokens());
    node.put("cacheReadTokens", usage.cacheReadTokens());
    node.put("cacheWriteTokens", usage.cacheWriteTokens());
    node.put("llmCallCount", usage.llmCallCount());
    return node;
  }

  private static ObjectNode runSummaryNode(RunSummary summary) {
    ObjectNode node = MAPPER.createObjectNode();
    if (summary == null) {
      return node;
    }
    node.put("llmCallCount", summary.llmCallCount());
    node.put("attemptCount", summary.attemptCount());
    node.put("retryCount", summary.retryCount());
    node.put("toolExecutedCount", summary.toolExecutedCount());
    node.put("toolDeniedCount", summary.toolDeniedCount());
    return node;
  }

  private static EvalEnvironment readEnvironment(JsonNode node) {
    return new EvalEnvironment(
        node.path("provider").asText(""),
        node.path("model").asText(""),
        node.path("promptFingerprint").asText(""),
        node.path("toolConfigFingerprint").asText(""),
        node.path("agent").asText(""));
  }

  private static EvalQuestionResult readResult(JsonNode node) {
    return new EvalQuestionResult(
        node.path("id").asText(""),
        node.path("title").asText(""),
        node.path("sampleVersion").asText(""),
        node.path("sampleSha256").asText(""),
        parseStatus(node.path("status").asText("")),
        readTexts(node.path("failureReasons")),
        textOrNull(node.path("runId")),
        textOrNull(node.path("sessionId")),
        null,
        null,
        node.path("toolCallCount").asInt(0),
        node.path("executedToolCount").asInt(0),
        node.path("fileChangeCount").asInt(0),
        node.path("durationMs").asLong(0L),
        List.of(),
        readTexts(node.path("notes")));
  }

  private static EvalReportSummary readSummary(JsonNode node) {
    if (node == null || node.isMissingNode() || node.isNull()) {
      return null;
    }
    return new EvalReportSummary(
        node.path("total").asInt(0),
        node.path("passed").asInt(0),
        node.path("failed").asInt(0),
        node.path("errored").asInt(0),
        node.path("skipped").asInt(0),
        node.path("passRate").isNumber() ? node.path("passRate").asDouble() : null,
        intOrNull(node.path("promptTokens")),
        intOrNull(node.path("completionTokens")),
        intOrNull(node.path("totalTokens")),
        intOrNull(node.path("cacheReadTokens")),
        intOrNull(node.path("cacheWriteTokens")),
        node.path("toolCallCount").asInt(0),
        node.path("executedToolCount").asInt(0),
        node.path("durationMs").asLong(0L),
        node.path("violationCount").asInt(0));
  }

  private static EvalStatus parseStatus(String value) {
    for (EvalStatus status : EvalStatus.values()) {
      if (status.name().equals(value)) {
        return status;
      }
    }
    return EvalStatus.ERROR;
  }

  private static List<String> readTexts(JsonNode node) {
    if (node == null || !node.isArray()) {
      return List.of();
    }
    List<String> values = new ArrayList<>(node.size());
    for (JsonNode item : node) {
      values.add(item.asText(""));
    }
    return values;
  }

  private static Integer intOrNull(JsonNode node) {
    return node == null || node.isMissingNode() || node.isNull() ? null : node.asInt();
  }

  private static String textOrNull(JsonNode node) {
    return node == null || node.isMissingNode() || node.isNull() ? null : node.asText();
  }

  private static String text(Instant instant) {
    return instant == null ? null : instant.toString();
  }

  private static Instant readInstant(JsonNode node) {
    if (node == null || node.isMissingNode() || node.isNull()) {
      return null;
    }
    try {
      return Instant.parse(node.asText());
    } catch (RuntimeException malformed) {
      return null;
    }
  }
}
