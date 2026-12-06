package com.sableos.core.hook;

import com.sableos.core.profile.Profile;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunEventSink;
import com.sableos.core.run.RunMode;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolInvocationAuditEntry;
import com.sableos.core.tool.ToolInvocationAuditor;
import com.sableos.core.tool.ToolResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** 029 core 测试夹具：内存规则/审计存储与计数工具。 */
final class HookTestFixtures {

  private HookTestFixtures() {}

  static Profile profile(String name, String... tools) {
    return new Profile(
        name,
        "测试 Agent",
        null,
        new Profile.ProviderRef("mock", "mock-model", null),
        List.of(tools),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null));
  }

  static RunContext runContext(String runId, String sessionId, RunMode mode) {
    return new RunContext(
        runId,
        null,
        sessionId,
        "test",
        mode,
        Instant.parse("2026-12-03T00:00:00Z").plusSeconds(60),
        new CancellationToken(),
        null);
  }

  static RunContext runContext(String runId, String sessionId, RunMode mode, RunEventSink sink) {
    return new RunContext(
        runId,
        null,
        sessionId,
        "test",
        mode,
        Instant.parse("2026-12-03T00:00:00Z").plusSeconds(60),
        new CancellationToken(),
        sink);
  }

  static HookRule rule(
      String id,
      String name,
      HookPoint point,
      int priority,
      HookActionType type,
      Map<String, Object> config,
      int timeoutMs) {
    Instant created = Instant.parse("2026-12-03T00:00:00Z");
    return new HookRule(
        id,
        name,
        null,
        point,
        priority,
        true,
        HookScope.ALL,
        List.of(),
        type,
        config,
        type == HookActionType.NOTIFY_CHANNEL,
        timeoutMs,
        "admin",
        "admin",
        created,
        created);
  }

  static HookRule rule(
      String id,
      String name,
      HookPoint point,
      int priority,
      HookActionType type,
      Map<String, Object> config,
      int timeoutMs,
      List<String> allowedInputFields,
      HookScope scope) {
    Instant created = Instant.parse("2026-12-03T00:00:00Z");
    return new HookRule(
        id,
        name,
        null,
        point,
        priority,
        true,
        scope,
        allowedInputFields,
        type,
        config,
        type == HookActionType.NOTIFY_CHANNEL,
        timeoutMs,
        "admin",
        "admin",
        created,
        created);
  }

  /** 内存规则存储：所有列表按确定性顺序返回。 */
  static final class InMemoryHookRuleStore implements HookRuleStore {

    private final CopyOnWriteArrayList<HookRule> rules = new CopyOnWriteArrayList<>();

    void add(HookRule... entries) {
      rules.addAll(List.of(entries));
    }

    @Override
    public List<HookRule> listAll() {
      return sorted(rules);
    }

    @Override
    public List<HookRule> listEnabled() {
      List<HookRule> enabled = new ArrayList<>();
      for (HookRule rule : rules) {
        if (rule.enabled()) {
          enabled.add(rule);
        }
      }
      return sorted(enabled);
    }

    @Override
    public Optional<HookRule> findById(String hookId) {
      for (HookRule rule : rules) {
        if (rule.id().equals(hookId)) {
          return Optional.of(rule);
        }
      }
      return Optional.empty();
    }

    @Override
    public Optional<HookRule> findByName(String name) {
      for (HookRule rule : rules) {
        if (rule.name().equals(name)) {
          return Optional.of(rule);
        }
      }
      return Optional.empty();
    }

    @Override
    public HookRule save(HookRule rule) {
      rules.removeIf(existing -> existing.id().equals(rule.id()));
      rules.add(rule);
      return rule;
    }

    @Override
    public boolean deleteById(String hookId) {
      return rules.removeIf(rule -> rule.id().equals(hookId));
    }

    @Override
    public long countEnabledByHookPoint(HookPoint hookPoint) {
      return rules.stream().filter(rule -> rule.enabled() && rule.hookPoint() == hookPoint).count();
    }

    private static List<HookRule> sorted(List<HookRule> source) {
      List<HookRule> copy = new ArrayList<>(source);
      copy.sort(HookRule.DETERMINISTIC_ORDER);
      return List.copyOf(copy);
    }
  }

  /** 内存审计 + 唯一键占坑：模拟 UNIQUE (hook_id, event_id) 的并发原子性。 */
  static final class InMemoryHookExecutionAuditor implements HookExecutionAuditor {

    private final AtomicLong ids = new AtomicLong();
    private final ConcurrentMap<String, HookExecutionRecord> records = new ConcurrentHashMap<>();
    private final ConcurrentMap<Long, String> keys = new ConcurrentHashMap<>();

    @Override
    public Optional<Long> tryClaim(HookExecutionRecord initial) {
      String key = key(initial.hookId(), initial.eventId());
      long id = ids.incrementAndGet();
      HookExecutionRecord stored =
          new HookExecutionRecord(
              id,
              initial.hookId(),
              initial.hookName(),
              initial.hookPoint(),
              initial.actionType(),
              initial.eventId(),
              initial.runId(),
              initial.sessionId(),
              initial.toolCallId(),
              initial.toolName(),
              initial.profileName(),
              initial.runMode(),
              initial.executionOrder(),
              initial.decision(),
              initial.status(),
              initial.executionMode(),
              initial.reason(),
              initial.inputSummaryJson(),
              initial.durationMs(),
              initial.traceId(),
              initial.createdAt(),
              null);
      HookExecutionRecord previous = records.putIfAbsent(key, stored);
      if (previous != null) {
        return Optional.empty();
      }
      keys.put(id, key);
      return Optional.of(id);
    }

    @Override
    public void complete(
        long executionId,
        HookDecision decision,
        HookExecutionStatus status,
        HookExecutionMode executionMode,
        String reason,
        long durationMs,
        Instant finishedAt) {
      String key = keys.get(executionId);
      if (key == null) {
        return;
      }
      records.computeIfPresent(
          key,
          (ignored, current) ->
              new HookExecutionRecord(
                  current.id(),
                  current.hookId(),
                  current.hookName(),
                  current.hookPoint(),
                  current.actionType(),
                  current.eventId(),
                  current.runId(),
                  current.sessionId(),
                  current.toolCallId(),
                  current.toolName(),
                  current.profileName(),
                  current.runMode(),
                  current.executionOrder(),
                  decision,
                  status,
                  executionMode,
                  reason,
                  current.inputSummaryJson(),
                  durationMs,
                  current.traceId(),
                  current.createdAt(),
                  finishedAt));
    }

    @Override
    public Optional<HookExecutionRecord> findByHookIdAndEventId(String hookId, String eventId) {
      return Optional.ofNullable(records.get(key(hookId, eventId)));
    }

    @Override
    public List<HookExecutionRecord> findByRunId(String runId) {
      List<HookExecutionRecord> matched = new ArrayList<>();
      for (HookExecutionRecord record : records.values()) {
        if (runId != null && runId.equals(record.runId())) {
          matched.add(record);
        }
      }
      matched.sort(
          Comparator.comparing(HookExecutionRecord::createdAt)
              .thenComparing(HookExecutionRecord::id));
      return List.copyOf(matched);
    }

    List<HookExecutionRecord> all() {
      return List.copyOf(records.values());
    }

    private static String key(String hookId, String eventId) {
      return hookId + "\u0000" + eventId;
    }
  }

  /** 记录每次工具审计条目。 */
  static final class RecordingToolInvocationAuditor implements ToolInvocationAuditor {

    private final CopyOnWriteArrayList<ToolInvocationAuditEntry> entries =
        new CopyOnWriteArrayList<>();

    @Override
    public void record(
        String sessionId,
        String toolName,
        String inputJson,
        String resultJson,
        boolean success,
        String errorMessage,
        long durationMs) {
      entries.add(
          new ToolInvocationAuditEntry(
              sessionId,
              null,
              null,
              com.sableos.core.tool.ToolExecutionMode.REAL,
              toolName,
              inputJson,
              resultJson,
              success,
              errorMessage,
              durationMs));
    }

    @Override
    public void record(ToolInvocationAuditEntry entry) {
      entries.add(entry);
    }

    List<ToolInvocationAuditEntry> entries() {
      return List.copyOf(entries);
    }
  }

  /** 可计数工具。 */
  static final class CountingTool implements SableTool {

    private final String name;
    private final AtomicInteger executions = new AtomicInteger();
    private final AtomicReferenceResult result = new AtomicReferenceResult();

    CountingTool(String name, ToolResult result) {
      this.name = name;
      this.result.set(result);
    }

    void result(ToolResult next) {
      result.set(next);
    }

    int executions() {
      return executions.get();
    }

    @Override
    public String getName() {
      return name;
    }

    @Override
    public String getDescription() {
      return "计数测试工具";
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\"}";
    }

    @Override
    public com.sableos.core.tool.ToolExecutionAttributes executionAttributes() {
      return new com.sableos.core.tool.ToolExecutionAttributes(
          false, false, SideEffectClass.EXTERNAL_NOTIFY);
    }

    @Override
    public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
      executions.incrementAndGet();
      return result.get();
    }
  }

  /** 单工具目录。 */
  static final class Catalog implements ToolCatalog {

    private final Map<String, SableTool> tools;

    Catalog(SableTool... entries) {
      Map<String, SableTool> map = new ConcurrentHashMap<>();
      for (SableTool tool : entries) {
        map.put(tool.getName(), tool);
      }
      this.tools = Map.copyOf(map);
    }

    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.copyOf(tools.values());
    }

    @Override
    public SableTool find(String name) {
      return tools.get(name);
    }

    @Override
    public boolean isAvailable(String name) {
      return tools.containsKey(name);
    }
  }

  static SensitiveDataSanitizer sanitizer(String... secrets) {
    return new SensitiveDataSanitizer(List.of(secrets));
  }

  private static final class AtomicReferenceResult {

    private volatile ToolResult value;

    void set(ToolResult next) {
      this.value = next;
    }

    ToolResult get() {
      return value;
    }
  }
}
