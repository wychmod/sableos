package com.sableos.cli.run;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.SingleRunError;
import com.sableos.core.run.SingleRunOutput;
import com.sableos.core.run.SingleRunOutputFormat;
import com.sableos.core.run.SingleRunUsage;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.PrintStream;
import java.time.Instant;
import java.util.concurrent.locks.ReentrantLock;

/**
 * {@code --output text|json|jsonl} 的唯一 stdout 格式化出口。
 *
 * <p>JSON 字段集合固定，缺失值为 {@code null} 也显式输出（绝不使用 NON_NULL）；JSONL 每行立即 flush，且只允许一条 {@code
 * RUN_TERMINAL}。并发工具事件由 {@link ReentrantLock} 串行化，锁内只做内存格式化与小段 IO。
 */
public final class SingleRunOutputWriter {

  private static final String STATUS_COMPLETED = "COMPLETED";
  private static final String NEWLINE = "\n";

  private final PrintStream out;
  private final ObjectMapper mapper;
  private final ReentrantLock writeLock = new ReentrantLock();
  private boolean terminalWritten;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：PrintStream 是调用方注入的唯一输出汇（生产为捕获的 stdout），本类只写入、不返回该字段，"
              + "也不暴露其内部状态。撤销条件：新增返回 out 的 getter 或在多处共享可变流。")
  public SingleRunOutputWriter(PrintStream out) {
    this.out = out;
    this.mapper = new ObjectMapper();
  }

  /**
   * 写出最终结果；TEXT 失败态保持 stdout 为空，JSONL 的终态由事件流负责。
   *
   * @param format 输出模式
   * @param output 终态视图
   */
  public void writeFinal(SingleRunOutputFormat format, SingleRunOutput output) {
    if (format == SingleRunOutputFormat.TEXT) {
      writeText(output);
    } else if (format == SingleRunOutputFormat.JSON) {
      writeJson(output);
    }
  }

  /**
   * 写一行 JSONL 运行事件。
   *
   * @param event 统一运行事件
   * @return 是否实际写出（重复终态返回 false）
   */
  public boolean writeEvent(RunEvent event) {
    if (event == null) {
      return false;
    }
    writeLock.lock();
    try {
      if (event.type() != null && event.type().isTerminal()) {
        if (terminalWritten) {
          return false;
        }
        terminalWritten = true;
      }
      out.print(mapper.writeValueAsString(eventNode(event)));
      out.print('\n');
      out.flush();
      return true;
    } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
      throw new IllegalStateException("运行事件序列化失败", failure);
    } finally {
      writeLock.unlock();
    }
  }

  private void writeText(SingleRunOutput output) {
    if (output == null || !STATUS_COMPLETED.equals(output.status())) {
      return;
    }
    String reply = output.reply() == null ? "" : output.reply();
    writeLock.lock();
    try {
      out.print(reply);
      if (!reply.endsWith(NEWLINE)) {
        out.print('\n');
      }
      out.flush();
    } finally {
      writeLock.unlock();
    }
  }

  private void writeJson(SingleRunOutput output) {
    writeLock.lock();
    try {
      out.print(mapper.writeValueAsString(outputNode(output)));
      out.print('\n');
      out.flush();
    } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
      throw new IllegalStateException("单次运行结果序列化失败", failure);
    } finally {
      writeLock.unlock();
    }
  }

  private ObjectNode outputNode(SingleRunOutput output) {
    ObjectNode node = mapper.createObjectNode();
    node.put("status", output.status());
    node.put("exitCode", output.exitCode());
    putNullable(node, "agent", output.agent());
    putNullable(node, "runId", output.runId());
    putNullable(node, "sessionId", output.sessionId());
    putNullable(node, "traceId", output.traceId());
    putNullable(node, "reply", output.reply());
    if (output.error() == null) {
      node.putNull("error");
    } else {
      node.set("error", errorNode(output.error()));
    }
    if (output.usage() == null) {
      node.putNull("usage");
    } else {
      node.set("usage", usageNode(output.usage()));
    }
    node.put("durationMs", output.durationMs());
    node.put("partialOutputIncomplete", output.partialOutputIncomplete());
    putInstant(node, "finishedAt", output.finishedAt());
    return node;
  }

  private ObjectNode usageNode(SingleRunUsage usage) {
    ObjectNode node = mapper.createObjectNode();
    putNullable(node, "promptTokens", usage.promptTokens());
    putNullable(node, "completionTokens", usage.completionTokens());
    putNullable(node, "totalTokens", usage.totalTokens());
    putNullable(node, "cacheReadTokens", usage.cacheReadTokens());
    putNullable(node, "cacheWriteTokens", usage.cacheWriteTokens());
    node.put("llmCallCount", usage.llmCallCount());
    ArrayNode missing = node.putArray("missingFields");
    usage.missingFields().forEach(missing::add);
    return node;
  }

  private ObjectNode errorNode(SingleRunError error) {
    ObjectNode node = mapper.createObjectNode();
    putNullable(node, "code", error.code());
    putNullable(node, "message", error.message());
    return node;
  }

  private ObjectNode eventNode(RunEvent event) {
    ObjectNode node = mapper.createObjectNode();
    putNullable(node, "eventId", event.eventId());
    putNullable(node, "runId", event.runId());
    putNullable(node, "sessionId", event.sessionId());
    putNullable(node, "traceId", event.traceId());
    node.put("seq", event.seq());
    putNullable(node, "type", event.type() == null ? null : event.type().name());
    putInstant(node, "timestamp", event.timestamp());
    JsonNode payload = mapper.valueToTree(event.payload());
    node.set("payload", payload == null ? mapper.createObjectNode() : payload);
    return node;
  }

  private static void putNullable(ObjectNode node, String field, String value) {
    if (value == null) {
      node.putNull(field);
    } else {
      node.put(field, value);
    }
  }

  private static void putNullable(ObjectNode node, String field, Integer value) {
    if (value == null) {
      node.putNull(field);
    } else {
      node.put(field, value);
    }
  }

  private static void putInstant(ObjectNode node, String field, Instant value) {
    if (value == null) {
      node.putNull(field);
    } else {
      node.put(field, value.toString());
    }
  }
}
